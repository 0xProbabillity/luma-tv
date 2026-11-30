package dev.luma.tv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Luma updates itself from its GitHub releases.
 *
 *  Every six hours (and when asked) it reads the list of releases, one small request that costs nothing when
 *  nothing changed (ETag). A newer version downloads in the background (resuming where a broken download stopped),
 *  is checked against the SHA-256 GitHub publishes and must be signed with the same key as the Luma on the TV.
 *  Then, by Settings → Automatic updates:
 *  - Automatic: installed at a quiet moment (the TV goes to sleep, or Luma has been in the background for a while),
 *    without a prompt where the TV allows it (Installer); Home then says what's new.
 *  - Notify only: a small "Update" button on Home; one press installs it.
 *  - Off: no requests at all; Settings → Check for updates still works.
 *  Earlier versions: Android's own rollback where the silent install kept one, else any older release. */
final class Updater {
    static final String REPO = "0xProbabillity/luma-tv", ASSET = "luma-tv.apk";
    static final String MODE = "update_mode";
    static final int AUTOMATIC = 0, NOTIFY = 1, OFF = 2;
    static final String[] MODES = {say("Automatic"), say("Notify only"), say("Off")};
    /** Marks English text shown to people (through L.t) for tools/i18n.py; returns it as it is. */
    static String say(String english) { return english; }
    private static final long EVERY = 6 * 3600_000L, QUIET = 2 * 60_000L;

    enum Phase { IDLE, CHECKING, DOWNLOADING, READY, INSTALLING, CONFIRMING }

    /** One GitHub release with its APK. */
    static final class Release {
        String version, tag, notes = "", url, digest = "";
        long size, published;
        boolean newer;
        /** Versions before 2.8 can't update themselves: going back to one would end updates for good. */
        boolean hasUpdater() { return compare(version, "2.8") >= 0; }
    }

    private static Updater instance;
    private final Context app;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "luma-updates"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); return t; });
    private final List<Runnable> listeners = new ArrayList<>();
    private volatile Phase phase = Phase.IDLE;
    private volatile int progress;
    private volatile String problem;
    private volatile List<Release> releases = new ArrayList<>();
    private volatile Release latest;
    private boolean visible, screenOn = true;
    private long hiddenSince, screenOffAt;
    /** The version Luma was before this start, when this start is the first after an update; else null. */
    private String updatedFrom;
    /** Release versions Android can roll back to (silent installs keep one), by version code. */
    private volatile List<Long> rollbacks = new ArrayList<>();

    static synchronized Updater get(Context c) { if (instance == null) instance = new Updater(c.getApplicationContext()); return instance; }

    private Updater(Context app) {
        this.app = app;
        prefs = app.getSharedPreferences("luma", Context.MODE_PRIVATE);
        long code = versionCode(), seen = prefs.getLong("update_seen_code", 0);
        if (seen > 0 && code != seen) {
            updatedFrom = prefs.getString("update_seen_name", "");
            prefs.edit().putString("update_from", updatedFrom).putLong("update_done_at", System.currentTimeMillis()).putBoolean("update_whats_new", code > seen).apply();
            Diag.log("Update", (code > seen ? "updated from " : "went back from ") + updatedFrom + " to " + version());
        }
        prefs.edit().putLong("update_seen_code", code).putString("update_seen_name", version()).remove("update_installing").apply();
        // Back from a rollback: Android restored the settings from before that update, so the version left behind
        // is noted outside them (a file in Luma's external folder, which a rollback doesn't touch).
        File marker = rollbackMarker();
        if (marker != null && marker.exists()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(marker), StandardCharsets.UTF_8))) {
                String left = r.readLine();
                if (left != null && compare(left.trim(), version()) > 0) { prefs.edit().putString("update_skip", left.trim()).putBoolean("update_whats_new", false).remove("update_ready").apply(); cleanDownloads(null); }
            } catch (IOException ignored) {}
            marker.delete();
        }
        releases = parse(prefs.getString("update_cache", ""));
        latest = newest(releases);
        // A ready download of this very version (or an older one) has done its job.
        String ready = prefs.getString("update_ready", "");
        if (!ready.isEmpty() && latest != null && latest.newer && ready.equals(latest.version) && file(ready).exists()) phase = Phase.READY;
        else if (latest == null || !latest.newer) cleanDownloads(null);   // a half-finished download of a newer one stays, to resume
        IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_OFF); screen.addAction(Intent.ACTION_SCREEN_ON);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                screenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
                if (!screenOn) { screenOffAt = SystemClock.elapsedRealtime(); quietMoment(); }
            }
        }, screen);
        main.postDelayed(tick, 20_000);
        // The version Android kept for Earlier versions (one quick local command), once Home has settled.
        main.postDelayed(() -> { if (silent()) worker.execute(() -> { rollbacks = Installer.rollbacks(app); changed(); }); }, 8_000);
    }

    /* ---------- State, for Home and Settings ---------- */

    void listen(Runnable r) { if (!listeners.contains(r)) listeners.add(r); }
    void unlisten(Runnable r) { listeners.remove(r); }
    private void changed() { main.post(() -> { for (Runnable r : new ArrayList<>(listeners)) r.run(); }); }

    int mode() { int m = prefs.getInt(MODE, AUTOMATIC); return m < AUTOMATIC || m > OFF ? AUTOMATIC : m; }
    void setMode(int m) { prefs.edit().putInt(MODE, m).apply(); if (m != OFF) checkSoon(); changed(); }
    Phase phase() { return phase; }
    int progress() { return progress; }
    /** What went wrong last, in English (shown through L.t), or null. */
    String problem() { return problem; }
    /** A newer release, or null. */
    Release update() { Release r = latest; return r != null && r.newer ? r : null; }
    /** One line for problem reports and dumpsys. */
    String summary() {
        Release u = update();
        return "mode=" + mode() + " phase=" + phase + " update=" + (u == null ? "-" : u.version) + " releases=" + releases.size()
            + " checked=" + checkedAt() + " silent=" + silent() + " rollbacks=" + rollbacks + " skip=" + prefs.getString("update_skip", "-") + " problem=" + problem;
    }
    List<Release> releases() { return releases; }
    long checkedAt() { return prefs.getLong("update_checked", 0); }
    boolean everChecked() { return checkedAt() > 0; }
    /** After an update: the version this Luma replaced, while Home still offers what's new. */
    String whatsNewFrom() {
        if (!prefs.getBoolean("update_whats_new", false)) return null;
        if (System.currentTimeMillis() - prefs.getLong("update_done_at", 0) > 3 * 86400_000L) return null;
        return prefs.getString("update_from", "");
    }
    void whatsNewSeen() { prefs.edit().putBoolean("update_whats_new", false).apply(); changed(); }
    /** The release of the running version (its notes), if GitHub has it. */
    Release current() { for (Release r : releases) if (compare(r.version, version()) == 0) return r; return null; }
    /** Home hides its Update button for a few days after Later. */
    boolean postponed() {
        Release r = update();
        if (r != null && (skipped(r) || r.version.equals(prefs.getString("update_bad", "")))) return true;
        return r != null && r.version.equals(prefs.getString("update_later", "")) && System.currentTimeMillis() - prefs.getLong("update_later_at", 0) < 3 * 86400_000L;
    }
    /** The version the owner rolled back from: never downloaded or installed by itself again (a newer one is). */
    boolean skipped(Release r) { return r.version.equals(prefs.getString("update_skip", "")); }
    private File rollbackMarker() { File d = app.getExternalFilesDir(null); return d == null ? null : new File(d, "rolled-back-from.txt"); }
    void later() { Release r = update(); if (r != null) prefs.edit().putString("update_later", r.version).putLong("update_later_at", System.currentTimeMillis()).apply(); changed(); }
    /** True where updates install without any prompt: the TV's debug shell allowed Luma. */
    boolean silent() { return Adb.get(app).silent(); }
    List<Long> rollbacks() { return rollbacks; }

    String version() { try { return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return ""; } }
    long versionCode() {
        try { PackageInfo p = app.getPackageManager().getPackageInfo(app.getPackageName(), 0); return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode; }
        catch (PackageManager.NameNotFoundException e) { return 0; }
    }

    /** Home is on screen (or not): installs wait for Luma to be out of sight. */
    /** Home was on screen, or was when the TV went to sleep: after an install, Home opens again (asleep, it is there
     *  when the TV wakes; otherwise the TV would bring back whichever app ran before). */
    private boolean inFront() {
        return visible || (!screenOn && screenOffAt > 0 && Math.abs(hiddenSince - screenOffAt) < 3000);
    }
    void visible(boolean on) {
        visible = on;
        if (!on) { hiddenSince = SystemClock.elapsedRealtime(); main.removeCallbacks(quiet); main.postDelayed(quiet, QUIET + 1000); }
        else { main.removeCallbacks(quiet); if (due()) checkSoon(); }
    }
    private final Runnable quiet = this::quietMoment;

    /* ---------- Checking ---------- */

    private final Runnable tick = new Runnable() { public void run() { if (due()) check(false); main.postDelayed(this, 3600_000L); } };
    private boolean due() { return mode() != OFF && System.currentTimeMillis() - checkedAt() > EVERY; }
    private void checkSoon() { main.removeCallbacks(soon); main.postDelayed(soon, 4000); }
    private final Runnable soon = () -> { if (mode() != OFF) check(false); };

    /** Reads the releases; manual: from Settings, even with updates off, and it shows its problems. */
    void check(boolean manual) {
        if (phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.INSTALLING) return;
        Phase before = phase;
        phase = Phase.CHECKING; problem = null; changed();
        worker.execute(() -> {
            try {
                List<Release> list = fetch();
                releases = list; latest = newest(list);
                prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply();
                Release r = update();
                Diag.log("Update", (manual ? "checked by hand: " : "checked: ") + list.size() + " releases, " + (r == null ? "up to date" : r.version + " available"));
                if (r != null && phaseReady(r)) phase = Phase.READY;
                else phase = Phase.IDLE;
                if (r != null && (skipped(r) || r.version.equals(prefs.getString("update_bad", ""))) && !manual) r = null;
                rollbacks = silent() ? Installer.rollbacks(app) : new ArrayList<>();
                changed();
                if (r != null && phase != Phase.READY) download(r, manual);
                else if (phase == Phase.READY) quietMoment();
            } catch (IOException | RuntimeException e) {
                Diag.warn("Update", "check failed", e);
                phase = before == Phase.READY ? Phase.READY : Phase.IDLE;
                if (manual) problem = online() ? say("Couldn't reach GitHub. Try again later.") : say("No internet connection.");
                changed();
            }
        });
    }
    /** A download that is there and still matches GitHub's checksum (a rollback restores old files with old data). */
    private boolean phaseReady(Release r) {
        File f = file(r.version);
        if (!r.version.equals(prefs.getString("update_ready", "")) || !f.exists()) return false;
        try { if (r.digest.isEmpty() || r.digest.equalsIgnoreCase(sha256(f))) return true; } catch (IOException ignored) {}
        f.delete(); prefs.edit().remove("update_ready").apply();
        return false;
    }

    /** For QA: `adb shell setprop log.tag.luma.updates http://<computer>:8000` reads releases from there instead of
     *  GitHub (a system property only the shell can set, so no app on the TV can redirect Luma's updates). */
    private static String feed() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", "log.tag.luma.updates"});
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) { String s = r.readLine(); if (s != null && s.startsWith("http")) return s.trim(); }
        } catch (IOException | RuntimeException ignored) {}
        return null;
    }

    private List<Release> fetch() throws IOException {
        String test = feed();
        URL url = new URL(test != null ? test + "/releases.json" : "https://api.github.com/repos/" + REPO + "/releases?per_page=30");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "LumaTV/" + version());
        String etag = prefs.getString("update_etag", ""), cache = prefs.getString("update_cache", "");
        if (!etag.isEmpty() && !cache.isEmpty() && test == null) c.setRequestProperty("If-None-Match", etag);
        try {
            int code = c.getResponseCode();
            if (code == 304) return parse(cache);
            if (code == 403 || code == 429) return latestFromPage();   // GitHub's hourly limit for this address
            if (code != 200) throw new IOException("HTTP " + code);
            String body = read(c.getInputStream());
            List<Release> list = parse(body);
            prefs.edit().putString("update_cache", body).putString("update_etag", test == null && c.getHeaderField("ETag") != null ? c.getHeaderField("ETag") : "").apply();
            return list;
        } finally { c.disconnect(); }
    }

    /** Without the API: github.com/…/releases/latest redirects to the latest tag. No notes or checksum then; the
     *  signature check still applies. */
    private List<Release> latestFromPage() throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://github.com/" + REPO + "/releases/latest").openConnection();
        c.setInstanceFollowRedirects(false); c.setConnectTimeout(15000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "LumaTV/" + version());
        try {
            String to = c.getHeaderField("Location");
            if (to == null || !to.contains("/tag/")) throw new IOException("No latest release");
            String tag = to.substring(to.lastIndexOf("/tag/") + 5);
            List<Release> list = new ArrayList<>(parse(prefs.getString("update_cache", "")));
            for (Release r : list) if (r.tag.equals(tag)) return list;
            Release r = new Release(); r.tag = tag; r.version = tag.replaceFirst("^[vV]", "");
            r.url = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + ASSET;
            r.newer = compare(r.version, version()) > 0;
            list.add(0, r);
            return list;
        } finally { c.disconnect(); }
    }

    private List<Release> parse(String json) {
        List<Release> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONArray a = new JSONArray(json);
            String mine = version();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (o.optBoolean("draft") || o.optBoolean("prerelease")) continue;
                JSONArray assets = o.optJSONArray("assets");
                if (assets == null) continue;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject asset = assets.getJSONObject(j);
                    if (!ASSET.equals(asset.optString("name"))) continue;
                    Release r = new Release();
                    r.tag = o.optString("tag_name");
                    r.version = r.tag.replaceFirst("^[vV]", "");
                    if (!r.version.matches("\\d+(\\.\\d+)*")) break;
                    r.notes = o.optString("body", "");
                    r.url = asset.optString("browser_download_url");
                    r.size = asset.optLong("size");
                    String d = asset.optString("digest", "");
                    r.digest = d.startsWith("sha256:") ? d.substring(7) : "";
                    r.published = date(o.optString("published_at"));
                    r.newer = compare(r.version, mine) > 0;
                    out.add(r);
                    break;
                }
            }
        } catch (Exception ignored) {}
        java.util.Collections.sort(out, (x, y) -> compare(y.version, x.version));
        return out;
    }
    private static Release newest(List<Release> list) { return list.isEmpty() ? null : list.get(0); }
    private static long date(String iso) {
        try { java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US); f.setTimeZone(java.util.TimeZone.getTimeZone("UTC")); return f.parse(iso).getTime(); }
        catch (Exception e) { return 0; }
    }
    /** 2.10 is newer than 2.9; 2.6.1 newer than 2.6. */
    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }
    private static int num(String s) { try { return Integer.parseInt(s.replaceAll("\\D.*", "")); } catch (NumberFormatException e) { return 0; } }
    private boolean online() {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        android.net.NetworkInfo n = cm == null ? null : cm.getActiveNetworkInfo();
        return n != null && n.isConnected();
    }

    /* ---------- Downloading ---------- */

    private File dir() { File d = new File(app.getFilesDir(), "updates"); d.mkdirs(); return d; }
    File file(String version) { return new File(dir(), "luma-" + version + ".apk"); }
    private void cleanDownloads(String keep) {
        File[] files = dir().listFiles();
        if (files != null) for (File f : files) if (keep == null || !f.getName().startsWith("luma-" + keep + ".apk")) f.delete();
        if (keep == null) prefs.edit().remove("update_ready").apply();
    }

    /** Downloads a release (in the background) and checks it; then installs it if that's the plan. */
    void download(Release r, boolean manual) {
        if (phase == Phase.DOWNLOADING || phase == Phase.INSTALLING) return;
        phase = Phase.DOWNLOADING; progress = 0; problem = null; changed();
        worker.execute(() -> {
            try {
                File apk = fetchApk(r);
                verify(apk, r);
                Diag.log("Update", "downloaded and verified " + r.version + " (" + apk.length() / 1024 + " KB)");
                if (r.newer) prefs.edit().putString("update_ready", r.version).apply();
                phase = Phase.READY; retries = 0; changed();
                if (installAfter == r) { installAfter = null; main.post(() -> install(r, true)); }
                else if (r.newer) quietMoment();
            } catch (Bad e) {
                Diag.warn("Update", "refused " + r.version + ": " + e.getMessage());
                file(r.version).delete();
                // Signed with another key: no point downloading it again by itself every few hours.
                if (e.getMessage().startsWith("This Luma was built")) prefs.edit().putString("update_bad", r.version).apply();
                phase = Phase.IDLE; problem = e.getMessage(); changed();
            } catch (IOException | RuntimeException e) {
                Diag.warn("Update", "download failed", e);
                phase = Phase.IDLE; problem = manual || r.newer ? (online() ? say("The download stopped. Luma will try again.") : say("No internet connection.")) : null; changed();
                // A dropped Wi-Fi or a slow mirror: try again in 2, 10 and 30 minutes, resuming where it stopped.
                if (r.newer && retries < RETRY.length) { long wait = RETRY[retries++]; main.postDelayed(() -> { if (mode() != OFF && phase == Phase.IDLE && update() == r) download(r, false); }, wait); }
            }
        });
    }
    private static final long[] RETRY = {2 * 60_000L, 10 * 60_000L, 30 * 60_000L};
    private int retries;
    /** An update that must not be installed, with the reason in English. */
    static final class Bad extends IOException { Bad(String why) { super(why); } }

    private File fetchApk(Release r) throws IOException {
        File done = file(r.version), part = new File(done.getPath() + ".part");
        if (done.exists() && (r.size <= 0 || done.length() == r.size)) return done;
        cleanDownloads(r.version);
        long have = part.exists() ? part.length() : 0;
        String test = feed();
        String source = test != null && !r.url.startsWith("http") ? test + "/" + r.url : r.url;
        HttpURLConnection c = (HttpURLConnection) new URL(source).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "LumaTV/" + version());
        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
        try {
            int code = c.getResponseCode();
            if (code == 416) { part.delete(); throw new IOException("Range"); }
            if (code != 200 && code != 206) throw new IOException("HTTP " + code);
            boolean append = code == 206 && have > 0;
            long total = r.size > 0 ? r.size : (append ? have : 0) + Math.max(0, c.getContentLength());
            long got = append ? have : 0;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[65536]; long shown = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n); got += n;
                    if (total > 0 && got - shown > total / 50) { shown = got; progress = (int) Math.min(99, got * 100 / total); changed(); }
                }
            }
            if (r.size > 0 && part.length() != r.size) { if (part.length() > r.size) part.delete(); throw new IOException("Short download"); }
            if (!part.renameTo(done)) throw new IOException("Rename");
            return done;
        } finally { c.disconnect(); }
    }

    /** The checksum GitHub published, the same app, and the same signing key as the Luma installed now. */
    private void verify(File apk, Release r) throws IOException {
        if (!r.digest.isEmpty() && !r.digest.equalsIgnoreCase(sha256(apk))) throw new Bad(say("The download was damaged. Luma will download it again."));
        PackageManager pm = app.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo theirs = pm.getPackageArchiveInfo(apk.getPath(), flags);
        if (theirs == null || !app.getPackageName().equals(theirs.packageName)) throw new Bad(say("This file isn't Luma."));
        try {
            PackageInfo mine = pm.getPackageInfo(app.getPackageName(), flags);
            Set<String> a = signers(mine), b = signers(theirs);
            if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) throw new Bad(say("This Luma was built on a computer, so it can't install updates from GitHub. Install Luma from GitHub once to get updates."));
        } catch (PackageManager.NameNotFoundException ignored) {}
    }
    private static Set<String> signers(PackageInfo p) {
        Set<String> out = new HashSet<>();
        Signature[] s = null;
        if (Build.VERSION.SDK_INT >= 28 && p.signingInfo != null) s = p.signingInfo.hasMultipleSigners() ? p.signingInfo.getApkContentsSigners() : p.signingInfo.getSigningCertificateHistory();
        else if (p.signatures != null) s = p.signatures;
        if (s == null) return out;
        // The history lists past keys too; the current one is last. Comparing the last of each is enough.
        if (Build.VERSION.SDK_INT >= 28 && p.signingInfo != null && !p.signingInfo.hasMultipleSigners() && s.length > 1) s = new Signature[]{s[s.length - 1]};
        for (Signature sig : s) out.add(hex(digest(sig.toByteArray())));
        return out;
    }
    static String sha256(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            return hex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }
    private static byte[] digest(byte[] b) { try { return MessageDigest.getInstance("SHA-256").digest(b); } catch (java.security.NoSuchAlgorithmException e) { return b; } }
    private static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x)); return s.toString(); }
    private static String read(InputStream in) throws IOException {
        try (InputStream i = in) { java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[16384]; for (int n; (n = i.read(buf)) > 0; ) b.write(buf, 0, n); return b.toString("UTF-8"); }
    }

    /* ---------- Installing ---------- */

    /** Automatic updates go in when nobody is looking: the screen is off, or Luma has been in the background for a
     *  couple of minutes (an app is open; Luma isn't on screen to restart) with no phone remote in use. */
    private void quietMoment() {
        if (mode() != AUTOMATIC || phase != Phase.READY) return;
        Release r = update(); if (r == null || skipped(r)) return;
        boolean away = !visible && SystemClock.elapsedRealtime() - hiddenSince >= QUIET;
        if (!(away || !screenOn) || Remote.get(app).phones() > 0 || Voice.get(app).listening()) return;
        if (silent()) install(r, false);
        else if (Build.VERSION.SDK_INT >= 31 && Installer.allowed(app) && !prefs.getBoolean("update_asks", false)) install(r, false);
    }

    /** Pressed Update while the download runs: it installs as soon as it's ready. */
    private volatile Release installAfter;
    void installWhenReady(Release r) { installAfter = r; changed(); }
    boolean installQueued() { return installAfter != null; }

    /** Installs a downloaded release now. userAsked: from Home or Settings (Luma is on screen and comes back). */
    void install(Release r, boolean userAsked) {
        if (phase == Phase.INSTALLING) return;
        File apk = file(r.version);
        if (!apk.exists()) { if (userAsked) installAfter = r; download(r, userAsked); return; }
        phase = Phase.INSTALLING; problem = null; changed();
        Diag.log("Update", "installing " + r.version + (userAsked ? ", asked by the owner" : ", automatically") + (silent() ? ", silent" : ", Android's installer"));
        prefs.edit().putLong("update_installing", System.currentTimeMillis()).apply();
        worker.execute(() -> {
            try {
                String sha = sha256(apk);
                if (!r.digest.isEmpty() && !r.digest.equalsIgnoreCase(sha)) {
                    apk.delete(); prefs.edit().remove("update_ready").apply();
                    phase = Phase.IDLE; changed(); if (userAsked) installAfter = r; main.post(() -> download(r, userAsked)); return;
                }
                boolean older = compare(r.version, version()) < 0;
                if (older) { File marker = rollbackMarker(); if (marker != null) try (OutputStream o = new FileOutputStream(marker)) { o.write(version().getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) {} }
                if (silent()) {
                    try {
                        Installer.shell(app, apk, sha, inFront(), older);
                        // Luma ends when the install succeeds; still here a while later means it failed.
                        for (int i = 0; i < 40; i++) {
                            SystemClock.sleep(1500);
                            String log = Installer.shellLog(app);
                            if (log.contains("Failure")) { installFailed(false, log); return; }
                        }
                        installFailed(false, "timeout");
                        return;
                    } catch (Adb.NotAllowed e) { prefs.edit().putBoolean(Adb.APPROVED, false).apply(); }
                }
                if (older) { installFailed(false, "downgrade"); return; }
                if (!Installer.allowed(app)) {
                    prefs.edit().putLong(AWAITING, System.currentTimeMillis()).apply();
                    phase = Phase.READY; problem = "@unknown-sources"; changed(); return;
                }
                Installer.session(app, apk, userAsked);
            } catch (IOException | RuntimeException e) {
                installFailed(false, String.valueOf(e.getMessage()));
            }
        });
    }
    /** Back to the version Android kept from before the last silent update. */
    void rollback() {
        if (phase == Phase.INSTALLING) return;
        phase = Phase.INSTALLING; problem = null; changed();
        Diag.log("Update", "rolling back from " + version());
        worker.execute(() -> {
            try {
                File marker = rollbackMarker();
                if (marker != null) try (OutputStream o = new FileOutputStream(marker)) { o.write(version().getBytes(StandardCharsets.UTF_8)); }
                Installer.rollback(app, inFront());
                for (int i = 0; i < 40; i++) {
                    SystemClock.sleep(1500);
                    String log = Installer.shellLog(app);
                    if (!log.isEmpty() && !log.contains("Success")) { installFailed(false, log); return; }
                }
                installFailed(false, "timeout");
            } catch (IOException | RuntimeException e) { installFailed(false, String.valueOf(e.getMessage())); }
        });
    }

    /* ---------- Install without asking: the TV's debug shell ---------- */

    private volatile boolean askingShell;
    boolean askingShell() { return askingShell; }
    /** Asks the TV to allow Luma's debugging key (its own prompt, once); the row in Settings follows. */
    void askShell() {
        if (askingShell) return;
        askingShell = true; changed();
        worker.execute(() -> {
            try { Adb.get(app).exec("echo ok", null, true, 10000); rollbacks = Installer.rollbacks(app); }
            catch (IOException | RuntimeException e) { problem = null; }
            askingShell = false; changed();
        });
    }
    void clearProblem() { problem = null; }

    private static final String AWAITING = "update_awaiting_permission";
    /** Back from "Install unknown apps": the update the owner asked for continues by itself once it's allowed. Kept
     *  on disk, as allowing it restarts Luma's process on some TVs (Android 11); the wait lasts a quarter hour. */
    void resumeIfAllowed() {
        long since = prefs.getLong(AWAITING, 0);
        if (since == 0) return;
        if (Math.abs(System.currentTimeMillis() - since) > 15 * 60_000L) { prefs.edit().remove(AWAITING).apply(); return; }
        if (!Installer.allowed(app)) return;
        prefs.edit().remove(AWAITING).apply();
        Release r = update();
        if (r != null) install(r, true);
    }

    /** The owner chose Not now: no update starts by itself when they come back from Settings later. */
    void stopWaiting() { prefs.edit().remove(AWAITING).apply(); }

    /** Whether this TV lets an app go back to an older version in place (debuggable builds): Android refuses it
     *  elsewhere, even from the debug shell, so Earlier versions offers only the rollback Android kept. */
    boolean downgrades() {
        if (!silent()) return false;
        if ((app.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return true;
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", "ro.debuggable"});
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) { return "1".equals(r.readLine()); }
        } catch (IOException | RuntimeException e) { return false; }
    }

    /** Release notes as plain text for the TV: no Markdown marks, bullets as "•", install instructions for computers
     *  left out (they're for people reading on GitHub). */
    static String notes(String md) {
        if (md == null) return "";
        StringBuilder out = new StringBuilder();
        boolean blank = false;
        for (String raw : md.replace("\r", "").replaceAll("(?s)<!--.*?-->", "").split("\n")) {
            String l = raw.trim();
            if (l.startsWith("Install:") || l.startsWith("```")) continue;
            l = l.replaceAll("^#+\\s*", "").replaceAll("^[-*+]\\s+", "•  ")
                .replaceAll("!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replaceAll("\\*\\*|__|`", "").replaceAll("(?<![\\w*])[*_](\\S[^*_]*?)[*_](?![\\w*])", "$1");
            if (l.isEmpty()) { blank = out.length() > 0; continue; }
            if (blank) out.append('\n');
            if (out.length() > 0) out.append('\n');
            out.append(l); blank = false;
        }
        return out.toString();
    }

    /* ---------- PackageInstaller's answers (Installer.Result) ---------- */

    void confirming() { phase = Phase.CONFIRMING; changed(); }
    /** An automatic install on a TV that asks first: Home's button waits for the owner. */
    void needsConfirmation() { prefs.edit().putBoolean("update_asks", true).apply(); phase = Phase.READY; changed(); }
    void installed() { phase = Phase.IDLE; changed(); }
    void installFailed(boolean cancelled, String detail) {
        Diag.warn("Update", "install failed: " + detail);
        prefs.edit().remove("update_installing").apply();
        phase = file(latest != null ? latest.version : "").exists() ? Phase.READY : Phase.IDLE;
        problem = cancelled ? null
            : detail != null && detail.contains("downgrade") ? say("Android doesn't allow going back to an earlier version on this TV without removing Luma.")
            : detail != null && (detail.contains("STORAGE") || detail.contains("space")) ? say("Not enough free space on the TV.")
            : detail != null && detail.contains("SIGNATURES") ? say("This Luma was built on a computer, so it can't install updates from GitHub. Install Luma from GitHub once to get updates.")
            : say("The update didn't install. Try again, or install it from a computer.");
        changed();
    }
}

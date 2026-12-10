package dev.luma.tv;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** Luma's own diagnostics, for Settings → Report a problem: a short journal of what Luma did and what went wrong
 *  (updates, the phone remote, voice, network), and a file for every crash. Nothing leaves the TV by itself: the
 *  owner sees the report on their phone (Reports) and shares it if they want to.
 *
 *  Everything here is for the developer, in English; personal data is taken out of the report (redact()). */
final class Diag {
    private Diag() {}
    private static final long JOURNAL_MAX = 160 * 1024;
    private static final int CRASHES_KEPT = 5;
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "Luma diag"); t.setDaemon(true); return t; });
    private static volatile File dir;
    private static volatile Context app;
    private static final SimpleDateFormat STAMP = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);

    /** Once per process, from every entry point (Home, the accessibility service, receivers). */
    static synchronized void init(Context context) {
        if (app != null) return;
        app = context.getApplicationContext();
        File d = new File(app.getFilesDir(), "diag");
        if (!d.isDirectory() && !d.mkdirs()) return;
        dir = d;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try { crashed(thread, error); } catch (Throwable ignored) {}
            if (previous != null) previous.uncaughtException(thread, error);
            else { Process.killProcess(Process.myPid()); System.exit(10); }
        });
        log("Luma", "started " + version(app) + ", process " + Process.myPid());
    }

    /** A line in the journal (and in logcat). */
    static void log(String area, String message) { write('I', area, message, null); }
    static void warn(String area, String message) { write('W', area, message, null); }
    static void warn(String area, String message, Throwable error) { write('W', area, message, error); }

    private static void write(char level, String area, String message, Throwable error) {
        if (level == 'W') android.util.Log.w("Luma" + area, message, error); else android.util.Log.i("Luma" + area, message);
        final File d = dir;
        if (d == null) return;
        final String line;
        synchronized (STAMP) { line = STAMP.format(new Date()) + " " + level + " " + area + ": " + message + (error != null ? " — " + summary(error) : "") + "\n"; }
        WRITER.execute(() -> {
            File journal = new File(d, "journal.log");
            if (journal.length() > JOURNAL_MAX) { File old = new File(d, "journal.old"); old.delete(); journal.renameTo(old); }
            try (OutputStream out = new FileOutputStream(journal, true)) { out.write(line.getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) {}
        });
    }
    private static String summary(Throwable e) {
        StackTraceElement[] st = e.getStackTrace();
        return e + (st.length > 0 ? " at " + st[0] : "");
    }

    /** Written on the crashing thread, before the process dies: the trace, the thread and what led up to it. */
    private static void crashed(Thread thread, Throwable error) throws IOException {
        File d = dir; if (d == null) return;
        StringWriter trace = new StringWriter(); error.printStackTrace(new PrintWriter(trace));
        String when; synchronized (STAMP) { when = STAMP.format(new Date()); }
        String text = "Crash " + when + " on thread \"" + thread.getName() + "\", Luma " + version(app)
            + ", up " + (SystemClock.uptimeMillis() / 1000) + " s\n" + trace;
        try (OutputStream out = new FileOutputStream(new File(d, "crash-" + System.currentTimeMillis() + ".txt"))) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
        File journal = new File(d, "journal.log");
        try (OutputStream out = new FileOutputStream(journal, true)) { out.write((when + " E Luma: crashed — " + summary(error) + "\n").getBytes(StandardCharsets.UTF_8)); }
        File[] crashes = crashes();
        for (int i = CRASHES_KEPT; i < crashes.length; i++) crashes[i].delete();
    }

    /** Crash files, newest first. */
    static File[] crashes() {
        File d = dir; if (d == null) return new File[0];
        File[] files = d.listFiles((f, name) -> name.startsWith("crash-") && name.endsWith(".txt"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        return files;
    }
    /** Crashes in the last week, for the Settings row. */
    static int recentCrashes() {
        int n = 0; long since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        for (File f : crashes()) if (f.lastModified() > since) n++;
        return n;
    }

    /* ---------- The report ---------- */

    /** Everything a developer needs to understand a problem, as plain text, without personal data. */
    static String report(Context c) {
        init(c);
        StringBuilder b = new StringBuilder();
        String now; synchronized (STAMP) { now = STAMP.format(new Date()); }
        b.append("Luma problem report\n").append("Created ").append(now).append(" (").append(utcOffset()).append(")\n\n");
        b.append("Luma ").append(version(c)).append(", ").append(signer(c)).append('\n');
        b.append("TV: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n");
        b.append("Android ").append(Build.VERSION.RELEASE).append(", API ").append(Build.VERSION.SDK_INT).append(", patch ").append(Build.VERSION.SECURITY_PATCH).append('\n');
        b.append("Build: ").append(Build.DISPLAY).append('\n');
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        b.append("Screen: ").append(m.widthPixels).append('x').append(m.heightPixels).append(", ").append(m.densityDpi).append(" dpi\n");
        b.append("Language: TV ").append(Locale.getDefault().toLanguageTag()).append(", Luma ").append(L.code()).append('\n');
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo(); am.getMemoryInfo(mi);
            b.append("Memory: ").append(mi.availMem >> 20).append(" of ").append(mi.totalMem >> 20).append(" MB free").append(mi.lowMemory ? " (low)" : "")
             .append(", Luma may use ").append(am.getMemoryClass()).append(" MB\n");
        }
        try { StatFs fs = new StatFs(c.getFilesDir().getPath()); b.append("Storage: ").append(fs.getAvailableBytes() >> 20).append(" MB free\n"); } catch (RuntimeException ignored) {}
        b.append("Up: TV ").append(SystemClock.elapsedRealtime() / 60000).append(" min, Luma ").append((SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 60000).append(" min\n");
        b.append("Updates: ").append(Updater.get(c).summary()).append("\n\n");

        b.append("== Settings ==\n").append(settings(c)).append('\n');

        File[] crashes = crashes();
        b.append("== Crashes (").append(crashes.length).append(") ==\n");
        if (crashes.length == 0) b.append("None recorded.\n");
        for (File f : crashes) b.append(read(f, 24 * 1024)).append('\n');
        b.append('\n');

        b.append("== Journal ==\n");
        File d = dir;
        if (d != null) b.append(tail(read(new File(d, "journal.old"), (int) JOURNAL_MAX) + read(new File(d, "journal.log"), (int) JOURNAL_MAX), 120 * 1024));
        b.append('\n');

        b.append("== Warnings and errors in logcat (this run) ==\n").append(logcat()).append('\n');
        return redact(c, b.toString());
    }

    /** Settings that tell how Luma is set up: switches and choices, never text the owner typed. */
    private static String settings(Context c) {
        SharedPreferences p = c.getSharedPreferences("luma", Context.MODE_PRIVATE);
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, ?> e : new TreeMap<>(p.getAll()).entrySet()) {
            Object v = e.getValue();
            if (v instanceof Boolean || v instanceof Integer || v instanceof Float) b.append(e.getKey()).append(" = ").append(v).append('\n');
            else if (v instanceof Long) b.append(e.getKey()).append(" = ").append(v).append('\n');
            else if (v instanceof String && SAFE_TEXT.contains(e.getKey())) b.append(e.getKey()).append(" = ").append(v).append('\n');
            else if (v != null) b.append(e.getKey()).append(" = (").append(v instanceof String ? ((String) v).length() + " characters" : v.getClass().getSimpleName()).append(")\n");
        }
        return b.toString();
    }
    /** Text settings that hold nothing personal: version numbers, units, app order. */
    private static final java.util.Set<String> SAFE_TEXT = new java.util.HashSet<>(Arrays.asList(
        "temp_unit", "update_skip", "update_seen_name", "update_ready", "update_from", "update_bad", "order", "widget_order", "widget_off", "scene_app_packages", "luma_language"));

    /** Luma's warnings and errors since it started, from Android's log. */
    private static String logcat() {
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "400", "-v", "threadtime", "--pid=" + Process.myPid(), "*:W"});
            StringBuilder b = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) b.append(l).append('\n');
            }
            return b.length() == 0 ? "Nothing.\n" : tail(b.toString(), 60 * 1024);
        } catch (IOException | RuntimeException e) { return "Unavailable: " + e + "\n"; }
    }

    private static final Pattern IPV4 = Pattern.compile("\\b(?!127\\.0\\.0\\.1\\b)(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}\\.(\\d{1,3})\\b");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern MAC = Pattern.compile("\\b([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b");
    private static final Pattern SECRET = Pattern.compile("(?i)\\b(k|key|token|auth|password|api[_-]?key)=([^\\s&\"']+)");
    private static final Pattern LONG_TOKEN = Pattern.compile("\\b(sk-[A-Za-z0-9_-]{8,}|[A-Za-z0-9_-]{40,})\\b");

    /** Takes personal data out: whatever text the owner typed into Luma (their name, places, keys), addresses on the
     *  home network, e-mail addresses, hardware addresses and tokens. */
    static String redact(Context c, String text) {
        SharedPreferences p = c.getSharedPreferences("luma", Context.MODE_PRIVATE);
        ArrayList<String> typed = new ArrayList<>();
        for (Map.Entry<String, ?> e : p.getAll().entrySet())
            if (e.getValue() instanceof String && !SAFE_TEXT.contains(e.getKey())) {
                String v = ((String) e.getValue()).trim();
                if (v.length() >= 3 && v.length() < 200) typed.add(v);
            }
        typed.sort((a, b) -> b.length() - a.length());
        for (String v : typed) text = text.replace(v, "[personal]");
        text = EMAIL.matcher(text).replaceAll("[e-mail]");
        text = SECRET.matcher(text).replaceAll("$1=[hidden]");
        text = LONG_TOKEN.matcher(text).replaceAll("[token]");
        text = MAC.matcher(text).replaceAll("[mac]");
        text = IPV4.matcher(text).replaceAll("$1.x.x.$2");
        return text;
    }

    /** The time zone as an offset, not its name: the name tells where the TV is. */
    private static String utcOffset() {
        int m = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000;
        return String.format(Locale.ROOT, "UTC%s%d%s", m < 0 ? "−" : "+", Math.abs(m) / 60, m % 60 != 0 ? String.format(Locale.ROOT, ":%02d", Math.abs(m) % 60) : "");
    }
    static String version(Context c) {
        try { PackageInfo i = c.getPackageManager().getPackageInfo(c.getPackageName(), 0); return i.versionName + " (" + i.getLongVersionCode() + ")"; }
        catch (Exception e) { return "?"; }
    }
    /** The start of the signing key's fingerprint: tells a GitHub release from a build made on someone's computer. */
    private static String signer(Context c) {
        try {
            PackageInfo i = c.getPackageManager().getPackageInfo(c.getPackageName(), android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            byte[] cert = i.signingInfo.getApkContentsSigners()[0].toByteArray();
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(cert);
            StringBuilder h = new StringBuilder("key ");
            for (int k = 0; k < 4; k++) h.append(String.format(Locale.ROOT, "%02X", d[k]));
            return h.toString();
        } catch (Exception e) { return "key unknown"; }
    }
    private static String read(File f, int max) {
        if (f == null || !f.isFile()) return "";
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            long skip = Math.max(0, f.length() - max); if (skip > 0) in.skip(skip);
            byte[] data = new byte[(int) Math.min(max, f.length())]; int n = 0;
            for (int r; n < data.length && (r = in.read(data, n, data.length - n)) > 0; ) n += r;
            return new String(data, 0, n, StandardCharsets.UTF_8);
        } catch (IOException e) { return ""; }
    }
    private static String tail(String s, int max) {
        if (s.length() <= max) return s;
        int cut = s.indexOf('\n', s.length() - max);
        return "…\n" + s.substring(cut < 0 ? s.length() - max : cut + 1);
    }

    /** For QA: everything apps have published to Android TV's home screen, unfiltered (Up Next hides rows that are not
     *  browsable or whose app Luma does not list): Watch Next, then the preview channels and their programmes.
     *  adb shell dumpsys activity dev.luma.tv/.MainActivity watchnext [package] */
    static void watchNext(Context context,PrintWriter out,String pkg){
        if(!CardsWidget.listings(context)){out.println("Watch Next: no "+CardsWidget.LISTINGS+" (./luma.sh widgets grants it)");return;}
        dumpTable(context,out,"Watch Next",UpNextWidget.WATCH_NEXT,pkg,"_id","package_name","title","episode_title","watch_next_type","type","browsable","last_engagement_time_utc_millis","last_playback_position_millis","duration_millis","internal_provider_id","intent_uri");
        dumpTable(context,out,"Channels",android.net.Uri.parse("content://android.media.tv/channel"),pkg,"_id","package_name","display_name","type","browsable","internal_provider_id","app_link_intent_uri");
        dumpTable(context,out,"Preview programs",android.net.Uri.parse("content://android.media.tv/preview_program"),pkg,"_id","package_name","channel_id","title","type","browsable","live","last_playback_position_millis","duration_millis","intent_uri");
    }
    private static void dumpTable(Context context,PrintWriter out,String name,android.net.Uri uri,String pkg,String... columns){
        try(android.database.Cursor c=context.getContentResolver().query(uri,null,null,null,null)){
            if(c==null){out.println(name+": no provider");return;}
            // Filtered here: the provider refuses a selection from apps.
            int p=c.getColumnIndex("package_name"),rows=0;StringBuilder all=new StringBuilder();
            while(c.moveToNext()){
                if(pkg!=null&&(p<0||!pkg.equals(c.getString(p))))continue;rows++;
                StringBuilder b=new StringBuilder("  ");
                for(String col:columns){int i=c.getColumnIndex(col);if(i<0||c.isNull(i))continue;String v=c.getString(i);if(v.length()>160)v=v.substring(0,160)+"…";b.append(col).append('=').append(v).append("  ");}
                all.append(b).append('\n');
            }
            out.println(name+": "+rows+" rows");out.print(all);
        }catch(RuntimeException e){out.println(name+": "+e);}
    }
}

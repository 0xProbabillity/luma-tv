package dev.luma.tv;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Puts a downloaded Luma on the TV, one of two ways.
 *
 *  Silent: where the owner allowed Luma on the TV's debug shell (Adb), the APK is copied to the shell's own folder,
 *  checked there, and installed by a detached `pm install` that outlives Luma (installing Luma ends its process).
 *  Android keeps a rollback of the previous version with its settings (--enable-rollback, where the TV has it).
 *
 *  Standard: Android's PackageInstaller. Android 12 and newer may install an app's update of itself without asking;
 *  older TVs show their own "Install" dialog. Needs "Install unknown apps" allowed for Luma once.
 *
 *  Shell commands live here, apart from Updater, so the translations tool never mistakes them for interface text. */
final class Installer {
    private Installer() {}
    static final String APK = "/data/local/tmp/luma-update.apk", LOG = "/data/local/tmp/luma-update.log";

    /** Lets a background command outlive the connection that started it. Some TVs' adbd (TCL, Android 12) signals the
     *  whole session when it closes, which nohup alone doesn't survive; signals ignored before the fork are inherited. */
    private static final String DETACH = "trap '' HUP INT TERM; ";

    /** Thrown when the shell copy differs from the download (a broken transfer). */
    static final class Mismatch extends IOException { Mismatch() { super("The copied update is damaged"); } }

    /** Copies the APK to the shell, checks its SHA-256 there and starts the install in the background. With restart,
     *  Home opens again afterwards (Luma was on screen); downgrade lets an earlier version replace this one where
     *  Android allows it (debuggable builds), keeping the settings. Returns at once; Luma's process ends when the
     *  install finishes. */
    static void shell(Context c, File apk, String sha256, boolean restart, boolean downgrade) throws IOException {
        Adb adb = Adb.get(c);
        String out;
        try (InputStream in = new FileInputStream(apk)) {
            out = adb.exec("rm -f " + APK + " " + LOG + "; head -c " + apk.length() + " > " + APK + "; wc -c < " + APK + "; sha256sum " + APK + " 2>/dev/null", in, false, 120000);
        }
        // The size, then the checksum where the TV's toolbox has sha256sum (older ones may not: Android checks the
        // APK's own signature over every byte when it installs anyway).
        String[] lines = out.trim().split("\\s+");
        if (lines.length == 0 || !lines[0].equals(String.valueOf(apk.length()))) throw new Mismatch();
        if (lines.length > 1 && lines[1].matches("[0-9a-fA-F]{64}") && !lines[1].equalsIgnoreCase(sha256)) throw new Mismatch();
        String install = "pm install -r" + (downgrade ? " -d" : "");
        // --enable-rollback keeps the version being replaced (and its data) for Settings → Earlier versions; a TV that
        // doesn't know the option installs plainly. The log tells Luma why an install failed.
        String script = "(" + install + " --enable-rollback " + APK + " || " + install + " " + APK + ") > " + LOG + " 2>&1; rm -f " + APK
            + (restart ? "; am start -a android.intent.action.MAIN -c android.intent.category.HOME -f 0x10000000 > /dev/null 2>&1" : "");
        adb.exec(DETACH + "nohup sh -c '" + script + "' > /dev/null 2>&1 < /dev/null &", null, false, 15000);
    }

    /** What the last silent install printed: "Success", a "Failure [REASON]" line, or "" while it runs. */
    static String shellLog(Context c) {
        try { return Adb.get(c).exec("cat " + LOG + " 2>/dev/null", null, false, 8000).trim(); } catch (IOException e) { return ""; }
    }

    /** Versions Android keeps to roll back to: package name and version code of each, from the rollback service. */
    static java.util.List<Long> rollbacks(Context c) {
        java.util.ArrayList<Long> codes = new java.util.ArrayList<>();
        try {
            String out = Adb.get(c).exec("dumpsys rollback 2>/dev/null", null, false, 8000);
            // Each rollback lists "<package> <from version> -> <to version>" among its lines.
            boolean available = false;
            for (String line : out.split("\n")) {
                String l = line.trim().replaceFirst("^-", "");
                if (l.startsWith("state:")) available = l.contains("available");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(c.getPackageName()) + " (\\d+) -> (\\d+)").matcher(l);
                if (available && m.find()) codes.add(Long.parseLong(m.group(2)));
            }
        } catch (IOException | RuntimeException ignored) {}
        return codes;
    }

    /** Rolls back to the version Android kept (rollbacks()), with the settings as they were then. Detached, like
     *  shell(): Luma's process ends when it's done. */
    static void rollback(Context c, boolean restart) throws IOException {
        String script = "pm rollback-app " + c.getPackageName() + " > " + LOG + " 2>&1"
            + (restart ? "; am start -a android.intent.action.MAIN -c android.intent.category.HOME -f 0x10000000 > /dev/null 2>&1" : "");
        Adb.get(c).exec("rm -f " + LOG + "; " + DETACH + "nohup sh -c '" + script + "' > /dev/null 2>&1 < /dev/null &", null, false, 15000);
    }

    /** Android's own installer. userAsked: the owner pressed Update, so the TV may show its confirmation; otherwise
     *  (an automatic update) a TV that would ask is left alone and the update waits for the owner. */
    static void session(Context c, File apk, boolean userAsked) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(params);
        try (PackageInstaller.Session session = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("luma-tv.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent result = new Intent(c, Result.class).putExtra("user", userAsked);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(c, id, result, flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            try { pi.abandonSession(id); } catch (RuntimeException ignored) {}
            throw e;
        }
    }

    /** Whether the owner has allowed Luma to install apps (Install unknown apps). */
    static boolean allowed(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }

    /** PackageInstaller's answer. Success usually never arrives: installing Luma ends this process first. */
    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent intent) {
            Diag.init(c);
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            Updater updater = Updater.get(c);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (intent.getBooleanExtra("user", false) && confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); updater.confirming(); return; } catch (RuntimeException ignored) {}
                }
                // An automatic update on a TV that wants to ask: no dialog over what the owner is watching.
                int id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
                if (id >= 0) try { c.getPackageManager().getPackageInstaller().abandonSession(id); } catch (RuntimeException ignored) {}
                updater.needsConfirmation();
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                updater.installed();
            } else {
                updater.installFailed(status == PackageInstaller.STATUS_FAILURE_ABORTED, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            }
        }
    }
}

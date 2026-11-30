package dev.luma.tv;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Settings → Report a problem: while its code is on screen, the TV serves Luma's problem report (Diag) to a phone
 *  on the same Wi-Fi. The phone page shows a summary, lets the owner add what happened, and copies, downloads or
 *  turns it into a GitHub issue. The server runs only while the code is shown (at most a quarter hour), and only a
 *  phone that scanned this code's one-time key gets the report. Nothing is sent anywhere by Luma itself. */
final class Reports {
    static final int PORT = 8660;
    private static final long LIFETIME = 15 * 60_000L;
    private static final String ISSUES = "https://github.com/" + Updater.REPO + "/issues/new";
    private static Reports instance;
    static synchronized Reports get(Context c) { if (instance == null) instance = new Reports(c.getApplicationContext()); return instance; }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ServerSocket server;
    private String key, url;
    private volatile String report;
    private final Runnable expire = this::stop;

    private Reports(Context app) { this.app = app; }

    /** Starts serving a fresh report and returns the address for the code, or null without a network. */
    synchronized String start() {
        stop();
        String ip = Remote.ip();
        if (ip == null) return null;
        for (int p = PORT; p < PORT + 10 && server == null; p++) {
            try { ServerSocket s = new ServerSocket(); s.setReuseAddress(true); s.bind(new InetSocketAddress(p), 8); server = s; }
            catch (IOException ignored) {}
        }
        if (server == null) { Diag.warn("Report", "no free port"); return null; }
        key = newKey();
        url = "http://" + ip + ":" + server.getLocalPort() + "/r/" + key;
        report = null;
        final ServerSocket s = server;
        Thread t = new Thread(() -> {
            report = Diag.report(app);   // built once, while the owner reaches for the phone
            while (!s.isClosed()) {
                try { Socket c = s.accept(); Thread h = new Thread(() -> serve(c), "Luma report page"); h.setDaemon(true); h.start(); }
                catch (IOException e) { break; }
            }
        }, "Luma report");
        t.setDaemon(true); t.start();
        main.postDelayed(expire, LIFETIME);
        Diag.log("Report", "showing the report code");
        return url;
    }
    synchronized void stop() {
        main.removeCallbacks(expire);
        if (server != null) { try { server.close(); } catch (IOException ignored) {} server = null; }
        key = null;
    }

    private static String newKey() {
        String alphabet = "abcdefghijkmnpqrstuvwxyz23456789"; SecureRandom r = new SecureRandom(); StringBuilder b = new StringBuilder();
        for (int i = 0; i < 12; i++) b.append(alphabet.charAt(r.nextInt(alphabet.length())));
        return b.toString();
    }

    private void serve(Socket s) {
        try (Socket socket = s) {
            socket.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(socket.getInputStream(), 4096);
            String request = line(in); if (request == null) return;
            for (String l; (l = line(in)) != null && !l.isEmpty(); ) {}
            String[] parts = request.split(" "); if (parts.length < 3) return;
            String path = parts[1]; int q = path.indexOf('?'); if (q >= 0) path = path.substring(0, q);
            String k = key;
            if (k == null || !parts[0].equals("GET")) { respond(socket, "405 Method Not Allowed", "text/plain", new byte[0], null); return; }
            if (path.equals("/r/" + k + "/luma-report.txt")) {
                respond(socket, "200 OK", "text/plain; charset=utf-8", text().getBytes(StandardCharsets.UTF_8), "attachment; filename=\"" + fileName() + "\"");
            } else if (path.equals("/r/" + k)) {
                respond(socket, "200 OK", "text/html; charset=utf-8", page().getBytes(StandardCharsets.UTF_8), null);
            } else {
                respond(socket, "403 Forbidden", "text/plain; charset=utf-8", L.t("Scan the code on the TV again.").getBytes(StandardCharsets.UTF_8), null);
            }
        } catch (IOException | RuntimeException ignored) {}
    }
    private String text() {
        String r = report;
        for (int i = 0; r == null && i < 100; i++) { try { Thread.sleep(100); } catch (InterruptedException e) { break; } r = report; }
        return r == null ? Diag.report(app) : r;
    }
    private static String fileName() { return "luma-report-" + new SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(new Date()) + ".txt"; }

    /** The phone page: in Luma's language, the report itself in English for the developer. */
    private String page() {
        String report = text();
        int crashes = Diag.recentCrashes();
        String device = Build.MANUFACTURER + " " + Build.MODEL;
        String summary = L.f("Luma {0} on {1}, Android {2}", Diag.version(app).replaceAll(" \\(.*", ""), device, Build.VERSION.RELEASE);
        String crashLine = crashes == 0 ? L.t("No crashes recorded this week.") : L.p(crashes, "1 crash this week", "{0} crashes this week");
        String issueTitle = "Problem on " + device + " (Luma " + Diag.version(app).replaceAll(" \\(.*", "") + ")";
        String issueBase = ISSUES + "?title=" + enc(issueTitle) + "&body=";
        String issueText = "**What happened**\n\n%NOTE%\n\n**Device**\n" + device + ", Android " + Build.VERSION.RELEASE + ", Luma " + Diag.version(app)
            + "\n\n**Report**\nThe full report is attached as a file (luma-report….txt).\n";
        return "<!doctype html><html lang=\"" + esc(L.code()) + "\" dir=\"" + (L.rtl() ? "rtl" : "ltr") + "\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\"><meta name=\"color-scheme\" content=\"dark\">"
            + "<title>" + esc(L.t("Luma problem report")) + "</title><style>"
            + ":root{--bg:#0B0B0F;--card:#17171D;--line:#2A2A33;--text:#F4F4F7;--dim:#A1A1AC;--accent:#F2A27E}"
            + "*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font:16px/1.45 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;padding:24px 16px 40px;max-width:640px;margin:auto}"
            + "h1{font-size:26px;margin:4px 0 6px;letter-spacing:-.02em}p{margin:0 0 6px;color:var(--dim)}.card{background:var(--card);border:1px solid var(--line);border-radius:16px;padding:16px;margin:18px 0}"
            + "label{display:block;font-weight:600;margin-bottom:8px}textarea{width:100%;min-height:110px;background:#0F0F14;color:var(--text);border:1px solid var(--line);border-radius:12px;padding:12px;font:inherit;resize:vertical}"
            + "button,a.btn{display:block;width:100%;text-align:center;border:0;border-radius:14px;padding:14px;font-family:inherit;font-size:16px;font-weight:600;line-height:1.2;margin-top:10px;cursor:pointer;text-decoration:none}"
            + ".primary{background:var(--accent);color:#1A0E09}.secondary{background:#26262E;color:var(--text)}details{margin-top:18px}summary{color:var(--dim);cursor:pointer}"
            + "pre{white-space:pre-wrap;word-break:break-word;font:12px/1.4 ui-monospace,Menlo,monospace;color:#C9C9D2;background:#0F0F14;border-radius:12px;padding:12px;max-height:60vh;overflow:auto}"
            + ".note{font-size:13px;color:var(--dim);margin-top:18px}.ok{color:#7FD4A3;font-size:14px;min-height:20px;margin-top:8px;text-align:center}</style></head><body>"
            + "<h1>" + esc(L.t("Luma problem report")) + "</h1><p>" + esc(summary) + "</p><p>" + esc(crashLine) + "</p>"
            + "<div class=\"card\"><label for=\"note\">" + esc(L.t("What happened?")) + "</label>"
            + "<textarea id=\"note\" dir=\"auto\" placeholder=\"" + esc(L.t("What you did, what you expected and what went wrong. Optional.")) + "\"></textarea>"
            + "<button class=\"primary\" id=\"download\">" + esc(L.t("Download the report")) + "</button>"
            + "<button class=\"secondary\" id=\"share\" hidden>" + esc(L.t("Share")) + "</button>"
            + "<button class=\"secondary\" id=\"copy\">" + esc(L.t("Copy the report")) + "</button>"
            + "<button class=\"secondary\" id=\"issue\">" + esc(L.t("Report on GitHub")) + "</button>"
            + "<div class=\"ok\" id=\"ok\" aria-live=\"polite\"></div></div>"
            + "<p class=\"note\">" + esc(L.t("To report on GitHub, download the report first, then attach the file to the issue that opens.")) + "</p>"
            + "<details><summary>" + esc(L.t("Show the report")) + "</summary><pre id=\"report\" dir=\"ltr\">" + esc(report) + "</pre></details>"
            + "<p class=\"note\">" + esc(L.t("This page comes from your TV. The report has no names, addresses or passwords, and goes nowhere until you send it.")) + "</p>"
            + "<script>(function(){var r=document.getElementById('report').textContent,n=document.getElementById('note'),ok=document.getElementById('ok');"
            + "var file=" + js(fileName()) + ",copied=" + js(L.t("Copied")) + ",saved=" + js(L.t("Downloaded")) + ";"
            + "function full(){var t=n.value.trim();return (t?'What happened: '+t+'\\n\\n':'')+r;}"
            + "function say(t){ok.textContent=t;setTimeout(function(){ok.textContent='';},2500);}"
            + "document.getElementById('download').onclick=function(){var a=document.createElement('a');a.href=URL.createObjectURL(new Blob([full()],{type:'text/plain'}));a.download=file;document.body.appendChild(a);a.click();a.remove();say(saved);};"
            + "function fallback(t){var x=document.createElement('textarea');x.value=t;x.setAttribute('readonly','');x.style.position='fixed';x.style.opacity='0';document.body.appendChild(x);x.select();x.setSelectionRange(0,t.length);"
            + "var done=false;try{done=document.execCommand('copy');}catch(e){}x.remove();if(done)say(copied);else{document.querySelector('details').open=true;say(" + js(L.t("Select the report below and copy it")) + ");}}"
            + "document.getElementById('copy').onclick=function(){var t=full();if(navigator.clipboard&&window.isSecureContext)navigator.clipboard.writeText(t).then(function(){say(copied);},function(){fallback(t);});else fallback(t);};"
            + "if(navigator.share&&window.isSecureContext){var s=document.getElementById('share');s.hidden=false;s.onclick=function(){var f=new File([full()],file,{type:'text/plain'});"
            + "if(navigator.canShare&&navigator.canShare({files:[f]}))navigator.share({files:[f],title:file});else navigator.share({text:full()});};}"
            + "document.getElementById('issue').onclick=function(){var t=n.value.trim()||'…';location.href=" + js(issueBase) + "+encodeURIComponent(" + js(issueText) + ".replace('%NOTE%',t));};"
            + "})();</script></body></html>";
    }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }
    private static String js(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '<') b.append("\\u003c");
            else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
    private static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); } catch (Exception e) { return ""; } }
    private static void respond(Socket s, String status, String type, byte[] body, String disposition) throws IOException {
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n"
            + (disposition != null ? "Content-Disposition: " + disposition + "\r\n" : "") + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(body); out.flush();
    }
    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder(); int c;
        while ((c = in.read()) != -1) { if (c == '\n') return b.toString(); if (c != '\r') b.append((char) c); if (b.length() > 4096) return null; }
        return b.length() == 0 ? null : b.toString();
    }
}

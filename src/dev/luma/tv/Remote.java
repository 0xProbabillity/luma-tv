package dev.luma.tv;

import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.os.*;
import android.provider.Settings;
import android.util.Base64;
import android.view.KeyEvent;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.json.*;

/** Settings → Phone remote: a tiny web server on this TV's Wi-Fi. A phone that scans the code on Home opens a page
 *  (res/raw/remote.html) and drives the TV over a WebSocket: a touchpad pointer, typing, keys, volume and apps.
 *  The pointer, taps, typing and Back/Home need the RemoteControl accessibility service; volume, playback, power
 *  and apps work without it. Only a phone that knows the code's token may send anything. The server is a single
 *  thread asleep in accept() until a phone connects, and is not running at all while the setting is off. */
final class Remote {
    static final String ON="remote",ON_HOME="remote_home",TOKEN="remote_token";
    static final int PORT=8642;
    private static Remote instance;
    static synchronized Remote get(Context context){if(instance==null)instance=new Remote(context.getApplicationContext());return instance;}

    final Context app;
    final SharedPreferences prefs;
    final Handler main=new Handler(Looper.getMainLooper());
    private ServerSocket server,secure;
    private int port,securePort;
    /** Phones on the HTTPS page whose browser won't open a WebSocket to the TV's own certificate (Safari): they
     *  post commands and collect replies over keep-alive HTTPS instead, by the id they made up. */
    private final ConcurrentHashMap<String,Phone> posting=new ConcurrentHashMap<>();
    private final AtomicInteger open=new AtomicInteger();
    /** Writes to phones: the main thread may not touch sockets, and a slow phone must not hold up the TV. */
    static final ExecutorService WRITER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Luma remote writer");t.setDaemon(true);return t;});
    final CopyOnWriteArrayList<Phone> phones=new CopyOnWriteArrayList<>();
    /** Told on the main thread when phones come and go or the pointer is allowed; Home shows it. */
    private Runnable listener;
    private byte[] page,pageGz,touchIcon;
    private final Map<String,byte[]> icons=Collections.synchronizedMap(new LinkedHashMap<String,byte[]>(16,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,byte[]> e){return size()>48;}});
    /** The text field focused on the TV, as last sent to phones ("f {...}"). */
    private volatile String field="f {\"edit\":false}";

    private Remote(Context context){app=context;prefs=context.getSharedPreferences("luma",Context.MODE_PRIVATE);Lang.init(context);}

    boolean enabled(){return prefs.getBoolean(ON,false);}
    boolean running(){return server!=null;}
    int phones(){return phones.size();}
    void setListener(Runnable r){listener=r;}
    void changed(){main.post(()->{Runnable r=listener;if(r!=null)r.run();});}

    /** Starts or stops the server to match the setting. */
    synchronized void sync(){if(enabled())start();else stop();}
    private void start(){
        if(server!=null)return;
        for(int p=PORT;p<PORT+10&&server==null;p++){
            try{ServerSocket s=new ServerSocket();s.setReuseAddress(true);s.bind(new InetSocketAddress(p),16);server=s;port=p;}catch(IOException ignored){}
        }
        if(server==null){Diag.warn("Remote","no free port from "+PORT);return;}
        Diag.log("Remote","server on port "+port);
        listen(server,"Luma remote");
        // HTTPS for Air Mouse, on the next free port. Making the key takes a second or two the first time: off the
        // main thread, and the plain page works meanwhile.
        final ServerSocket plain=server;
        Thread t=new Thread(()->{
            try{
                javax.net.ssl.SSLServerSocketFactory f=Tls.serverFactory(app,ip());
                synchronized(Remote.this){
                    if(server!=plain)return;
                    for(int p=port+1;p<port+10&&secure==null;p++){
                        try{ServerSocket s=f.createServerSocket();s.setReuseAddress(true);s.bind(new InetSocketAddress(p),16);secure=s;securePort=p;}catch(IOException ignored){}
                    }
                    if(secure!=null)listen(secure,"Luma remote https");
                }
                accessChanged();
            }catch(Exception e){Diag.warn("Remote","no HTTPS: "+e);}
        },"Luma remote keys");
        t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);t.start();
        changed();
    }
    private void listen(final ServerSocket s,String name){
        Thread t=new Thread(()->{
            while(!s.isClosed()){
                try{Socket c=s.accept();
                    if(open.incrementAndGet()>24){open.decrementAndGet();close(c);continue;}
                    Thread h=new Thread(()->{try{serve(c);}finally{open.decrementAndGet();close(c);}},"Luma remote client");h.setDaemon(true);h.start();
                }catch(IOException e){if(s.isClosed())break;}
            }
        },name);
        t.setDaemon(true);t.setPriority(Thread.NORM_PRIORITY-1);t.start();
    }
    private synchronized void stop(){
        if(server==null)return;
        try{server.close();}catch(IOException ignored){}
        if(secure!=null)try{secure.close();}catch(IOException ignored){}
        server=secure=null;
        for(Phone p:phones)p.close();
        changed();
    }

    String token(){
        String t=prefs.getString(TOKEN,"");
        if(t.length()!=8){t=newToken();prefs.edit().putString(TOKEN,t).apply();}
        return t;
    }
    private static String newToken(){
        // Uppercase letters and digits: the QR code's compact alphanumeric mode. No 0/O or 1/I to confuse anyone reading it.
        String abc="23456789ABCDEFGHJKLMNPQRSTUVWXYZ";SecureRandom r=new SecureRandom();StringBuilder b=new StringBuilder();
        for(int i=0;i<8;i++)b.append(abc.charAt(r.nextInt(abc.length())));return b.toString();
    }
    /** A new code: phones that had the old one are disconnected and must scan again. */
    void forget(){prefs.edit().putString(TOKEN,newToken()).apply();for(Phone p:phones)p.close();}

    /** This TV's address on the local network, or null when it has none. */
    static String ip(){
        String fallback=null;
        try{
            for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces())){
                if(!n.isUp()||n.isLoopback()||n.isVirtual())continue;
                for(InetAddress a:Collections.list(n.getInetAddresses())){
                    if(!(a instanceof Inet4Address)||a.isLoopbackAddress()||a.isLinkLocalAddress())continue;
                    String name=n.getName();
                    if(a.isSiteLocalAddress()&&(name.startsWith("wlan")||name.startsWith("eth")))return a.getHostAddress();
                    if(fallback==null)fallback=a.getHostAddress();
                }
            }
        }catch(Exception ignored){}
        return fallback;
    }
    /** "192.168.1.50:8642", or null while the server is off or the TV is offline. */
    String address(){String ip=ip();return server==null||ip==null?null:port==80?ip:ip+":"+port;}
    /** The address in the QR code. Upper case keeps it in QR's alphanumeric mode: a smaller code that scans from the
     *  sofa. Browsers lower-case the scheme and host themselves; the path, the token, is matched as it is. */
    /** The promo demo's made-up address: films show a code, never the TV's own. */
    static final String PROMO_ADDRESS="192.168.1.42:8642",PROMO_URL="HTTP://"+PROMO_ADDRESS+"/K7MQ2RXP";
    String url(){String a=address();return a==null?null:"HTTP://"+a+"/"+token();}

    /* ---------- The code ---------- */

    /** The code as Luma draws it: rounded modules in a deep indigo-to-violet gradient on a white plate, with soft
     *  rounded finder eyes. Dark on light, as every phone camera expects, with a two-module quiet zone. */
    static Bitmap art(String text,int size){
        Qr q=Qr.encode(text,Qr.M);int quiet=2;float cell=size/(float)(q.size+quiet*2);
        Bitmap b=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);
        Paint plate=new Paint(Paint.ANTI_ALIAS_FLAG);plate.setColor(0xFFFDFDFF);
        c.drawRoundRect(0,0,size,size,cell*2.6f,cell*2.6f,plate);
        Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setShader(new LinearGradient(0,0,size,size,new int[]{0xFF23266E,0xFF3B32A8,0xFF5E34C2},null,Shader.TileMode.CLAMP));
        float o=quiet*cell,dot=cell*.88f,round=cell*.32f;RectF r=new RectF();
        for(int y=0;y<q.size;y++)for(int x=0;x<q.size;x++){
            if(!q.modules[y][x]||q.inFinder(x,y))continue;
            float cx=o+(x+.5f)*cell,cy=o+(y+.5f)*cell;r.set(cx-dot/2,cy-dot/2,cx+dot/2,cy+dot/2);c.drawRoundRect(r,round,round,ink);
        }
        int[][] eyes={{0,0},{q.size-7,0},{0,q.size-7}};
        for(int[] e:eyes){
            float x=o+e[0]*cell,y=o+e[1]*cell;
            r.set(x,y,x+7*cell,y+7*cell);c.drawRoundRect(r,cell*2.2f,cell*2.2f,ink);
            r.set(x+cell,y+cell,x+6*cell,y+6*cell);c.drawRoundRect(r,cell*1.5f,cell*1.5f,plate);
            r.set(x+2*cell,y+2*cell,x+5*cell,y+5*cell);c.drawRoundRect(r,cell*1.1f,cell*1.1f,ink);
        }
        return b;
    }
    /** Settings' preview card: the code, large, on Luma's indigo glow. */
    static Bitmap poster(String text,int w,int h){
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);
        Paint bg=new Paint();bg.setShader(new LinearGradient(0,0,w,h,new int[]{0xFF1B1E4B,0xFF2E2378,0xFF4A2A86},null,Shader.TileMode.CLAMP));c.drawRect(0,0,w,h,bg);
        Paint glow=new Paint(Paint.ANTI_ALIAS_FLAG);glow.setShader(new RadialGradient(w/2f,h/2f,h*.75f,0x5598A0FF,0x0098A0FF,Shader.TileMode.CLAMP));c.drawRect(0,0,w,h,glow);
        int side=Math.round(h*.78f);Bitmap code=art(text,side);
        Paint shadow=new Paint(Paint.ANTI_ALIAS_FLAG);shadow.setColor(0x66000000);shadow.setMaskFilter(new BlurMaskFilter(h*.05f,BlurMaskFilter.Blur.NORMAL));
        float x=(w-side)/2f,y=(h-side)/2f;c.drawRoundRect(x,y+h*.02f,x+side,y+side+h*.02f,side*.08f,side*.08f,shadow);
        c.drawBitmap(code,x,y,null);code.recycle();
        return b;
    }

    /* ---------- HTTP ---------- */

    /** Requests on one connection, kept alive between them (the HTTPS fallback posts many small ones), until the
     *  browser closes it, it idles for 10 s, or it becomes a WebSocket. */
    private void serve(Socket s){
        try{
            s.setTcpNoDelay(true);s.setSoTimeout(10000);
            InputStream in=new BufferedInputStream(s.getInputStream(),4096);
            while(true){
                String request=line(in);if(request==null)return;
                String[] parts=request.split(" ");if(parts.length<3)return;
                Map<String,String> headers=new HashMap<>();
                for(String l;(l=line(in))!=null&&!l.isEmpty();){int i=l.indexOf(':');if(i>0)headers.put(l.substring(0,i).trim().toLowerCase(Locale.ROOT),l.substring(i+1).trim());if(headers.size()>50)return;}
                int length=0;try{length=Integer.parseInt(String.valueOf(headers.get("content-length")));}catch(NumberFormatException ignored){}
                if(length<0||length>65536)return;
                byte[] body=new byte[length];for(int n=0;n<length;){int r=in.read(body,n,length-n);if(r<0)return;n+=r;}
                String target=parts[1],path=target,query="";int q=target.indexOf('?');if(q>=0){path=target.substring(0,q);query=target.substring(q+1);}
                boolean ok=token().equals(param(query,"k"));
                if(parts[0].equals("POST")&&path.equals("/c")){
                    if(!ok){respond(s,403,"text/plain",new byte[0],"no-store");continue;}
                    respond(s,200,"text/plain",post(param(query,"i"),new String(body,StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8),"no-store");continue;
                }
                if(!parts[0].equals("GET")){respond(s,405,"text/plain","Only GET".getBytes(),null);continue;}
                switch(path){
                    case "/ws":
                        if(!ok){respond(s,403,"text/plain",L.t("Scan the code on the TV again.").getBytes(StandardCharsets.UTF_8),null);return;}
                        String key=headers.get("sec-websocket-key");if(key==null){respond(s,400,"text/plain","WebSocket only".getBytes(),null);return;}
                        String accept=Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest((key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)),Base64.NO_WRAP);
                        OutputStream out=s.getOutputStream();
                        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+accept+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();
                        s.setSoTimeout(45000); // the page pings every 10 s; a phone that went away is dropped
                        new Phone(s,in,out).run();
                        return;
                    case "/apps":
                        if(!ok){respond(s,403,"application/json","[]".getBytes(),null);continue;}
                        respond(s,200,"application/json",apps().getBytes(StandardCharsets.UTF_8),"no-store");continue;
                    case "/icon":
                        byte[] icon=ok?icon(param(query,"p")):null;
                        if(icon==null){respond(s,404,"text/plain",new byte[0],null);continue;}
                        respond(s,200,"image/webp",icon,"private, max-age=86400");continue;
                    case "/touch-icon.png":
                        respond(s,200,"image/png",touchIcon(),"max-age=86400");continue;
                    case "/manifest.webmanifest":
                        respond(s,200,"application/manifest+json",("{\"name\":\"Luma Remote\",\"short_name\":\"Remote\",\"display\":\"standalone\",\"background_color\":\"#0A0A0F\",\"theme_color\":\"#0A0A0F\",\"icons\":[{\"src\":\"/touch-icon.png\",\"sizes\":\"180x180\",\"type\":\"image/png\"}]}").getBytes(StandardCharsets.UTF_8),"max-age=3600");continue;
                    case "/favicon.ico":
                        respond(s,404,"text/plain",new byte[0],null);continue;
                    default: page(s,headers);
                }
            }
        }catch(Exception ignored){}
    }
    /** The HTTPS fallback: runs the posted commands (one per line) and answers with what the TV has to say. */
    private String post(String id,String body){
        if(id.length()<8||id.length()>40)return "";
        Phone p=posting.get(id);
        if(p==null){if(posting.size()>=8)return "";p=new Phone(id);posting.put(id,p);p.joined();}
        p.seen();
        for(String m:body.split("\n"))if(!m.isEmpty())try{command(p,m);}catch(RuntimeException|LinkageError e){p.send("x "+e);}
        return p.drain();
    }
    /** The page, gzipped when the browser accepts it; revalidated with an ETag so a reload costs a few bytes. */
    private void page(Socket s,Map<String,String> headers) throws IOException{
        loadPage();
        String etag="\"luma-"+Arrays.hashCode(page)+"\"";
        if(etag.equals(headers.get("if-none-match"))){respondRaw(s,"304 Not Modified","ETag: "+etag+"\r\nCache-Control: no-cache\r\n",null);return;}
        boolean gz=String.valueOf(headers.get("accept-encoding")).contains("gzip");
        byte[] body=gz?pageGz:page;
        respondRaw(s,"200 OK","Content-Type: text/html; charset=utf-8\r\nCache-Control: no-cache\r\nETag: "+etag+"\r\n"+(gz?"Content-Encoding: gzip\r\n":"")+"Content-Length: "+body.length+"\r\n",body);
    }
    private String pageLanguage;
    /** The page in Luma's language: built once per language. The page itself stays English; a small script swaps its
     *  words for the translations as they appear (texts set later by the page's own code included). */
    private synchronized void loadPage() throws IOException{
        if(page!=null&&L.code().equals(pageLanguage))return;
        pageLanguage=L.code();
        try(InputStream in=app.getResources().openRawResource(R.raw.remote)){page=readAll(in);}
        if(!L.english())page=localize(new String(page,StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream b=new ByteArrayOutputStream();try(GZIPOutputStream z=new GZIPOutputStream(b)){z.write(page);}pageGz=b.toByteArray();
    }
    private static void respond(Socket s,int code,String type,byte[] body,String cache) throws IOException{
        String status=code==200?"200 OK":code==403?"403 Forbidden":code==404?"404 Not Found":code==405?"405 Method Not Allowed":"400 Bad Request";
        respondRaw(s,status,"Content-Type: "+type+"\r\n"+(cache!=null?"Cache-Control: "+cache+"\r\n":"")+"Content-Length: "+body.length+"\r\n",body);
    }
    private static void respondRaw(Socket s,String status,String headers,byte[] body) throws IOException{
        OutputStream out=s.getOutputStream();
        out.write(("HTTP/1.1 "+status+"\r\n"+headers+"Connection: keep-alive\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        if(body!=null)out.write(body);out.flush();
    }
    private static String line(InputStream in) throws IOException{
        StringBuilder b=new StringBuilder();int c;
        while((c=in.read())!=-1){if(c=='\n')return b.toString();if(c!='\r')b.append((char)c);if(b.length()>4096)return null;}
        return b.length()==0?null:b.toString();
    }
    private static String param(String query,String name){
        for(String p:query.split("&")){int i=p.indexOf('=');if(i>0&&p.substring(0,i).equals(name))try{return URLDecoder.decode(p.substring(i+1),"UTF-8");}catch(Exception e){return "";}}
        return "";
    }
    private static byte[] readAll(InputStream in) throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[8192];for(int n;(n=in.read(buf))>0;)b.write(buf,0,n);return b.toByteArray();}
    private static void close(Closeable c){try{c.close();}catch(IOException ignored){}}

    /* ---------- Apps ---------- */

    /** The TV's apps in Luma's order (favourites first), without the ones hidden from Home. */
    private String apps(){
        PackageManager pm=app.getPackageManager();
        LinkedHashMap<String,String> found=new LinkedHashMap<>();
        for(String category:new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER,Intent.CATEGORY_LAUNCHER})
            for(ResolveInfo r:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category),0)){
                String pkg=r.activityInfo.packageName;if(pkg.equals(app.getPackageName())||found.containsKey(pkg))continue;
                if(category.equals(Intent.CATEGORY_LAUNCHER)&&pm.getLeanbackLaunchIntentForPackage(pkg)==null&&isSystemSetup(pkg))continue;
                found.put(pkg,String.valueOf(r.loadLabel(pm)));
            }
        ArrayList<String> order=new ArrayList<>();
        String saved=prefs.getString("order","");if(!saved.isEmpty())order.addAll(Arrays.asList(saved.split(",")));
        for(String pkg:MainActivity.FIRST)if(!order.contains(pkg))order.add(pkg);
        ArrayList<String> rest=new ArrayList<>(found.keySet());Collections.sort(rest,(a,b)->found.get(a).compareToIgnoreCase(found.get(b)));
        for(String pkg:rest)if(!order.contains(pkg))order.add(pkg);
        Set<String> hidden=prefs.getStringSet("hidden",Collections.<String>emptySet());
        JSONArray list=new JSONArray();
        for(String pkg:order){if(!found.containsKey(pkg)||hidden.contains(pkg))continue;
            try{list.put(new JSONObject().put("p",pkg).put("n",found.get(pkg)));}catch(JSONException ignored){}}
        return list.toString();
    }
    private static boolean isSystemSetup(String pkg){return pkg.contains("setupwraith")||pkg.contains("provision")||pkg.equals("com.android.tv.settings");}
    /** An app's TV banner (or its icon on a dark card), 16:9, as WebP. */
    @SuppressWarnings("deprecation")
    private byte[] icon(String pkg){
        if(pkg.isEmpty())return null;
        byte[] cached=icons.get(pkg);if(cached!=null)return cached;
        try{
            PackageManager pm=app.getPackageManager();ApplicationInfo info=pm.getApplicationInfo(pkg,0);
            Intent launch=pm.getLeanbackLaunchIntentForPackage(pkg);
            Drawable banner=null;
            if(launch!=null)try{banner=pm.getActivityBanner(launch);}catch(Exception ignored){}
            if(banner==null)banner=info.loadBanner(pm);
            int w=320,h=180;Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);
            if(banner!=null){banner.setBounds(0,0,w,h);banner.draw(c);}
            else{c.drawColor(0xFF1C1C22);Drawable icon=info.loadIcon(pm);int s=104;icon.setBounds((w-s)/2,(h-s)/2,(w+s)/2,(h+s)/2);icon.draw(c);}
            ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.WEBP,82,out);b.recycle();
            byte[] bytes=out.toByteArray();icons.put(pkg,bytes);return bytes;
        }catch(Exception e){return null;}
    }
    private synchronized byte[] touchIcon(){
        if(touchIcon!=null)return touchIcon;
        Bitmap b=Bitmap.createBitmap(180,180,Bitmap.Config.ARGB_8888);Drawable d=app.getDrawable(R.drawable.app_icon);
        // The launcher icon has a safe zone; the phone's own mask rounds it, so it is drawn a little larger than full.
        d.setBounds(-20,-20,200,200);d.draw(new Canvas(b));
        ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.PNG,100,out);b.recycle();
        return touchIcon=out.toByteArray();
    }

    /* ---------- Phones ---------- */

    /** Sent to every phone: the TV's name, whether the pointer is allowed, and the focused text field. */
    String hello(){
        try{
            String name=Settings.Global.getString(app.getContentResolver(),"device_name");if(name==null||name.isEmpty())name=Build.MODEL;
            return "h "+new JSONObject().put("name",name).put("access",RemoteControl.live!=null).put("tls",secure!=null?securePort:0).put("lang",Voice.LOCALES[Voice.get(app).language()]).toString();
        }catch(JSONException e){return "h {}";}
    }
    void accessChanged(){String h=hello();for(Phone p:phones)p.send(h);changed();}
    void field(String json){String f="f "+json;if(f.equals(field))return;field=f;for(Phone p:phones)p.send(f);}
    private String localize(String html){
        org.json.JSONObject words=new org.json.JSONObject();String js="";
        try(java.io.BufferedReader r=new java.io.BufferedReader(new java.io.InputStreamReader(app.getResources().openRawResource(R.raw.remote_words),StandardCharsets.UTF_8))){
            String key;while((key=r.readLine())!=null){if(key.isEmpty())continue;
                Map<String,String> forms=L.forms(key);if(forms!=null){words.put(key,new org.json.JSONObject(forms));continue;}
                String t=L.t(key);if(!t.equals(key))words.put(key,t);}
            js=new String(readAll(app.getResources().openRawResource(R.raw.remote_i18n)),StandardCharsets.UTF_8);
        }catch(Exception ignored){}
        String tag=Lang.locale().toLanguageTag().replaceAll("-u-.*","");
        String script="<script>var D="+words.toString().replace("</","<\\/")+",LANG=\""+tag+"\";\n"+js+"</script>"
            +(L.rtl()?"<style>p,h1,h2,h3,label,small,em,.hint,.sheet,.gate,.toast{unicode-bidi:plaintext}</style>":"");
        return html.replaceFirst("<html lang=\"en\">","<html lang=\""+tag+"\">").replaceFirst("<head>","<head>"+java.util.regex.Matcher.quoteReplacement(script));
    }
    void notice(Phone to,String text){if(to!=null)to.send("x "+L.t(text));}
    /** Arrows pressed before Luma's keyboard is allowed: says once per phone where to allow it. */
    void keysMissing(Phone to){if(to!=null&&!to.toldKeys){to.toldKeys=true;notice(to,"Arrows in every app need a one-time setup on the TV: Luma → Settings → Phone remote → Arrows and OK.");}}

    /** One connected phone: a WebSocket it sends commands over, or (HTTPS fallback) an id it posts them with. */
    final class Phone {
        final Socket socket;final InputStream in;final OutputStream out;
        final String id;private final ArrayDeque<String> queue;private volatile long lastSeen;boolean toldKeys;
        private final Runnable expire=()->{if(SystemClock.uptimeMillis()-lastSeen>=19000)close();};
        Phone(Socket s,InputStream in,OutputStream out){socket=s;this.in=in;this.out=out;id=null;queue=null;}
        Phone(String id){socket=null;in=null;out=null;this.id=id;queue=new ArrayDeque<>();}
        void joined(){
            phones.add(this);Diag.log("Remote","a phone connected ("+phones.size()+")");
            if(phones.size()==1){RemoteControl r=RemoteControl.live;if(r!=null)r.watch(true);}
            Adb.get(app).phones(phones.size());
            changed();
            send(hello());send(field);
        }
        private void left(){
            if(!phones.remove(this))return;
            Diag.log("Remote","a phone left ("+phones.size()+")");
            if(phones.isEmpty()){RemoteControl r=RemoteControl.live;if(r!=null)r.watch(false);}
            Adb.get(app).phones(phones.size());
            changed();
        }
        /** A posting phone is gone after 20 s without a request (the page posts at least every second). */
        void seen(){lastSeen=SystemClock.uptimeMillis();main.removeCallbacks(expire);main.postDelayed(expire,20000);}
        synchronized String drain(){StringBuilder b=new StringBuilder();while(!queue.isEmpty()){if(b.length()>0)b.append('\n');b.append(queue.poll());}return b.toString();}
        void run(){
            joined();
            try{
                ByteArrayOutputStream message=new ByteArrayOutputStream();int messageOp=0;
                while(true){
                    int b0=in.read(),b1=in.read();if(b0<0||b1<0)break;
                    int op=b0&0x0F;boolean fin=(b0&0x80)!=0;long len=b1&0x7F;
                    if(len==126)len=(read()<<8)|read();else if(len==127){len=0;for(int i=0;i<8;i++)len=(len<<8)|read();}
                    if(len>65536)break;
                    byte[] mask=new byte[4];if((b1&0x80)!=0)readFully(mask);
                    byte[] data=new byte[(int)len];readFully(data);
                    if((b1&0x80)!=0)for(int i=0;i<data.length;i++)data[i]^=mask[i&3];
                    if(op==8){sendFrame(8,new byte[0]);break;}
                    if(op==9){sendFrame(10,data);continue;}
                    if(op==10)continue;
                    if(op!=0)messageOp=op;
                    message.write(data);
                    if(message.size()>65536)break;
                    if(!fin)continue;
                    if(messageOp==1)try{command(this,new String(message.toByteArray(),StandardCharsets.UTF_8));}
                        catch(RuntimeException|LinkageError e){Diag.warn("Remote","command failed",e);send("x "+e);} // one bad command never drops the phone
                    message.reset();
                }
            }catch(IOException ignored){
            }finally{close();}
        }
        private int read() throws IOException{int c=in.read();if(c<0)throw new EOFException();return c;}
        private void readFully(byte[] b) throws IOException{for(int n=0;n<b.length;){int r=in.read(b,n,b.length-n);if(r<0)throw new EOFException();n+=r;}}
        /** Any thread may send, the main thread included: frames are written in order on the writer thread; a posting
         *  phone collects them with its next request. */
        void send(String text){
            if(queue!=null){synchronized(this){if(queue.size()>=64)queue.poll();queue.add(text);}return;}
            byte[] b=text.getBytes(StandardCharsets.UTF_8);WRITER.execute(()->{try{sendFrame(1,b);}catch(IOException|RuntimeException e){close();}});
        }
        private void sendFrame(int op,byte[] data) throws IOException{
            synchronized(out){
                int n=data.length;
                if(n<126)out.write(new byte[]{(byte)(0x80|op),(byte)n});
                else out.write(new byte[]{(byte)(0x80|op),126,(byte)(n>>8),(byte)n});
                out.write(data);out.flush();
            }
        }
        void close(){if(socket!=null)Remote.close(socket);else{posting.remove(id,this);main.removeCallbacks(expire);}left();}
    }

    /* ---------- Commands ---------- */

    /** d / u (a finger on / off the touchpad) · m dx dy · c · l (long press) · s dx dy (scroll) · k key · t text · e (enter) · a package · z (pointer to the middle) · p (ping). Moves
     *  and scrolls are in thousandths of the screen's width. */
    void command(Phone from,String m){
        if(m.isEmpty())return;
        String arg=m.length()>2?m.substring(2):"";
        RemoteControl r=RemoteControl.live;
        switch(m.charAt(0)){
            case 'p':from.send("o");return;
            case 'm':{float[] d=floats(arg);if(r!=null)r.move(d[0],d[1]);return;}
            case 's':{float[] d=floats(arg);if(r!=null)r.scroll(d[0],d[1]);return;}
            case 'd':if(r!=null)r.touch(true);return;
            case 'u':if(r!=null)r.touch(false);return;
            case 'c':if(r!=null)r.tap(false);return;
            case 'l':if(r!=null)r.tap(true);return;
            case 't':if(r==null)notice(from,"Allow Pointer and typing on the TV to type.");else r.text(arg,from);return;
            case 'e':if(r!=null)r.enter(from);return;
            case 'a':launch(arg,from);return;
            case 'z':if(r!=null)r.center();return;
            case 'k':key(arg,from,r);return;
            case 'v':voice(arg,from);return;
            case 'y':claude(arg,from);return;
        }
    }
    /** Words said or typed into the phone's Voice sheet: the TV carries them out and answers "r {…}". */
    private void voice(String words,Phone from){
        if(words.trim().isEmpty())return;
        Voice.get(app).run(words.length()>300?words.substring(0,300):words,(ok,heard,title,detail)->{
            try{from.send("r "+new JSONObject().put("ok",ok).put("heard",heard).put("title",title).put("detail",detail));}catch(JSONException ignored){}
        });
    }
    /** The phone's Claude page: y (state) · y add KEY · y use ID · y del ID · y on · y off · y reset. Every phone gets
     *  "y {…}" when anything changes; keys themselves never leave the TV, only their last four characters. */
    private void claude(String arg,Phone from){
        Claude.Keys keys=Voice.get(app).keys;
        String[] p=arg.trim().split("\\s+",2);String verb=p[0],rest=p.length>1?p[1].replaceAll("\\s+",""):"";
        switch(verb){
            case "":from.send("y "+keys.state());return;
            case "add":
                if(rest.length()<20){notice(from,"That doesn't look like a whole key. Copy it again from console.anthropic.com.");return;}
                new Thread(()->{
                    String why=null;
                    try{if(!Claude.check(rest))why="Anthropic doesn't accept this key. Copy it again from console.anthropic.com.";}
                    catch(Claude.Failure f){why=f.kind==Claude.Failure.OFFLINE?"The TV can't reach Anthropic. Check its internet.":"Anthropic didn't answer. Try again in a moment.";}
                    if(why!=null){notice(from,why);from.send("y "+keys.state());return;}
                    keys.add(rest);main.post(this::claudeChanged);notice(from,"Key added. Claude is on.");
                },"Luma Claude key").start();
                return;
            case "use":keys.use(rest);break;
            case "del":keys.remove(rest);break;
            case "on":if(!keys.any()){notice(from,"Add a key first.");return;}keys.setOn(true);break;
            case "off":keys.setOn(false);break;
            case "reset":keys.resetStats();break;
            default:return;
        }
        claudeChanged();
    }
    /** Claude's keys or spending changed: every phone and Luma's Settings show it. */
    void claudeChanged(){String s="y "+Voice.get(app).keys.state();for(Phone p:phones)p.send(s);changed();}
    private static float[] floats(String s){
        float[] d=new float[2];String[] p=s.split(" ");
        for(int i=0;i<2&&i<p.length;i++)try{float v=Float.parseFloat(p[i]);d[i]=Float.isNaN(v)?0:Math.max(-2000,Math.min(2000,v));}catch(NumberFormatException ignored){}
        return d;
    }
    private void key(String key,Phone from,RemoteControl r){
        AudioManager audio=(AudioManager)app.getSystemService(Context.AUDIO_SERVICE);
        switch(key){
            case "volup":audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_RAISE,AudioManager.FLAG_SHOW_UI);return;
            case "voldown":audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_LOWER,AudioManager.FLAG_SHOW_UI);return;
            case "mute":audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_TOGGLE_MUTE,AudioManager.FLAG_SHOW_UI);return;
            case "play":media(audio,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);return;
            case "next":media(audio,KeyEvent.KEYCODE_MEDIA_NEXT);return;
            case "prev":media(audio,KeyEvent.KEYCODE_MEDIA_PREVIOUS);return;
            case "rew":media(audio,KeyEvent.KEYCODE_MEDIA_REWIND);return;
            case "ff":media(audio,KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);return;
            case "power":power(from,r);return;
        }
        if(r==null){
            if(key.equals("home")){launchHome();return;}
            notice(from,"Allow Pointer and typing on the TV: Luma → Settings → Phone remote.");return;
        }
        r.key(key,from);
    }
    static void media(AudioManager audio,int code){
        long now=SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(now,now,KeyEvent.ACTION_DOWN,code,0));
        audio.dispatchMediaKeyEvent(new KeyEvent(now,now,KeyEvent.ACTION_UP,code,0));
    }
    /** Sleep while the screen is on (needs the service), wake while it is off. */
    @SuppressWarnings("deprecation")
    private void power(Phone from,RemoteControl r){
        PowerManager pm=(PowerManager)app.getSystemService(Context.POWER_SERVICE);
        if(pm.isInteractive()){if(r==null||!r.sleep())notice(from,"Allow Pointer and typing on the TV to turn it off from here.");return;}
        PowerManager.WakeLock lock=pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK|PowerManager.ACQUIRE_CAUSES_WAKEUP|PowerManager.ON_AFTER_RELEASE,"luma:remote");
        lock.acquire(2000);
    }
    private void launchHome(){
        try{app.startActivity(new Intent(app,MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));}catch(RuntimeException ignored){}
    }
    private void launch(String pkg,Phone from){
        PackageManager pm=app.getPackageManager();
        Intent intent=pm.getLeanbackLaunchIntentForPackage(pkg);if(intent==null)intent=pm.getLaunchIntentForPackage(pkg);
        if(intent==null){notice(from,"This app is not on the TV.");return;}
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        final Intent start=intent;
        main.post(()->{
            RemoteControl r=RemoteControl.live;
            // The accessibility service may start activities from the background; without it Android may refuse.
            try{(r!=null?r:app).startActivity(start);}catch(RuntimeException e){notice(from,"The TV did not open this app.");}
        });
    }
}

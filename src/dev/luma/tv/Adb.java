package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import java.io.*;
import java.math.BigInteger;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;

/** Real key presses and touches for the phone remote. Before Android 13 an app can't press keys in other apps, and
 *  some TVs (a TCL among them) don't take accessibility touches either; the TV's debug shell can do both. Where the
 *  owner has turned on debugging, Luma connects to the TV's own ADB on this device, the TV asks once whether to
 *  allow it, and Luma starts ShellInput there. It runs only while a phone is connected (and a minute after). */
final class Adb {
    enum State{OFF,CONNECTING,CONFIRM,READY,UNAVAILABLE,DENIED}
    static final String APPROVED="remote_adb";
    private static final int CNXN=0x4e584e43,AUTH=0x48545541,OPEN=0x4e45504f,OKAY=0x59414b4f,CLSE=0x45534c43,WRTE=0x45545257,STLS=0x534c5453;
    private static Adb instance;
    private final Context app;
    private final SharedPreferences prefs;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private volatile State state=State.OFF;
    private Thread thread;
    private Socket socket;
    private OutputStream out;
    private int remoteId;
    private boolean writable;
    private final StringBuilder pending=new StringBuilder();
    private final Runnable idle=this::stop;
    private int retries;

    static synchronized Adb get(Context c){if(instance==null)instance=new Adb(c.getApplicationContext());return instance;}
    private Adb(Context app){this.app=app;prefs=app.getSharedPreferences("luma",Context.MODE_PRIVATE);}

    State state(){return state;}
    boolean ready(){return state==State.READY;}
    boolean approved(){return prefs.getBoolean(APPROVED,false);}
    /** Only before Android 13: from it on, accessibility presses the arrows itself. Touches still help on TVs that
     *  drop accessibility gestures, but are not worth a debugging prompt there. */
    static boolean useful(){return Build.VERSION.SDK_INT<33;}

    /** Phones come and go: the shell runs while one is connected and a minute after the last one leaves. */
    void phones(int count){
        main.post(()->{
            main.removeCallbacks(idle);
            if(count>0){if(approved()&&useful())start();}
            else main.postDelayed(idle,60000);
        });
    }
    /** Starts the connection; the first time, the TV asks the owner to allow it. */
    synchronized void start(){
        if(thread!=null)return;
        Thread t=new Thread(this::run,"luma-adb");thread=t;t.setDaemon(true);t.start();
    }
    synchronized void stop(){
        thread=null;Socket s=socket;socket=null;
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }

    void key(int code){write("k "+code+"\n");}
    void tap(float x,float y,boolean hold){write((hold?"l ":"t ")+Math.round(x)+" "+Math.round(y)+"\n");}
    void swipe(float x1,float y1,float x2,float y2,int ms){write("w "+Math.round(x1)+" "+Math.round(y1)+" "+Math.round(x2)+" "+Math.round(y2)+" "+ms+"\n");}

    private synchronized void write(String line){if(state!=State.READY)return;pending.append(line);flush();}
    /** One write in flight at a time (ADB's flow control); what comes meanwhile goes out together. */
    private synchronized void flush(){
        if(!writable||pending.length()==0)return;
        final byte[] data=pending.toString().getBytes(StandardCharsets.UTF_8);pending.setLength(0);writable=false;
        final int id=remoteId;
        writer.execute(()->{try{packet(WRTE,1,id,data);}catch(IOException e){stop();}});
    }

    private void set(State s){
        if(state==s)return;state=s;
        main.post(()->Remote.get(app).accessChanged());
    }

    private void run(){
        Socket s=new Socket();boolean wasReady=false;
        synchronized(this){if(thread!=Thread.currentThread())return;socket=s;}
        try{
            set(State.CONNECTING);
            s.connect(new InetSocketAddress("127.0.0.1",5555),1500);
            s.setTcpNoDelay(true);s.setSoTimeout(8000);
            DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
            synchronized(this){out=new BufferedOutputStream(s.getOutputStream());}
            packet(CNXN,0x01000001,256*1024,"host::luma\0".getBytes(StandardCharsets.US_ASCII));
            KeyPair keys=keys();boolean signed=false;
            for(;;){
                int[] h=header(in);byte[] data=body(in,h[3]);
                if(h[0]==CNXN)break;
                if(h[0]==STLS)throw new IOException("This TV only offers wireless debugging with pairing");
                if(h[0]==AUTH&&h[1]==1){
                    if(!signed){signed=true;packet(AUTH,2,0,sign(keys.getPrivate(),data));}
                    else{packet(AUTH,3,0,publicKey((RSAPublicKey)keys.getPublic()));set(State.CONFIRM);s.setSoTimeout(120000);}
                }
            }
            prefs.edit().putBoolean(APPROVED,true).apply();
            s.setSoTimeout(0);
            String apk=app.getApplicationInfo().sourceDir;
            packet(OPEN,1,0,("shell:CLASSPATH="+apk+" exec app_process /system/bin "+ShellInput.class.getName()+"\0").getBytes(StandardCharsets.UTF_8));
            for(;;){
                int[] h=header(in);byte[] data=body(in,h[3]);
                if(h[0]==OKAY&&h[2]==1){synchronized(this){remoteId=h[1];writable=true;}flush();}
                else if(h[0]==WRTE){
                    packet(OKAY,1,h[1],new byte[0]);
                    if(new String(data,StandardCharsets.UTF_8).contains("ready")){wasReady=true;retries=0;set(State.READY);
                        // Started from Settings with no phone yet: it stops a minute later like any other time.
                        if(Remote.get(app).phones()==0)phones(0);}
                }
                else if(h[0]==CLSE)break;
            }
            set(State.OFF);
        }catch(ConnectException e){
            set(State.UNAVAILABLE);
        }catch(Exception e){
            set(state==State.CONFIRM?State.DENIED:State.OFF);
        }finally{
            synchronized(this){writable=false;pending.setLength(0);out=null;if(thread==Thread.currentThread()){thread=null;socket=null;}}
            try{s.close();}catch(IOException ignored){}
        }
        // The shell can end (the TV restarted adbd): start it again while phones still need it.
        if(wasReady&&retries++<3)main.postDelayed(()->{if(Remote.get(app).phones()>0)start();},2000);
    }

    /* ---------- One command at a time (updates) ---------- */

    /** Thrown when the TV hasn't allowed Luma's key and Luma was told not to ask. */
    static final class NotAllowed extends IOException {NotAllowed(){super("Debugging is not allowed for Luma");}}

    /** Runs one command as the TV's debug shell on its own ADB and returns what it printed. With input, the bytes
     *  are fed to the command's standard input (it must stop reading by itself, as head -c does). With ask=false a
     *  TV that hasn't allowed Luma's key fails at once (NotAllowed) instead of showing its prompt. Blocking: never on
     *  the main thread. */
    String exec(String command,InputStream input,boolean ask,int timeoutMs) throws IOException {
        try(Socket s=new Socket()){
            s.connect(new InetSocketAddress("127.0.0.1",5555),1500);
            s.setTcpNoDelay(true);s.setSoTimeout(8000);
            DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
            OutputStream o=new BufferedOutputStream(s.getOutputStream());
            send(o,CNXN,0x01000001,256*1024,"host::luma\0".getBytes(StandardCharsets.US_ASCII));
            KeyPair keys;try{keys=keys();}catch(Exception e){throw new IOException(e);}
            boolean signed=false;int max=4096;
            for(;;){
                int[] h=header(in);byte[] data=body(in,h[3]);
                if(h[0]==CNXN){max=Math.max(4096,Math.min(h[2],64*1024));break;}
                if(h[0]==STLS)throw new IOException("This TV only offers wireless debugging with pairing");
                if(h[0]==AUTH&&h[1]==1){
                    if(!signed){signed=true;try{send(o,AUTH,2,0,sign(keys.getPrivate(),data));}catch(IOException e){throw e;}catch(Exception e){throw new IOException(e);}}
                    else if(!ask)throw new NotAllowed();
                    else{send(o,AUTH,3,0,publicKey((RSAPublicKey)keys.getPublic()));s.setSoTimeout(120000);}
                }
            }
            prefs.edit().putBoolean(APPROVED,true).apply();
            s.setSoTimeout(timeoutMs);
            send(o,OPEN,1,0,("exec:"+command+"\0").getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream output=new ByteArrayOutputStream();
            int remote=-1;boolean sending=input!=null;byte[] chunk=new byte[max];
            for(;;){
                int[] h=header(in);byte[] data=body(in,h[3]);
                if(h[0]==OKAY&&h[2]==1){
                    remote=h[1];
                    // ADB's flow control: the next piece of input once the TV has taken the last one.
                    if(sending){int n=readFully(input,chunk);if(n>0){byte[] piece=n==chunk.length?chunk:java.util.Arrays.copyOf(chunk,n);send(o,WRTE,1,remote,piece);}if(n<chunk.length)sending=false;}
                }else if(h[0]==WRTE){
                    if(output.size()<64*1024)output.write(data,0,Math.min(data.length,64*1024-output.size()));
                    send(o,OKAY,1,h[1],new byte[0]);
                }else if(h[0]==CLSE)break;
            }
            if(remote>=0)try{send(o,CLSE,1,remote,new byte[0]);}catch(IOException ignored){}
            return output.toString("UTF-8");
        }
    }
    private static int readFully(InputStream in,byte[] buf) throws IOException {int n=0;for(int r;n<buf.length&&(r=in.read(buf,n,buf.length-n))>0;)n+=r;return n;}
    /** Whether the TV can take Luma's commands without asking: debugging on and Luma's key allowed before. */
    boolean silent(){
        return approved()&&Settings.Global.getInt(app.getContentResolver(),Settings.Global.ADB_ENABLED,0)==1;
    }

    /* ---------- ADB messages ---------- */

    private static void send(OutputStream o,int command,int arg0,int arg1,byte[] data) throws IOException {
        ByteBuffer b=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        int sum=0;for(byte x:data)sum+=x&0xFF;
        b.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~command);
        o.write(b.array());o.write(data);o.flush();
    }

    private void packet(int command,int arg0,int arg1,byte[] data) throws IOException {
        ByteBuffer b=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        int sum=0;for(byte x:data)sum+=x&0xFF;
        b.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~command);
        synchronized(this){
            OutputStream o=out;if(o==null)throw new IOException("closed");
            o.write(b.array());o.write(data);o.flush();
        }
    }
    private static int[] header(DataInputStream in) throws IOException {
        byte[] h=new byte[24];in.readFully(h);ByteBuffer b=ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        int[] r=new int[6];for(int i=0;i<6;i++)r[i]=b.getInt();
        if(r[3]<0||r[3]>1024*1024)throw new IOException("Bad ADB message");
        return r;
    }
    private static byte[] body(DataInputStream in,int n) throws IOException {byte[] d=new byte[n];in.readFully(d);return d;}

    /** Luma's own debugging key, made once and kept in its private storage. */
    private KeyPair keys() throws Exception {
        File priv=new File(app.getFilesDir(),"adb-key"),pub=new File(app.getFilesDir(),"adb-key.pub");
        KeyFactory f=KeyFactory.getInstance("RSA");
        if(priv.exists()&&pub.exists())
            return new KeyPair(f.generatePublic(new X509EncodedKeySpec(read(pub))),f.generatePrivate(new PKCS8EncodedKeySpec(read(priv))));
        KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);KeyPair k=g.generateKeyPair();
        save(pub,k.getPublic().getEncoded());save(priv,k.getPrivate().getEncoded());
        return k;
    }
    private static byte[] read(File f) throws IOException {
        try(InputStream in=new FileInputStream(f)){ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[4096];for(int n;(n=in.read(buf))>0;)b.write(buf,0,n);return b.toByteArray();}
    }
    private static void save(File f,byte[] data) throws IOException {
        File tmp=new File(f.getPath()+".tmp");try(OutputStream o=new FileOutputStream(tmp)){o.write(data);}
        if(!tmp.renameTo(f))throw new IOException("Could not save "+f.getName());
    }
    /** ADB signs its 20-byte token as if it were a SHA-1 digest (PKCS #1 v1.5). */
    private static byte[] sign(PrivateKey key,byte[] token) throws Exception {
        byte[] prefix={0x30,0x21,0x30,0x09,0x06,0x05,0x2b,0x0e,0x03,0x02,0x1a,0x05,0x00,0x04,0x14};
        Cipher c=Cipher.getInstance("RSA/ECB/PKCS1Padding");c.init(Cipher.ENCRYPT_MODE,key);c.update(prefix);return c.doFinal(token);
    }
    /** The public key in ADB's own format (mincrypt's RSAPublicKey, base64), named for the TV's prompt. */
    private static byte[] publicKey(RSAPublicKey key){
        BigInteger n=key.getModulus(),r32=BigInteger.ONE.shiftLeft(32);
        int words=n.bitLength()/32;
        ByteBuffer b=ByteBuffer.allocate(4+4+words*8+4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words);
        b.putInt(n.mod(r32).modInverse(r32).negate().mod(r32).intValue());
        for(int i=0;i<words;i++)b.putInt(n.shiftRight(32*i).mod(r32).intValue());
        BigInteger rr=BigInteger.ONE.shiftLeft(32*words*2).mod(n);
        for(int i=0;i<words;i++)b.putInt(rr.shiftRight(32*i).mod(r32).intValue());
        b.putInt(key.getPublicExponent().intValue());
        String text=android.util.Base64.encodeToString(b.array(),android.util.Base64.NO_WRAP)+" Luma Phone Remote\0";
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}

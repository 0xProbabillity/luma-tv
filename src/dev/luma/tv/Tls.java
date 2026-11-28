package dev.luma.tv;

import android.content.Context;
import java.io.*;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.text.SimpleDateFormat;
import java.util.*;
import javax.net.ssl.*;

/** The phone remote's HTTPS: a browser shows motion sensors (Air Mouse) only to a secure page. No public authority
 *  can vouch for a TV on a home network, so the TV makes its own certificate, for its own address, and the phone's
 *  browser asks once whether to trust it. The key stays in this app's private storage; a new address gets a new
 *  certificate. Written by hand in DER: Android has no public API to make an X.509 certificate. */
final class Tls {
    private static final char[] PASSWORD="luma-remote".toCharArray();

    static SSLServerSocketFactory serverFactory(Context context,String ip) throws Exception{
        File file=new File(context.getFilesDir(),"remote-tls.p12");
        String stamp=context.getSharedPreferences("luma",Context.MODE_PRIVATE).getString("remote_tls_ip","");
        KeyStore store=KeyStore.getInstance("PKCS12");
        if(file.exists()&&stamp.equals(String.valueOf(ip))){
            try(InputStream in=new FileInputStream(file)){store.load(in,PASSWORD);}
        }else{
            KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);KeyPair pair=g.generateKeyPair();
            byte[] der=certificate(pair,ip);
            Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
            store.load(null,null);store.setKeyEntry("remote",pair.getPrivate(),PASSWORD,new Certificate[]{cert});
            File tmp=new File(file.getPath()+".tmp");
            try(OutputStream out=new FileOutputStream(tmp)){store.store(out,PASSWORD);}
            if(!tmp.renameTo(file))throw new IOException("Could not save the certificate");
            context.getSharedPreferences("luma",Context.MODE_PRIVATE).edit().putString("remote_tls_ip",String.valueOf(ip)).apply();
        }
        KeyManagerFactory kmf=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());kmf.init(store,PASSWORD);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(kmf.getKeyManagers(),null,new SecureRandom());
        return ssl.getServerSocketFactory();
    }

    /** A self-signed certificate for "Luma TV" at this address, valid for two years. */
    private static byte[] certificate(KeyPair pair,String ip) throws Exception{
        byte[] algorithm=seq(oid(1,2,840,113549,1,1,11),new byte[]{5,0}); // sha256WithRSAEncryption
        byte[] name=seq(set(seq(oid(2,5,4,3),tlv(0x0C,"Luma TV".getBytes("UTF-8")))));
        SimpleDateFormat utc=new SimpleDateFormat("yyMMddHHmmss'Z'",Locale.US);utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        long now=System.currentTimeMillis();
        byte[] validity=seq(tlv(0x17,utc.format(new Date(now-86400000L)).getBytes("US-ASCII")),tlv(0x17,utc.format(new Date(now+730L*86400000L)).getBytes("US-ASCII")));
        ByteArrayOutputStream names=new ByteArrayOutputStream();
        names.write(tlv(0x82,"luma.local".getBytes("US-ASCII")));
        if(ip!=null)names.write(tlv(0x87,java.net.InetAddress.getByName(ip).getAddress()));
        byte[] extensions=tlv(0xA3,seq(
            seq(oid(2,5,29,17),tlv(0x04,tlv(0x30,names.toByteArray()))),          // subjectAltName
            seq(oid(2,5,29,37),tlv(0x04,seq(oid(1,3,6,1,5,5,7,3,1)))),             // extendedKeyUsage: serverAuth
            seq(oid(2,5,29,15),new byte[]{1,1,(byte)0xFF},tlv(0x04,new byte[]{3,2,5,(byte)0xA0})) // keyUsage, critical
        ));
        byte[] serial=tlv(0x02,new BigInteger(64,new SecureRandom()).add(BigInteger.ONE).toByteArray());
        byte[] tbs=seq(tlv(0xA0,tlv(0x02,new byte[]{2})),serial,algorithm,name,validity,name,pair.getPublic().getEncoded(),extensions);
        Signature s=Signature.getInstance("SHA256withRSA");s.initSign(pair.getPrivate());s.update(tbs);
        byte[] sig=s.sign(),bits=new byte[sig.length+1];System.arraycopy(sig,0,bits,1,sig.length);
        return seq(tbs,algorithm,tlv(0x03,bits));
    }
    private static byte[] seq(byte[]... parts){return tlv(0x30,join(parts));}
    private static byte[] set(byte[]... parts){return tlv(0x31,join(parts));}
    private static byte[] join(byte[]... parts){ByteArrayOutputStream b=new ByteArrayOutputStream();for(byte[] p:parts)b.write(p,0,p.length);return b.toByteArray();}
    private static byte[] tlv(int tag,byte[] value){
        ByteArrayOutputStream b=new ByteArrayOutputStream();b.write(tag);int n=value.length;
        if(n<128)b.write(n);else if(n<256){b.write(0x81);b.write(n);}else if(n<65536){b.write(0x82);b.write(n>>8);b.write(n&0xFF);}
        else{b.write(0x83);b.write(n>>16);b.write((n>>8)&0xFF);b.write(n&0xFF);}
        b.write(value,0,n);return b.toByteArray();
    }
    private static byte[] oid(int... arcs){
        ByteArrayOutputStream b=new ByteArrayOutputStream();b.write(arcs[0]*40+arcs[1]);
        for(int i=2;i<arcs.length;i++){int v=arcs[i];byte[] tmp=new byte[5];int n=0;tmp[n++]=(byte)(v&0x7F);v>>>=7;
            while(v>0){tmp[n++]=(byte)(0x80|(v&0x7F));v>>>=7;}for(int j=n-1;j>=0;j--)b.write(tmp[j]);}
        return tlv(0x06,b.toByteArray());
    }
}

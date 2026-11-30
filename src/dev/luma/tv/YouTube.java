package dev.luma.tv;

import android.content.Intent;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.*;
import org.json.*;

/** What voice commands need from YouTube, without an account or a key: YouTube's own web search (the same request its
 *  site makes) finds a channel or a video, and a channel's public uploads feed names its latest video. Then the TV's
 *  YouTube app opens it by its link. Call from a background thread. */
final class YouTube {
    static final String APP="com.google.android.youtube.tv";
    /** Search filters, as youtube.com encodes them: channels only, videos only. */
    private static final String CHANNELS="EgIQAg%3D%3D",VIDEOS="EgIQAQ%3D%3D";

    static final class Item {final String id,title,channel;Item(String id,String title,String channel){this.id=id;this.title=title;this.channel=channel;}}

    /** The channel YouTube ranks first for the name, or null. */
    static Item channel(String name,String language) throws IOException,JSONException {
        JSONObject r=first(search(name,CHANNELS,language),"channelRenderer");
        return r==null?null:new Item(r.getString("channelId"),text(r.optJSONObject("title")),text(r.optJSONObject("title")));
    }
    /** The video YouTube ranks first for the words, or null. */
    static Item video(String words,String language) throws IOException,JSONException {
        JSONObject r=first(search(words,VIDEOS,language),"videoRenderer");
        if(r==null)return null;
        JSONObject owner=r.optJSONObject("ownerText");if(owner==null)owner=r.optJSONObject("longBylineText");
        return new Item(r.getString("videoId"),text(r.optJSONObject("title")),text(owner));
    }
    /** The channel's newest video. Shorts are left out (the "UULF" uploads list), unless the channel has nothing else. */
    static Item latest(Item channel) throws IOException {
        String tail=channel.id.startsWith("UC")?channel.id.substring(2):channel.id;
        for(String list:new String[]{"UULF"+tail,"UU"+tail}){
            String xml;
            try{xml=get("https://www.youtube.com/feeds/videos.xml?playlist_id="+list);}catch(FileNotFoundException e){continue;}
            Matcher m=Pattern.compile("<entry>.*?<yt:videoId>([^<]+)</yt:videoId>.*?<title>([^<]*)</title>",Pattern.DOTALL).matcher(xml);
            if(m.find())return new Item(m.group(1),unescape(m.group(2)),channel.title);
        }
        return null;
    }

    static Intent watch(String videoId){return open("https://www.youtube.com/watch?v="+videoId);}
    static Intent channelPage(String channelId){return open("https://www.youtube.com/channel/"+channelId);}
    static Intent results(String words){try{return open("https://www.youtube.com/results?search_query="+URLEncoder.encode(words,"UTF-8"));}catch(UnsupportedEncodingException e){throw new AssertionError(e);}}
    private static Intent open(String url){return new Intent(Intent.ACTION_VIEW,Uri.parse(url)).setPackage(APP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP);}

    /* ---------- The requests ---------- */

    private static JSONObject search(String query,String filter,String language) throws IOException,JSONException {
        JSONObject client=new JSONObject().put("clientName","WEB").put("clientVersion","2.20241120.01.00").put("hl",language);
        String body=new JSONObject().put("context",new JSONObject().put("client",client)).put("query",query).put("params",filter).toString();
        HttpURLConnection c=(HttpURLConnection)new URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false").openConnection();
        c.setConnectTimeout(6000);c.setReadTimeout(8000);c.setDoOutput(true);c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("User-Agent",AGENT);
        try(OutputStream out=c.getOutputStream()){out.write(body.getBytes(StandardCharsets.UTF_8));}
        return new JSONObject(read(c));
    }
    private static String get(String url) throws IOException {
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(6000);c.setReadTimeout(8000);c.setRequestProperty("User-Agent",AGENT);
        return read(c);
    }
    private static final String AGENT="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    private static String read(HttpURLConnection c) throws IOException {
        try(InputStream in=c.getInputStream()){
            ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[16384];
            for(int n;(n=in.read(buf))>0;){b.write(buf,0,n);if(b.size()>4<<20)throw new IOException("too large");}
            return new String(b.toByteArray(),StandardCharsets.UTF_8);
        }finally{c.disconnect();}
    }

    /** The first object under the key, searching the reply depth-first in order (results come in ranking order). */
    private static JSONObject first(Object node,String key){
        if(node instanceof JSONObject){
            JSONObject o=(JSONObject)node;JSONObject hit=o.optJSONObject(key);if(hit!=null)return hit;
            for(java.util.Iterator<String> i=o.keys();i.hasNext();){JSONObject r=first(o.opt(i.next()),key);if(r!=null)return r;}
        }else if(node instanceof JSONArray){
            JSONArray a=(JSONArray)node;for(int i=0;i<a.length();i++){JSONObject r=first(a.opt(i),key);if(r!=null)return r;}
        }
        return null;
    }
    /** YouTube's text: {"simpleText":…} or {"runs":[{"text":…},…]}. */
    private static String text(JSONObject t){
        if(t==null)return "";
        String simple=t.optString("simpleText",null);if(simple!=null)return simple;
        JSONArray runs=t.optJSONArray("runs");if(runs==null)return "";
        StringBuilder b=new StringBuilder();for(int i=0;i<runs.length();i++){JSONObject r=runs.optJSONObject(i);if(r!=null)b.append(r.optString("text"));}
        return b.toString();
    }
    private static String unescape(String s){return s.replace("&quot;","\"").replace("&#39;","'").replace("&lt;","<").replace("&gt;",">").replace("&amp;","&");}
}

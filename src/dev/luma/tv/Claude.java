package dev.luma.tv;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.*;
import android.content.SharedPreferences;

/** For words Luma's own phrases don't cover ("поставь что-нибудь смешное про котов", "сделай потише, а то дети
 *  спят"): Claude, by Anthropic, turns them into one of the same commands. Only with the owner's own API key, and
 *  only for those words: they and the names of the TV's apps are all that is sent. Raw HTTP, as Luma has no
 *  libraries; call from a background thread. */
final class Claude {
    /** Before several keys: the one key, moved into Keys on first use. */
    static final String KEY="claude_key";
    /** Quick enough to wait for at the TV, and plenty for picking a command. "claude-haiku-5-5" is faster and cheaper
     *  still; "claude-opus-5-5" thinks harder. */
    static final String MODEL="claude-sonnet-5-5";

    /** Why Claude couldn't help: the key, a busy service, no connection, or anything else. */
    static final class Failure extends Exception {
        static final int KEY=0,BUSY=1,OFFLINE=2,OTHER=3;
        final int kind;
        Failure(int kind,String detail){super(detail);this.kind=kind;}
    }
    /** What Claude made of the words: a command, or (type UNKNOWN) a short reason. */
    static final class Answer {
        final Commands.Command command;final String reply;
        /** What the request cost, in millionths of a dollar, at Anthropic's list prices for the model that answered. */
        long micros;
        Answer(Commands.Command c,String r){command=c;reply=r;}
    }

    private static final String[] ACTIONS={"volume_up","volume_down","volume_set","mute","unmute","pause","play","next","previous",
        "home","back","sleep","latest","channel","search","watch","open","none"};
    private static final String SYSTEM=
        "You turn what someone said to their Android TV into exactly one action the TV's launcher can carry out. "+
        "The words come from automatic speech recognition, so expect misheard words, slang, and names spelled by ear; work out what was meant.\n"+
        "Actions:\n"+
        "- volume_up, volume_down, mute, unmute; volume_set with number = the volume in percent (0-100).\n"+
        "- pause, play (resume), next, previous: the media playing now.\n"+
        "- home (Home screen), back (one screen back), sleep (turn the TV off).\n"+
        "- latest: play the newest video of a YouTube channel; subject = the channel or creator.\n"+
        "- channel: open a YouTube channel's page; subject = the channel or creator.\n"+
        "- search: show YouTube search results; subject = the search query.\n"+
        "- watch: play the top YouTube result; subject = a search query that finds a good video for the request.\n"+
        "- open: open an app; subject = its name exactly as written in the list of apps on this TV.\n"+
        "- none: anything else, or too unclear to act on.\n"+
        "Write names in the form YouTube knows them by, in the nominative case (\"включи Айдена\" -> \"Айден\"). "+
        "A wish to watch something with no app named means watch, with a query in the language the person spoke. "+
        "Use number -1 unless the action is volume_set. "+
        "reply is empty unless the action is none; then it is one short sentence (under 70 characters) in the person's language saying what the TV can't do or what to say instead.";

    private static JSONObject schema() throws JSONException {
        JSONObject props=new JSONObject()
            .put("action",new JSONObject().put("type","string").put("enum",new JSONArray(java.util.Arrays.asList(ACTIONS))))
            .put("subject",new JSONObject().put("type","string").put("description","Channel, search query or app name; empty when the action needs none."))
            .put("number",new JSONObject().put("type","integer").put("description","Volume percent for volume_set, otherwise -1."))
            .put("reply",new JSONObject().put("type","string").put("description","Only for none: one short sentence in the person's language."));
        return new JSONObject().put("type","object").put("properties",props)
            .put("required",new JSONArray().put("action").put("subject").put("number").put("reply")).put("additionalProperties",false);
    }

    /** Asks Claude what the words mean. apps: the names of the apps on this TV. */
    static Answer understand(String key,String heard,List<String> apps,boolean russian) throws Failure {
        try{
            JSONObject body=new JSONObject()
                .put("model",MODEL).put("max_tokens",2048)
                .put("system",SYSTEM)
                // A quick everyday decision: little thinking, and the answer in the shape above.
                .put("output_config",new JSONObject().put("effort","low").put("format",new JSONObject().put("type","json_schema").put("schema",schema())))
                // Should Claude decline, the API answers with the model it picks instead.
                .put("fallbacks","default")
                .put("messages",new JSONArray().put(new JSONObject().put("role","user")
                    .put("content","Apps on this TV: "+String.join(", ",apps)+"\nSaid: "+heard)));
            JSONObject r=post("https://api.anthropic.com/v1/messages",key,body.toString());
            long micros=cost(r);
            if("refusal".equals(r.optString("stop_reason"))){Answer no=new Answer(new Commands.Command(Commands.Type.UNKNOWN,"",-1,russian),"");no.micros=micros;return no;}
            JSONArray content=r.optJSONArray("content");String text=null;
            if(content!=null)for(int i=0;i<content.length();i++){JSONObject b=content.optJSONObject(i);if(b!=null&&"text".equals(b.optString("type")))text=b.optString("text");}
            if(text==null)throw new Failure(Failure.OTHER,"no text");
            JSONObject a=new JSONObject(text);
            String action=a.optString("action","none");
            Commands.Type type="none".equals(action)?Commands.Type.UNKNOWN:Commands.Type.valueOf(action.toUpperCase(java.util.Locale.ROOT));
            int number=type==Commands.Type.VOLUME_SET?Math.max(0,Math.min(100,a.optInt("number",-1))):-1;
            if(type==Commands.Type.VOLUME_SET&&a.optInt("number",-1)<0)type=Commands.Type.UNKNOWN;
            String subject=a.optString("subject","").trim();
            if(needsSubject(type)&&subject.isEmpty())type=Commands.Type.UNKNOWN;
            Answer done=new Answer(new Commands.Command(type,subject,number,russian),a.optString("reply","").trim());done.micros=micros;
            return done;
        }catch(JSONException|IllegalArgumentException e){throw new Failure(Failure.OTHER,"answer: "+e.getMessage());}
    }
    /** A reply's price from its token counts: dollars per million input and output tokens, by model. Writing to the
     *  prompt cache costs 1.25 times input, reading from it a tenth. */
    static long cost(JSONObject reply){
        JSONObject u=reply.optJSONObject("usage");if(u==null)return 0;
        String model=reply.optString("model",MODEL);
        double in,out;
        if(model.startsWith("claude-haiku-5"))     {in=.10;out=.50;}
        else if(model.startsWith("claude-sonnet-5")){in=2;out=10;}
        else if(model.startsWith("claude-opus-5-5")){in=4;out=20;}
        else if(model.startsWith("claude-opus"))    {in=5;out=25;}
        else if(model.startsWith("claude-fable"))   {in=8;out=40;}
        else                                        {in=4;out=20;}
        double tokens=u.optLong("input_tokens")*in+u.optLong("cache_creation_input_tokens")*in*1.25+u.optLong("cache_read_input_tokens")*in*.1+u.optLong("output_tokens")*out;
        return Math.round(tokens); // dollars per million tokens × tokens = millionths of a dollar
    }

    /** The owner's Anthropic API keys, kept only in Luma's storage on the TV: which one is in use, whether Claude is
     *  on, and what each has spent through Luma (worked out from the token counts in every reply; Anthropic's
     *  console has the exact bill). Phones see only each key's last four characters. */
    static final class Keys {
        private static final String LIST="claude_keys",ACTIVE="claude_active",ON="claude_on";
        private final SharedPreferences prefs;
        Keys(SharedPreferences prefs){
            this.prefs=prefs;
            String old=prefs.getString(KEY,"");
            if(!old.isEmpty()){add(old);prefs.edit().remove(KEY).apply();}
        }
        private synchronized JSONArray list(){try{return new JSONArray(prefs.getString(LIST,"[]"));}catch(JSONException e){return new JSONArray();}}
        private synchronized void save(JSONArray a){prefs.edit().putString(LIST,a.toString()).apply();}
        private static String month(){return new java.text.SimpleDateFormat("yyyy-MM",java.util.Locale.ROOT).format(new java.util.Date());}

        /** The key in use while Claude is on, or null. */
        synchronized String active(){
            if(!prefs.getBoolean(ON,true))return null;
            JSONObject k=find(prefs.getString(ACTIVE,""));
            return k==null?null:k.optString("key",null);
        }
        synchronized boolean any(){return list().length()>0;}
        synchronized boolean on(){return prefs.getBoolean(ON,true)&&any();}
        synchronized void setOn(boolean on){prefs.edit().putBoolean(ON,on).apply();}
        private JSONObject find(String id){JSONArray a=list();for(int i=0;i<a.length();i++){JSONObject k=a.optJSONObject(i);if(k!=null&&id.equals(k.optString("id")))return k;}return null;}

        /** Adds a key (or finds it again) and puts it in use. */
        synchronized void add(String key){
            JSONArray a=list();String id=null;
            for(int i=0;i<a.length();i++){JSONObject k=a.optJSONObject(i);if(k!=null&&key.equals(k.optString("key")))id=k.optString("id");}
            if(id==null){
                id=Long.toString(System.currentTimeMillis(),36);
                try{a.put(new JSONObject().put("id",id).put("key",key).put("added",System.currentTimeMillis()));}catch(JSONException e){return;}
                save(a);
            }
            prefs.edit().putString(ACTIVE,id).putBoolean(ON,true).apply();
        }
        synchronized void use(String id){if(find(id)!=null)prefs.edit().putString(ACTIVE,id).putBoolean(ON,true).apply();}
        /** Forgets a key; if it was in use, the next one takes over. */
        synchronized void remove(String id){
            JSONArray a=list(),kept=new JSONArray();
            for(int i=0;i<a.length();i++){JSONObject k=a.optJSONObject(i);if(k!=null&&!id.equals(k.optString("id")))kept.put(k);}
            save(kept);
            if(id.equals(prefs.getString(ACTIVE,""))){JSONObject next=kept.optJSONObject(0);prefs.edit().putString(ACTIVE,next==null?"":next.optString("id")).apply();}
        }
        /** Counts one request on the key that made it. */
        synchronized void spent(String key,long micros){
            JSONArray a=list();String m=month();
            for(int i=0;i<a.length();i++){
                JSONObject k=a.optJSONObject(i);if(k==null||!key.equals(k.optString("key")))continue;
                try{
                    if(!m.equals(k.optString("month"))){k.put("month",m).put("monthUses",0).put("monthMicros",0);}
                    k.put("uses",k.optLong("uses")+1).put("micros",k.optLong("micros")+micros)
                     .put("monthUses",k.optLong("monthUses")+1).put("monthMicros",k.optLong("monthMicros")+micros).put("last",System.currentTimeMillis());
                }catch(JSONException ignored){}
            }
            save(a);
        }
        synchronized void resetStats(){
            JSONArray a=list();
            for(int i=0;i<a.length();i++){JSONObject k=a.optJSONObject(i);if(k!=null){k.remove("uses");k.remove("micros");k.remove("month");k.remove("monthUses");k.remove("monthMicros");k.remove("last");}}
            save(a);
        }
        /** For phones: everything but the keys themselves. */
        synchronized JSONObject state(){
            JSONObject s=new JSONObject();JSONArray out=new JSONArray();JSONArray a=list();String m=month(),active=prefs.getString(ACTIVE,"");
            long uses=0,micros=0,mUses=0,mMicros=0,last=0;
            try{
                for(int i=0;i<a.length();i++){
                    JSONObject k=a.optJSONObject(i);if(k==null)continue;
                    String key=k.optString("key");boolean thisMonth=m.equals(k.optString("month"));
                    long ku=k.optLong("uses"),km=k.optLong("micros"),kmu=thisMonth?k.optLong("monthUses"):0,kmm=thisMonth?k.optLong("monthMicros"):0;
                    uses+=ku;micros+=km;mUses+=kmu;mMicros+=kmm;last=Math.max(last,k.optLong("last"));
                    out.put(new JSONObject().put("id",k.optString("id")).put("tail",key.substring(Math.max(0,key.length()-4)))
                        .put("added",k.optLong("added")).put("uses",ku).put("micros",km).put("monthUses",kmu).put("monthMicros",kmm)
                        .put("last",k.optLong("last")).put("active",k.optString("id").equals(active)));
                }
                s.put("on",prefs.getBoolean(ON,true)&&a.length()>0).put("model",MODEL).put("keys",out)
                 .put("uses",uses).put("micros",micros).put("monthUses",mUses).put("monthMicros",mMicros).put("last",last);
            }catch(JSONException ignored){}
            return s;
        }
    }

    private static boolean needsSubject(Commands.Type t){return t==Commands.Type.LATEST||t==Commands.Type.CHANNEL||t==Commands.Type.SEARCH||t==Commands.Type.WATCH||t==Commands.Type.OPEN;}

    /** Whether the key works: lists the models, which costs nothing. */
    static boolean check(String key) throws Failure {
        try{
            HttpURLConnection c=open("https://api.anthropic.com/v1/models?limit=1",key);
            int code=c.getResponseCode();c.disconnect();
            if(code==401||code==403)return false;
            if(code>=400)throw new Failure(code==429||code>=500?Failure.BUSY:Failure.OTHER,"HTTP "+code);
            return true;
        }catch(IOException e){throw new Failure(Failure.OFFLINE,e.toString());}
    }

    private static HttpURLConnection open(String url,String key) throws IOException {
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(6000);c.setReadTimeout(25000);
        c.setRequestProperty("x-api-key",key);
        c.setRequestProperty("anthropic-version","2026-10-21");
        c.setRequestProperty("anthropic-beta","server-side-fallback-2026-07-01");
        return c;
    }
    private static JSONObject post(String url,String key,String body) throws Failure,JSONException {
        try{
            HttpURLConnection c=open(url,key);
            c.setDoOutput(true);c.setRequestMethod("POST");c.setRequestProperty("Content-Type","application/json");
            try(OutputStream out=c.getOutputStream()){out.write(body.getBytes(StandardCharsets.UTF_8));}
            int code=c.getResponseCode();
            String reply=read(code<400?c.getInputStream():c.getErrorStream());c.disconnect();
            if(code==401||code==403)throw new Failure(Failure.KEY,"HTTP "+code);
            if(code==429||code==529||code>=500)throw new Failure(Failure.BUSY,"HTTP "+code);
            if(code>=400){
                String why=reply;try{why=new JSONObject(reply).getJSONObject("error").optString("message",reply);}catch(JSONException ignored){}
                Diag.warn("Voice","Claude "+code+": "+why);
                throw new Failure(Failure.OTHER,"HTTP "+code);
            }
            return new JSONObject(reply);
        }catch(IOException e){throw new Failure(Failure.OFFLINE,e.toString());}
    }
    private static String read(InputStream in) throws IOException {
        if(in==null)return "";
        try(InputStream s=in){
            ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[8192];
            for(int n;(n=s.read(buf))>0;){b.write(buf,0,n);if(b.size()>1<<20)throw new IOException("too large");}
            return new String(b.toByteArray(),StandardCharsets.UTF_8);
        }
    }
}

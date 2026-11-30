package dev.luma.tv;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.*;
import android.provider.Settings;
import android.speech.*;
import android.view.*;
import android.widget.Toast;
import java.util.*;
import java.util.concurrent.*;

/** Voice control: "включи на YouTube последний ролик Айдена", "open Netflix", "громче". Words come from the remote's
 *  mic button (the TV's own speech recognizer, Google's on Android TV) or from a phone running the phone remote.
 *  Commands (Commands) are carried out directly: YouTube by its links, apps by name, volume and playback by Android.
 *  Nothing is recorded or kept; YouTube's search sees only the name being looked for. */
final class Voice {
    static final String MIC="voice_mic",LANGUAGE="voice_language";
    /** Spoken languages Luma understands. */
    static final String[] LANGUAGES={"English","Русский"},LOCALES={"en-US","ru-RU"};
    static final int ASK_MIC=41;
    private static Voice instance;
    static synchronized Voice get(Context c){if(instance==null)instance=new Voice(c.getApplicationContext());return instance;}

    final Context app;
    final SharedPreferences prefs;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Luma voice");t.setDaemon(true);return t;});
    private SpeechRecognizer recognizer;
    private boolean listening;
    /** The remote's microphone ("RC In") appears only once its button is down, a moment after the key: a start
     *  that finds no microphone is tried again for a little while. */
    private Intent request;private long started;private int attempts;
    private final Runnable retry=()->{if(listening&&recognizer!=null&&request!=null)try{recognizer.startListening(request);}catch(RuntimeException e){listening=false;}};
    private VoicePanel panel;
    private WindowManager panelWindows;
    private final Runnable hide=this::hidePanel;
    /** Home, while it is in front: the panel then lives in its window, and the microphone can be asked for there. */
    static volatile Activity front;

    /** Claude's keys and what they spent. */
    final Claude.Keys keys;
    private Voice(Context c){app=c;prefs=c.getSharedPreferences("luma",Context.MODE_PRIVATE);keys=new Claude.Keys(prefs);}

    /** The remote's mic button opens Luma's voice (the default) rather than Google Assistant. */
    boolean ownsMic(){return prefs.getBoolean(MIC,true);}
    int language(){
        int saved=prefs.getInt(LANGUAGE,-1);if(saved>=0&&saved<LOCALES.length)return saved;
        return Locale.getDefault().getLanguage().equals("ru")?1:0;
    }
    boolean russian(){return language()==1;}
    /** Luma answers in the language it was spoken to in; prompts before that, in the chosen one. */
    private volatile Boolean answerRussian;
    /** Russian when spoken to in Russian; otherwise English, shown in Luma's interface language when that is neither
     *  English nor Russian (a German interface answers an English command in German). */
    String t(String en,String ru){Boolean a=answerRussian;if(a!=null?a:russian())return ru;return L.code().equals("ru")?en:L.t(en);}
    boolean listening(){return listening;}
    /** The remote's mic, search and assistant buttons. */
    static boolean micKey(int key){return key==KeyEvent.KEYCODE_SEARCH||key==KeyEvent.KEYCODE_VOICE_ASSIST||key==KeyEvent.KEYCODE_ASSIST;}

    /* ---------- Listening on the TV ---------- */

    /** The mic button: starts listening, or stops and acts on what was heard so far. */
    void toggle(){main.post(()->{if(listening)finish();else listen();});}
    void cancel(){main.post(()->{if(!listening)return;listening=false;main.removeCallbacks(retry);if(recognizer!=null)recognizer.cancel();letGo();hidePanel();});}
    /** Between commands Luma holds no connection to the TV's speech service: it is made again for the next one. */
    private void letGo(){main.post(()->{if(listening||recognizer==null)return;recognizer.destroy();recognizer=null;});}
    private void finish(){if(recognizer!=null)recognizer.stopListening();}

    private void listen(){
        if(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            Activity a=front;
            if(a!=null){a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},ASK_MIC);return;}
            // Android asks for the microphone only from a screen: Home asks, then listens.
            show(VoicePanel.State.FAILED,t("Microphone","Микрофон"),t("Press the mic button on Luma's Home once to allow it","Нажмите кнопку микрофона на главном экране Luma"),3500);
            return;
        }
        if(!SpeechRecognizer.isRecognitionAvailable(app)){
            show(VoicePanel.State.FAILED,t("Voice","Голос"),t("This TV has no speech recognition","На этом ТВ нет распознавания речи"),3500);return;
        }
        if(recognizer==null){recognizer=SpeechRecognizer.createSpeechRecognizer(app);recognizer.setRecognitionListener(new Listener());}
        Intent intent=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE,LOCALES[language()])
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE,LOCALES[language()])
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,3)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE,app.getPackageName());
        listening=true;request=intent;started=SystemClock.uptimeMillis();attempts=0;
        answerRussian=null;
        show(VoicePanel.State.LISTENING,t("Listening…","Слушаю…"),t("Say “Play the latest video from …”","Скажите: «Включи последний ролик …»"),0);
        try{recognizer.startListening(intent);}
        catch(RuntimeException e){listening=false;show(VoicePanel.State.FAILED,t("Voice","Голос"),t("The microphone didn't start","Микрофон не включился"),3000);}
    }
    /** Home asked for the microphone: listen now if it was allowed. */
    void permissionResult(boolean granted){
        if(granted)listen();
        else show(VoicePanel.State.FAILED,t("Microphone","Микрофон"),t("Voice needs the microphone","Для голоса нужен микрофон"),3000);
    }

    private final class Listener implements RecognitionListener {
        private String partial="";
        /** Loudness heard, for the log: a microphone Android silences reads flat. */
        private float quiet=99,loud=-99;
        @Override public void onReadyForSpeech(Bundle b){partial="";quiet=99;loud=-99;}
        @Override public void onBeginningOfSpeech(){}
        @Override public void onRmsChanged(float rms){quiet=Math.min(quiet,rms);loud=Math.max(loud,rms);if(panel!=null)panel.level(rms);}
        @Override public void onBufferReceived(byte[] b){}
        @Override public void onEndOfSpeech(){if(listening&&panel!=null)panel.show(VoicePanel.State.THINKING,t("Got it","Понял"),partial.isEmpty()?"…":partial);}
        @Override public void onError(int error){
            if(!listening)return;
            if(error==SpeechRecognizer.ERROR_AUDIO&&attempts<6&&SystemClock.uptimeMillis()-started<3000){attempts++;main.postDelayed(retry,300);return;}
            listening=false;letGo();
            String why;
            switch(error){
                case SpeechRecognizer.ERROR_NO_MATCH:case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:why=t("Didn't hear anything. Press the mic and speak","Ничего не услышал. Нажмите микрофон и говорите");break;
                case SpeechRecognizer.ERROR_NETWORK:case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:case SpeechRecognizer.ERROR_SERVER:why=t("Speech recognition needs the internet","Для распознавания речи нужен интернет");break;
                case SpeechRecognizer.ERROR_AUDIO:why=t("The remote's microphone isn't available","Микрофон пульта недоступен");break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:why=t("Voice needs the microphone","Для голоса нужен микрофон");break;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:why=t("The TV is busy listening elsewhere","Распознавание занято другим приложением");break;
                default:why=t(L.code().equals("ru")?"Couldn't listen ("+error+")":L.f("Couldn't listen ({0})",error),"Не получилось послушать ("+error+")");
            }
            Diag.log("Voice","recognizer error "+error+", loudness "+quiet+"…"+loud+" dB");
            show(VoicePanel.State.FAILED,t("Voice","Голос"),why,3200);
        }
        @Override public void onPartialResults(Bundle b){
            String s=best(b);if(s.isEmpty()||!listening)return;partial=s;
            if(panel!=null)panel.show(VoicePanel.State.LISTENING,t("Listening…","Слушаю…"),s);
        }
        @Override public void onResults(Bundle b){
            if(!listening)return;listening=false;letGo();
            android.util.Log.i("LumaVoice","heard, loudness "+quiet+"…"+loud+" dB");
            String s=best(b);if(s.isEmpty())s=partial;
            if(s.isEmpty()){show(VoicePanel.State.FAILED,t("Voice","Голос"),t("Didn't catch that","Не расслышал"),2600);return;}
            run(s,null);
        }
        @Override public void onEvent(int type,Bundle b){}
        private String best(Bundle b){ArrayList<String> r=b==null?null:b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);return r==null||r.isEmpty()||r.get(0)==null?"":r.get(0).trim();}
    }

    /* ---------- Carrying out a command ---------- */

    /** Told how a command went: what to show on the phone that sent it. */
    interface Reply {void done(boolean ok,String heard,String title,String detail);}

    /** Runs words heard by the TV or sent by a phone; the TV shows what happens either way. */
    void run(String heard,Reply reply){
        main.post(()->{
            main.removeCallbacks(hide);
            Commands.Command parsed=Commands.parse(heard);
            Commands.Command c=new Commands.Command(parsed.type,original(parsed.subject,heard),parsed.number,parsed.russian);
            answerRussian=Commands.russian(heard)||!heard.matches(".*[A-Za-z].*")&&russian();
            android.util.Log.i("LumaVoice","\""+heard+"\" -> "+c);
            String quote="«"+heard+"»";
            show(VoicePanel.State.THINKING,quote,working(c),0);
            worker.execute(()->{
                Outcome o;
                try{o=c.type==Commands.Type.UNKNOWN&&claude()?askClaude(heard,quote,c.russian):perform(c);}catch(Exception e){Diag.warn("Voice","command failed",e);o=new Outcome(false,t("Something went wrong","Что-то пошло не так"),String.valueOf(e.getMessage()));}
                final Outcome done=o;
                main.post(()->{
                    show(done.ok?VoicePanel.State.DONE:VoicePanel.State.FAILED,done.ok?(done.detail.isEmpty()?quote:done.detail):quote,done.title,done.ok?3200:4200);
                    if(reply!=null)reply.done(done.ok,heard,done.title,done.detail);
                });
            });
        });
    }
    /** Claude helps with words Luma doesn't know once its owner has given Luma an Anthropic API key. */
    boolean claude(){return keys.active()!=null;}
    /** Words Luma's phrases don't cover go to Claude, which answers with one of the same commands. */
    private Outcome askClaude(String heard,String quote,boolean russian) throws Exception {
        main.post(()->show(VoicePanel.State.THINKING,quote,t("Asking Claude…","Спрашиваю Claude…"),0));
        Claude.Answer a;String key=keys.active();
        if(key==null)return perform(new Commands.Command(Commands.Type.UNKNOWN,heard,-1,russian));
        try{a=Claude.understand(key,heard,appNames(),russian);}
        catch(Claude.Failure f){
            Diag.warn("Voice","Claude: "+f.getMessage());
            switch(f.kind){
                case Claude.Failure.KEY:return no(t("Claude's key doesn't work. Check it in Settings → Voice","Ключ Claude не подходит. Проверьте его: Настройки → Voice"));
                case Claude.Failure.BUSY:return no(t("Claude is busy. Try again in a moment","Claude занят. Попробуйте ещё раз"));
                case Claude.Failure.OFFLINE:return no(t("Claude needs the internet","Для Claude нужен интернет"));
                default:return no(t("Claude couldn't help with that","Claude не смог с этим помочь"));
            }
        }
        android.util.Log.i("LumaVoice","Claude -> "+a.command+" ("+a.micros+" µ$)");
        keys.spent(key,a.micros);Remote.get(app).claudeChanged();
        if(a.command.type==Commands.Type.UNKNOWN)
            return no(a.reply.isEmpty()?t("Luma can't do that yet","Luma пока так не умеет"):a.reply);
        main.post(()->show(VoicePanel.State.THINKING,quote,working(a.command),0));
        return perform(a.command);
    }
    /** The names of the apps on this TV, for Claude to pick from. */
    private List<String> appNames(){
        PackageManager pm=app.getPackageManager();LinkedHashSet<String> names=new LinkedHashSet<>();
        for(String category:new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER,Intent.CATEGORY_LAUNCHER})
            for(ResolveInfo r:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category),0))
                if(!r.activityInfo.packageName.equals(app.getPackageName()))names.add(String.valueOf(r.loadLabel(pm)));
        return new ArrayList<>(names);
    }
    /** The subject as it was said or typed ("Айдена", "MrBeast"), not lower-cased. */
    private static String original(String subject,String heard){
        if(subject.isEmpty())return subject;
        String[] words=subject.split(" ");StringBuilder re=new StringBuilder();
        for(String w:words){if(re.length()>0)re.append("[^\\p{L}\\p{N}]+");re.append(java.util.regex.Pattern.quote(w).replace("е","\\E[её]\\Q"));}
        java.util.regex.Matcher m=java.util.regex.Pattern.compile(re.toString(),java.util.regex.Pattern.CASE_INSENSITIVE|java.util.regex.Pattern.UNICODE_CASE).matcher(heard);
        return m.find()?m.group():subject;
    }
    private String working(Commands.Command c){
        switch(c.type){
            case LATEST:return t(L.code().equals("ru")?"Looking for "+c.subject+"'s latest video…":L.f("Looking for {0}'s latest video…",c.subject),"Ищу последнее видео: "+c.subject+"…");
            case CHANNEL:return t("Looking for the channel…","Ищу канал…");
            case WATCH:case PLAY_ANY:return t("Looking on YouTube…","Ищу на YouTube…");
            case SEARCH:return t("Searching YouTube…","Ищу на YouTube…");
            default:return "…";
        }
    }
    private static final class Outcome {
        final boolean ok;final String title,detail;
        Outcome(boolean ok,String title,String detail){this.ok=ok;this.title=title;this.detail=detail==null?"":detail;}
    }
    private Outcome ok(String title,String detail){return new Outcome(true,title,detail);}
    private Outcome no(String title){return new Outcome(false,title,"");}

    private Outcome perform(Commands.Command c) throws Exception {
        String hl=russian()||c.russian?"ru":"en";
        AudioManager audio=(AudioManager)app.getSystemService(Context.AUDIO_SERVICE);
        switch(c.type){
            case VOLUME_UP:case VOLUME_DOWN:{
                int max=audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),now=audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                int step=Math.max(1,Math.round(max/10f)),to=Math.max(0,Math.min(max,now+(c.type==Commands.Type.VOLUME_UP?step:-step)));
                audio.setStreamVolume(AudioManager.STREAM_MUSIC,to,AudioManager.FLAG_SHOW_UI);
                return ok(t("Volume {0}","Громкость {0}").replace("{0}",percent(to,max)),"");
            }
            case VOLUME_SET:{
                int max=audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),to=Math.round(c.number*max/100f);
                audio.setStreamVolume(AudioManager.STREAM_MUSIC,to,AudioManager.FLAG_SHOW_UI);
                return ok(t("Volume {0}","Громкость {0}").replace("{0}",percent(to,max)),"");
            }
            case MUTE:audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_MUTE,AudioManager.FLAG_SHOW_UI);return ok(t("Sound off","Звук выключен"),"");
            case UNMUTE:audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_UNMUTE,AudioManager.FLAG_SHOW_UI);return ok(t("Sound on","Звук включён"),"");
            case PAUSE:Remote.media(audio,KeyEvent.KEYCODE_MEDIA_PAUSE);return ok(t("Paused","Пауза"),"");
            case PLAY:Remote.media(audio,KeyEvent.KEYCODE_MEDIA_PLAY);return ok(t("Playing","Продолжаю"),"");
            case NEXT:Remote.media(audio,KeyEvent.KEYCODE_MEDIA_NEXT);return ok(t("Next","Дальше"),"");
            case PREVIOUS:Remote.media(audio,KeyEvent.KEYCODE_MEDIA_PREVIOUS);return ok(t("Previous","Назад к предыдущему"),"");
            case HOME:start(new Intent(app,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));return ok(t("Home","Главный экран"),"");
            case BACK:{
                RemoteControl r=RemoteControl.live;
                if(r!=null&&r.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))return ok(t("Back","Назад"),"");
                Adb adb=Adb.get(app);if(adb.ready()){adb.key(KeyEvent.KEYCODE_BACK);return ok(t("Back","Назад"),"");}
                return no(t("Allow Pointer and typing in Luma's Settings first","Сначала разрешите «Pointer and typing» в настройках Luma"));
            }
            case SLEEP:{
                RemoteControl r=RemoteControl.live;
                if(r!=null&&r.sleep())return ok(t("Good night","Спокойной ночи"),"");
                Adb adb=Adb.get(app);if(adb.ready()){adb.key(KeyEvent.KEYCODE_SLEEP);return ok(t("Good night","Спокойной ночи"),"");}
                return no(t("This TV won't turn off from Luma","Этот ТВ не выключается из Luma"));
            }
            case LATEST:{
                YouTube.Item ch=YouTube.channel(c.subject,hl);
                if(ch==null)return no(t("No channel called “{0}”","Не нашёл канал «{0}»").replace("{0}",c.subject));
                YouTube.Item v=YouTube.latest(ch);
                if(v==null)return no(t(ch.title+" has no videos yet",ch.title+": видео пока нет"));
                start(YouTube.watch(v.id));
                return ok(v.title,"▶  "+ch.title+" · "+t("latest video","последнее видео"));
            }
            case CHANNEL:{
                YouTube.Item ch=YouTube.channel(c.subject,hl);
                if(ch==null)return no(t("No channel called “{0}”","Не нашёл канал «{0}»").replace("{0}",c.subject));
                start(YouTube.channelPage(ch.id));
                return ok(ch.title,t("YouTube channel","Канал на YouTube"));
            }
            case SEARCH:start(YouTube.results(c.subject));return ok(c.subject,t("YouTube search","Поиск на YouTube"));
            case OPEN:{
                if(settings(c.subject)){start(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));return ok(t("Settings","Настройки"),"");}
                App a=app(c.subject);
                if(a==null)return no(t("No app called “{0}”","Не нашёл приложение «{0}»").replace("{0}",c.subject));
                start(a.intent);return ok(a.label,t("Opening","Открываю"));
            }
            case PLAY_ANY:{
                App a=app(c.subject);
                if(a!=null){start(a.intent);return ok(a.label,t("Opening","Открываю"));}
            } // not an app: something to watch
            case WATCH:{
                YouTube.Item v=YouTube.video(c.subject,hl);
                if(v==null)return no(t("Nothing on YouTube for “{0}”","На YouTube ничего не нашлось: «{0}»").replace("{0}",c.subject));
                start(YouTube.watch(v.id));
                return ok(v.title,"▶  "+(v.channel.isEmpty()?"YouTube":v.channel));
            }
            default:
                return no(t("Try “Play the latest video from …” or “Open Netflix”","Попробуйте: «Включи последний ролик …» или «Открой Netflix»"));
        }
    }
    private static String percent(int v,int max){return max<=0?"":Math.round(v*100f/max)+"%";}
    private static boolean settings(String s){String n=Commands.normalize(s);return n.equals("settings")||n.equals("настройки")||n.equals("настройки телевизора")||n.equals("tv settings");}

    /** Starts an activity from wherever Luma is: Home, or in the background through its accessibility service,
     *  which Android lets start activities. */
    private void start(Intent intent){
        final Intent i=intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        main.post(()->{
            Context from=front!=null?front:RemoteControl.live!=null?RemoteControl.live:app;
            try{from.startActivity(i);}
            catch(ActivityNotFoundException e){
                if(i.getPackage()!=null){i.setPackage(null);try{from.startActivity(i);}catch(RuntimeException ignored){}}
            }catch(RuntimeException e){Diag.warn("Voice","start failed",e);}
        });
    }

    private static final class App {final String label;final Intent intent;App(String l,Intent i){label=l;intent=i;}}
    /** The installed app whose name sounds most like the words, or null. */
    private App app(String spoken){
        PackageManager pm=app.getPackageManager();
        App best=null;float score=.74f;
        HashSet<String> seen=new HashSet<>();
        for(String category:new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER,Intent.CATEGORY_LAUNCHER})
            for(ResolveInfo r:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category),0)){
                String pkg=r.activityInfo.packageName;if(pkg.equals(app.getPackageName())||!seen.add(pkg))continue;
                String label=String.valueOf(r.loadLabel(pm));
                float s=Commands.match(spoken,label);
                if(s>score){
                    Intent launch=pm.getLeanbackLaunchIntentForPackage(pkg);if(launch==null)launch=pm.getLaunchIntentForPackage(pkg);
                    if(launch!=null){score=s;best=new App(label,launch);}
                }
            }
        return best;
    }

    /* ---------- The panel ---------- */

    /** Shows the panel over whatever is on screen; hides it after ms (0: stays). */
    private void show(VoicePanel.State state,String top,String line,long ms){
        main.removeCallbacks(hide);
        if(panel==null&&!attach()){if(state!=VoicePanel.State.LISTENING&&state!=VoicePanel.State.THINKING)Toast.makeText(app,line,Toast.LENGTH_LONG).show();return;}
        panel.show(state,top,line);
        if(ms>0)main.postDelayed(hide,ms);
    }
    private boolean attach(){
        // Over any app through the accessibility service; on Home, in Home's own window; else not at all.
        RemoteControl r=RemoteControl.live;Activity a=front;
        Context host=r!=null?r:a;
        if(host==null)return false;
        float unit=host.getResources().getDisplayMetrics().widthPixels/960f;
        VoicePanel p=new VoicePanel(host,unit);
        WindowManager.LayoutParams lp=new WindowManager.LayoutParams(p.windowWidth(),p.windowHeight(),
            r!=null?WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY:WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT);
        lp.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;lp.y=Math.round(34*unit)-p.margin;lp.setTitle("Luma voice");
        if(r==null)lp.token=a.getWindow().getDecorView().getWindowToken();
        WindowManager wm=(WindowManager)host.getSystemService(Context.WINDOW_SERVICE);
        try{wm.addView(p,lp);}catch(RuntimeException e){Diag.warn("Voice","no panel",e);return false;}
        panel=p;panelWindows=wm;
        p.enter(motion());
        return true;
    }
    private boolean motion(){return prefs.getBoolean("motion",true)&&android.animation.ValueAnimator.areAnimatorsEnabled();}
    private void hidePanel(){
        main.removeCallbacks(hide);
        final VoicePanel p=panel;final WindowManager wm=panelWindows;panel=null;panelWindows=null;
        if(p==null)return;
        p.leave(motion(),()->{try{wm.removeViewImmediate(p);}catch(RuntimeException ignored){}});
    }
    /** Home is going away: a panel in its window goes with it. */
    void homeClosing(Activity a){
        if(front==a)front=null;
        if(panel!=null&&panel.getContext()==a){try{panelWindows.removeViewImmediate(panel);}catch(RuntimeException ignored){}panel=null;panelWindows=null;}
    }
}

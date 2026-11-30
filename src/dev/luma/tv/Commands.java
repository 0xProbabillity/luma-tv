package dev.luma.tv;

import java.util.*;
import java.util.regex.*;

/** What a spoken (or typed) command asks for, in Russian or English. Pure Java, no Android: Voice carries it out.
 *  The words that say what to do are taken out of the sentence and what is left is the subject, so
 *  "включи на ютубе последний ролик Айдена" and "Aiden's latest video" both come to LATEST "Айдена"/"Aiden" (YouTube's
 *  own search copes with Russian endings). */
final class Commands {
    enum Type {VOLUME_UP,VOLUME_DOWN,VOLUME_SET,MUTE,UNMUTE,PAUSE,PLAY,NEXT,PREVIOUS,HOME,BACK,SLEEP,
        LATEST,CHANNEL,SEARCH,WATCH,OPEN,PLAY_ANY,UNKNOWN}
    static final class Command {
        final Type type;final String subject;final int number;final boolean russian;
        Command(Type type,String subject,int number,boolean russian){this.type=type;this.subject=subject;this.number=number;this.russian=russian;}
        @Override public String toString(){return type+(subject.isEmpty()?"":" \""+subject+"\"")+(number>=0?" "+number:"");}
    }

    static boolean russian(String s){for(int i=0;i<s.length();i++){char c=s.charAt(i);if(c>='Ѐ'&&c<='ӿ')return true;}return false;}
    static String normalize(String s){
        s=s.toLowerCase(Locale.ROOT).replace('ё','е').replace('’','\'');
        s=s.replaceAll("[^\\p{L}\\p{N}' ]+"," ").replaceAll("\\s+"," ").trim();
        // Politeness and a wake word say nothing about what to do.
        s=(" "+s+" ").replaceAll(" (пожалуйста|please|плиз|ну|давай|окей|ok|okay|hey|эй|луми|лума|luma|можешь|can you|could you|would you) "," ");
        return s.replaceAll("\\s+"," ").trim();
    }

    /** \w as letters of any alphabet, the same on Android (ICU) and desktop Java, where it means a-z only. */
    private static Pattern p(String regex){return Pattern.compile("^(?:"+regex.replace("\\w","[\\p{L}\\p{N}_]")+")$");}
    // Whole-sentence commands first: "выключи звук" before "выключи телевизор", volume before playing.
    private static final Pattern MUTE=p("(?:выключи|отключи|убери)(?:те)? звук|без звука|заглуши.*|mute|mute (?:the )?(?:tv|sound)|silence"),
        UNMUTE=p("(?:включи|верни)(?:те)? звук|unmute|sound on"),
        VOLUME_SET=p("(?:сделай |поставь |установи )?(?:громкость|звук|volume|set (?:the )?volume)(?: на| в| to| at)? (\\d{1,3})(?: процент\\w*| percent|%)?"),
        VOLUME_UP=p("(?:сделай |сделайте |чуть |еще |немного )*(?:по)?громче(?: еще| пожалуйста)?|(?:прибав|увелич|подним)\\w* (?:звук|громкост\\w*)|звук громче|(?:turn (?:it |the volume |the sound )?up|volume up|louder|make it louder|increase (?:the )?volume)"),
        VOLUME_DOWN=p("(?:сделай |сделайте |чуть |еще |немного )*(?:по)?тише(?: еще)?|(?:убав|уменьш|опуст|сниз)\\w* (?:звук|громкост\\w*)|звук тише|(?:turn (?:it |the volume |the sound )?down|volume down|quieter|softer|make it quieter|lower (?:the )?volume|decrease (?:the )?volume)"),
        SLEEP=p("(?:выключи|выключите|отключи)(?: (?:телевизор|тв|телик|экран|приставку))?|выключись|спать|усни|(?:turn|switch|power) (?:off|the tv off|off (?:the )?(?:tv|television|screen))|power off|go to sleep|sleep"),
        PAUSE=p("пауза|(?:по)?ставь на паузу|на паузу|паузу|стоп|останови\\w*|замри|pause|pause (?:it|the video|playback)|stop|stop (?:it|playing)"),
        PLAY=p("продолж\\w*|играй|воспроизвед\\w*|воспроизвести|сними с паузы|сними паузу|сними с паузы|плей|resume|continue|play|unpause|keep playing"),
        NEXT=p("(?:дальше|следующ\\w*|вперед|пропусти)(?: (?:видео|ролик|трек|песн\\w*|сери\\w*|эпизод))?|next|next (?:video|track|song|episode)|skip(?: (?:it|this))?"),
        PREVIOUS=p("(?:предыдущ\\w*|прошл\\w*|верни предыдущ\\w*)(?: (?:видео|ролик|трек|песн\\w*|сери\\w*|эпизод))?|previous(?: \\w+)?|go back a track"),
        HOME=p("домой|на главную|главн\\w* экран|(?:открой|покажи|верни\\w*) (?:главн\\w*|домашн\\w*)(?: экран)?|home|go home|home screen"),
        BACK=p("назад|вернись|вернуться назад|back|go back");

    private static final Set<String> YOUTUBE=set("ютуб","ютуба","ютубе","ютубу","ютубом","ютьюб","ютьюбе","ютьюба","ютюб","ютюбе","youtube","youtube's","ютубчик","ютубчике");
    private static final Set<String> LATEST=set("последний","последнее","последнюю","последняя","последние","последнего","новый","новое","новую","новенькое","новенький","свежий","свежее","свежую","latest","newest","last","new","recent","most","freshest");
    private static final Set<String> VIDEO=set("ролик","ролика","ролики","видео","видос","видосик","выпуск","выпуска","серию","серия","стрим","video","videos","upload","episode","clip","vid","stream");
    private static final Set<String> CHANNEL=set("канал","канала","канале","channel","channel's");
    private static final Set<String> FILLER=set("на","в","во","с","со","у","от","из","по","про","мне","нам","самый","самое","самую","его","ее","их","этот","эту","это",
        "the","a","an","from","by","of","on","in","at","me","us","for","his","her","their","its","to","up","video's");
    private static final Set<String> PLAY_WORDS=set("включи","включите","включить","поставь","поставьте","покажи","покажите","проиграй","воспроизведи","хочу","посмотреть","смотреть","посмотрим","глянем",
        "play","put","show","watch","start");
    private static final Set<String> OPEN_WORDS=set("открой","откройте","открыть","зайди","перейди","запусти","запустите","open","launch","start","go","run");
    private static final Set<String> SEARCH_WORDS=set("найди","найдите","поищи","ищи","поиск","найти","search","find","look","lookup");
    private static Set<String> set(String... words){return new HashSet<>(Arrays.asList(words));}

    static Command parse(String spoken){
        boolean ru=russian(spoken);
        String s=normalize(spoken);
        if(s.isEmpty())return new Command(Type.UNKNOWN,"",-1,ru);
        Matcher m;
        if(MUTE.matcher(s).matches())return new Command(Type.MUTE,"",-1,ru);
        if(UNMUTE.matcher(s).matches())return new Command(Type.UNMUTE,"",-1,ru);
        if((m=VOLUME_SET.matcher(s)).matches())return new Command(Type.VOLUME_SET,"",Math.min(100,Integer.parseInt(m.group(1))),ru);
        if(VOLUME_UP.matcher(s).matches())return new Command(Type.VOLUME_UP,"",-1,ru);
        if(VOLUME_DOWN.matcher(s).matches())return new Command(Type.VOLUME_DOWN,"",-1,ru);
        if(SLEEP.matcher(s).matches())return new Command(Type.SLEEP,"",-1,ru);
        if(PAUSE.matcher(s).matches())return new Command(Type.PAUSE,"",-1,ru);
        if(PLAY.matcher(s).matches())return new Command(Type.PLAY,"",-1,ru);
        if(NEXT.matcher(s).matches())return new Command(Type.NEXT,"",-1,ru);
        if(PREVIOUS.matcher(s).matches())return new Command(Type.PREVIOUS,"",-1,ru);
        if(HOME.matcher(s).matches())return new Command(Type.HOME,"",-1,ru);
        if(BACK.matcher(s).matches())return new Command(Type.BACK,"",-1,ru);

        List<String> words=new ArrayList<>(Arrays.asList(s.split(" ")));
        // "you tube" as two words.
        for(int i=0;i+1<words.size();i++)if(words.get(i).equals("you")&&words.get(i+1).startsWith("tube")){words.set(i,"youtube");words.remove(i+1);}
        boolean youtube=false,latest=false,video=false,channel=false,play=false,open=false,search=false;
        for(String w:words){
            if(YOUTUBE.contains(w))youtube=true;
            if(LATEST.contains(w))latest=true;
            if(VIDEO.contains(w))video=true;
            if(CHANNEL.contains(w))channel=true;
        }
        String first=words.get(0);
        if(SEARCH_WORDS.contains(first)||words.size()>1&&first.equals("look")&&words.get(1).equals("for"))search=true;
        else if(OPEN_WORDS.contains(first)&&!first.equals("start"))open=true;
        else if(PLAY_WORDS.contains(first))play=true;
        // "открой ютуб" / "open YouTube": the app itself.
        String rest=subject(words,true);
        String bare=subject(words,false);
        if(youtube&&rest.isEmpty()&&!latest)return new Command(Type.OPEN,"youtube",-1,ru);
        // "открой ютуб музыку", "open YouTube Music": an app whose name says YouTube.
        if(open&&!latest&&!channel&&!search)return new Command(Type.OPEN,String.join(" ",words.subList(1,words.size())),-1,ru);
        if(latest&&(video||youtube||channel)&&!rest.isEmpty())return new Command(Type.LATEST,rest,-1,ru);
        if(channel&&!rest.isEmpty()&&!search)return new Command(Type.CHANNEL,rest,-1,ru);
        if(search)return rest.isEmpty()?new Command(Type.OPEN,"youtube",-1,ru):new Command(Type.SEARCH,rest,-1,ru);
        if(youtube&&!rest.isEmpty())return new Command(Type.WATCH,rest,-1,ru);
        if(open&&!bare.isEmpty())return new Command(Type.OPEN,bare,-1,ru);
        if(play&&!bare.isEmpty())return new Command(Type.PLAY_ANY,bare,-1,ru);
        return new Command(Type.UNKNOWN,s,-1,ru);
    }
    /** The sentence without its command words. With all=false only the leading verb and YouTube go, so an app's name
     *  ("YouTube Music", "Prime Video") stays whole. */
    private static String subject(List<String> words,boolean all){
        StringBuilder b=new StringBuilder();
        for(int i=0;i<words.size();i++){
            String w=words.get(i);
            if(i==0&&(PLAY_WORDS.contains(w)||OPEN_WORDS.contains(w)||SEARCH_WORDS.contains(w)))continue;
            if(i==1&&words.get(0).equals("look")&&w.equals("for"))continue;
            if(YOUTUBE.contains(w)){if(b.length()>0&&isPreposition(last(b)))trimLast(b);continue;}
            if(all&&(LATEST.contains(w)||VIDEO.contains(w)||CHANNEL.contains(w)||FILLER.contains(w)||PLAY_WORDS.contains(w)))continue;
            if(!all&&b.length()==0&&isPreposition(w))continue;
            if(all&&w.endsWith("'s"))w=w.substring(0,w.length()-2);
            if(b.length()>0)b.append(' ');b.append(w);
        }
        String out=b.toString().trim();
        // A trailing "on"/"на" left by "… on YouTube" when YouTube was the last word.
        while(!out.isEmpty()&&isPreposition(out.substring(out.lastIndexOf(' ')+1)))out=out.contains(" ")?out.substring(0,out.lastIndexOf(' ')):"";
        return out;
    }
    private static boolean isPreposition(String w){return w.equals("на")||w.equals("в")||w.equals("во")||w.equals("on")||w.equals("in")||w.equals("from")||w.equals("с")||w.equals("из");}
    private static String last(StringBuilder b){int i=b.lastIndexOf(" ");return b.substring(i+1);}
    private static void trimLast(StringBuilder b){int i=b.lastIndexOf(" ");b.setLength(Math.max(0,i));}

    /* ---------- Matching an app by its spoken name ---------- */

    /** Spoken Russian names of apps whose labels are Latin. */
    private static final String[][] ALIASES={{"ютуб музыка","youtube music"},{"ютуб мьюзик","youtube music"},{"ютуб","youtube"},{"ютьюб","youtube"},{"нетфликс","netflix"},
        {"спотифай","spotify"},{"спотифи","spotify"},{"кинопоиск","kinopoisk"},{"твич","twitch"},{"плекс","plex"},{"коди","kodi"},{"дисней","disney"},{"прайм","prime video"},
        {"амазон","prime video"},{"плей маркет","google play store"},{"плеймаркет","google play store"},{"гугл плей","google play store"},{"окко","okko"},{"иви","ivi"},{"винк","wink"},
        {"кинотеатр","kinopoisk"},{"премьер","premier"},{"старт","start"},{"рутуб","rutube"},{"вк видео","vk video"},{"вконтакте","vk"},{"тикток","tiktok"},{"браузер","browser"},
        {"хром","chrome"},{"музыка","music"},{"фото","photos"},{"галерея","gallery"},{"телеграм","telegram"},{"смотрешка","smotreshka"},{"лайм","limehd"},{"кино","cinema"}};
    static String alias(String spoken){
        String s=normalize(spoken);
        for(String[] a:ALIASES)if(s.equals(a[0]))return a[1];
        return s;
    }
    static String latin(String s){
        String[] map={"а","a","б","b","в","v","г","g","д","d","е","e","ж","zh","з","z","и","i","й","y","к","k","л","l","м","m","н","n","о","o","п","p","р","r","с","s","т","t",
            "у","u","ф","f","х","h","ц","ts","ч","ch","ш","sh","щ","sch","ъ","","ы","y","ь","","э","e","ю","yu","я","ya"};
        s=s.toLowerCase(Locale.ROOT).replace('ё','е');
        StringBuilder b=new StringBuilder();
        outer:for(int i=0;i<s.length();i++){
            String c=s.substring(i,i+1);
            for(int k=0;k<map.length;k+=2)if(map[k].equals(c)){b.append(map[k+1]);continue outer;}
            if(Character.isLetterOrDigit(c.charAt(0)))b.append(c);
        }
        // Spelling the ear can't hear: x/ks, ph/f, w/v, oo/u.
        return b.toString().replace("ks","x").replace("ph","f").replace("w","v").replace("oo","u").replace("ck","k").replace("c","k").replace("q","k");
    }
    /** How well a spoken name fits an app's label, 0…1. */
    static float match(String spoken,String label){
        String a=latin(alias(spoken)),b=latin(label);
        if(a.isEmpty()||b.isEmpty())return 0;
        if(a.equals(b))return 1;
        float best=0;
        if(b.startsWith(a)&&a.length()>=3)best=.92f-.02f*Math.min(4,b.length()-a.length())/4f;
        else if(b.contains(a)&&a.length()>=4)best=.86f;
        best=Math.max(best,similarity(a,b));
        // A single word of a longer label: "Prime" for "Prime Video", "Кинопоиск" for "Кинопоиск: фильмы".
        for(String w:label.split("[\\s:–—\\-]+")){String lw=latin(w);if(lw.length()>=3)best=Math.max(best,similarity(a,lw)*.97f);}
        return best;
    }
    private static float similarity(String a,String b){
        int[] prev=new int[b.length()+1],cur=new int[b.length()+1];
        for(int j=0;j<=b.length();j++)prev[j]=j;
        for(int i=1;i<=a.length();i++){cur[0]=i;for(int j=1;j<=b.length();j++)cur[j]=Math.min(Math.min(cur[j-1]+1,prev[j]+1),prev[j-1]+(a.charAt(i-1)==b.charAt(j-1)?0:1));int[] t=prev;prev=cur;cur=t;}
        return 1-prev[b.length()]/(float)Math.max(a.length(),b.length());
    }
}

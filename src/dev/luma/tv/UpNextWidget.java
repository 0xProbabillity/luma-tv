package dev.luma.tv;

import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Process;
import java.util.*;

/** Up Next: what you were watching, from Android TV's Watch Next list (the "Continue watching" row that apps such
 *  as YouTube and Netflix fill in), then the apps you used most recently. OK resumes the programme in its app.
 *  Reading Watch Next needs the TV listings permission; recent apps come from usage access when granted, else
 *  from the apps opened from Luma. Nothing leaves the TV except poster pictures loaded from the apps' own links. */
final class UpNextWidget extends CardsWidget {
    static final Uri WATCH_NEXT=Uri.parse("content://android.media.tv/watch_next_program");

    UpNextWidget(Context context,WidgetBoard.Host host){
        super(context,host,"upnext","Up Next","Shows and videos you start will appear here.");
        refresh();
    }
    @Override void refresh(){
        final Context app=getContext().getApplicationContext();
        WidgetBoard.IO.execute(()->{
            ArrayList<Item> items;
            try{items=load(app);}catch(RuntimeException e){return;} // an uncaught error on the pool would end the launcher
            post(()->show(items));
        });
    }

    private ArrayList<Item> load(Context context){
        ArrayList<Item> items=new ArrayList<>();HashSet<String> seen=new HashSet<>();
        if(Promo.on){for(Object[] v:Promo.videos()){Item i=new Item();i.pkg="com.google.android.youtube.tv";i.key="promo:"+v[0];i.title=(String)v[0];
            if(v[2] instanceof Integer){int m=(Integer)v[2];String state=m>0?left(m*60000L):L.t("Next episode");i.line=join(state,"YouTube");i.detail=join((String)v[1],join(state,L.f("in {0}","YouTube")));}
            else{i.line=(String)v[1];i.detail=(String)v[2];}i.art=v[3] instanceof String?(String)v[3]:"res:"+v[3];i.progress=(Float)v[4]>0?(Float)v[4]:-1;items.add(i);}return items;}
        boolean listings=listings(context),exists=tvProvider(context);   // no TV provider (not a TV): no Watch Next to ask for
        if(listings)for(Item i:watchNext(context))if(items.size()<SLOTS&&seen.add(i.key)){items.add(i);}
        HashSet<String> withPrograms=new HashSet<>();for(Item i:items)withPrograms.add(i.pkg);
        int room=SLOTS-items.size()-(listings||!exists?0:1);
        HashMap<String,Long> lastUsed=new HashMap<>();
        for(String pkg:recent(context,lastUsed)){
            if(room<=0)break;if(withPrograms.contains(pkg))continue;
            MainActivity.App a=host.app(pkg);if(a==null)continue;
            Item i=new Item();i.app=true;i.pkg=pkg;i.key="app:"+pkg;i.title=a.label;
            long at=lastUsed.containsKey(pkg)?lastUsed.get(pkg):0;i.line=at>0?ago(at):"Recently used";i.detail=at>0?opened(at):"Recently used";
            items.add(i);room--;
        }
        if(!listings&&exists)items.add(allowItem());
        return items;
    }
    /** Android TV's Watch Next programmes, most recently watched first. */
    private ArrayList<Item> watchNext(Context context){
        ArrayList<Item> out=new ArrayList<>();
        String[] columns={"_id","package_name","title","episode_title","season_display_number","episode_display_number","poster_art_uri","thumbnail_uri","intent_uri","last_playback_position_millis","duration_millis","last_engagement_time_utc_millis","watch_next_type","browsable"};
        try(Cursor c=context.getContentResolver().query(WATCH_NEXT,columns,null,null,null)){
            if(c==null)return out;
            ArrayList<Object[]> rows=new ArrayList<>();
            while(c.moveToNext()){
                if(!c.isNull(13)&&c.getInt(13)==0)continue;
                String pkg=c.getString(1);if(pkg==null||host.app(pkg)==null)continue;
                rows.add(new Object[]{c.getLong(11),c.getLong(0),pkg,c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getString(7)!=null?c.getString(7):c.getString(6),c.getString(8),c.getLong(9),c.getLong(10),c.getInt(12)});
            }
            Collections.sort(rows,(a,b)->Long.compare((Long)b[0],(Long)a[0]));
            for(Object[] r:rows){
                Item i=new Item();i.pkg=(String)r[2];i.key="tv:"+r[1];i.title=r[3]==null?host.app(i.pkg).label:(String)r[3];i.art=(String)r[7];
                i.intent=link((String)r[8],i.pkg);
                long pos=(Long)r[9],dur=(Long)r[10];if(dur>0&&pos>0)i.progress=Math.max(.03f,Math.min(1,pos/(float)dur));
                String episode=r[5]!=null&&r[6]!=null?L.f("S{0} E{1}",r[5],r[6]):r[6]!=null?L.f("Episode {0}",r[6]):"";
                String state=dur>0&&pos>0?left(dur-pos):L.t((Integer)r[11]==1?"Next episode":(Integer)r[11]==2?"New":(Integer)r[11]==3?"Watchlist":"");
                String app=host.app(i.pkg).label;
                i.line=join(episode.isEmpty()?state:episode,app);
                i.detail=join(join(episode,r[4]==null?"":(String)r[4]),join(state,L.f("in {0}",app)));
                out.add(i);
            }
        }catch(RuntimeException ignored){/* the provider can refuse a query; Up Next then shows recent apps */}
        return out;
    }
    /** Recently used apps: usage access when granted, else Luma's own record of the apps it opened. lastUsed
     *  receives when each was last used; it is the caller's own map, as two loads can run at once. */
    private ArrayList<String> recent(Context context,HashMap<String,Long> lastUsed){
        ArrayList<String> out=new ArrayList<>();long now=System.currentTimeMillis();
        try{
            AppOpsManager ops=(AppOpsManager)context.getSystemService(Context.APP_OPS_SERVICE);
            if(ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),context.getPackageName())==AppOpsManager.MODE_ALLOWED){
                UsageStatsManager usage=(UsageStatsManager)context.getSystemService(Context.USAGE_STATS_SERVICE);
                ArrayList<UsageStats> stats=new ArrayList<>(usage.queryAndAggregateUsageStats(now-14L*86400000L,now).values());
                Collections.sort(stats,(a,b)->Long.compare(b.getLastTimeUsed(),a.getLastTimeUsed()));
                for(UsageStats s:stats){String pkg=s.getPackageName();if(s.getTotalTimeInForeground()<15000||skip(context,pkg))continue;out.add(pkg);lastUsed.put(pkg,s.getLastTimeUsed());}
            }
        }catch(RuntimeException ignored){}
        for(String entry:host.prefs().getString("recent","").split(",")){
            String[] f=entry.split(":");if(f.length!=2||out.contains(f[0])||skip(context,f[0]))continue;
            try{long at=Long.parseLong(f[1]);int i=0;while(i<out.size()&&lastUsed.getOrDefault(out.get(i),0L)>at)i++;out.add(i,f[0]);lastUsed.put(f[0],at);}catch(NumberFormatException ignored){}
        }
        return out;
    }
    private static boolean skip(Context c,String pkg){return pkg.equals(c.getPackageName())||pkg.startsWith("com.android.")||pkg.startsWith("com.google.android.tv")||pkg.equals("com.google.android.katniss")||pkg.contains("launcher")||pkg.contains("setupwraith");}
    static String join(String a,String b){return a==null||a.isEmpty()?(b==null?"":b):b==null||b.isEmpty()?a:a+" · "+b;}
    static String left(long ms){long m=Math.max(1,ms/60000);return m<60?L.p(m,"1 min left","{0} min left"):m%60>0?L.f("{0} h {1} min left",m/60,m%60):L.p(m/60,"1 h left","{0} h left");}
    static String ago(long at){long m=Math.max(0,(System.currentTimeMillis()-at)/60000);if(m<2)return L.t("Just now");if(m<60)return L.p(m,"1 min ago","{0} min ago");if(m<1440)return L.p(m/60,"1 h ago","{0} h ago");long d=m/1440;return d==1?L.t("Yesterday"):L.p(d,"1 day ago","{0} days ago");}
    /** "Opened 5 min ago", as one phrase: some languages put the time first. */
    static String opened(long at){long m=Math.max(0,(System.currentTimeMillis()-at)/60000);if(m<2)return L.t("Opened just now");if(m<60)return L.p(m,"Opened 1 min ago","Opened {0} min ago");if(m<1440)return L.p(m/60,"Opened 1 h ago","Opened {0} h ago");long d=m/1440;return d==1?L.t("Opened yesterday"):L.p(d,"Opened 1 day ago","Opened {0} days ago");}
}

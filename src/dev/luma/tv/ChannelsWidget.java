package dev.luma.tv;

import android.content.*;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;

/** From Your Apps: what apps recommend on Android TV's home screen. Apps publish rows of programmes there as preview
 *  channels (Twitch's live streams, Netflix's and Prime Video's picks, Spotify's playlists); this shows one row at a
 *  time, and the pill at the top turns to the next row. OK opens the programme in its app. Like Up Next it needs the
 *  TV listings permission, and nothing leaves the TV except poster pictures loaded from the apps' own links. */
final class ChannelsWidget extends CardsWidget {
    static final Uri CHANNELS=Uri.parse("content://android.media.tv/channel");
    /** Rows that are not programmes: Google's suggestions of apps to install. */
    static final Set<String> SKIP=new HashSet<>(Collections.singletonList("com.google.android.tvrecommendations"));
    static final long FRESH=10*60000L;   // live streams come and go; apps refresh their rows about this often
    static final float CHIP_W=104;

    static final class Row{long id;String pkg,name,app;
        /** "Twitch · Recommended streams"; a row named after its app (Netflix's "Netflix") is just the app. */
        String label(){return name.isEmpty()||name.equalsIgnoreCase(app)?app:UpNextWidget.join(app,name);}}
    static final class Result{ArrayList<Row> rows=new ArrayList<>();int pick;ArrayList<Item> items=new ArrayList<>();}

    final FrameLayout chip;
    final TextView chipText;
    final Glyph chipGlyph;
    boolean chipFocused;
    Result result=new Result();
    final Runnable tick=new Runnable(){public void run(){if(!active)return;refresh();postDelayed(this,FRESH);}};

    ChannelsWidget(Context context,WidgetBoard.Host host){
        super(context,host,"channels","From Your Apps","What your apps recommend will appear here.");
        ((LayoutParams)caption.getLayoutParams()).width=px(w-PAD*2-CHIP_W-10);
        chip=new FrameLayout(context);chip.setClipChildren(false);chip.setVisibility(GONE);
        chipText=text("Next row",11.5f,ink(0xCC),"sans-serif-medium");chip.addView(chipText,pos(CHIP_W-34,15,12,4));
        chipGlyph=new Glyph(context).kind("next").color(ink(0xCC));chip.addView(chipGlyph,pos(11,11,CHIP_W-22,6));
        chip.setPivotX(px(CHIP_W/2));chip.setPivotY(px(11));
        addView(chip,pos(CHIP_W,22,w-PAD-CHIP_W,10));
        control(chip,0,1.06f,f->{chipFocused=f;paintChip();},()->{Row next=next();return new String[]{"channels:next","Next row",next==null?"":next.label()};},this::turn);
        refresh();
    }
    @Override void setActive(boolean value){
        boolean was=active;super.setActive(value);removeCallbacks(tick);
        if(value&&!was)postDelayed(tick,FRESH);
    }
    @Override void refresh(){
        final Context app=getContext().getApplicationContext();final String wanted=host.prefs().getString("channels_row","");
        WidgetBoard.IO.execute(()->{
            Result r;
            try{r=load(app,wanted);}catch(RuntimeException e){return;} // an uncaught error on the pool would end the launcher
            post(()->apply(r));
        });
    }
    private void apply(Result r){
        if(!isAttachedToWindow())return;
        result=r;
        Row row=r.rows.isEmpty()?null:r.rows.get(r.pick);
        caption.setText(row==null?"From Your Apps":L.v(row.label()));
        chip.setVisibility(r.rows.size()>1?VISIBLE:GONE);
        if(chip.hasFocus()&&chip.getVisibility()!=VISIBLE&&!r.items.isEmpty())post(()->{if(cards.getChildCount()>0)cards.getChildAt(0).requestFocus();});
        show(r.items);
    }
    private Row next(){return result.rows.size()>1?result.rows.get((result.pick+1)%result.rows.size()):null;}
    /** OK on the pill: the next row, remembered for the next time Home opens. */
    private void turn(){
        Row next=next();if(next==null)return;
        host.prefs().edit().putString("channels_row",key(next)).apply();
        String[] h={"channels:next:"+key(next),"Next row",""};
        Row after=result.rows.size()>1?result.rows.get((result.pick+2)%result.rows.size()):null;
        if(after!=null)h[2]=after.label();
        host.hero(h[0],h[1],h[2]);
        refresh();
    }
    private void paintChip(){
        chip.setBackground(round(chipFocused?focusFill():restFill(),11));
        chipText.setTextColor(chipFocused?focusInk():ink(0xCC));chipGlyph.color(chipFocused?focusInk():ink(0xCC));
    }
    static String key(Row row){return row.pkg+"/"+row.name;}

    /** The apps' rows (preview channels that are on), in the order chosen in Settings: rows not placed there yet
     *  follow in the order the apps added them. With all=false the rows turned off there are left out. */
    static ArrayList<Row> rows(Context context,java.util.function.Function<String,MainActivity.App> apps,SharedPreferences prefs,boolean all){
        ArrayList<Row> rows=new ArrayList<>();
        if(!tvProvider(context)||!listings(context))return rows;
        try(Cursor c=context.getContentResolver().query(CHANNELS,new String[]{"_id","package_name","display_name","type","browsable"},null,null,null)){
            while(c!=null&&c.moveToNext()){
                if(!"TYPE_PREVIEW".equals(c.getString(3))||!c.isNull(4)&&c.getInt(4)==0)continue;
                String pkg=c.getString(1);if(pkg==null||SKIP.contains(pkg))continue;
                MainActivity.App a=apps.apply(pkg);if(a==null)continue;
                Row row=new Row();row.id=c.getLong(0);row.pkg=pkg;row.name=c.getString(2)==null?"":c.getString(2);row.app=a.label;rows.add(row);
            }
        }catch(RuntimeException ignored){/* the provider can refuse a query: no rows */}
        List<String> placed=Arrays.asList(prefs.getString(ORDER,"").split("\n"));
        Collections.sort(rows,(a,b)->{
            int i=placed.indexOf(key(a)),j=placed.indexOf(key(b));
            if(i>=0||j>=0)return i<0?1:j<0?-1:Integer.compare(i,j);
            return Long.compare(a.id,b.id);
        });
        if(!all){Set<String> off=off(prefs);rows.removeIf(r->off.contains(key(r)));}
        return rows;
    }
    /** Preferences: the rows' order and the rows turned off, by key, one per line (an app's row name may hold a comma). */
    static final String ORDER="channels_order",OFF="channels_off";
    static Set<String> off(SharedPreferences prefs){HashSet<String> off=new HashSet<>();for(String k:prefs.getString(OFF,"").split("\n"))if(!k.isEmpty())off.add(k);return off;}
    static void save(SharedPreferences prefs,List<String> order,Set<String> off){prefs.edit().putString(ORDER,String.join("\n",order)).putString(OFF,String.join("\n",off)).apply();}

    /** The rows that are on, then the programmes of the chosen one. */
    private Result load(Context context,String wanted){
        Result r=new Result();
        if(!tvProvider(context))return r;
        if(!listings(context)){r.items.add(allowItem());return r;}
        r.rows=rows(context,host::app,host.prefs(),false);
        for(int i=0;i<r.rows.size();i++)if(key(r.rows.get(i)).equals(wanted))r.pick=i;
        // An empty row (an app that has not filled it yet) is passed over for the next one that has programmes.
        for(int n=0;n<r.rows.size();n++){
            int at=(r.pick+n)%r.rows.size();ArrayList<Item> items=programs(context,r.rows.get(at));
            if(!items.isEmpty()){r.pick=at;r.items=items;break;}
        }
        return r;
    }
    private ArrayList<Item> programs(Context context,Row row){
        ArrayList<Object[]> found=new ArrayList<>();
        String[] columns={"_id","title","episode_title","short_description","poster_art_uri","thumbnail_uri","intent_uri","live","weight","last_playback_position_millis","duration_millis","author","browsable"};
        // The provider refuses a selection from apps; a channel's programmes are asked for by its link instead.
        Uri uri=android.media.tv.TvContract.buildPreviewProgramsUriForChannel(row.id);
        try(Cursor c=context.getContentResolver().query(uri,columns,null,null,null)){
            while(c!=null&&c.moveToNext()){
                if(!c.isNull(12)&&c.getInt(12)==0)continue;
                Item i=new Item();i.pkg=row.pkg;i.key="p:"+c.getLong(0);
                String title=c.getString(1),episode=c.getString(2),about=c.getString(3),author=c.getString(11);
                i.title=title!=null&&!title.isEmpty()?title:episode!=null?episode:row.app;
                i.art=c.getString(4)!=null?c.getString(4):c.getString(5);
                i.intent=link(c.getString(6),row.pkg);
                i.live=!c.isNull(7)&&c.getInt(7)==1;
                long pos=c.isNull(9)?0:c.getLong(9),dur=c.isNull(10)?0:c.getLong(10);if(dur>0&&pos>0)i.progress=Math.max(.03f,Math.min(1,pos/(float)dur));
                String said=about!=null&&!about.isEmpty()?about:episode!=null&&!episode.equals(i.title)?episode:author;
                i.line=said!=null&&!said.isEmpty()?said:row.app;
                i.detail=UpNextWidget.join(said,i.live?L.f("Live in {0}",row.app):L.f("in {0}",row.app));
                found.add(new Object[]{c.isNull(8)?0:c.getInt(8),c.getLong(0),i});
            }
        }catch(RuntimeException e){Diag.warn("Channels","programs of "+row.pkg,e);}
        // Higher weight first, as Android TV's own home screen orders a row; then the order the app wrote them in.
        Collections.sort(found,(a,b)->{int w=Integer.compare((Integer)b[0],(Integer)a[0]);return w!=0?w:Long.compare((Long)a[1],(Long)b[1]);});
        ArrayList<Item> items=new ArrayList<>();
        for(Object[] f:found){if(items.size()>=SLOTS)break;items.add((Item)f[2]);}
        return items;
    }
}

package dev.luma.tv;

import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;

/** A widget of poster cards, three in a row: Up Next (what you were watching) and From Your Apps (what your apps
 *  recommend). A subclass loads the items on WidgetBoard.IO and hands them to show(); the cards, their posters, focus
 *  and OK are shared. Both read Android TV's own lists, which need the TV listings permission: without it the last
 *  card asks for it. */
abstract class CardsWidget extends Widget {
    static final String LISTINGS="android.permission.READ_TV_LISTINGS";
    static final int SLOTS=3;
    static final float PAD=18,GAP_X=12,CARD_Y=38;
    /** Posters already decoded, by link: Home rebuilds often (every return from an app), posters rarely change. */
    static final android.util.LruCache<String,Bitmap> posters=new android.util.LruCache<String,Bitmap>(6*1024*1024){@Override protected int sizeOf(String key,Bitmap b){return b.getByteCount();}};
    static final class Item{String key,title,line,detail,pkg,art;Intent intent;float progress=-1;boolean app,allow,live;}

    final String id;
    final float cardW=(w-PAD*2-GAP_X*(SLOTS-1))/SLOTS,cardH=cardW*9/16;
    final TextView caption;
    final FrameLayout cards;
    final TextView empty;
    String shown=null;   // null: nothing shown yet, so an empty list still shows its message

    CardsWidget(Context context,WidgetBoard.Host host,String id,String title,String emptyText){
        super(context,host,WidgetBoard.width(id));this.id=id;
        caption=text(title,12.5f,ink(0x99),"sans-serif-medium");addView(caption,pos(w-PAD*2-2,16,PAD+2,14));
        cards=new FrameLayout(context);cards.setClipChildren(false);cards.setClipToPadding(false);addView(cards,new LayoutParams(-1,-1));
        empty=text(emptyText,13,ink(0x99),"sans-serif");empty.setGravity(Gravity.CENTER);empty.setVisibility(GONE);addView(empty,pos(w-PAD*2,20,PAD,88));
    }

    /** Whether Android TV's lists can be read: no permission (yet), or no TV provider at all (not a TV). */
    static boolean listings(Context context){return context.checkSelfPermission(LISTINGS)==PackageManager.PERMISSION_GRANTED;}
    static boolean tvProvider(Context context){try{context.getPackageManager().getPermissionInfo(LISTINGS,0);return true;}catch(PackageManager.NameNotFoundException e){return false;}}
    /** The card that asks for the TV listings permission. */
    static Item allowItem(){Item i=new Item();i.allow=true;i.key="allow";i.title="Continue watching";i.line="Allow access";i.detail="Allow Luma to read the Continue watching list that your apps share with Android TV.";return i;}

    /** A link written by another app may only open that app: no selector, no handed-over URI permissions. Any app can
     *  write these rows, so a link aimed at another package (Luma's private screens, say) falls back to opening the app. */
    static Intent safe(Intent intent,String pkg){
        intent.setSelector(null);
        intent.setFlags(intent.getFlags()&~(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        if(intent.getComponent()!=null&&!pkg.equals(intent.getComponent().getPackageName()))return null;
        if(intent.getPackage()!=null&&!pkg.equals(intent.getPackage()))return null;
        if(intent.getComponent()==null)intent.setPackage(pkg);
        return intent;
    }
    /** An app's intent: URI (intent:, or a plain link such as twitch://stream/… or https://…), limited to that app. */
    static Intent link(String uri,String pkg){
        if(uri==null||uri.isEmpty())return null;
        try{return safe(Intent.parseUri(uri,Intent.URI_INTENT_SCHEME),pkg);}catch(Exception e){return null;}
    }

    /** Rebuilds the cards only when the list changed, and keeps focus on the same slot. */
    void show(ArrayList<Item> items){
        // Only a change of programmes or progress rebuilds the cards; "5 min ago" ticking on updates the text in place,
        // so a focused card keeps its focus and its lift.
        StringBuilder key=new StringBuilder();for(Item i:items)key.append(i.key).append('|').append(i.app?"":i.line).append('|').append(i.progress).append('|').append(i.art).append(';');
        if(!isAttachedToWindow())return;
        if(key.toString().equals(shown)){
            for(int s=0;s<Math.min(items.size(),cards.getChildCount());s++){Object tag=cards.getChildAt(s).getTag();String line=items.get(s).line==null?"":items.get(s).line;if(tag instanceof TextView&&!line.contentEquals(((TextView)tag).getText()))((TextView)tag).setText(line);}
            return;
        }
        shown=key.toString();
        int focusedSlot=-1;for(int s=0;s<cards.getChildCount();s++)if(cards.getChildAt(s).hasFocus())focusedSlot=s;
        cards.removeAllViews();
        empty.setVisibility(items.isEmpty()?VISIBLE:GONE);
        for(int s=0;s<items.size();s++)cards.addView(card(items.get(s),s),pos(cardW,cardH+46,PAD+s*(cardW+GAP_X),CARD_Y));
        if(focusedSlot>=0&&cards.getChildCount()>0)cards.getChildAt(Math.min(focusedSlot,cards.getChildCount()-1)).requestFocus();
    }
    private View card(Item item,int slot){
        Context c=getContext();
        FrameLayout cell=new FrameLayout(c);cell.setClipChildren(false);
        FrameLayout face=new FrameLayout(c);face.setClipToOutline(true);face.setElevation(px(2));
        GradientDrawable bg=round(item.allow?(light()?0x14000000:0x1AFFFFFF):0xFF1C1C1E,12);face.setBackground(bg);
        cell.addView(face,pos(cardW,cardH,0,0));
        if(item.allow){
            Glyph g=new Glyph(c).kind("tv").color(ink(0xD9));face.addView(g,pos(30,30,(cardW-30)/2,cardH/2-24));
            TextView t=text("Allow access",12,ink(0xD9),"sans-serif-medium");t.setGravity(Gravity.CENTER);face.addView(t,pos(cardW,16,0,cardH/2+12));
        } else if(item.app){
            View art=host.art(item.pkg);if(art!=null)face.addView(art,new LayoutParams(-1,-1));
        } else {
            ImageView poster=new ImageView(c);poster.setScaleType(ImageView.ScaleType.CENTER_CROP);face.addView(poster,new LayoutParams(-1,-1));
            View art=host.art(item.pkg);if(art!=null){art.setAlpha(1);face.addView(art,0,new LayoutParams(-1,-1));}
            if(item.art!=null)loadPoster(item.art,poster,art);
            View shade=new View(c);shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x00000000,0x00000000,0x8C000000}));face.addView(shade,new LayoutParams(-1,-1));
            if(item.progress>0){
                View track=new View(c);track.setBackground(round(0x59FFFFFF,1.5f));face.addView(track,pos(cardW-20,3,10,cardH-10));
                View fill=new View(c);fill.setBackground(round(Color.WHITE,1.5f));face.addView(fill,pos((cardW-20)*item.progress,3,10,cardH-10));
            }
            if(item.live){
                // A small red pill, as streaming apps mark what is on air now.
                TextView live=text("Live",9.5f,Color.WHITE,"sans-serif-medium");live.setGravity(Gravity.CENTER);live.setBackground(round(0xFFE5243B,4));
                live.setPadding(px(5),0,px(5),0);live.setSingleLine(true);
                FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,px(15));lp.setMarginStart(px(8));lp.topMargin=px(8);face.addView(live,lp);
            }
        }
        GradientDrawable rim=round(Color.TRANSPARENT,12);rim.setStroke(px(1.2f),0xF0FFFFFF);rim.setAlpha(0);face.setForeground(rim);
        TextView title=text(L.v(item.title),13,ink(0xF2),"sans-serif-medium");cell.addView(title,pos(cardW,17,1,cardH+9));
        TextView line=text(item.line==null?"":item.line,11.5f,ink(0x99),"sans-serif");cell.addView(line,pos(cardW,15,1,cardH+28));cell.setTag(line);
        face.setPivotX(px(cardW/2));face.setPivotY(px(cardH/2));
        cell.setFocusable(true);cell.setFocusableInTouchMode(true);cell.setSoundEffectsEnabled(false);cell.setContentDescription(item.title);
        cell.setOnFocusChangeListener((v,f)->{
            face.animate().cancel();title.animate().cancel();line.animate().cancel();float s=f?1.08f:1;
            if(motion()){face.animate().scaleX(s).scaleY(s).translationY(f?-px(2):0).setDuration(f?460:300).setInterpolator(f?spring:ease).start();
                title.animate().translationY(f?px(5):0).setDuration(300).setInterpolator(ease).start();line.animate().translationY(f?px(5):0).setDuration(300).setInterpolator(ease).start();}
            else{face.setScaleX(s);face.setScaleY(s);}
            face.setElevation(px(f?14:2));rim.setAlpha(f?220:0);cell.setTranslationZ(px(f?20:0));
            if(f){host.hero(id+":"+item.key,item.title,item.detail);host.step(slot);}
        });
        cell.setOnClickListener(v->{host.open();press(face,1.08f);open(item);});
        return cell;
    }
    void open(Item item){
        if(item.allow){
            android.app.Activity a=host.activity();
            if(a.shouldShowRequestPermissionRationale(LISTINGS)||!host.prefs().getBoolean("asked_listings",false)){host.prefs().edit().putBoolean("asked_listings",true).apply();a.requestPermissions(new String[]{LISTINGS},7);}
            else host.start(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.getPackageName())));
            return;
        }
        if(item.intent!=null){
            try{item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);host.start(item.intent);return;}catch(RuntimeException ignored){}
        }
        host.launch(item.pkg);
    }
    /** Loads a poster off the main thread (content:, android.resource: or https: links), scaled to the card. */
    private void loadPoster(String link,ImageView view,View fallback){
        Bitmap cached=posters.get(link);if(cached!=null){view.setImageBitmap(cached);if(fallback!=null)fallback.setVisibility(INVISIBLE);return;}
        final Context context=getContext().getApplicationContext();final int width=Math.round(px(cardW)*1.25f);
        WidgetBoard.IO.execute(()->{
            Bitmap b=null;
            try{
                byte[] data=read(context,link);
                BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,o);
                int sample=1;while(o.outWidth/(sample*2)>=width)sample*=2;
                // Posters are opaque: 16-bit pixels halve their memory, and the card shows them scaled down anyway.
                o=new BitmapFactory.Options();o.inSampleSize=sample;o.inPreferredConfig=Bitmap.Config.RGB_565;b=BitmapFactory.decodeByteArray(data,0,data.length,o);
            }catch(Exception|OutOfMemoryError ignored){}
            final Bitmap result=b;
            if(result!=null)view.post(()->{posters.put(link,result);view.setImageBitmap(result);view.setAlpha(0f);view.animate().alpha(1).setDuration(motion()?320:0).withEndAction(()->{if(fallback!=null)fallback.setVisibility(INVISIBLE);}).start();});
        });
    }
    private static byte[] read(Context context,String link)throws Exception{
        InputStream in;
        if(link.startsWith("res:")){try(InputStream s=context.getResources().openRawResource(Integer.parseInt(link.substring(4)));java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()){byte[] buf=new byte[65536];int n;while((n=s.read(buf))>0)out.write(buf,0,n);return out.toByteArray();}}
        if(link.startsWith("http://")||link.startsWith("https://")){HttpURLConnection c=(HttpURLConnection)new URL(link).openConnection();c.setConnectTimeout(6000);c.setReadTimeout(8000);in=c.getInputStream();}
        else in=context.getContentResolver().openInputStream(Uri.parse(link));
        try(InputStream s=in;java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()){byte[] buf=new byte[16384];int n;while((n=s.read(buf))>0&&out.size()<6_000_000)out.write(buf,0,n);return out.toByteArray();}
    }
}

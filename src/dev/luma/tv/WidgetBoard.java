package dev.luma.tv;

import android.app.Activity;
import android.content.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/** Home pages. The widgets chosen in Settings flow, in order, into pages of one row each (864 design units wide);
 *  the Smart Home widget (House Control's scenes and 3D home) is a page of its own, drawn by HouseWidgets beneath
 *  this board. The favourites stay below every page. Left and Right past the last control of a page turn the page;
 *  focus moves inside a page with the platform's FocusFinder, limited to that page. */
final class WidgetBoard extends FrameLayout {
    static final float W=960,H=392,X=48,ROW_Y=190,ROW_H=186,ROW_W=864,GAP=16,DOTS_Y=380;
    /** Every widget, in the default order. */
    static final String[] IDS={"house","upnext","weather","inputs","control","music","channels"};
    /** Widgets do their network and disk work here, away from the launcher's own loader (wallpapers, apps). */
    static final ExecutorService IO=Executors.newFixedThreadPool(2,r->{Thread t=new Thread(r,"Luma widgets");t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY+1);return t;});

    interface Host {
        float unit();boolean light();boolean motion();
        void step(int index);void open();
        void hero(String key,String title,String detail);
        View up();View down(float screenX);
        /** The page changed to (house=true) or away from the Smart Home page; direction is +1 (right) or -1. */
        void pageChanged(boolean house,int direction);
        View houseEntry(int direction);
        void nudgeHouse(int direction);
        MainActivity.App app(String pkg);View art(String pkg);
        void launch(String pkg);void start(Intent intent);
        SharedPreferences prefs();Activity activity();
    }
    static String title(String id){switch(id){case "house":return "Smart Home";case "inputs":return "Inputs";case "upnext":return "Up Next";case "weather":return "Weather";case "music":return "Now Playing";case "channels":return "From Your Apps";default:return "Control";}}
    static String glyph(String id){switch(id){case "house":return "home";case "inputs":return "hdmi";case "upnext":return "tv";case "weather":return "partly";case "music":return "note";case "channels":return "play";default:return "gear";}}
    static String about(String id){switch(id){
        case "house":return "Scenes and your live 3D home, from House Control TV.";
        case "upnext":return "Pick up shows and videos where you left off, and your recent apps.";
        case "weather":return "Now, the next hours and the coming days where you are.";
        case "music":return "What's playing on this TV, with play, pause and skip.";
        case "channels":return "Live streams, shows and music that your apps recommend on the home screen.";
        case "inputs":return "Your HDMI devices and live TV: switch to a console or a set-top box in one press.";
        default:return "Wi-Fi, picture and sound, accessories and settings in one place.";}}
    static float width(String id){switch(id){case "upnext":case "channels":return 560;case "weather":return 288;case "inputs":return InputsWidget.widthFor(InputsWidget.count);default:return 424;}}

    /** All widgets in the saved order, and which of them are on. A widget added in a later version goes in after
     *  the one it follows in IDS. */
    static ArrayList<String> order(SharedPreferences prefs){
        ArrayList<String> ids=new ArrayList<>();if(Promo.on){ids.addAll(Arrays.asList(Promo.ORDER));return ids;}
        for(String id:prefs.getString("widget_order","").split(","))if(Arrays.asList(IDS).contains(id)&&!ids.contains(id))ids.add(id);
        for(int i=0;i<IDS.length;i++)if(!ids.contains(IDS[i]))ids.add(i==0?0:ids.indexOf(IDS[i-1])+1,IDS[i]);
        return ids;
    }
    static boolean on(SharedPreferences prefs,String id){return !Arrays.asList(prefs.getString("widget_off","").split(",")).contains(id);}
    static void save(SharedPreferences prefs,List<String> order,Set<String> off){
        if(Promo.on){prefs.edit().putString("widget_off",String.join(",",off)).apply();return;} // the promo order is not the user's
        prefs.edit().putString("widget_order",String.join(",",order)).putString("widget_off",String.join(",",off)).apply();}
    /** Pages of widget ids: the house alone, the others packed left to right into rows of ROW_W. Smart Home needs
     *  House Control TV and Inputs a TV with inputs; without them they are skipped. */
    static ArrayList<ArrayList<String>> pages(SharedPreferences prefs,boolean house,boolean inputs){
        ArrayList<ArrayList<String>> pages=new ArrayList<>();ArrayList<String> row=null;float used=0;
        for(String id:order(prefs)){
            if(!on(prefs,id))continue;
            if(id.equals("inputs")&&!inputs)continue;
            if(id.equals("house")){if(!house)continue;pages.add(new ArrayList<>(Collections.singletonList(id)));row=null;continue;}
            float w=width(id);
            if(row==null||used+GAP+w>ROW_W){row=new ArrayList<>();pages.add(row);used=w;}else used+=GAP+w;
            row.add(id);
        }
        return pages;
    }

    final Host host;
    final ArrayList<ArrayList<String>> layout;
    final ArrayList<FrameLayout> pageViews=new ArrayList<>();
    final ArrayList<ArrayList<Widget>> widgets=new ArrayList<>();
    final PageDots dots;
    final PathInterpolator ease=new PathInterpolator(.22f,1f,.36f,1f);
    int index;boolean active;

    WidgetBoard(Context context,Host host,ArrayList<ArrayList<String>> layout,int start){
        super(context);this.host=host;this.layout=layout;setClipChildren(false);setClipToPadding(false);
        index=Math.max(0,Math.min(layout.size()-1,start));
        for(int p=0;p<layout.size();p++){
            FrameLayout page=new FrameLayout(context);page.setClipChildren(false);page.setClipToPadding(false);
            page.setVisibility(p==index?VISIBLE:INVISIBLE);
            addView(page,new LayoutParams(-1,-1));pageViews.add(page);widgets.add(new ArrayList<>());
        }
        // Only the page in view is built now; the others follow once Home has drawn (or when turned to), which
        // keeps a cold start's first frame about 80 ms sooner on the stick.
        fill(index);
        dots=new PageDots(context,layout.size());
        LayoutParams dp=new LayoutParams(px(200),px(8));dp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;dp.topMargin=px(DOTS_Y);addView(dots,dp);
        dots.setVisibility(layout.size()>1?VISIBLE:GONE);dots.select(index,false);
    }
    private final boolean[] filled=new boolean[16];
    private void fill(int p){
        if(p<0||p>=layout.size()||p>=filled.length||filled[p])return;filled[p]=true;
        FrameLayout page=pageViews.get(p);ArrayList<Widget> list=widgets.get(p);float x=X;
        for(String id:layout.get(p)){
            if(id.equals("house"))continue;
            Widget w=create(id);if(w==null)continue;
            page.addView(w,lp(width(id),ROW_H,x,ROW_Y));list.add(w);x+=width(id)+GAP;
        }
    }
    /** One page per message, so building them never holds up a key press for long. */
    private final Runnable fillRest=new Runnable(){public void run(){
        for(int p=0;p<layout.size();p++)if(p<filled.length&&!filled[p]){fill(p);postDelayed(this,120);return;}
    }};
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();postDelayed(fillRest,700);}
    private Widget create(String id){
        Context c=getContext();
        switch(id){
            case "upnext":return new UpNextWidget(c,host);
            case "channels":return new ChannelsWidget(c,host);
            case "weather":return new WeatherWidget(c,host);
            case "music":return new NowPlayingWidget(c,host);
            case "control":return new ControlWidget(c,host);
            case "inputs":return new InputsWidget(c,host);
            default:return null;
        }
    }
    int px(float v){return Math.round(v*host.unit());}
    LayoutParams lp(float w,float h,float x,float y){LayoutParams p=new LayoutParams(px(w),px(h));p.setMarginStart(px(x));p.topMargin=px(y);return p;}
    boolean onHouse(){return !layout.isEmpty()&&layout.get(index).contains("house");}
    boolean hasHouse(){for(ArrayList<String> p:layout)if(p.contains("house"))return true;return false;}
    int pageCount(){return layout.size();}

    void setActive(boolean value){active=value;for(int p=0;p<widgets.size();p++)for(Widget w:widgets.get(p))w.setActive(value&&p==index);}
    void refresh(){for(Widget w:widgets.get(index))w.refresh();}
    @Override protected void onDetachedFromWindow(){active=false;removeCallbacks(wake);removeCallbacks(fillRest);for(ArrayList<Widget> list:widgets)for(Widget w:list)w.setActive(false);super.onDetachedFromWindow();}
    /** Wakes the widgets of the page that has just landed (see show). */
    private final Runnable wake=()->{if(!isAttachedToWindow())return;for(Widget w:widgets.get(index)){w.setActive(active);if(active)w.refresh();}};

    /** Page dots in one view: the current page is a short pill, the others small, quiet dots. Animating the pill's
     *  width redraws this view only, without laying out Home on every frame. */
    final class PageDots extends View {
        final int count;final float[] width;final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF r=new android.graphics.RectF();
        int selected=-1;android.animation.ValueAnimator move;
        PageDots(Context context,int count){super(context);this.count=count;width=new float[count];for(int i=0;i<count;i++)width[i]=6;}
        void select(int page,boolean animate){
            if(page==selected)return;selected=page;
            final float[] from=width.clone();if(move!=null)move.cancel();
            if(!animate||!host.motion()){for(int i=0;i<count;i++)width[i]=i==page?16:6;invalidate();return;}
            move=android.animation.ValueAnimator.ofFloat(0,1);move.setDuration(320);move.setInterpolator(ease);
            move.addUpdateListener(a->{float f=(float)a.getAnimatedValue();for(int i=0;i<count;i++)width[i]=from[i]+((i==page?16:6)-from[i])*f;invalidate();});
            move.start();
        }
        @Override protected void onDraw(android.graphics.Canvas c){
            int on=host.light()?0xD91D1D1F:0xE6FFFFFF,off=host.light()?0x401D1D1F:0x47FFFFFF;
            float total=0;for(float w:width)total+=px(w)+px(6);
            float x=(getWidth()-total)/2f+px(3),y=(getHeight()-px(6))/2f;
            for(int j=0;j<count;j++){int i=L.rtl()?count-1-j:j;float w=px(width[i]);r.set(x,y,x+w,y+px(6));paint.setColor(i==selected?on:off);c.drawRoundRect(r,px(3),px(3),paint);x+=w+px(6);}
        }
    }

    /** Focus stays inside the current page; past its edges it turns the page, goes up to the tabs or down to the apps. */
    @Override public View focusSearch(View focused,int direction){
        if(focused==null||index>=pageViews.size()||!isDescendant(pageViews.get(index),focused))return super.focusSearch(focused,direction);
        View next=FocusFinder.getInstance().findNextFocus(pageViews.get(index),focused,direction);
        if(next!=null)return next;
        switch(direction){
            case FOCUS_LEFT:return flip(L.rtl()?1:-1,focused);
            case FOCUS_RIGHT:return flip(L.rtl()?-1:1,focused);
            case FOCUS_UP:return host.up();
            case FOCUS_DOWN:{View down=host.down(centerX(focused));return down!=null?down:focused;}
            default:return super.focusSearch(focused,direction);
        }
    }
    static boolean isDescendant(ViewGroup parent,View v){for(ViewParent p=v.getParent();p!=null;p=p.getParent())if(p==parent)return true;return false;}
    static float centerX(View v){int[] l=new int[2];v.getLocationOnScreen(l);return l[0]+v.getWidth()/2f;}
    static float centerY(View v){int[] l=new int[2];v.getLocationOnScreen(l);return l[1]+v.getHeight()/2f;}

    /** Turns to the next (+1) or previous (-1) page and returns the control to focus there: the one nearest the
     *  edge it was entered from, at about the same height. At the first or last page the row nudges and stays. */
    View flip(int direction,View from){
        int next=index+direction;
        if(next<0||next>=layout.size()){nudge(direction);return from;}
        float y=from==null?0:centerY(from);
        show(next,direction);
        if(onHouse())return host.houseEntry(direction);
        // A page with nothing to focus (an empty Up Next, say): land on the apps below rather than stay on a hidden page.
        View target=edge(direction>0!=L.rtl(),y);if(target==null&&from!=null)target=host.down(centerX(from));return target!=null?target:from;
    }
    /** Switches pages with a short slide; the outgoing page stops taking focus at once. */
    void show(int next,int direction){
        if(next==index)return;
        fill(next);
        FrameLayout out=pageViews.get(index),in=pageViews.get(next);
        for(Widget w:widgets.get(index))w.setActive(false);
        index=next;
        out.animate().cancel();in.animate().cancel();
        in.setVisibility(VISIBLE);
        // Each page slides as one cached layer: fading a group of glass cards without one re-blends them every frame.
        if(host.motion()){
            int side=L.rtl()?-direction:direction;
            out.animate().translationX(-side*px(56)).alpha(0).setDuration(240).setInterpolator(ease).withLayer().withEndAction(()->{if(pageViews.indexOf(out)!=index){out.setVisibility(INVISIBLE);out.setTranslationX(0);out.setAlpha(1);}}).start();
            in.setTranslationX(side*px(72));in.setAlpha(0);in.animate().translationX(0).alpha(1).setDuration(460).setStartDelay(40).setInterpolator(ease).withLayer().start();
        } else {out.setVisibility(INVISIBLE);in.setTranslationX(0);in.setAlpha(1);}
        // Widgets start their work once the page has landed, so binder calls and decoding stay out of the slide.
        removeCallbacks(wake);postDelayed(wake,host.motion()?480:0);
        dots.select(index,true);
        host.pageChanged(onHouse(),direction);
    }
    /** Jumps to a page (Back from a later page returns to the first one). */
    void showPage(int page){if(page!=index&&page>=0&&page<layout.size())show(page,page>index?1:-1);}
    private void nudge(int direction){
        if(onHouse()){host.nudgeHouse(direction);return;}
        if(!host.motion())return;View page=pageViews.get(index);page.animate().cancel();
        page.animate().translationX((L.rtl()?-direction:direction)*px(10)).setDuration(110).setInterpolator(ease).withEndAction(()->page.animate().translationX(0).setDuration(380).setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)).start()).start();
    }
    private ArrayList<View> focusables(){ArrayList<View> list=new ArrayList<>();if(index<pageViews.size())pageViews.get(index).addFocusables(list,FOCUS_FORWARD);return list;}
    /** The leftmost (or rightmost) control of the page, preferring the row nearest y. */
    View edge(boolean leftmost,float y){
        View best=null;float score=Float.MAX_VALUE;
        for(View v:focusables()){float x=centerX(v),s=(leftmost?x:-x)+Math.abs(centerY(v)-y)*.6f;if(s<score){score=s;best=v;}}
        return best;
    }
    View first(){if(onHouse())return host.houseEntry(1);ArrayList<View> list=focusables();View best=null;for(View v:list)if(best==null||centerY(v)<centerY(best)-2||Math.abs(centerY(v)-centerY(best))<=2&&centerX(v)<centerX(best))best=v;return best;}
    /** Up from a favourite: the lowest control nearest above it. */
    View nearest(float x){
        View best=null;float score=Float.MAX_VALUE;
        for(View v:focusables()){float s=Math.abs(centerX(v)-x)-centerY(v)*.35f;if(s<score){score=s;best=v;}}
        return best;
    }
}

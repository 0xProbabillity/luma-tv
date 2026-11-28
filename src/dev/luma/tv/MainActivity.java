package dev.luma.tv;

import android.app.*;
import android.animation.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.view.animation.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** An offline, remote-first home screen. No network, analytics, or accessibility service. */
public final class MainActivity extends Activity {
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ExecutorService appLoader = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayList<App> apps = new ArrayList<>();
    private final ArrayList<View> tabs = new ArrayList<>();
    private final ArrayList<Tile> tiles = new ArrayList<>();
    private SharedPreferences prefs;
    private HomeArtCache homeArt;
    private boolean appScanPending;
    private int cachedAppCount;
    private long creationStarted, cachedShelfMillis, scanMillis, wallpaperMillis;private int scannedApps,loadedArt;private long processMillis,createMillis,firstDrawMillis;private volatile long loaderStartMs,quickReadyMs;
    private SonicFeedback sonic;
    private HouseWidgets houseWidgets;
    private FrameLayout root, content, hero;
    private final ArrayList<Animator> pageAnimations=new ArrayList<>();
    private View sceneryShade;
    private Wallpaper wallpaper;
    private TextView heroTitle, heroDescription, clock;
    private String heroKey="";
    private boolean holdGreeting;
    private ScrollView scroll;
    private LinearLayout rows;
    private String page = "home", selectedPackage = "com.google.android.youtube.tv";
    private JSONObject lastHome;
    private View sceneVeil;
    private TextView brand;
    private boolean sceneTransition;
    /** The wallpaper is pale (Silver by day): text and glyphs turn dark and glass turns white. */
    private boolean light;
    private Daylight daylight;
    private final Runnable daylightTick=this::syncDaylight;
    private FrameLayout tabBar;
    /** House Control TV is installed and enabled: only then does Home show the scenes and the 3D home. */
    private boolean house;
    /** Home pages of widgets chosen in Settings (WidgetBoard); homePage is the page shown, kept across rebuilds. */
    private WidgetBoard board;
    private int homePage;
    /** Installed apps by package, replaced as a whole on each discovery: widgets read it from their own threads. */
    private volatile Map<String,App> appIndex=Collections.emptyMap();
    private static final String HOUSE_CONTROL="dev.housecontrol.tv";
    private static final String CHRISTMAS_MODE="christmas_mode", HOME_LAYOUT="home_layout", HOLIDAY_WALLPAPER="holiday_wallpaper", SNOW="christmas_snow", CHRISTMAS_ALWAYS="christmas_always", CELEBRATE="christmas_celebrate";
    private static final String[] SNOW_CHOICES={"Falling and on icons","Falling only","On icons only","Off"};
    /** Home layout names; without House Control TV there are no scenes to mention. */
    private String[] homeLayouts(){return house&&!Promo.on?new String[]{"Full Home","Six apps + scenes","Three apps + scenes","Apps and wallpaper only"}:new String[]{"Full Home","Six apps","Three apps","Apps and wallpaper only"};}
    private static final int FULL_HOME=0, SIX_APPS=1, THREE_APPS=2, WALLPAPER_ONLY=3;
    private final BroadcastReceiver packages=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            Uri data=intent.getData();if(data==null)return;
            // An update removes and re-adds the package; only the final state matters.
            if(Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())&&intent.getBooleanExtra(Intent.EXTRA_REPLACING,false))return;
            if(HOUSE_CONTROL.equals(data.getSchemeSpecificPart()))syncHouse();
            discover();
        }
    };
    private boolean loaded, loading, started, homeGreeting=true;
    private float unit = 1f;
    private int lastDirectionX=1, lastDirectionY=0;
    private String heroPackage="";
    private final android.view.animation.Interpolator ease = new PathInterpolator(.22f,1f,.36f,1f);
    private final android.view.animation.Interpolator drift = new PathInterpolator(.2f,.72f,.25f,1f);
    private final android.view.animation.Interpolator spring = t -> {
        if(t>=1)return 1;
        double time=t*.42,frequency=25,damping=.72;
        double damped=frequency*Math.sqrt(1-damping*damping);
        return (float)(1-Math.exp(-damping*frequency*time)*(Math.cos(damped*time)+damping*frequency/damped*Math.sin(damped*time)));
    };
    private final Runnable clockTick = new Runnable() {
        public void run() {
            if (!started) return;
            if (clock != null) clock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(now())));
            seasonTick();
            // Next tick on the minute: the clock, a midnight's new line and fireworks change on time.
            long ms=now()%60000;handler.postDelayed(this,Math.min(15000,60000-ms+40));
        }
    };
    static final String[] FIRST = {"com.google.android.youtube.tv", "com.netflix.ninja", "com.amazon.amazonvideo.livingroom", "com.disney.disneyplus", "com.spotify.tv.android", "com.google.android.youtube.tvmusic"};

    @Override public void onCreate(Bundle state) {
        creationStarted=SystemClock.uptimeMillis();
        super.onCreate(state);
        prefs = getSharedPreferences("luma", MODE_PRIVATE);
        homeArt=new HomeArtCache(this);
        // The favourites' cached artwork is read while the shell is built, so it can make Home's first frame.
        discover();
        unit = getResources().getDisplayMetrics().widthPixels / 960f;
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        sonic=new SonicFeedback(this);
        daylight=new Daylight(this);
        // 2.2 introduces Silver, light by day and dark after sunset, as the default wallpaper.
        if(!prefs.getBoolean("silver_default",false))prefs.edit().putInt("wallpaper",SILVER).putBoolean("silver_default",true).apply();
        migrateHolidayWallpaper();
        house=houseInstalled();
        light=pale(variant(homeStyle()));
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_PACKAGE_ADDED);filter.addAction(Intent.ACTION_PACKAGE_REMOVED);filter.addAction(Intent.ACTION_PACKAGE_CHANGED);filter.addDataScheme("package");
        registerReceiver(packages,filter);
        createShell();
        Remote remote=Remote.get(this);remote.setListener(this::remoteChanged);remote.sync();
        processMillis=creationStarted-android.os.Process.getStartUptimeMillis();createMillis=SystemClock.uptimeMillis()-creationStarted;
        root.getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener(){public void onDraw(){
            if(firstDrawMillis!=0)return;firstDrawMillis=SystemClock.uptimeMillis()-creationStarted;
            root.post(()->root.getViewTreeObserver().removeOnDrawListener(this));}});
    }

    @Override protected void onResume() {
        super.onResume();
        started = true;
        if(sceneTransition)resetSceneTransition();
        handler.removeCallbacks(clockTick);
        handler.post(clockTick);
        if(loaded && page.equals("home")){selectedPackage="com.google.android.youtube.tv";showGreeting();root.post(()->{holdGreeting=true;focusFirst();});}
        syncHouse();
        // A sunrise or sunset that passed while an app was open switches a moment after Home returns, once that
        // app has given back its GPU memory: switching at once could fail to allocate (EGL_BAD_ALLOC) on this stick.
        handler.removeCallbacks(daylightTick);handler.postDelayed(daylightTick,900);
        wallpaper.syncAmbient();
        syncSnowfall();
        if(houseWidgets!=null)houseWidgets.setActive(board==null||board.onHouse());
        if(board!=null){board.setActive(true);board.refresh();}
        if(page.equals("settings")&&overlay==null&&remoteAccess!=RemoteControl.enabled(this)){View f=getCurrentFocus();int row=f!=null&&content.getTag() instanceof ArrayList?((ArrayList<?>)content.getTag()).indexOf(f):-1;showPage("settings",row<0);if(row>=0)controlsFocus(row);}
        else if(page.equals("home"))syncRemoteBadge();
    }
    @Override protected void onPause() {
        super.onPause(); if(houseWidgets!=null)houseWidgets.setActive(false); if(board!=null)board.setActive(false); started = false; handler.removeCallbacks(clockTick); handler.removeCallbacks(daylightTick);
        if(!sceneTransition&&revealed){content.animate().cancel();content.setAlpha(1);}
        for(Tile tile:tiles) tile.movement.snap();
        wallpaper.pauseAmbient();wallpaper.rest();syncSnowfall();
    }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused);if(wallpaper!=null)wallpaper.syncAmbient();syncSnowfall(); }
    @Override protected void onDestroy() { try{unregisterReceiver(packages);}catch(IllegalArgumentException ignored){} if(wallpaper!=null){wallpaper.pauseAmbient();wallpaper.surfaceThread.quitSafely();}super.onDestroy(); handler.removeCallbacksAndMessages(null); loader.shutdownNow();appLoader.shutdownNow(); if(sonic!=null)sonic.release(); }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String date=intent.getStringExtra("luma.date");
        if(date!=null){
            try{dateShift=date.equals("now")?0:new SimpleDateFormat(date.length()>16?"yyyy-MM-dd'T'HH:mm:ss":"yyyy-MM-dd'T'HH:mm",Locale.US).parse(date).getTime()-System.currentTimeMillis();}catch(java.text.ParseException ignored){}
            showPage(page,true);
        }
        String look=intent.getStringExtra("luma.daylight");
        if(look!=null&&look.matches("day|night|auto")){daylightOverride=look;if(started)syncDaylight();}
        String demo=intent.getStringExtra("luma.demo");if(demo!=null){Promo.on=demo.equals("promo");if(Promo.on)Promo.start(this);board=null;homePage=0;showPage("home",true);} // board=null: start on the first page
        // QA and films: --es luma.apps pkg,pkg,… sets the favourites shown in the promo demo (not saved; "" clears).
        String film=intent.getStringExtra("luma.apps");if(film!=null){Promo.APPS=film.isEmpty()?null:film.split(",");showPage(page,true);}
        String inputs=intent.getStringExtra("luma.inputs");if(inputs!=null){InputsWidget.demo=inputs.equals("demo");showPage(page,true);} // arrives while paused
        if(intent.hasCategory(Intent.CATEGORY_HOME)){
            selectedPackage="com.google.android.youtube.tv";
            homePage=0;
            if(!page.equals("home"))showPage("home",true);
            else {
                if(overlay!=null)closeOverlay(true);
                if(board!=null&&board.index!=0)board.showPage(0);
                showGreeting();
                root.post(()->{holdGreeting=true;focusFirst();});
            }
        }
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(board!=null)board.refresh();
    }

    @Override public void dump(String prefix,FileDescriptor fd,PrintWriter writer,String[] args) {
        super.dump(prefix,fd,writer,args);
        if(wallpaper!=null)writer.println(prefix+"Luma ambient: running="+wallpaper.ambientRunning+" ticks="+wallpaper.ambientTicks+" seconds="+wallpaper.ambientSeconds+" style="+wallpaper.requestedStyle+" page="+page);
        if(wallpaper!=null)writer.println(prefix+"Luma Christmas: enabled="+christmasMode()+" snowVisible="+wallpaper.snowVisible+" snowRunning="+wallpaper.snowRunning+" snowFrames="+wallpaper.snowFrames+" glass="+(wallpaperGlass(wallpaper.requestedStyle)!=null)+" season="+inSeason(festiveNow())+" celebrate="+celebrate()+" afterChristmas="+afterChristmas()+" fireworks="+fireworks()+" line="+greetingLine()+" layout="+homeLayout()+" migratedFrom="+prefs.getInt("migrated_wallpaper",-1)+" holidayChoice="+holidayChoice()+" name="+(prefs.getString("name","").isEmpty()?"-":"set")+" holiday="+(holiday(wallpaper.requestedStyle)?HOLIDAYS[wallpaper.requestedStyle-HOLIDAY].name:"-"));
        writer.println(prefix+"Luma Home artwork: cachedApps="+cachedAppCount+" house="+(houseWidgets==null?"hidden":houseWidgets.previewSource())+" shelfReadyMs="+cachedShelfMillis+" scanMs="+scanMillis+" apps="+scannedApps+" newArt="+loadedArt+" wallpaperMs="+wallpaperMillis+" processToCreateMs="+processMillis+" onCreateMs="+createMillis+" firstDrawMs="+firstDrawMillis+" loaderStartMs="+loaderStartMs+" quickReadyMs="+quickReadyMs);
        if(daylight!=null){long now=System.currentTimeMillis();long[] sun=daylight.times(now);SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.US);
            writer.println(prefix+"Luma daylight: zone="+TimeZone.getDefault().getID()+" sunrise="+f.format(new Date(sun[0]))+" sunset="+f.format(new Date(sun[1]))+" day="+daylight.isDay(now)+" next="+f.format(new Date(daylight.nextChange(now)))+" light="+light);}
    }
    private boolean houseInstalled(){try{return getPackageManager().getApplicationInfo(HOUSE_CONTROL,0).enabled;}catch(PackageManager.NameNotFoundException e){return false;}}
    /** Rebuilds Home when House Control TV is installed, removed, switched on or off. */
    private void syncHouse(){
        boolean now=houseInstalled();if(now==house)return;house=now;
        if(!now)lastHome=null;
        if(page.equals("home"))showPage("home",started);
    }
    private int px(float value) { return Math.round(value * unit); }
    private boolean motion() { return prefs.getBoolean("motion", true) && ValueAnimator.areAnimatorsEnabled(); }
    /** The switch in Settings. Christmas mode itself is on only in the season, unless it is set to stay. */
    /** Android's animation scale (developer options); 1 normally. Slow-motion film takes set it to 10. */
    private static float animationScale(){return Math.max(.01f,ValueAnimator.getDurationScale());}
    private boolean christmasSwitch(){return prefs.getBoolean(CHRISTMAS_MODE,false);}
    private boolean christmasAlways(){return prefs.getBoolean(CHRISTMAS_ALWAYS,false);}
    private boolean christmasMode(){return christmasSwitch()&&(christmasAlways()||inSeason(festiveNow()));}
    /** QA: am start -n dev.luma.tv/.MainActivity --es luma.date 2026-12-31T23:58 shows Christmas mode on another
     *  day and time (not saved; "now" ends it). Only the season and the clock follow it. */
    private long dateShift;
    private long now(){return System.currentTimeMillis()+dateShift;}
    private Calendar festiveNow(){Calendar c=Calendar.getInstance();c.setTimeInMillis(now());return c;}
    static boolean inSeason(Calendar c){return Season.inSeason(c);}
    /** Settings → Celebrate: what the countdown waits for (Season.AUTOMATIC follows the time zone). */
    private int celebrate(){return Math.max(0,Math.min(Season.CHOICES.length-1,prefs.getInt(CELEBRATE,Season.AUTOMATIC)));}
    private static String zone(){return TimeZone.getDefault().getID();}
    private boolean afterChristmas(){return Season.afterChristmas(festiveNow(),celebrate(),zone());}
    /** New Year fireworks: from 6 pm on New Year's Eve through New Year's Day, busiest around midnight.
     *  Returns -1 outside that time, else how busy the sky is, 0 to 1. */
    private float fireworks(){
        if(!christmasMode())return -1;
        Calendar c=festiveNow();int m=c.get(Calendar.MONTH),d=c.get(Calendar.DAY_OF_MONTH),minute=c.get(Calendar.HOUR_OF_DAY)*60+c.get(Calendar.MINUTE);
        boolean eve=m==Calendar.DECEMBER&&d==31,day=m==Calendar.JANUARY&&d==1;
        if(!(eve&&minute>=18*60||day))return -1;
        int fromMidnight=eve?24*60-minute:minute;
        if(fromMidnight<=6)return 1;
        if(fromMidnight<=30)return .45f;
        return 0;
    }
    private String festiveShown="";
    /** Every clock tick: the season can change at midnight (a new countdown, a new picture, fireworks, the end of
     *  the season), so Home follows without waiting for a rebuild. */
    private void seasonTick(){
        syncSnowfall();
        if(overlay!=null||sceneTransition)return;
        String key=christmasMode()+"|"+homeStyle()+"|"+snowOnIcons();
        if(!key.equals(festiveShown)){
            if(page.equals("settings")){wallpaper.update();festiveShown=key;}
            else rebuildSoftly();
            return;
        }
        if(page.equals("home")&&heroDescription!=null&&"@greeting".equals(heroKey)){String line=greetingLine();if(!line.contentEquals(heroDescription.getText()))heroDescription.setText(line);}
    }
    /** Rebuilds the page behind a short fade, as when Silver turns from day to night. */
    private void rebuildSoftly(){
        if(!motion()){showPage(page,true);return;}
        content.animate().cancel();
        content.animate().alpha(0).setDuration(220).setInterpolator(ease).withEndAction(()->{if(!started){content.setAlpha(1);return;}showPage(page,true);content.setAlpha(0);content.animate().alpha(1).setDuration(420).setInterpolator(ease).start();}).start();
    }
    private int homeLayout(){return Math.max(FULL_HOME,Math.min(WALLPAPER_ONLY,prefs.getInt(HOME_LAYOUT,FULL_HOME)));}
    private boolean minimalHome(){return page.equals("home")&&homeLayout()==WALLPAPER_ONLY;}
    private boolean compactHome(){return page.equals("home")&&homeLayout()==THREE_APPS;}
    private void focusMinimalNavigation(){tabs.get(1).requestFocus();}
    private int snowChoice(){return Math.max(0,Math.min(SNOW_CHOICES.length-1,prefs.getInt(SNOW,0)));}
    private boolean snowFalling(){return christmasMode()&&(snowChoice()==0||snowChoice()==1);}
    private boolean snowOnIcons(){return christmasMode()&&(snowChoice()==0||snowChoice()==2);}
    /** True while the holiday picker previews pictures: the snow previews with them. */
    private boolean holidayPicking;
    /** Snow falls inside the wallpaper's surface, only on holiday pictures that have sky or a window to fall in. */
    private void syncSnowfall(){
        if(wallpaper==null)return;
        HolidayArt art=holidayArt(wallpaper.requestedStyle);
        boolean show=started&&snowFalling()&&art!=null&&art.snow!=SNOW_NONE&&(holidayPicking||(!page.equals("settings")&&overlay==null));
        float sky=started&&art!=null&&art.snow!=SNOW_NONE&&(holidayPicking||(!page.equals("settings")&&overlay==null))?fireworks():-1;
        wallpaper.setSnow(show,sky,(show||sky>=0)&&hasWindowFocus()&&motion());
    }
    private boolean revealed;
    private final Runnable revealUi=()->{
        if(revealed)return;revealed=true;
        for(View v:new View[]{content,tabBar,clock}){v.animate().cancel();if(motion())v.animate().alpha(1).setDuration(200).setInterpolator(ease).start();else v.setAlpha(1);}
    };
    private void sound() { if (prefs.getBoolean("sound", true)) sonic.open(); }
    private void navigationSound(int index) { if(prefs.getBoolean("sound",true))sonic.step((index%6)/5f,lastDirectionX+lastDirectionY); }
    private TextView text(String value, float size, int color, String family) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextColor(color);
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(size));
        view.setTypeface(Typeface.create(family, Typeface.NORMAL));
        view.setIncludeFontPadding(false);
        return view;
    }
    private FrameLayout.LayoutParams pos(float w, float h, float x, float y) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w < 0 ? (int)w : px(w), h < 0 ? (int)h : px(h));
        lp.leftMargin = px(x); lp.topMargin = px(y); return lp;
    }
    private GradientDrawable shape(int color, float radius) {
        GradientDrawable gd = new GradientDrawable(); gd.setColor(color); gd.setCornerRadius(px(radius)); return gd;
    }
    /** Text and glyph colour with the given alpha: near-black on a pale wallpaper, white elsewhere. */
    private int ink(int alpha){return (alpha<<24)|(light?0x1D1D1F:0xFFFFFF);}
    /** Unfocused glass: frosted white on a pale wallpaper, a faint white veil on dark ones. */
    private int glass(){return light?0x8CFFFFFF:0x1FFFFFFF;}
    private void shadow(TextView t,float radius){if(light)t.setShadowLayer(0,0,0,0);else t.setShadowLayer(px(radius),0,px(1),0x55000000);}
    /** Test builds before 2.6 listed the holiday pictures among the everyday wallpapers (indices 8–19). A TV that
     *  chose one keeps it: it becomes Christmas mode's picture, and the everyday wallpaper returns to Silver. Pictures
     *  that did not ship map to the nearest one that did. */
    private void migrateHolidayWallpaper(){
        int saved=prefs.getInt("wallpaper",SILVER);
        if(saved<WALLPAPERS.length||prefs.contains("migrated_wallpaper"))return;
        // Chalet, Window, Mountains→Chalet, Home→Window, River, Eiffel→Paris, Paris, Liberty→New York, New York,
        // Fireplace→City Lights, Alpine Fireside, City Lights.
        int[] map={0,5,0,5,8,6,6,7,7,3,4,3};
        int holiday=saved-8<map.length?map[saved-8]:AUTOMATIC;
        prefs.edit().putInt("migrated_wallpaper",saved).putInt("wallpaper",SILVER).putBoolean(CHRISTMAS_MODE,true).putInt(HOLIDAY_WALLPAPER,holiday).apply();
    }
    /** The everyday wallpaper chosen in Settings → Wallpaper. */
    private int wallpaperStyle(){return Math.max(0,Math.min(WALLPAPERS.length-1,prefs.getInt("wallpaper",SILVER)));}
    /** What Home shows now: the everyday wallpaper, or in Christmas mode the holiday one. */
    private int homeStyle(){return christmasMode()?holidayStyle():wallpaperStyle();}
    /** Settings → Holiday wallpaper: a picture, or AUTOMATIC (-1). */
    private static final int AUTOMATIC=-1;
    private int holidayChoice(){int saved=prefs.getInt(HOLIDAY_WALLPAPER,AUTOMATIC);return saved>=0&&saved<HOLIDAYS.length?saved:AUTOMATIC;}
    private int holidayStyle(){int choice=holidayChoice();return HOLIDAY+(choice==AUTOMATIC?automaticHoliday():choice);}
    /** Automatic: a picture whose subject the current Home layout leaves in view, a different one each day. */
    private int automaticHoliday(){
        int layout=homeLayout(),fits;
        if(layout==WALLPAPER_ONLY)fits=FITS_OPEN;
        else if(layout==THREE_APPS)fits=house?FITS_THREE:FITS_SIX;
        else if(layout==SIX_APPS)fits=FITS_SIX;
        else fits=WidgetBoard.pages(prefs,house,InputsWidget.available(this,prefs)).isEmpty()?FITS_SIX:FITS_FULL;
        ArrayList<Integer> matches=new ArrayList<>();
        boolean winter=afterChristmas();
        // New Year's Eve and Day have fireworks: only night pictures then (Frosted Pines is a dawn).
        Calendar c=festiveNow();boolean night=c.get(Calendar.MONTH)==Calendar.DECEMBER&&c.get(Calendar.DAY_OF_MONTH)==31||c.get(Calendar.MONTH)==Calendar.JANUARY&&c.get(Calendar.DAY_OF_MONTH)==1;
        for(int i=0;i<HOLIDAYS.length;i++)if((HOLIDAYS[i].fits&fits)!=0&&(!winter||HOLIDAYS[i].winter)&&!(night&&HOLIDAYS[i].dawn))matches.add(i);
        if(matches.isEmpty()&&night)for(int i=0;i<HOLIDAYS.length;i++)if((HOLIDAYS[i].fits&fits)!=0&&!HOLIDAYS[i].dawn)matches.add(i);
        if(matches.isEmpty())for(int i=0;i<HOLIDAYS.length;i++)if((HOLIDAYS[i].fits&fits)!=0)matches.add(i);
        if(matches.isEmpty())return 0;
        // A new picture each day, from 6 am: the evening's picture stays through the night (and New Year's midnight).
        Calendar today=festiveNow();today.add(Calendar.HOUR_OF_DAY,-6);
        return matches.get((today.get(Calendar.YEAR)*7+today.get(Calendar.DAY_OF_YEAR))%matches.size());
    }
    /** Silver shows its light picture between sunrise and sunset and its dark one at night. */
    private int variant(int style){return style==SILVER&&!isDay()?SILVER_NIGHT:style;}
    /** QA: am start -n dev.luma.tv/.MainActivity --es luma.daylight day|night|auto previews either look (not saved). */
    private String daylightOverride="auto";
    private boolean isDay(){return daylightOverride.equals("auto")?daylight.isDay(System.currentTimeMillis()):daylightOverride.equals("day");}
    private static boolean pale(int variant){return variant==SILVER;}
    /** Follows sunrise and sunset: switches Silver's picture and, with it, the colours of the page. */
    private void syncDaylight(){
        handler.removeCallbacks(daylightTick);
        if(!started)return;
        if(!TimeZone.getDefault().getID().equals(daylight.zone()))daylight=new Daylight(this);
        long now=System.currentTimeMillis();
        handler.postDelayed(daylightTick,Math.max(30000,Math.min(3600000,daylight.nextChange(now)-now+2000)));
        if(overlay!=null)return; // the wallpaper picker previews freely; the theme follows once it closes
        wallpaper.update();
        boolean next=pale(variant(homeStyle()));
        if(next==light)return;
        if(!motion()||sceneTransition){showPage(page,true);return;}
        content.animate().cancel();
        // Not while another app starts: a new page (and its WebView) then competes with it for GPU memory, which
        // ended in EGL_BAD_ALLOC on this stick once. Paused, the colours are left as they are; onResume switches them.
        content.animate().alpha(0).setDuration(220).setInterpolator(ease).withEndAction(()->{if(!started){content.setAlpha(1);return;}showPage(page,true);content.setAlpha(0);content.animate().alpha(1).setDuration(420).setInterpolator(ease).start();}).start();
    }
    /** Colours of the parts that stay across pages: tab bar, clock and the settings scrim. */
    private void paintChrome(){
        if(tabBar!=null)tabBar.setBackground(shape(light?0x47FFFFFF:0x1FFFFFFF,22));
        if(clock!=null){clock.setTextColor(ink(0xF2));shadow(clock,6);}
        if(sceneryShade!=null)sceneryShade.setBackgroundColor(light?0x73F2F2F5:0x80000000);
    }

    private void createShell() {
        root = new FrameLayout(this); root.setClipChildren(false); root.setClipToPadding(false);
        wallpaper = new Wallpaper(); root.addView(wallpaper, new FrameLayout.LayoutParams(-1, -1));
        sceneryShade=new View(this);sceneryShade.setBackgroundColor(0x80000000);sceneryShade.setAlpha(0);
        root.addView(sceneryShade,new FrameLayout.LayoutParams(-1,-1));
        content = new FrameLayout(this); content.setClipChildren(false); root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        // No wordmark: the page opens with the greeting, as on tvOS.
        brand = text("luma", 23, Color.WHITE, "sans-serif-medium"); brand.setVisibility(View.GONE);
        root.addView(brand, pos(120, 32, 48, 29));
        LinearLayout navigation = new LinearLayout(this); navigation.setGravity(Gravity.CENTER);
        String[] titles = {"Home", "Apps", "Settings"};
        String[] pages = {"home", "apps", "settings"};
        for (int i=0;i<titles.length;i++) {
            final int index=i;
            TextView tab = text(titles[i], 14, 0xB3FFFFFF, "sans-serif-medium");
            tab.setPadding(px(17), px(9), px(17), px(9)); tab.setGravity(Gravity.CENTER);
            tab.setFocusable(true); tab.setFocusableInTouchMode(true); tab.setSoundEffectsEnabled(false);
            tab.setOnClickListener(v -> { sound(); showPage(pages[index], true); });
            // One pill slides between tabs; leaving the bar it settles, translucent, on the current page.
            tab.setOnFocusChangeListener((v, focus) -> { if(focus) moveTabIndicator(true); else tab.post(()->{ if(focusedTab()<0)moveTabIndicator(true); }); });
            tab.setOnKeyListener((v,key,e) -> {
                if (e.getAction()==KeyEvent.ACTION_DOWN && key==KeyEvent.KEYCODE_DPAD_DOWN) {
                    if(minimalHome()&&pages[index].equals(page)){focusFirst();return true;}
                    View widget=index==0&&board!=null?board.first():null;
                    if (!page.equals(pages[index])) showPage(pages[index], true); else if(widget!=null)widget.requestFocus();else focusFirst();
                    return true;
                }
                return false;
            });
            tabs.add(tab); navigation.addView(tab, new LinearLayout.LayoutParams(-2, px(36)));
        }
        FrameLayout bar = new FrameLayout(this); bar.setClipChildren(false); tabBar=bar;
        tabIndicatorShape = shape(0x24FFFFFF, 18); tabIndicator = new View(this); tabIndicator.setBackground(tabIndicatorShape);
        bar.addView(tabIndicator, new FrameLayout.LayoutParams(0, px(36), Gravity.CENTER_VERTICAL));
        bar.addView(navigation, new FrameLayout.LayoutParams(-2, -1));
        bar.setPadding(px(4),px(2),px(4),px(2)); bar.setBackground(shape(0x1FFFFFFF,22));
        root.addView(bar, pos(-2, 40, 0, 26));
        bar.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l==or-ol)return;
            bar.setTranslationX((getResources().getDisplayMetrics().widthPixels-bar.getWidth())/2f);
            moveTabIndicator(false);
        });
        clock = text("", 18, 0xF2FFFFFF, "sans-serif-medium"); clock.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL); clock.setLetterSpacing(.01f);
        root.addView(clock, pos(130, 36, 782, 28));
        paintChrome();
        setContentView(root);
        // Home appears with its wallpaper, not on black before it: the interface waits for the wallpaper surface's
        // first picture (a frame or two on a warm start, longer on the first start after an install), at most 1.2 s.
        for(View v:new View[]{content,tabBar,clock})v.setAlpha(0);
        handler.postDelayed(revealUi,1200);
        showPage("home", false);
    }

    private void discover() {
        if(loading){appScanPending=true;return;}
        loading=true;
        boolean readCache=!loaded;
        Map<String,App> reusable=new HashMap<>(appIndex);
        appLoader.execute(() -> {
            long scanStart=SystemClock.uptimeMillis();int art=0;
            ArrayList<App> found = new ArrayList<>();
            HashSet<String> seen = new HashSet<>();
            PackageManager pm = getPackageManager();
            if(readCache){
                List<App> cached=homeArt.read(pm);
                for(App app:cached)reusable.put(app.pkg,app);
                if(!cached.isEmpty())runOnUiThread(()->{
                    if(isDestroyed())return;
                    cachedAppCount=cached.size();
                    applyAppList(cached,false);
                    cachedShelfMillis=SystemClock.uptimeMillis()-creationStarted;
                });
            }
            for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
                Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
                for (ResolveInfo info : pm.queryIntentActivities(query, 0)) {
                    String pkg=info.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || Arrays.asList(STOCK_HOMES).contains(pkg) || !seen.add(pkg)) continue;
                    if (pm.getLaunchIntentForPackage(pkg)==null && pm.getLeanbackLaunchIntentForPackage(pkg)==null) continue;
                    try {
                        long updated=pm.getPackageInfo(pkg,0).lastUpdateTime;
                        String label=info.loadLabel(pm).toString();
                        App known=reusable.get(pkg);
                        if(known!=null&&known.updatedAt==updated&&known.label.equals(label)){found.add(known);continue;}
                        App app = new App(); app.pkg=pkg;app.label=label;app.updatedAt=updated;art++;
                        app.icon=bitmap(info.loadIcon(pm), 120, 120);
                        app.color=colorFor(pkg);
                        app.description=descriptionFor(pkg);
                        app.tag=tagFor(pkg);
                        Drawable banner=info.activityInfo.applicationInfo.loadBanner(pm);
                        if (banner!=null) app.banner=bitmap(banner, 320, 180);
                        found.add(app);
                    } catch (RuntimeException|PackageManager.NameNotFoundException ignored) { /* A package can disappear during an update. */ }
                }
            }
            Collections.sort(found, (a,b)->a.label.compareToIgnoreCase(b.label));
            final long took=SystemClock.uptimeMillis()-scanStart;final int newArt=art;
            runOnUiThread(() -> {
                scanMillis=took;scannedApps=found.size();loadedArt=newArt;
                if (isDestroyed()) return;
                loading=false;
                applyAppList(found,true);
                saveHomeArt();
                if(appScanPending){appScanPending=false;discover();}
            });
        });
    }

    private void applyAppList(List<App> found,boolean complete){
        boolean focus=(!loaded&&tiles.isEmpty())||getCurrentFocus() instanceof Tile;
        apps.clear();apps.addAll(found);
        HashMap<String,App> index=new HashMap<>();
        for(App app:found)index.put(app.pkg,app);
        appIndex=index;
        loaded=complete;
        if(overlay==null&&!page.equals("settings"))renderAppShelf(focus);
    }

    private void saveHomeArt(){
        if(!loaded)return;
        ArrayList<App> favorites=visibleApps(false);
        LinkedHashSet<App> keep=new LinkedHashSet<>(favorites.subList(0,Math.min(6,favorites.size())));
        List<App> snapshot=new ArrayList<>(keep);
        appLoader.execute(()->homeArt.write(snapshot));
    }

    private Bitmap bitmap(Drawable drawable, int w, int h) {
        Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(bitmap); drawable.setBounds(0,0,w,h); drawable.draw(c); return bitmap;
    }
    private ArrayList<String> order() {
        ArrayList<String> ids=new ArrayList<>();
        String saved=prefs.getString("order", "");
        if (!saved.isEmpty()) ids.addAll(Arrays.asList(saved.split(",")));
        for (String pkg:FIRST) if (!ids.contains(pkg)) ids.add(pkg);
        for (App app:apps) if (!ids.contains(app.pkg)) ids.add(app.pkg);
        return ids;
    }
    private ArrayList<App> visibleApps(boolean all) {
        if(Promo.on&&Promo.APPS!=null&&!all){ArrayList<App> film=new ArrayList<>();for(String pkg:Promo.APPS){App a=appIndex.get(pkg);if(a!=null)film.add(a);}return film;}
        ArrayList<App> result=new ArrayList<>();
        Set<String> hidden=prefs.getStringSet("hidden", Collections.emptySet());
        for(String id:order()){
            App app=appIndex.get(id);
            if(app!=null&&(all||!hidden.contains(id)))result.add(app);
        }
        return result;
    }

    private void showPage(String next, boolean focus) {
        String previous=page;
        boolean transition=loaded && !previous.equals(next) && motion();
        for(Animator animation:pageAnimations)animation.cancel();pageAnimations.clear();
        for(Tile tile:tiles) tile.movement.stop();
        content.animate().cancel();content.setAlpha(revealed?1:0);content.setTranslationX(0);
        if(houseWidgets!=null&&houseWidgets.current!=null)lastHome=houseWidgets.current;
        if(board!=null)homePage=board.index;
        content.removeAllViews();houseWidgets=null;board=null;content.setTag(null);
        page=next;homeGreeting=page.equals("home");heroPackage=homeGreeting?"@greeting":"";tiles.clear();
        light=pale(variant(homeStyle()));paintChrome();
        boolean minimal=minimalHome();
        tabs.get(0).setVisibility(minimal?View.GONE:View.VISIBLE);
        clock.setVisibility(!minimal&&prefs.getBoolean("clock", true) ? View.VISIBLE : View.GONE);
        moveTabIndicator(transition);
        wallpaper.update();wallpaper.rest();wallpaper.syncAmbient();syncSnowfall();
        festiveShown=christmasMode()+"|"+homeStyle()+"|"+snowOnIcons();
        // Settings' scrim fades with the page change, as the page itself does, instead of switching at once.
        sceneryShade.animate().cancel();float shade=page.equals("settings")?1:0;
        if(transition)sceneryShade.animate().alpha(shade).setDuration(320).setInterpolator(ease).start();else sceneryShade.setAlpha(shade);
        if (page.equals("settings")) { settings(focus); animatePage(previous,transition); return; }
        boolean home=page.equals("home"), compact=compactHome();
        hero=new FrameLayout(this){@Override public boolean hasOverlappingRendering(){return false;}};
        heroTitle=text(home ? welcome() : "All your apps", 42, ink(0xFF), "sans-serif-medium");
        heroTitle.setLetterSpacing(-.035f); heroTitle.setSingleLine(true); heroTitle.setEllipsize(android.text.TextUtils.TruncateAt.END); shadow(heroTitle,10);
        hero.addView(heroTitle,pos(home?392:860,54,0,0));
        heroDescription=text(home ? greetingLine() : "Everything installed on this TV.", 16, ink(0xB3), "sans-serif");
        heroDescription.setSingleLine(true); heroDescription.setEllipsize(android.text.TextUtils.TruncateAt.END); shadow(heroDescription,8); hero.addView(heroDescription,pos(home?392:860,22,1,60));
        // Without widgets, the greeting moves down to sit just above the favourites and the wallpaper stays open above it.
        int homeLayout=homeLayout();
        ArrayList<ArrayList<String>> layout=home&&homeLayout==FULL_HOME?WidgetBoard.pages(prefs,house,InputsWidget.available(this,prefs)):new ArrayList<>();
        boolean housePage=false;for(ArrayList<String> p:layout)housePage|=p.contains("house");
        boolean scenesOnly=home&&house&&!Promo.on&&(compact||homeLayout==SIX_APPS); // the promo demo never shows the owner's scenes
        content.addView(hero,pos(864,88,48,home?(!layout.isEmpty()||scenesOnly?96:272):100));
        if(minimal)hero.setVisibility(View.GONE);
        heroKey=home?"@greeting":"";
        remoteBadge=null;remoteBadgeUrl=null;if(home)syncRemoteBadge();
        if(home&&(housePage||scenesOnly)){
            HouseWidgets.Layout sceneLayout=housePage?HouseWidgets.Layout.MODEL:compact?HouseWidgets.Layout.SCENES_RIGHT:HouseWidgets.Layout.SCENES_LEFT;
            houseWidgets=new HouseWidgets(this,unit,sceneLayout,new HouseWidgets.Callbacks(){
                public void up(){tabs.get(0).requestFocus();}
                public void down(float x){focusNearestTile(x);}
                public void open(){try{startActivity(new Intent().setComponent(new ComponentName("dev.housecontrol.tv","dev.housecontrol.tv.MainActivity")));overridePendingTransition(0,0);}catch(Exception e){Toast.makeText(MainActivity.this,"Install House Control to connect your home.",Toast.LENGTH_SHORT).show();}}
                public void focusHome(String title,String detail){holdGreeting=false;homeGreeting=false;setHero("@home:"+title,title,detail);navigationSound(2);}
                public void activate(){sound();}
                public boolean sceneApplied(String id){return MainActivity.this.sceneApplied(id);}
                public boolean motion(){return MainActivity.this.motion();}
                public String sceneDetail(String id,String name){return MainActivity.this.sceneDetail(id);}
                public boolean light(){return light;}
                public boolean christmasMode(){return snowOnIcons();}
                public boolean appShelfReady(){return loaded||!tiles.isEmpty();}
                public void edge(int direction){
                    if(compact&&direction<0&&!tiles.isEmpty()){tiles.get(tiles.size()-1).requestFocus();return;}
                    if(board==null)return;View from=getCurrentFocus(),to=board.flip(direction,from);if(to!=null&&to!=from)to.requestFocus();
                }
            });
            content.addView(houseWidgets,pos(HouseWidgets.W,compact?510:HouseWidgets.PAGE_H,0,0));
            // Home can be rebuilt while another app is in front (House Control installed meanwhile): it starts quiet.
            houseWidgets.setActive(started);
        }
        if(home&&!layout.isEmpty()){
            board=new WidgetBoard(this,boardHost,layout,homePage);homePage=board.index;
            content.addView(board,pos(WidgetBoard.W,WidgetBoard.H,0,0));
            if(houseWidgets!=null&&!board.onHouse()){houseWidgets.setVisibility(View.INVISIBLE);houseWidgets.setActive(false);}
            board.setActive(started);
        }
        scroll=new ScrollView(this); scroll.setFillViewport(false); scroll.setClipChildren(false); scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false); scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rows=new LinearLayout(this); rows.setOrientation(LinearLayout.VERTICAL); rows.setClipChildren(false); rows.setClipToPadding(false);
        rows.setPadding(px(48),px(home?16:10),compact?0:px(48),px(30));
        scroll.addView(rows,new ScrollView.LayoutParams(-1,-2));
        content.addView(scroll,pos(compact?516:960, home ? 150 : 330,0,home ? 388 : 200));
        renderAppShelf(focus);
        animatePage(previous,transition);
    }

    private void renderAppShelf(boolean focus){
        boolean home=page.equals("home"),compact=compactHome();
        ArrayList<App> list=visibleApps(!home);
        if(compact){
            // The first three favourites, in the order set with Hold OK.
            while(list.size()>3)list.remove(list.size()-1);
        }
        int count=home?Math.min(6,list.size()):list.size();
        if(count>0&&tiles.size()==count){
            boolean same=true;
            for(int i=0;i<count;i++)if(tiles.get(i).app!=list.get(i)){same=false;break;}
            if(same)return;
        }
        for(Tile tile:tiles)tile.movement.stop();
        rows.removeAllViews();tiles.clear();
        if (!loaded && list.isEmpty()) {
            rows.addView(text("Finding your apps…",15,ink(0xBB),"sans-serif"));
        } else if (list.isEmpty()) {
            rows.addView(text("Your home is empty. Find your apps in the Apps tab.",15,ink(0xBB),"sans-serif"));
        } else {
            for (int start=0;start<count;start+=6) {
                LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false); row.setClipToPadding(false); row.setGravity(Gravity.TOP);
                for (int i=start;i<Math.min(start+6,count);i++) {
                    App app=list.get(i); Tile tile=new Tile(app,i);
                    LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(px(132),px(108));
                    if (i>start) tp.leftMargin=px(14.4f);
                    row.addView(tile,tp); tiles.add(tile);
                }
                rows.addView(row,new LinearLayout.LayoutParams(-1,px(112)));
            }
        }
        if(focus){
            // The window's first focus goes to the favourite at once (not to the 3D home, the first focusable in the
            // tree), and the greeting stays: on a cold start this ran half a second later and flipped the title.
            holdGreeting=page.equals("home");
            Tile target=focusTarget();if(target!=null)target.setFocusedByDefault(true);
            root.post(()->{holdGreeting=page.equals("home");if(holdGreeting)showGreeting();focusFirst();});
        }
    }

    private void animatePage(String previous,boolean transition) {
        if(!transition)return;
        int before=previous.equals("home")?0:previous.equals("apps")?1:2;
        int after=page.equals("home")?0:page.equals("apps")?1:2;
        float direction=after>=before?1:-1;
        // Animate real element bounds rather than blending two full-screen textures.
        // This preserves the soft page entrance within a small TV chip's fill-rate budget.
        ArrayList<View> entering=new ArrayList<>();
        for(int i=0;i<content.getChildCount();i++)if(!(content.getChildAt(i) instanceof ScrollView)&&!"scroll-frame".equals(content.getChildAt(i).getTag()))entering.add(content.getChildAt(i));
        if(page.equals("settings")) {
            Object tag=content.getTag();if(tag instanceof ArrayList)for(Object row:(ArrayList<?>)tag)if(row instanceof View)entering.add((View)row);
        } else {
            for(int i=0;i<rows.getChildCount();i++)if(rows.getChildAt(i) instanceof TextView)entering.add(rows.getChildAt(i));
            entering.addAll(tiles);
        }
        for(int i=0;i<entering.size();i++) {
            View view=entering.get(i);float offset=px(16)*direction;
            view.setAlpha(0);view.setTranslationX(offset);
            ObjectAnimator fade=ObjectAnimator.ofFloat(view,View.ALPHA,0,1);fade.setDuration(270);
            ObjectAnimator slide=ObjectAnimator.ofFloat(view,View.TRANSLATION_X,offset,0);slide.setDuration(340);
            AnimatorSet set=new AnimatorSet();set.playTogether(fade,slide);set.setInterpolator(ease);set.setStartDelay(Math.min(i,5)*10);
            pageAnimations.add(set);set.start();
        }
    }

    private Tile focusTarget(){for(Tile tile:tiles)if(tile.app.pkg.equals(selectedPackage))return tile;return tiles.isEmpty()?null:tiles.get(0);}
    private void focusFirst() {
        Tile target=focusTarget();if(target==null)return;
        // Already focused: no focus change will come to use up holdGreeting, and the next move would keep the greeting.
        if(target.hasFocus()){holdGreeting=false;return;}
        target.requestFocus();
    }
    /** Under the greeting: today's date, quietly. */
    private String greetingLine(){
        String season=christmasMode()?season():resting()?"See you next winter":null;
        return season==null?today():today()+"  ·  "+season;
    }
    /** The first day after the season, once: why the snow has gone. */
    private boolean resting(){Calendar c=festiveNow();return christmasSwitch()&&!christmasAlways()&&c.get(Calendar.MONTH)==Calendar.JANUARY&&c.get(Calendar.DAY_OF_MONTH)==8;}
    /** Christmas mode's line under the greeting: a countdown to what this TV celebrates, a wish on the day itself. */
    private String season(){return Season.line(festiveNow(),celebrate(),zone());}
    /** "Hello, <name>" with the name saved in Settings, else the build's greeting: "Hello", or LUMA_GREETING /
     *  .local/greeting.txt (see build.sh). */
    private String welcome(){String name=prefs.getString("name","").trim();return name.isEmpty()?getString(R.string.greeting):"Hello, "+name;}
    /** Settings → Your name: typed with the TV keyboard and kept only in this app's storage on the TV. */
    private void nameEditor(){
        FrameLayout o=openOverlay(0xA6000000);
        FrameLayout panel=new FrameLayout(this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(440),px(232));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
        panel.addView(text("Your name",22,Color.WHITE,"sans-serif-medium"),pos(392,30,24,24));
        panel.addView(text("Home will say Hello and your name. Leave it empty for a plain Hello.",13,0xB3FFFFFF,"sans-serif"),pos(392,20,24,60));
        EditText field=new EditText(this);field.setSingleLine(true);field.setText(prefs.getString("name",""));field.setSelection(field.getText().length());
        field.setHint("Name");field.setHintTextColor(0x66FFFFFF);field.setTextColor(Color.WHITE);field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,px(17));
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});field.setPadding(px(16),0,px(16),0);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE|android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        Runnable ring=()->{GradientDrawable bg=shape(0x1FFFFFFF,12);if(field.hasFocus())bg.setStroke(px(1.5f),Color.WHITE);field.setBackground(bg);};ring.run();
        field.setOnFocusChangeListener((v,f)->{ring.run();if(f)navigationSound(0);});
        panel.addView(field,pos(392,46,24,94));
        Runnable save=()->{prefs.edit().putString("name",field.getText().toString().trim()).apply();
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(field.getWindowToken(),0);
            closeOverlay(false);showPage("settings",false);controlsFocus(1);};
        field.setOnEditorActionListener((v,action,e)->{if(action==android.view.inputmethod.EditorInfo.IME_ACTION_DONE){save.run();return true;}return false;});
        LinearLayout buttons=new LinearLayout(this);buttons.setOrientation(LinearLayout.HORIZONTAL);panel.addView(buttons,pos(392,42,24,166));
        LinearLayout a=new LinearLayout(this),b=new LinearLayout(this);a.setOrientation(LinearLayout.VERTICAL);b.setOrientation(LinearLayout.VERTICAL);
        buttons.addView(a,new LinearLayout.LayoutParams(px(120),-1));LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(px(120),-1);gap.leftMargin=px(10);buttons.addView(b,gap);
        TextView done=(TextView)menuRow(a,"Save",false,save);done.setGravity(Gravity.CENTER);
        TextView clear=(TextView)menuRow(b,"Clear",false,()->{field.setText("");field.requestFocus();});clear.setGravity(Gravity.CENTER);
        root.post(()->{field.requestFocus();((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(field,0);});
    }
    private String greeting(){int h=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);return h<5?"Good night":h<12?"Good morning":h<18?"Good afternoon":"Good evening";}
    private String today(){return new SimpleDateFormat("EEEE, MMMM d",Locale.ENGLISH).format(new Date(now()));}
    private void focusNearestTile(float x){Tile best=nearestTile(x);if(best!=null)best.requestFocus();}
    private Tile nearestTile(float x){
        Tile best=null;float d=Float.MAX_VALUE;int[] l=new int[2];
        for(Tile t:tiles){if(t.index>=6)break;t.getLocationOnScreen(l);float e=Math.abs(l[0]+t.getWidth()/2f-x);if(e<d){d=e;best=t;}}
        if(best!=null){lastDirectionY=1;lastDirectionX=0;}
        return best;
    }
    /** What the Home widgets need from the launcher: sizes, colours, sounds, the hero line and app details. */
    private final WidgetBoard.Host boardHost=new WidgetBoard.Host(){
        public float unit(){return unit;}
        public boolean light(){return light;}
        public boolean motion(){return MainActivity.this.motion();}
        public void step(int index){navigationSound(index);}
        public void open(){sound();}
        public void hero(String key,String title,String detail){holdGreeting=false;homeGreeting=false;setHero(key,title,detail);}
        public View up(){return tabs.get(0);}
        public View down(float x){return nearestTile(x);}
        public void pageChanged(boolean onHouse,int direction){if(board!=null)homePage=board.index;showHouse(onHouse,direction);}
        public View houseEntry(int direction){if(houseWidgets==null)return null;return direction<0||houseWidgets.scenes.isEmpty()?houseWidgets.cover:houseWidgets.scenes.get(0);}
        public void nudgeHouse(int direction){
            if(houseWidgets==null||!motion())return;final HouseWidgets h=houseWidgets;h.animate().cancel();
            h.animate().translationX(direction*px(10)).setDuration(110).setInterpolator(ease).withEndAction(()->h.animate().translationX(0).setDuration(380).setInterpolator(new OvershootInterpolator(1.4f)).start()).start();
        }
        public App app(String pkg){return appIndex.get(pkg);}
        public View art(String pkg){App a=appIndex.get(pkg);return a==null?null:new Art(a);}
        public void launch(String pkg){App a=appIndex.get(pkg);if(a!=null)MainActivity.this.launch(a);else Toast.makeText(MainActivity.this,"This app is not installed.",Toast.LENGTH_SHORT).show();}
        public void start(Intent intent){try{startActivity(intent);overridePendingTransition(0,0);}catch(RuntimeException e){Toast.makeText(MainActivity.this,"This can't be opened on this TV.",Toast.LENGTH_SHORT).show();}}
        public SharedPreferences prefs(){return prefs;}
        public Activity activity(){return MainActivity.this;}
    };
    /** The Smart Home page slides in or out with the widget pages; it polls House Control only while shown. */
    private void showHouse(boolean show,int direction){
        if(houseWidgets==null)return;final HouseWidgets h=houseWidgets;h.animate().cancel();
        if(show){
            // The 3D renderer wakes once the page has landed: resuming WebGL mid-slide cost frames on this stick.
            h.setVisibility(View.VISIBLE);if(!motion())h.setActive(started);else h.postDelayed(()->{if(houseWidgets==h&&board!=null&&board.onHouse())h.setActive(started);},480);
            if(motion()){h.setTranslationX(direction*px(72));h.setAlpha(0);h.animate().translationX(0).alpha(1).setDuration(460).setStartDelay(40).setInterpolator(ease).withLayer().start();}
            else{h.setTranslationX(0);h.setAlpha(1);}
        } else {
            h.setActive(false);
            Runnable hide=()->{if(houseWidgets==h&&board!=null&&!board.onHouse()){h.setVisibility(View.INVISIBLE);h.setTranslationX(0);h.setAlpha(1);}};
            if(motion())h.animate().translationX(-direction*px(56)).alpha(0).setDuration(240).setInterpolator(ease).withLayer().withEndAction(hide).start();else hide.run();
        }
    }
    /** Apps opened from Luma, newest first: Up Next falls back to them without usage access. */
    private void remember(String pkg){
        ArrayList<String> list=new ArrayList<>();list.add(pkg+":"+System.currentTimeMillis());
        for(String e:prefs.getString("recent","").split(","))if(!e.isEmpty()&&!e.startsWith(pkg+":")&&list.size()<12)list.add(e);
        prefs.edit().putString("recent",String.join(",",list)).apply();
    }
    private String sceneDetail(String id){
        String app=sceneApp(id),opens=app.isEmpty()?"":" · Opens "+appLabel(app);
        switch(id){
            case "bright":return "Every light, full brightness"+opens;
            case "cozy":return "Warm, low light for the evening"+opens;
            case "movie":return "Lights down, warm glow behind the TV"+opens;
            case "night":return "Only the bedside lamps"+opens;
            case "away":return "Everything off while you are out"+opens;
            default:return "Set the mood in one press"+opens;
        }
    }
    private void showGreeting() {
        homeGreeting=true;
        if(heroTitle==null || !page.equals("home"))return;
        setHero("@greeting",welcome(),greetingLine());
    }
    /** Cross-fades the hero to a new title and line. */
    private void setHero(String key,String title,String detail){
        if(heroTitle==null||key.equals(heroKey))return;heroKey=key;
        final TextView t=heroTitle,d=heroDescription;t.animate().cancel();d.animate().cancel();
        if(!motion()){t.setText(title);d.setText(detail);t.setAlpha(1);d.setAlpha(1);t.setTranslationY(0);d.setTranslationY(0);return;}
        t.animate().alpha(0).translationY(-px(4)).setDuration(90).withEndAction(()->{
            if(heroTitle!=t||!heroKey.equals(key))return;
            t.setText(title);d.setText(detail);t.setTranslationY(px(8));d.setTranslationY(px(5));d.setAlpha(0);
            t.animate().alpha(1).translationY(0).setDuration(300).setInterpolator(ease).start();
            d.animate().alpha(1).translationY(0).setDuration(360).setStartDelay(30).setInterpolator(ease).start();
        }).start();
        d.animate().alpha(0).setDuration(90).start();
    }
    private void selectApp(App app) {
        selectedPackage=app.pkg;
        if(holdGreeting){holdGreeting=false;return;}
        if(heroTitle==null || !page.equals("home")) return;
        homeGreeting=false;setHero(app.pkg,app.label,app.description);
    }

    private void launch(App app) {
        try {
            Intent intent=getPackageManager().getLeanbackLaunchIntentForPackage(app.pkg);
            if (intent==null) intent=getPackageManager().getLaunchIntentForPackage(app.pkg);
            if (intent==null) throw new ActivityNotFoundException();
            sound(); startActivity(intent);overridePendingTransition(0,0);remember(app.pkg);
        } catch (RuntimeException error) { Toast.makeText(this,"Could not open this app. It may be updating.",Toast.LENGTH_SHORT).show(); discover(); }
    }

    private String sceneApp(String scene){try{JSONObject saved=new JSONObject(prefs.getString("scene_app_packages","{}"));if(saved.has(scene))return saved.optString(scene);}catch(Exception ignored){}return scene.equals("movie")?"com.netflix.ninja":"";}
    private String appLabel(String pkg){if(pkg.isEmpty())return "None";for(App app:apps)if(app.pkg.equals(pkg))return app.label;return pkg;}
    /* ---------- overlays: menus, notices and the wallpaper picker (no stock dialogs) ---------- */
    private View nav(){return (View)tabs.get(0).getParent().getParent();}
    private View tabIndicator;private GradientDrawable tabIndicatorShape;private ValueAnimator tabMove;private int tabColor=0x24FFFFFF;
    private int focusedTab(){for(int i=0;i<tabs.size();i++)if(tabs.get(i).hasFocus())return i;return -1;}
    private int pageTab(){return page.equals("apps")?1:page.equals("settings")?2:0;}
    /** Slides the tab pill under the focused tab (white), or the current page's tab (glass) when focus is elsewhere. */
    private void moveTabIndicator(boolean animate){
        if(tabIndicator==null||tabs.isEmpty())return;
        int focused=focusedTab();
        if(minimalHome()&&focused<0){
            if(tabMove!=null)tabMove.cancel();
            tabIndicator.setVisibility(View.INVISIBLE);
            for(View tab:tabs)((TextView)tab).setTextColor(ink(0xD9));
            return;
        }
        tabIndicator.setVisibility(View.VISIBLE);
        int index=focused>=0?focused:pageTab();View target=tabs.get(index),row=(View)target.getParent();
        if(target.getWidth()==0){target.post(()->moveTabIndicator(false));return;}
        final float fromX=tabIndicator.getTranslationX(),toX=row.getLeft()+target.getLeft()-((View)row.getParent()).getPaddingLeft();
        final int fromW=tabIndicator.getLayoutParams().width,toW=target.getWidth(),fromColor=tabColor,toColor=focused>=0?(light?0xFF1D1D1F:0xF5FFFFFF):(light?0xE6FFFFFF:0x24FFFFFF);
        final int[] fromText=new int[tabs.size()],toText=new int[tabs.size()];
        for(int i=0;i<tabs.size();i++){fromText[i]=((TextView)tabs.get(i)).getCurrentTextColor();toText[i]=i==focused?(light?Color.WHITE:0xFF17202B):ink(i==pageTab()?0xFF:0xA6);}
        if(tabMove!=null)tabMove.cancel();
        ArgbEvaluator argb=new ArgbEvaluator();
        ValueAnimator.AnimatorUpdateListener step=a->{float f=(float)a.getAnimatedValue();
            tabIndicator.setTranslationX(fromX+(toX-fromX)*f);ViewGroup.LayoutParams lp=tabIndicator.getLayoutParams();lp.width=Math.round(fromW+(toW-fromW)*f);tabIndicator.setLayoutParams(lp);
            tabColor=(int)argb.evaluate(f,fromColor,toColor);tabIndicatorShape.setColor(tabColor);
            float t=Math.max(0,Math.min(1,(f-.12f)/.3f)); // text flips quickly, so it never matches the pill mid-way
            for(int i=0;i<tabs.size();i++)((TextView)tabs.get(i)).setTextColor((int)argb.evaluate(t,fromText[i],toText[i]));};
        tabMove=ValueAnimator.ofFloat(0,1);tabMove.addUpdateListener(step);
        if(!animate||!motion()||fromW==0){tabMove.setDuration(0);}else{tabMove.setDuration(280);tabMove.setInterpolator(ease);}
        tabMove.start();
    }
    private FrameLayout overlay;private View overlayReturn;private Runnable overlayCancel;
    private void closeOverlay(boolean cancelled){
        if(overlay==null)return;final FrameLayout o=overlay;overlay=null;Runnable c=overlayCancel;overlayCancel=null;if(cancelled&&c!=null)c.run();
        syncSnowfall();
        trapFocus(false);
        // A fade's end action is skipped when the animation is cancelled, which left the picker stuck over Home:
        // the closing overlay takes no focus, and is removed on a timer, not by the animation.
        o.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);o.animate().cancel();
        if(motion()){o.animate().alpha(0).setDuration(180).start();root.postDelayed(()->root.removeView(o),200);}else root.removeView(o);
        if(overlayReturn!=null){View r=overlayReturn;overlayReturn=null;root.post(r::requestFocus);}
        if(!page.equals("settings"))renderAppShelf(false);
    }
    private void trapFocus(boolean on){int mode=on?ViewGroup.FOCUS_BLOCK_DESCENDANTS:ViewGroup.FOCUS_BEFORE_DESCENDANTS;content.setDescendantFocusability(mode);((ViewGroup)nav()).setDescendantFocusability(mode);}
    private FrameLayout openOverlay(int scrim){
        // One overlay replacing another (About → Support) keeps the original place to return to.
        View back=overlay!=null?overlayReturn:getCurrentFocus();overlayReturn=null;closeOverlay(false);overlayReturn=back;
        trapFocus(true); // the page and tabs behind a dialog take no focus while it is open
        overlay=new FrameLayout(this);overlay.setBackgroundColor(scrim);overlay.setClipChildren(false);overlay.setTranslationZ(px(120));
        root.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        syncSnowfall();
        if(motion()){overlay.setAlpha(0);overlay.animate().alpha(1).setDuration(220).setInterpolator(ease).start();}
        return overlay;
    }
    private TextView menuRow(LinearLayout list,String label,boolean checked,Runnable action){
        TextView row=text(label,15,Color.WHITE,"sans-serif-medium");row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(px(18),0,px(18),0);
        row.setSingleLine(true);row.setEllipsize(android.text.TextUtils.TruncateAt.END);row.setFocusable(true);row.setFocusableInTouchMode(true);row.setSoundEffectsEnabled(false);
        if(checked)row.setCompoundDrawablePadding(px(8));
        Runnable paint=()->{boolean f=row.hasFocus();row.setBackground(f?shape(0xF7FFFFFF,12):null);row.setTextColor(f?0xFF111827:Color.WHITE);row.setText((checked?"✓  ":"")+label);};
        paint.run();
        row.setOnFocusChangeListener((v,f)->{paint.run();row.animate().cancel();if(motion())row.animate().scaleX(f?1.02f:1).scaleY(f?1.02f:1).setDuration(240).setInterpolator(ease).start();if(f)navigationSound(list.indexOfChild(row));});
        row.setOnClickListener(v->{sound();action.run();});
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,px(42));lp.bottomMargin=px(4);list.addView(row,lp);return row;
    }
    /** A centred glass menu. pick receives the chosen index. */
    private void menu(String title,String[] items,int checked,java.util.function.IntConsumer pick){
        FrameLayout o=openOverlay(0xA6000000);
        FrameLayout panel=new FrameLayout(this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));
        int rows=Math.min(items.length,7);float h=74+rows*46+18;
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(400),px(h));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
        TextView t=text(title,20,Color.WHITE,"sans-serif-medium");t.setSingleLine(true);t.setEllipsize(android.text.TextUtils.TruncateAt.END);panel.addView(t,pos(352,28,24,24));
        ScrollView sv=new ScrollView(this);sv.setVerticalScrollBarEnabled(false);sv.setClipToPadding(false);sv.setPadding(px(10),0,px(10),0);
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(px(4),px(4),px(4),px(10));list.setClipToPadding(false);list.setClipChildren(false);sv.addView(list);
        panel.addView(sv,pos(400,h-66,0,62));
        View first=null;
        for(int i=0;i<items.length;i++){final int index=i;View r=menuRow(list,items[i],i==checked,()->{closeOverlay(false);pick.accept(index);});if(i==Math.max(0,checked)||first==null&&i==0)first=r;}
        if(motion()){panel.setScaleX(.96f);panel.setScaleY(.96f);panel.animate().scaleX(1).scaleY(1).setDuration(360).setInterpolator(spring).start();}
        final View focus=first;root.post(()->{if(focus!=null)focus.requestFocus();});
    }
    private void notice(String title,String message){
        FrameLayout o=openOverlay(0xA6000000);
        FrameLayout panel=new FrameLayout(this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(440),px(260));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
        panel.addView(text(title,22,Color.WHITE,"sans-serif-medium"),pos(392,30,24,26));
        TextView body=text(message,14,0xC7FFFFFF,"sans-serif");body.setLineSpacing(px(5),1);panel.addView(body,pos(392,140,24,66));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);panel.addView(list,pos(140,42,286,200));
        View done=menuRow(list,"Done",false,()->closeOverlay(false));((TextView)done).setGravity(Gravity.CENTER);root.post(done::requestFocus);
    }
    /** Full-screen wallpaper picker: moving between thumbnails previews each wallpaper live. With holiday=true it
     *  lists Christmas mode's pictures, Automatic first. */
    private void wallpaperPicker(boolean holiday){
        final int count=holiday?HOLIDAYS.length+1:WALLPAPERS.length;
        final int saved=holiday?holidayChoice()+1:wallpaperStyle();
        final int settingsRow=holiday?holidayRow:0;
        FrameLayout o=openOverlay(Color.TRANSPARENT);
        holidayPicking=holiday;
        Runnable restore=()->{content.animate().alpha(1).setDuration(260).start();nav().animate().alpha(1).setDuration(260).start();sceneryShade.animate().alpha(1).setDuration(260).start();};
        overlayCancel=()->{holidayPicking=false;wallpaper.update();restore.run();syncSnowfall();};
        content.animate().alpha(0).setDuration(240).start();nav().animate().alpha(0).setDuration(240).start();sceneryShade.animate().alpha(0).setDuration(300).start();
        View fade=new View(this);fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x00000000,0x99000000,0xE6000000}));o.addView(fade,pos(960,260,0,280));
        java.util.function.IntFunction<String> title=i->holiday?(i==0?"Automatic":HOLIDAYS[i-1].name):WALLPAPERS[i];
        java.util.function.IntUnaryOperator style=i->holiday?(i==0?HOLIDAY+automaticHoliday():HOLIDAY+i-1):i;
        TextView name=text(title.apply(saved),34,Color.WHITE,"sans-serif-medium");name.setLetterSpacing(-.02f);name.setShadowLayer(px(10),0,px(1),0x66000000);o.addView(name,pos(700,44,48,338));
        String defaultHint="OK to choose  ·  Back to keep the current one";
        TextView hint=text(defaultHint,13,0xB3FFFFFF,"sans-serif");hint.setSingleLine(true);o.addView(hint,pos(800,20,49,386));
        HorizontalScrollView strip=new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);strip.setOverScrollMode(View.OVER_SCROLL_NEVER);
        strip.setFocusable(false);strip.setFillViewport(false);o.addView(strip,pos(874,88,43,415));
        LinearLayout row=new LinearLayout(this);row.setClipChildren(false);row.setClipToPadding(false);
        row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(px(10),0,px(10),0);
        strip.addView(row,new HorizontalScrollView.LayoutParams(-2,-1));
        ArrayList<View> cells=new ArrayList<>();
        for(int i=0;i<count;i++){
            final int index=i;
            FrameLayout cell=new FrameLayout(this);cell.setFocusable(true);cell.setFocusableInTouchMode(true);cell.setSoundEffectsEnabled(false);cell.setClipToOutline(true);
            cell.setContentDescription(title.apply(i));cell.setSelected(i==saved);
            cell.setBackground(shape(0xFF101521,12));
            ImageView img=new ImageView(this);img.setScaleType(ImageView.ScaleType.CENTER_CROP);img.setImageResource(wallpaperThumb(style.applyAsInt(i)));cell.addView(img,new FrameLayout.LayoutParams(-1,-1));
            if(holiday&&i==0){
                // Automatic shows today's picture under a frosted label.
                View veil=new View(this);veil.setBackgroundColor(0x73000000);cell.addView(veil,new FrameLayout.LayoutParams(-1,-1));
                TextView auto=text("Auto",13,Color.WHITE,"sans-serif-medium");auto.setGravity(Gravity.CENTER);cell.addView(auto,new FrameLayout.LayoutParams(-1,-1));
            }
            GradientDrawable ring=shape(Color.TRANSPARENT,12);ring.setStroke(px(1.5f),i==saved?0xCCFFFFFF:0x33FFFFFF);cell.setForeground(ring);
            cell.setOnFocusChangeListener((v,f)->{
                GradientDrawable r=shape(Color.TRANSPARENT,12);r.setStroke(px(f?2:1.5f),f?Color.WHITE:index==saved?0xCCFFFFFF:0x33FFFFFF);cell.setForeground(r);cell.setElevation(px(f?18:2));
                cell.animate().cancel();float s=f?1.16f:1;if(motion())cell.animate().scaleX(s).scaleY(s).translationY(f?-px(4):0).setDuration(420).setInterpolator(spring).start();else{cell.setScaleX(s);cell.setScaleY(s);}
                if(f){name.setText(title.apply(index));wallpaper.show(style.applyAsInt(index));navigationSound(index);
                    hint.setText(holiday&&index==0?"Today: "+HOLIDAYS[automaticHoliday()].name+"  ·  Matches your Home layout, a new picture every day":defaultHint);
                    strip.scrollTo(cell.getLeft()+cell.getWidth()/2-strip.getWidth()/2,0);}
            });
            cell.setOnKeyListener((v,key,event)->{
                if(event.getAction()!=KeyEvent.ACTION_DOWN||(key!=KeyEvent.KEYCODE_DPAD_LEFT&&key!=KeyEvent.KEYCODE_DPAD_RIGHT))return false;
                int next=index+(key==KeyEvent.KEYCODE_DPAD_RIGHT?1:-1);
                if(next>=0&&next<cells.size())cells.get(next).requestFocus();
                return true;
            });
            cell.setOnClickListener(v->{sound();
                if(holiday)prefs.edit().putInt(HOLIDAY_WALLPAPER,index==0?AUTOMATIC:index-1).apply();else prefs.edit().putInt("wallpaper",index).apply();
                holidayPicking=false;overlayCancel=null;closeOverlay(false);restore.run();showPage("settings",false);controlsFocus(settingsRow);});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(px(96),px(54));
            if(i>0)lp.leftMargin=px(9);
            row.addView(cell,lp);cells.add(cell);
        }
        root.post(()->cells.get(saved).requestFocus());
    }

    /** Non-comment lines of a res/raw text file, split on "|". */
    private ArrayList<String[]> rawLines(int id){
        ArrayList<String[]> out=new ArrayList<>();
        try(java.io.BufferedReader r=new java.io.BufferedReader(new java.io.InputStreamReader(getResources().openRawResource(id),java.nio.charset.StandardCharsets.UTF_8))){
            String line;while((line=r.readLine())!=null){line=line.trim();if(!line.isEmpty()&&!line.startsWith("#"))out.add(line.split("\\s*\\|\\s*",-1));}
        }catch(java.io.IOException ignored){}
        return out;
    }
    private String about(String key){for(String[] l:rawLines(R.raw.about))if(l[0].startsWith(key+"="))return l[0].substring(key.length()+1);return "";}
    private String version(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(PackageManager.NameNotFoundException e){return "";}}
    private ImageView qr(String name){ImageView img=new ImageView(this);img.setScaleType(ImageView.ScaleType.FIT_CENTER);img.setBackground(shape(Color.WHITE,12));img.setPadding(px(5),px(5),px(5),px(5));
        int id=getResources().getIdentifier(name,"drawable",getPackageName());if(id!=0)img.setImageResource(id);return img;}
    /** Credits, links and a QR code to the source. */
    private void aboutScreen(){
        FrameLayout o=openOverlay(0xA6000000);
        FrameLayout panel=new FrameLayout(this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(600),px(330));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
        panel.addView(text("Luma TV",26,Color.WHITE,"sans-serif-medium"),pos(380,34,26,24));
        panel.addView(text("Version "+version(),13,0x99FFFFFF,"sans-serif"),pos(380,18,27,62));
        TextView body=text("A calm home screen for Android TV. No ads, no sponsored rows, no tracking: your settings stay on this TV. Hold OK on an app to organise your Home.",13,0xC7FFFFFF,"sans-serif");body.setLineSpacing(px(4),1);panel.addView(body,pos(380,66,27,94));
        panel.addView(text("Made by "+about("author"),15,Color.WHITE,"sans-serif-medium"),pos(380,22,27,172));
        String links=about("x").replaceFirst("^https?://","")+"\n"+about("github").replaceFirst("^https?://","");
        TextView link=text(links,12,0xB3FFFFFF,"sans-serif");link.setLineSpacing(px(4),1);panel.addView(link,pos(380,40,27,198));
        panel.addView(qr("qr_source"),pos(150,150,426,28));
        TextView caption=text("Source code",12,0x99FFFFFF,"sans-serif");caption.setGravity(Gravity.CENTER);panel.addView(caption,pos(150,18,426,184));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.HORIZONTAL);panel.addView(list,pos(400,42,26,262));
        LinearLayout a=new LinearLayout(this),b=new LinearLayout(this);a.setOrientation(LinearLayout.VERTICAL);b.setOrientation(LinearLayout.VERTICAL);
        list.addView(a,new LinearLayout.LayoutParams(px(200),-1));LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(px(110),-1);gap.leftMargin=px(10);list.addView(b,gap);
        menuRow(a,"Support the author",false,this::supportScreen);View done=menuRow(b,"Done",false,()->closeOverlay(false));((TextView)done).setGravity(Gravity.CENTER);
        root.post(done::requestFocus);
    }
    /** Crypto tips: a QR code per coin from res/raw/support.txt (drawn by tools/support-qr.sh). */
    private void supportScreen(){
        FrameLayout o=openOverlay(0xF20B0B0D);
        TextView title=text("Support the author",30,Color.WHITE,"sans-serif-medium");title.setLetterSpacing(-.02f);o.addView(title,pos(700,40,48,38));
        TextView body=text("Luma is free and has no ads. If it earned a place on your TV, a tip in crypto helps it grow. Scan a code with your phone's wallet, and send each coin only over the network named on its card.",13,0xC7FFFFFF,"sans-serif");
        body.setLineSpacing(px(4),1);o.addView(body,pos(760,44,48,84));
        ArrayList<String[]> coins=rawLines(R.raw.support);int n=Math.max(1,Math.min(4,coins.size()));float w=(864-(n-1)*16)/(float)n;
        for(int i=0;i<Math.min(4,coins.size());i++){String[] c=coins.get(i);
            FrameLayout card=new FrameLayout(this);card.setBackground(shape(0x1AFFFFFF,18));o.addView(card,pos(w,322,48+i*(w+16),146));
            TextView name=text(c[0],14,Color.WHITE,"sans-serif-medium");name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);card.addView(name,pos(w-28,20,14,14));
            TextView note=text(c.length>1?c[1]:"",10.5f,0x99FFFFFF,"sans-serif");note.setMaxLines(2);card.addView(note,pos(w-28,30,14,37));
            float side=Math.min(w-40,170);card.addView(qr("qr_"+i),pos(side,side,(w-side)/2,74));
            TextView address=text(c.length>2?c[2]:"",10,0xD9FFFFFF,"monospace");address.setGravity(Gravity.CENTER);address.setLineSpacing(px(2),1);card.addView(address,pos(w-24,58,12,82+side));
        }
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);o.addView(list,pos(140,42,410,482));
        View done=menuRow(list,"Done",false,()->closeOverlay(false));((TextView)done).setGravity(Gravity.CENTER);root.post(done::requestFocus);
    }
    // Stock launchers that luma.sh may have switched off to let Luma be the home screen.
    static final String[] STOCK_HOMES={"com.google.android.tvlauncher","com.google.android.apps.tv.launcherx","com.google.android.leanbacklauncher"};
    private Intent homeIntent(){return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);}
    private boolean lumaIsHome(){ResolveInfo r=getPackageManager().resolveActivity(homeIntent(),PackageManager.MATCH_DEFAULT_ONLY);return r!=null&&r.activityInfo!=null&&getPackageName().equals(r.activityInfo.packageName);}
    private void homeScreen(){
        if(!lumaIsHome()){notice("Home screen","To make Luma your home screen, run  ./luma.sh home  on a computer with this TV on the same Wi-Fi. Some TVs also offer it in Settings → Apps → Default apps.");return;}
        menu("Home screen",new String[]{"Keep Luma","Return to the TV's home screen"},0,choice->{if(choice==1)restoreHome();});
    }
    /** Hands Home back to the TV's own launcher. A launcher switched off over ADB can only be switched on over ADB. */
    private void restoreHome(){
        PackageManager pm=getPackageManager();boolean off=false;
        for(String pkg:STOCK_HOMES)try{int state=pm.getApplicationEnabledSetting(pkg);off|=state==PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER||state==PackageManager.COMPONENT_ENABLED_STATE_DISABLED;}catch(IllegalArgumentException notInstalled){}
        ResolveInfo other=null;
        for(ResolveInfo r:pm.queryIntentActivities(homeIntent(),0)){String pkg=r.activityInfo.packageName;if(pkg.equals(getPackageName())||pkg.equals("com.android.tv.settings")||pkg.contains("setupwraith")||pkg.contains("provision"))continue;if(other==null||r.priority>other.priority)other=r;}
        if(off||other==null){notice("Return to the TV's home screen","Your TV's own home screen was switched off from a computer so that Luma could replace it. Only a computer can switch it back on: run  ./luma.sh restore  in the Luma folder, with this TV on the same Wi-Fi.");return;}
        pm.clearPackagePreferredActivities(getPackageName());
        startActivity(homeIntent().setComponent(new ComponentName(other.activityInfo.packageName,other.activityInfo.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    private void sceneApps(){
        if(!house){notice("Scene apps","Scenes come from House Control TV. Install it to control your lights from Home.");return;}
        JSONArray scenes=lastHome==null?null:lastHome.optJSONObject("plan").optJSONArray("scenes");
        if(scenes==null||scenes.length()==0){notice("Scene apps","Open Home once so Luma can load your scenes from House Control.");return;}
        ArrayList<String> ids=new ArrayList<>(),names=new ArrayList<>();for(int i=0;i<scenes.length();i++){JSONObject scene=scenes.optJSONObject(i);ids.add(scene.optString("id"));names.add(scene.optString("name")+"   →   "+appLabel(sceneApp(scene.optString("id"))));}
        menu("Open an app after a scene",names.toArray(new String[0]),-1,index->{
            ArrayList<String> labels=new ArrayList<>();labels.add("None — stay on Home");int current=0;String chosen=sceneApp(ids.get(index));
            for(int i=0;i<apps.size();i++){labels.add(apps.get(i).label);if(apps.get(i).pkg.equals(chosen))current=i+1;}
            menu("After "+scenes.optJSONObject(index).optString("name"),labels.toArray(new String[0]),current,choice->{
                try{JSONObject saved=new JSONObject(prefs.getString("scene_app_packages","{}"));saved.put(ids.get(index),choice==0?"":apps.get(choice-1).pkg);prefs.edit().putString("scene_app_packages",saved.toString()).apply();}catch(Exception ignored){}
                root.post(this::sceneApps);
            });
        });
    }
    /** true when the scene opens an app: the 3D card becomes the screen and flies into the modelled TV. */
    private boolean sceneApplied(String id){
        String pkg=sceneApp(id);if(pkg.isEmpty()||sceneTransition)return false;App target=null;for(App app:apps)if(app.pkg.equals(pkg))target=app;
        if(target==null){Toast.makeText(this,"The scene app is not installed.",Toast.LENGTH_SHORT).show();return false;}
        final App selected=target;if(!motion()||houseWidgets==null||!houseWidgets.canAnimatePortal()){launch(selected);return false;}
        sceneTransition=true;content.setTranslationZ(px(40));
        sceneVeil=new View(this);sceneVeil.setBackgroundColor(Color.BLACK);sceneVeil.setAlpha(0);sceneVeil.setFocusable(true);sceneVeil.setFocusableInTouchMode(true);sceneVeil.setOnKeyListener((v,k,e)->true);sceneVeil.setTranslationZ(px(200));root.addView(sceneVeil,new FrameLayout.LayoutParams(-1,-1));sceneVeil.requestFocus();
        final int flight=1500;
        wallpaper.pauseAmbient();
        hero.animate().alpha(0).translationY(-px(6)).setDuration(360).setInterpolator(ease).withLayer().start();
        for(Tile t:tiles)t.animate().alpha(0).translationY(px(14)).setDuration(420).setInterpolator(ease).withLayer().start();
        nav().animate().alpha(0).setDuration(320).withLayer().start();
        if(clock!=null)clock.animate().alpha(0).setDuration(320).start();
        brand.animate().alpha(0).setDuration(320).start();
        if(board!=null)board.dots.animate().alpha(0).setDuration(260).start();
        houseWidgets.fadeControls(260);houseWidgets.portalToTV(flight);
        sceneVeil.animate().alpha(1).setStartDelay(flight-420).setDuration(420).setInterpolator(new PathInterpolator(.5f,0f,1f,1f)).start();
        // Delays follow the system animation scale, like the animations themselves.
        handler.postDelayed(()->{if(sceneTransition&&started)launch(selected);},Math.round((flight+40)*Math.max(.01f,ValueAnimator.getDurationScale())));
        return true;
    }
    private void resetSceneTransition(){
        sceneTransition=false;if(sceneVeil!=null){sceneVeil.animate().cancel();root.removeView(sceneVeil);sceneVeil=null;}if(content!=null)content.setTranslationZ(0);if(hero!=null){hero.animate().cancel();hero.setAlpha(1);hero.setTranslationY(0);}nav().animate().cancel();nav().setAlpha(1);if(clock!=null){clock.animate().cancel();clock.setAlpha(1);}if(brand!=null){brand.animate().cancel();brand.setAlpha(1);}if(sceneryShade!=null){sceneryShade.animate().cancel();sceneryShade.setAlpha(page.equals("settings")?1:0);}for(Tile t:tiles){t.animate().cancel();t.setAlpha(1);t.setTranslationY(0);}if(board!=null){board.dots.animate().cancel();board.dots.setAlpha(1);}if(houseWidgets!=null)houseWidgets.resetPortal();
    }

    private void appMenu(App app) {
        Set<String> hidden=new HashSet<>(prefs.getStringSet("hidden",Collections.emptySet()));
        String[] choices=new String[]{"Open","Move to first position","Move left","Move right",hidden.contains(app.pkg)?"Show on Home":"Hide from Home","App info"};
        menu(app.label,choices,-1,index-> {
            if (index==0) { launch(app); return; }
            if (index==5) { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:"+app.pkg))); return; }
            ArrayList<String> ids=order(); int current=ids.indexOf(app.pkg);
            if (index==1) { ids.remove(app.pkg); ids.add(0,app.pkg); hidden.remove(app.pkg); }
            if (index==2 && current>0) Collections.swap(ids,current,current-1);
            if (index==3 && current<ids.size()-1) Collections.swap(ids,current,current+1);
            if (index==4) { if (hidden.contains(app.pkg)) hidden.remove(app.pkg); else hidden.add(app.pkg); }
            prefs.edit().putString("order",String.join(",",ids)).putStringSet("hidden",hidden).apply();
            saveHomeArt();
            selectedPackage=app.pkg;showPage(page,true);
        });
    }

    /* ---------- Phone remote ---------- */
    private FrameLayout remoteBadge;private TextView remoteCaption;private View remoteDot;private String remoteBadgeUrl;private boolean remoteAccess;
    /** Remote tells us phones connected or left, or the server started or stopped. */
    private void remoteChanged(){
        if(page.equals("home"))syncRemoteBadge();
        // The arrows' row follows the connection as it starts, waits for the TV's prompt and runs.
        if(page.equals("settings")&&keysOption instanceof FrameLayout&&keysOption.isAttachedToWindow()){
            View d=((FrameLayout)keysOption).getChildAt(1);if(d instanceof TextView){String v=keysState();((TextView)d).setText(v+(v.isEmpty()?"›":"   ›"));}
            if(keysOption.hasFocus())keysPreview();
        }
    }
    private View keysOption;
    private String keysState(){
        Adb adb=Adb.get(this);
        switch(adb.state()){
            case READY:return "On";
            case CONNECTING:return "Starting…";
            case CONFIRM:return "Confirm on TV";
            default:return adb.approved()?"Ready":"Set up";
        }
    }
    private static boolean debugging(Context c){return Settings.Global.getInt(c.getContentResolver(),Settings.Global.ADB_ENABLED,0)==1;}
    private void keysPreview(){
        Adb adb=Adb.get(this);String body;
        switch(adb.state()){
            case READY:body="On. The phone's arrows, OK and two-finger scrolling press real keys and touches in every app.";break;
            case CONFIRM:body="The TV is asking to allow debugging from Luma. Check Always allow, then choose Allow.";break;
            case UNAVAILABLE:body="This TV doesn't accept debugging over its network. Turn on USB debugging (and Network debugging, where the TV has it) in Developer options.";break;
            case DENIED:body="The TV didn't allow it. Select to ask again, then choose Allow.";break;
            default:body=adb.approved()?"Set up. It starts by itself when a phone connects.":"Makes the phone's arrows and OK work in every app, YouTube included. Uses the TV's USB debugging; the TV asks once.";
        }
        preview(0,"Arrows and OK",body);
    }
    /** Starts Luma's debug connection; where USB debugging is off, says how to turn it on. */
    private void allowKeys(){
        if(debugging(this)){Adb.get(this).start();return;}
        FrameLayout o=openOverlay(0xA6000000);
        FrameLayout panel=new FrameLayout(this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(460),px(288));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
        panel.addView(text("Turn on USB debugging",22,Color.WHITE,"sans-serif-medium"),pos(412,30,24,26));
        TextView body=text("In Settings → Device Preferences → About, select Build seven times. Then in Device Preferences → Developer options, turn on USB debugging. Come back here and select Arrows and OK; the TV asks once whether to allow Luma.",14,0xC7FFFFFF,"sans-serif");
        body.setSingleLine(false);body.setLineSpacing(px(5),1);panel.addView(body,pos(412,150,24,68));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.HORIZONTAL);panel.addView(list,pos(412,42,24,224));
        LinearLayout a=new LinearLayout(this),b=new LinearLayout(this);a.setOrientation(LinearLayout.VERTICAL);b.setOrientation(LinearLayout.VERTICAL);
        list.addView(a,new LinearLayout.LayoutParams(px(250),-1));LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(px(150),-1);gap.leftMargin=px(12);list.addView(b,gap);
        View go=menuRow(a,"Open Settings",false,()->{closeOverlay(false);try{startActivity(new Intent(Settings.ACTION_SETTINGS));}catch(RuntimeException ignored){}});((TextView)go).setGravity(Gravity.CENTER);
        View later=menuRow(b,"Not now",false,()->closeOverlay(false));((TextView)later).setGravity(Gravity.CENTER);
        root.post(go::requestFocus);
    }
    /** The code in Home's top-right corner, under the clock: a phone that scans it becomes a remote. */
    private void syncRemoteBadge(){
        Remote r=Remote.get(this);
        String url=r.enabled()&&prefs.getBoolean(Remote.ON_HOME,true)?(Promo.on?Remote.PROMO_URL:r.url()):null;
        if(url==null||!url.equals(remoteBadgeUrl)){
            if(remoteBadge!=null){content.removeView(remoteBadge);remoteBadge=null;}
            remoteBadgeUrl=url;if(url==null)return;
            FrameLayout card=new FrameLayout(this){@Override public boolean hasOverlappingRendering(){return false;}};
            GradientDrawable bg=shape(light?0x8CFFFFFF:0x1FFFFFFF,18);bg.setStroke(Math.max(1,px(.8f)),light?0x14000000:0x1FFFFFFF);card.setBackground(bg);
            ImageView code=new ImageView(this);code.setImageBitmap(Remote.art(url,px(72)));card.addView(code,pos(72,72,8,8));
            // The caption and, while a phone is connected, a green dot before it, centred together under the code.
            LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER);
            remoteDot=new View(this);remoteDot.setBackground(shape(0xFF30D158,3));LinearLayout.LayoutParams dot=new LinearLayout.LayoutParams(px(6),px(6));dot.rightMargin=px(5);line.addView(remoteDot,dot);
            remoteCaption=text("Phone remote",10.5f,ink(0xD9),"sans-serif-medium");line.addView(remoteCaption,new LinearLayout.LayoutParams(-2,-2));
            card.addView(line,pos(88,14,0,85));
            content.addView(card,pos(88,106,824,74));remoteBadge=card;
            if(motion()&&revealed){card.setAlpha(0);card.animate().alpha(1).setDuration(400).setInterpolator(ease).start();}
        }
        boolean connected=r.phones()>0;
        remoteCaption.setText(connected?"Connected":"Phone remote");
        remoteDot.setVisibility(connected?View.VISIBLE:View.GONE);
    }
    private void remotePreview(){
        Remote r=Remote.get(this);String url=r.enabled()?(Promo.on?Remote.PROMO_URL:r.url()):null;
        String body="Scan the code with your phone's camera: a touchpad, a keyboard, volume and your apps, in any app on the TV. Only on this Wi-Fi.";
        if(url==null){preview(0,"Phone remote",r.enabled()?"Connect the TV to Wi-Fi to use your phone as a remote.":body);return;}
        if(previewImage==null)return;
        previewImage.setImageBitmap(Remote.poster(url,px(352),px(198)));previewImage.setAlpha(1f);
        previewTitle.setText("Phone remote");previewBody.setText(body+"\n"+(Promo.on?Remote.PROMO_ADDRESS:r.address()));
    }
    /** Asks for the accessibility service that moves the pointer, and opens the TV's Accessibility settings. */
    private void allowPointer(){
        if(RemoteControl.enabled(this)){openAccessibility();return;}
        FrameLayout o=openOverlay(0xA6000000);
        FrameLayout panel=new FrameLayout(this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(460),px(268));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
        panel.addView(text("Allow pointer and typing",22,Color.WHITE,"sans-serif-medium"),pos(412,30,24,26));
        TextView body=text("Your phone's touchpad and keyboard need one permission. In Settings → Device Preferences → Accessibility, choose Luma Phone Remote and turn it on.\n\nVolume, playback and your apps work without it.",14,0xC7FFFFFF,"sans-serif");
        body.setSingleLine(false);body.setLineSpacing(px(5),1);panel.addView(body,pos(412,130,24,68));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.HORIZONTAL);panel.addView(list,pos(412,42,24,204));
        LinearLayout a=new LinearLayout(this),b=new LinearLayout(this);a.setOrientation(LinearLayout.VERTICAL);b.setOrientation(LinearLayout.VERTICAL);
        list.addView(a,new LinearLayout.LayoutParams(px(250),-1));LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(px(150),-1);gap.leftMargin=px(12);list.addView(b,gap);
        View go=menuRow(a,"Open Settings",false,()->{closeOverlay(false);openAccessibility();});((TextView)go).setGravity(Gravity.CENTER);
        View later=menuRow(b,"Not now",false,()->closeOverlay(false));((TextView)later).setGravity(Gravity.CENTER);
        root.post(go::requestFocus);
    }
    /** The TV's Accessibility page, or its main Settings where it has no link of its own: on the Xiaomi stick the
     *  action reaches only a stub ("no app can do this") and its TV link closes at once. The dialog names the path. */
    private void openAccessibility(){
        for(String action:new String[]{Settings.ACTION_ACCESSIBILITY_SETTINGS,Settings.ACTION_SETTINGS}){
            Intent intent=new Intent(action);ResolveInfo r=getPackageManager().resolveActivity(intent,PackageManager.MATCH_DEFAULT_ONLY);
            if(r==null||r.activityInfo==null||r.activityInfo.packageName.contains("frameworkpackagestubs"))continue;
            try{startActivity(intent);return;}catch(RuntimeException ignored){}
        }
    }
    /* ---------- Settings ---------- */
    private ImageView previewImage;private TextView previewTitle,previewBody;
    private void preview(int thumb,String title,String body){
        if(previewImage==null)return;
        if(thumb!=0){previewImage.setImageResource(thumb);previewImage.setAlpha(1f);}else previewImage.setAlpha(.35f);
        previewTitle.setText(title);previewBody.setText(body);
    }
    private void settings(boolean focus) {
        TextView title=text("Settings",42,ink(0xFF),"sans-serif-medium"); title.setLetterSpacing(-.035f); shadow(title,10);
        content.addView(title,pos(450,52,48,84));
        // The list scrolls itself (reveal): the stock ScrollView stops a focused row flush with its edge, where the
        // row's lift and shadow were cut off. Rows scroll away under a soft edge, not over the title.
        ScrollView sv=new ScrollView(this){@Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect){return 0;}};
        sv.setVerticalScrollBarEnabled(false); sv.setClipToPadding(false); sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setVerticalFadingEdgeEnabled(true); sv.setFadingEdgeLength(px(40));
        // No padding on the ScrollView itself: Android fades only the area inside a view's padding, which left the
        // shadow outside it unfaded, as a visible rectangle. The room for the focus lift is the list's padding.
        LinearLayout list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); list.setPadding(px(22),px(12),px(22),px(48)); list.setClipChildren(false); list.setClipToPadding(false);
        sv.addView(list);settingsScroll=sv;
        FrameLayout frame=new FrameLayout(this); frame.setTag("scroll-frame"); frame.addView(sv,new FrameLayout.LayoutParams(-1,-1)); content.addView(frame,pos(520,400,26,138));
        // live preview on the right
        FrameLayout card=new FrameLayout(this);card.setBackground(shape(glass(),22));card.setClipToOutline(true);
        previewImage=new ImageView(this);previewImage.setScaleType(ImageView.ScaleType.CENTER_CROP);card.addView(previewImage,pos(352,198,0,0));
        previewTitle=text("",19,ink(0xFF),"sans-serif-medium");card.addView(previewTitle,pos(320,26,18,214));
        previewBody=text("",13,ink(0xC2),"sans-serif");previewBody.setLineSpacing(px(4),1);card.addView(previewBody,pos(316,80,18,246));
        content.addView(card,pos(352,330,560,150));
        int wp=wallpaperStyle();
        ArrayList<View> controls=new ArrayList<>();
        caption(list,"Appearance",true);
        controls.add(option(list,"Wallpaper",()->WALLPAPERS[wallpaperStyle()],null,()->wallpaperPicker(false),
            ()->preview(THUMBS[wallpaperStyle()],WALLPAPERS[wallpaperStyle()],christmasMode()?"Your everyday wallpaper. While Christmas mode is on, Home shows a holiday picture instead, and this one returns when it ends.":WALLPAPER_DESCRIPTION)));
        controls.add(option(list,"Your name",()->{String n=prefs.getString("name","").trim();return n.isEmpty()?"Add":n;},null,this::nameEditor,
            ()->preview(0,"Your name","Home greets you by name. It is saved only on this TV.")));
        controls.add(option(list,"Clock",null,"clock",()->{},()->preview(0,"Clock","Shows the time in the top-right corner of every page.")));
        caption(list,"Christmas",false);
        int christmasRow=controls.size();
        controls.add(option(list,"Christmas mode",null,CHRISTMAS_MODE,()->{showPage("settings",false);controlsFocus(christmasRow);},
            ()->preview(christmasMode()?wallpaperThumb(holidayStyle()):HOLIDAYS[0].thumb,"Christmas mode",christmasSwitch()&&!christmasMode()
                ?"Resting until November 15, when it comes back by itself with a countdown to the holidays. Your own wallpaper is on Home until then."
                :"A holiday wallpaper, falling snow and a countdown to the holidays, then fireworks for the New Year. It rests after January 7 and comes back next winter.")));
        if(christmasSwitch()){
            int celebrateRow=controls.size();
            controls.add(option(list,"Celebrate",()->Season.SHORT[celebrate()],null,()->menu("Celebrate",Season.CHOICES,celebrate(),choice->{
                    prefs.edit().putInt(CELEBRATE,choice).apply();showPage("settings",false);controlsFocus(celebrateRow);}),
                ()->{String line=christmasMode()?season():null;
                    preview(0,"Celebrate",Season.about(celebrate(),zone())+(line==null?"":"\nOn Home: "+line));}));
            holidayRow=controls.size();
            controls.add(option(list,"Holiday wallpaper",()->holidayChoice()==AUTOMATIC?"Automatic":HOLIDAYS[holidayChoice()].name,null,()->wallpaperPicker(true),
                ()->preview(wallpaperThumb(holidayStyle()),holidayChoice()==AUTOMATIC?"Automatic · "+HOLIDAYS[holidayStyle()-HOLIDAY].name:HOLIDAYS[holidayChoice()].name,
                    holidayChoice()==AUTOMATIC?"Picks a picture that fits your Home layout, so nothing covers it, and a new one every day.":"Choose Automatic for a picture that fits your Home layout, new every day.")));
            int snowRow=controls.size();
            controls.add(option(list,"Snow",()->SNOW_CHOICES[snowChoice()],null,()->menu("Snow",SNOW_CHOICES,snowChoice(),choice->{
                    prefs.edit().putInt(SNOW,choice).apply();showPage("settings",false);controlsFocus(snowRow);}),
                ()->preview(0,"Snow","Soft snow falls behind the interface (and only outside the window on indoor pictures), and dusts your icons and scenes.")));
            int endsRow=controls.size();
            controls.add(option(list,"Ends",()->christmasAlways()?"When I turn it off":"After the holidays",null,()->menu("Christmas mode ends",new String[]{"After the holidays","When I turn it off"},christmasAlways()?1:0,choice->{
                    prefs.edit().putBoolean(CHRISTMAS_ALWAYS,choice==1).apply();showPage("settings",false);controlsFocus(endsRow);}),
                ()->preview(0,"Ends",christmasAlways()?"Christmas mode stays on until you turn it off, with winter pictures after the holidays.":"After January 7 Christmas mode rests and Home shows your own wallpaper. On November 15 it comes back by itself.")));
        }
        caption(list,"Motion and sound",false);
        controls.add(option(list,"Fluid motion",null,"motion",()->{},()->preview(0,"Fluid motion","Springy focus, depth and the 3D flight into your TV. Turn off for a calmer, simpler screen.")));
        controls.add(option(list,"Living wallpaper",null,"ambient",()->wallpaper.syncAmbient(),()->preview(THUMBS[wallpaperStyle()],"Living wallpaper","Clouds drift and water moves very slowly. Pauses whenever an app is open.")));
        controls.add(option(list,"Navigation sounds",null,"sound",()->{},()->preview(0,"Navigation sounds","Soft, quiet feedback as you move and open apps.")));
        caption(list,"Home",false);
        int layoutRow=controls.size();
        controls.add(option(list,"Home layout",()->homeLayouts()[homeLayout()],null,()->chooseHomeLayout(layoutRow),
            ()->preview(0,"Home layout","Choose which apps and scenes appear on Home. Apps and Settings stay available in the simplest layout.")));
        widgetsRow=controls.size();
        controls.add(option(list,"Home widgets",this::widgetSummary,null,this::widgetEditor,
            ()->preview(0,"Home widgets","Choose what Home shows above your apps — "+(house?"Smart Home, ":"")+"Up Next, Weather, "+(InputsWidget.count>0?"Inputs, ":"")+"Now Playing and Control — and their order. Left and Right turn the pages.")));
        locationRow=controls.size();
        controls.add(option(list,"Weather location",()->{Places.Place p=Places.pinned(prefs);return p==null?"Automatic":p.name;},null,this::locationPicker,
            ()->preview(0,"Weather location",locationAbout())));
        controls.add(option(list,"Temperature",()->new String[]{"Automatic","Celsius","Fahrenheit"}[unitIndex()],null,this::temperatureMenu,
            ()->preview(0,"Temperature","Weather in Celsius or Fahrenheit. Automatic follows the country of the weather's city.")));
        if(house)controls.add(option(list,"Scene apps",()->"Choose",null,this::sceneApps,()->preview(0,"Scene apps","Open an app after a scene — Movie can start Netflix as the lights go down.")));
        controls.add(option(list,"Home screen",()->lumaIsHome()?"Luma":"TV default",null,this::homeScreen,
            ()->preview(0,"Home screen",lumaIsHome()?"Luma opens when you press Home. Choose to return to your TV's own home screen.":"Your TV's own home screen opens when you press Home.")));
        caption(list,"Phone remote",false);
        int remoteRow=controls.size();remoteAccess=RemoteControl.enabled(this);boolean remoteRunning=RemoteControl.live!=null;
        controls.add(option(list,"Phone remote",null,Remote.ON,()->{Remote.get(this).sync();showPage("settings",false);controlsFocus(remoteRow);if(Remote.get(this).enabled()&&!RemoteControl.enabled(this))root.post(this::allowPointer);},this::remotePreview));
        if(Remote.get(this).enabled()){
            controls.add(option(list,"Pointer and typing",()->remoteRunning?"On":remoteAccess?"Stopped":"Allow",null,this::allowPointer,
                ()->preview(0,"Pointer and typing",remoteRunning?"On. Your phone moves a pointer, taps, scrolls and types in any app. To turn it off, choose Luma Phone Remote in Accessibility.":remoteAccess?"Allowed, but the TV isn't running it. Some TVs stop apps from starting in the background: allow Luma to auto-start in the TV's app or security settings, then turn Luma Phone Remote off and on in Accessibility.":"Lets your phone move a pointer, tap, scroll and type in any app. Allow Luma Phone Remote once in the TV's Accessibility settings.")));
            if(Adb.useful()){
                int keysRow=controls.size();
                keysOption=option(list,"Arrows and OK",this::keysState,null,()->{allowKeys();controlsFocus(keysRow);},this::keysPreview);controls.add(keysOption);
            }
            controls.add(option(list,"Code on Home",null,Remote.ON_HOME,()->{},()->preview(0,"Code on Home","A small code in the corner of Home, for when the remote goes missing. Turn off to show it only here.")));
            int forgetRow=controls.size();
            controls.add(option(list,"New code",()->"",null,()->menu("Make a new code?",new String[]{"New code","Cancel"},-1,choice->{
                    if(choice==0){Remote.get(this).forget();Toast.makeText(this,"Phones that scanned the old code are disconnected.",Toast.LENGTH_SHORT).show();}
                    showPage("settings",false);controlsFocus(forgetRow);}),
                ()->preview(0,"New code","Disconnects every phone that scanned the code. Scan the new one to connect again.")));
        }
        caption(list,"System",false);
        controls.add(option(list,"Device settings",()->"",null,()->startActivity(new Intent(Settings.ACTION_SETTINGS)),()->preview(0,"Device settings","Network, picture, sound and accounts.")));
        controls.add(option(list,"Support the author",()->"",null,this::supportScreen,()->preview(0,"Support the author","Luma is free and has no ads. A tip in crypto helps it grow.")));
        controls.add(option(list,"About Luma",()->"",null,this::aboutScreen,()->preview(0,"About Luma","Version "+version()+" · made by "+about("author"))));
        content.setTag(controls);
        // The card starts on what Home shows: rows without a picture of their own dim it rather than show another.
        preview(wallpaperThumb(homeStyle()),WALLPAPERS[wp],WALLPAPER_DESCRIPTION);
        if (focus) root.post(()->controls.get(0).requestFocus());
    }
    private void caption(LinearLayout list,String label,boolean first){
        TextView c=text(label,13,ink(0x99),"sans-serif-medium");c.setPadding(px(10),0,0,0);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,px(20));lp.topMargin=px(first?0:12);lp.bottomMargin=px(6);list.addView(c,lp);
    }
    private ScrollView settingsScroll;private ValueAnimator settingsGlide;private int widgetsRow,locationRow,holidayRow;
    /** Scrolls the settings list so the focused row, with room for its lift and shadow (and its group's caption
     *  above the first row of a group), clears the faded edges. */
    private void reveal(View row){
        ScrollView sv=settingsScroll;if(sv==null||row.getParent()==null||row.getParent().getParent()!=sv)return;
        ViewGroup list=(ViewGroup)row.getParent();int i=list.indexOfChild(row),top=row.getTop(),bottom=row.getBottom();
        if(i>0&&!list.getChildAt(i-1).isFocusable())top=list.getChildAt(i-1).getTop();
        if(i<=1)top=0;
        int margin=px(54),h=sv.getHeight(),y=sv.getScrollY(),max=Math.max(0,list.getHeight()-h),target=y;
        if(top-margin<y)target=top-margin;else if(bottom+margin>y+h)target=bottom+margin-h;
        target=Math.max(0,Math.min(max,target));
        if(settingsGlide!=null)settingsGlide.cancel();
        if(target==y)return;
        if(!motion()){sv.scrollTo(0,target);return;}
        settingsGlide=ValueAnimator.ofInt(y,target);settingsGlide.setDuration(420);settingsGlide.setInterpolator(ease);
        settingsGlide.addUpdateListener(a->sv.scrollTo(0,(int)a.getAnimatedValue()));settingsGlide.start();
    }
    private String widgetSummary(){boolean inputs=InputsWidget.available(this,prefs);int n=0;for(String id:WidgetBoard.IDS)if(WidgetBoard.on(prefs,id)&&(house||!id.equals("house"))&&(inputs||!id.equals("inputs")))n++;return n==0?"Off":n+" on";}
    private int unitIndex(){String u=prefs.getString("temp_unit","auto");return u.equals("c")?1:u.equals("f")?2:0;}
    private void temperatureMenu(){
        menu("Temperature",new String[]{"Automatic","Celsius","Fahrenheit"},unitIndex(),choice->{
            prefs.edit().putString("temp_unit",new String[]{"auto","c","f"}[choice]).apply();showPage("settings",false);controlsFocus(locationRow+1);});
    }
    private String locationAbout(){
        Places.Place pinned=Places.pinned(prefs),now=Places.current(this,prefs);
        if(pinned!=null)return "The forecast is for "+pinned.full()+". Choose Automatic to follow the TV's internet connection.";
        return "Automatic finds your city from the TV's internet connection, with no location permission"+(now==null?"":": now "+now.full())+". Or search for any city.";
    }
    private void locationPicker(){new LocationPicker();}
    /** Settings → Weather location: Automatic, or any city found by name (Places). Results come as you type;
     *  Search on the keyboard puts it away and moves to the first city. */
    private final class LocationPicker {
        static final int SHOWN=5;
        final FrameLayout o=openOverlay(0xA6000000);
        final EditText field=new EditText(MainActivity.this);
        final LinearLayout list=new LinearLayout(MainActivity.this);
        final Runnable search=this::search;
        ArrayList<Places.Place> found;String status;int generation;boolean jump;
        LocationPicker(){
            FrameLayout panel=new FrameLayout(MainActivity.this);panel.setBackground(shape(0xF51C1C1E,24));panel.setElevation(px(24));panel.setClipChildren(false);
            // Near the top, not centred: the TV's keyboard covers the lower part of the screen, and the window does not pan.
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(520),px(152+(SHOWN+1)*46+14));lp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;lp.topMargin=px(28);o.addView(panel,lp);
            panel.addView(text("Weather location",22,Color.WHITE,"sans-serif-medium"),pos(472,30,24,24));
            panel.addView(text("Type a city to search, or let Luma find it from the TV's connection.",13,0xB3FFFFFF,"sans-serif"),pos(472,20,24,60));
            field.setSingleLine(true);field.setHint("Search for a city");field.setHintTextColor(0x66FFFFFF);field.setTextColor(Color.WHITE);field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,px(17));
            field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(48)});field.setPadding(px(16),0,px(16),0);
            field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH|android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            Runnable ring=()->{GradientDrawable bg=shape(0x1FFFFFFF,12);if(field.hasFocus())bg.setStroke(px(1.5f),Color.WHITE);field.setBackground(bg);};ring.run();
            field.setOnFocusChangeListener((v,f)->{ring.run();if(f)navigationSound(0);});
            panel.addView(field,pos(472,46,24,94));
            field.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence c,int a,int b,int d){}
                public void onTextChanged(CharSequence c,int a,int b,int d){}
                public void afterTextChanged(android.text.Editable e){
                    root.removeCallbacks(search);generation++;
                    if(query().length()<2){found=null;status=null;rows();}else{status="Searching…";if(found==null)rows();root.postDelayed(search,350);}
                }});
            field.setOnEditorActionListener((v,action,e)->{
                if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH&&action!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
                keyboard(false);
                if(query().length()<2)return true;
                if(found!=null&&!found.isEmpty()&&status==null)list.getChildAt(1).requestFocus();else{jump=true;root.removeCallbacks(search);search();}
                return true;});
            list.setOrientation(LinearLayout.VERTICAL);list.setClipChildren(false);list.setClipToPadding(false);panel.addView(list,pos(488,(SHOWN+1)*46,16,152));
            rows();
            // The automatic city may be out of date: look it up again while the picker is open.
            WidgetBoard.IO.execute(()->{Places.locate(prefs);root.post(()->{if(overlay==o)rows();});});
            if(motion()){panel.setScaleX(.96f);panel.setScaleY(.96f);panel.animate().scaleX(1).scaleY(1).setDuration(360).setInterpolator(spring).start();}
            root.post(()->{field.requestFocus();keyboard(true);});
        }
        String query(){return field.getText().toString().trim();}
        void keyboard(boolean show){
            android.view.inputmethod.InputMethodManager im=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if(show)im.showSoftInput(field,0);else im.hideSoftInputFromWindow(field.getWindowToken(),0);
        }
        void search(){
            final int ticket=generation;final String q=query();if(q.length()<2)return;
            WidgetBoard.IO.execute(()->{
                ArrayList<Places.Place> result=null;try{result=Places.search(q);}catch(Exception ignored){}
                final ArrayList<Places.Place> done=result;
                root.post(()->{
                    if(overlay!=o||ticket!=generation)return; // closed, or the text changed meanwhile
                    found=done==null?new ArrayList<>():done;
                    status=done==null?"Can't search right now. Check the connection.":done.isEmpty()?"No cities called “"+q+"”":null;
                    rows();
                    if(jump){jump=false;(found.isEmpty()?list.getChildAt(0):list.getChildAt(1)).requestFocus();}
                });
            });
        }
        /** Automatic first, then the search results (or, before a search, the pinned city). Focus stays on the
         *  same row when the list is rebuilt under it. */
        void rows(){
            View had=getCurrentFocus();int at=had!=null&&had.getParent()==list?list.indexOfChild(had):-1;
            list.removeAllViews();
            Places.Place pinned=Places.pinned(prefs),auto=Places.Place.parse(prefs.getString("place_auto",""));if(auto==null)auto=Places.zone(MainActivity.this);
            menuRow(list,auto==null?"Automatic":"Automatic  ·  "+auto.name,pinned==null,()->pick(null));
            List<Places.Place> shown=found!=null?found.subList(0,Math.min(SHOWN,found.size())):pinned!=null?Collections.singletonList(pinned):Collections.emptyList();
            for(Places.Place p:shown)menuRow(list,p.full(),p.same(pinned),()->pick(p));
            if(status!=null&&(found==null||found.isEmpty()||!status.startsWith("Searching"))){
                TextView t=text(status,14,0x99FFFFFF,"sans-serif");t.setGravity(Gravity.CENTER_VERTICAL);t.setPadding(px(18),0,px(18),0);t.setSingleLine(true);t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                list.addView(t,new LinearLayout.LayoutParams(-1,px(42)));
            }
            if(at>=0){int n=list.getChildCount();View v=null;for(int i=Math.min(at,n-1);i>=0&&v==null;i--)if(list.getChildAt(i).isFocusable())v=list.getChildAt(i);if(v!=null)v.requestFocus();}
        }
        void pick(Places.Place p){
            Places.pin(prefs,p);keyboard(false);closeOverlay(false);showPage("settings",false);controlsFocus(locationRow);
        }
    }
    private void widgetEditor(){new WidgetEditor();}
    /** Settings → Home widgets. OK turns a widget on or off; Hold OK picks it up, Up and Down move it, OK or Back
     *  puts it down. On the right, miniature pages show how the widgets fill Home, updated with every change. */
    private final class WidgetEditor {
        final ArrayList<String> order=WidgetBoard.order(prefs);
        final HashSet<String> off=new HashSet<>();
        final HashMap<String,Runnable> paints=new HashMap<>();
        final LinearLayout list=new LinearLayout(MainActivity.this);
        final FrameLayout pages=new FrameLayout(MainActivity.this);
        final TextView hint;
        String moving;boolean ignoreUp;
        WidgetEditor(){
            for(String id:prefs.getString("widget_off","").split(","))if(!id.isEmpty())off.add(id);
            FrameLayout o=openOverlay(0xB3000000);
            overlayCancel=()->root.post(()->{showPage("settings",false);controlsFocus(widgetsRow);});
            FrameLayout panel=new FrameLayout(MainActivity.this);panel.setBackground(shape(0xF51C1C1E,26));panel.setElevation(px(24));panel.setClipChildren(false);
            float h=Math.max(440,98+order.size()*61+20); // grows with the number of widgets
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(px(760),px(h));lp.gravity=Gravity.CENTER;o.addView(panel,lp);
            panel.addView(text("Home widgets",24,Color.WHITE,"sans-serif-medium"),pos(420,32,28,26));
            hint=text("",13,0xB3FFFFFF,"sans-serif");hint.setSingleLine(true);panel.addView(hint,pos(420,18,29,64));setHint();
            list.setOrientation(LinearLayout.VERTICAL);list.setClipChildren(false);list.setClipToPadding(false);list.setPadding(px(8),0,px(8),0);
            panel.addView(list,pos(436,order.size()*61,20,98));
            pages.setClipChildren(false);panel.addView(pages,pos(262,370,472,34));
            for(String id:order)list.addView(row(id),rowParams());
            drawPages();
            if(motion()){panel.setScaleX(.96f);panel.setScaleY(.96f);panel.animate().scaleX(1).scaleY(1).setDuration(360).setInterpolator(spring).start();}
            root.post(()->list.getChildAt(0).requestFocus());
        }
        LinearLayout.LayoutParams rowParams(){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,px(54));p.bottomMargin=px(7);return p;}
        final boolean inputs=!InputsWidget.list(MainActivity.this).isEmpty();
        boolean available(String id){return id.equals("house")?house:id.equals("inputs")?inputs:true;}
        void setHint(){hint.setText(moving!=null?"Up and Down move it. OK puts it down.":"OK turns a widget on or off. Hold OK to move it.");}
        GradientDrawable oval(int color){GradientDrawable d=new GradientDrawable();d.setShape(GradientDrawable.OVAL);d.setColor(color);return d;}
        View row(String id){
            FrameLayout row=new FrameLayout(MainActivity.this);row.setFocusable(true);row.setFocusableInTouchMode(true);row.setSoundEffectsEnabled(false);row.setClipChildren(false);
            row.setContentDescription(WidgetBoard.title(id));
            View disc=new View(MainActivity.this);row.addView(disc,pos(32,32,12,11));
            Glyph glyph=new Glyph(MainActivity.this).kind(WidgetBoard.glyph(id));row.addView(glyph,pos(18,18,19,18));
            TextView name=text(WidgetBoard.title(id),15,Color.WHITE,"sans-serif-medium");row.addView(name,pos(280,19,56,9));
            TextView about=text(available(id)?WidgetBoard.about(id):id.equals("inputs")?"Only on TVs: a TV stick has no HDMI inputs.":"Install House Control TV to add your home.",11.5f,0x99FFFFFF,"sans-serif");
            about.setSingleLine(true);about.setEllipsize(android.text.TextUtils.TruncateAt.END);row.addView(about,pos(288,15,56,31));
            View track=new View(MainActivity.this),knob=new View(MainActivity.this);row.addView(track,pos(40,24,368,15));row.addView(knob,pos(20,20,370,17));
            TextView grip=text("≡",22,0xFF111827,"sans-serif-medium");grip.setGravity(Gravity.CENTER);grip.setAlpha(0);row.addView(grip,pos(40,24,368,13));
            Runnable paint=()->{
                boolean f=row.hasFocus(),m=id.equals(moving),lit=f||m,on=!off.contains(id)&&available(id);
                row.setBackground(shape(lit?0xFAFFFFFF:0x14FFFFFF,14));
                name.setTextColor(lit?0xFF111827:Color.WHITE);about.setTextColor(lit?0xFF5B6472:0x99FFFFFF);
                disc.setBackground(oval(on?0xFF0A84FF:lit?0x1A000000:0x26FFFFFF));glyph.color(on?Color.WHITE:lit?0xFF111827:0xCCFFFFFF);
                track.setBackground(shape(on?0xFF34C759:lit?0x2E111827:0x33FFFFFF,12));knob.setBackground(shape(Color.WHITE,10));knob.setElevation(px(1.5f));
                float x=on?px(16):0;knob.animate().cancel();if(motion())knob.animate().translationX(x).setDuration(260).setInterpolator(spring).start();else knob.setTranslationX(x);
                track.setAlpha(m?0:1);knob.setAlpha(m?0:1);grip.setAlpha(m?1:0);
                row.setAlpha(available(id)?1:.5f);
            };
            paints.put(id,paint);paint.run();
            row.setOnFocusChangeListener((v,f)->{paint.run();lift(row,f);if(f)navigationSound(list.indexOfChild(row));});
            row.setOnClickListener(v->{
                if(moving!=null)return;sound();
                if(!available(id)){row.animate().cancel();row.setTranslationX(0);if(motion())row.animate().translationX(px(6)).setDuration(70).withEndAction(()->row.animate().translationX(0).setDuration(320).setInterpolator(new OvershootInterpolator(3f)).start()).start();return;}
                if(!off.remove(id))off.add(id);save();paint.run();drawPages();
            });
            row.setOnLongClickListener(v->{sound();moving=id;ignoreUp=true;setHint();paint.run();lift(row,true);return true;});
            row.setOnKeyListener((v,key,e)->{
                if(!id.equals(moving))return false;
                boolean down=e.getAction()==KeyEvent.ACTION_DOWN;
                if(key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_BACK){if(!down){if(ignoreUp&&key!=KeyEvent.KEYCODE_BACK)ignoreUp=false;else drop(row);}return true;}
                if(key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN){if(down)move(row,id,key==KeyEvent.KEYCODE_DPAD_UP?-1:1);return true;}
                return key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT;
            });
            return row;
        }
        void lift(View row,boolean f){
            boolean m=moving!=null&&row.hasFocus();float s=m?1.045f:f?1.02f:1;row.animate().cancel();
            if(motion())row.animate().scaleX(s).scaleY(s).setDuration(300).setInterpolator(spring).start();else{row.setScaleX(s);row.setScaleY(s);}
            row.setElevation(px(m?22:f?10:0));row.setTranslationZ(px(m?10:0));
        }
        /** Swaps the picked-up row with its neighbour. The neighbour moves in the list (the focused row stays
         *  attached, so it keeps focus) and both glide from their old places. */
        void move(View row,String id,int d){
            int i=order.indexOf(id),j=i+d;if(j<0||j>=order.size())return;
            View other=list.getChildAt(j);int rowTop=row.getTop(),otherTop=other.getTop();
            Collections.swap(order,i,j);list.removeView(other);list.addView(other,i,rowParams());
            for(View v:new View[]{row,other}){float from=v==row?rowTop-otherTop:otherTop-rowTop;v.animate().cancel();v.setTranslationY(from);
                if(motion())v.animate().translationY(0).setDuration(300).setInterpolator(ease).start();else v.setTranslationY(0);}
            row.animate().scaleX(1.045f).scaleY(1.045f).setDuration(300).start();
            navigationSound(j);save();drawPages();
        }
        void drop(View row){moving=null;sound();setHint();for(Runnable r:paints.values())r.run();lift(row,true);save();}
        void save(){WidgetBoard.save(prefs,order,off);}
        /** Miniature Home pages: the greeting, the widgets of each page, and the apps that stay underneath. */
        void drawPages(){
            pages.removeAllViews();
            pages.addView(text("Your Home",13,0x99FFFFFF,"sans-serif-medium"),pos(240,16,2,0));
            ArrayList<ArrayList<String>> layout=WidgetBoard.pages(prefs,house,inputs);
            if(layout.isEmpty()){TextView t=text("Only the greeting and your apps.",12.5f,0x80FFFFFF,"sans-serif");pages.addView(t,pos(250,18,2,30));return;}
            float mw=122,mh=69,k=(mw-16)/WidgetBoard.ROW_W;
            for(int p=0;p<Math.min(6,layout.size());p++){
                float x=(p%2)*(mw+14),y=28+(p/2)*(mh+30);
                FrameLayout mini=new FrameLayout(MainActivity.this);GradientDrawable bg=shape(0x14FFFFFF,8);bg.setStroke(Math.max(1,px(.8f)),0x26FFFFFF);mini.setBackground(bg);
                pages.addView(mini,pos(mw,mh,x,y));
                View g1=new View(MainActivity.this);g1.setBackground(shape(0x66FFFFFF,1.5f));mini.addView(g1,pos(30,3.5f,8,8));
                View g2=new View(MainActivity.this);g2.setBackground(shape(0x33FFFFFF,1.5f));mini.addView(g2,pos(20,2.5f,8,14));
                ArrayList<String> ids=layout.get(p);
                if(ids.contains("house")){
                    for(int s=0;s<5;s++){View dot=new View(MainActivity.this);dot.setBackground(oval(0x4DFFFFFF));mini.addView(dot,pos(6,6,8+s*8.5f,34));}
                    Glyph g=new Glyph(MainActivity.this).kind("home").color(0xCCFFFFFF);mini.addView(g,pos(26,26,mw-40,14));
                } else {
                    float bx=8;
                    for(String id:ids){float bw=WidgetBoard.width(id)*k;View b=new View(MainActivity.this);b.setBackground(shape(0x33FFFFFF,3));mini.addView(b,pos(bw,24,bx,24));
                        Glyph g=new Glyph(MainActivity.this).kind(WidgetBoard.glyph(id)).color(0xD9FFFFFF);mini.addView(g,pos(12,12,bx+bw/2-6,30));bx+=bw+WidgetBoard.GAP*k;}
                }
                float aw=(mw-16-5*3)/6f;for(int a=0;a<6;a++){View app=new View(MainActivity.this);app.setBackground(shape(0x26FFFFFF,2));mini.addView(app,pos(aw,9,8+a*(aw+3),mh-15));}
                ArrayList<String> names=new ArrayList<>();for(String id:ids)names.add(WidgetBoard.title(id));
                TextView label=text(String.join(" · ",names),11,0xA6FFFFFF,"sans-serif");
                label.setSingleLine(true);label.setEllipsize(android.text.TextUtils.TruncateAt.END);pages.addView(label,pos(mw,15,x+1,y+mh+6));
            }
        }
    }
    @SuppressWarnings("unchecked") private void controlsFocus(int i) { root.post(()-> { Object tag=content.getTag(); if(tag instanceof ArrayList) ((ArrayList<View>)tag).get(i).requestFocus(); }); }
    private void chooseHomeLayout(int settingsRow){
        menu("Home layout",homeLayouts(),homeLayout(),index->{
            prefs.edit().putInt(HOME_LAYOUT,index).apply();showPage("settings",false);controlsFocus(settingsRow);
        });
    }
    private boolean settingEnabled(String key){return key.equals("motion")?motion():prefs.getBoolean(key,!key.equals(CHRISTMAS_MODE)&&!key.equals(Remote.ON));}
    /** A settings row: either a value with a chevron, or a switch bound to a preference. */
    private View option(LinearLayout parent,String title,java.util.function.Supplier<String> value,String toggle,Runnable action,Runnable onFocus) {
        FrameLayout row=new FrameLayout(this);row.setFocusable(true);row.setFocusableInTouchMode(true);row.setSoundEffectsEnabled(false);
        TextView name=text(title,15,Color.WHITE,"sans-serif-medium");row.addView(name,pos(300,20,18,12));
        TextView detail=value==null?null:text(value.get()+(value.get().equals("")?"›":"   ›"),14,0x99FFFFFF,"sans-serif");
        if(detail!=null){detail.setGravity(Gravity.RIGHT);row.addView(detail,pos(200,20,258,12));}
        final View track=new View(this),knob=new View(this);
        if(toggle!=null){row.addView(track,pos(40,24,418,9));row.addView(knob,pos(20,20,420,11));}
        Runnable paint=()->{boolean f=row.hasFocus();row.setBackground(shape(f?0xFAFFFFFF:light?0x8CFFFFFF:0x14FFFFFF,14));name.setTextColor(f?0xFF111827:ink(0xFF));
            if(detail!=null)detail.setTextColor(f?0xFF5B6472:ink(0x99));
            if(toggle!=null){boolean on=settingEnabled(toggle);row.setSelected(on);track.setBackground(shape(on?0xFF34C759:f||light?0x2E111827:0x33FFFFFF,12));knob.setBackground(shape(Color.WHITE,10));knob.setElevation(px(1.5f));
                float x=on?px(16):0;knob.animate().cancel();if(motion())knob.animate().translationX(x).setDuration(260).setInterpolator(spring).start();else knob.setTranslationX(x);}};
        paint.run();
        row.setOnFocusChangeListener((v,f)->{paint.run();row.animate().cancel();if(motion())row.animate().scaleX(f?1.02f:1).scaleY(f?1.02f:1).setDuration(300).setInterpolator(spring).start();else{row.setScaleX(1);row.setScaleY(1);}row.setElevation(px(f?10:0));if(f){onFocus.run();navigationSound(parent.indexOfChild(row));reveal(row);}});
        row.setOnClickListener(v->{sound();
            if(toggle!=null){boolean on=settingEnabled(toggle);prefs.edit().putBoolean(toggle,!on).apply();
                if(toggle.equals("clock"))clock.setVisibility(!on?View.VISIBLE:View.GONE);paint.run();}
            action.run();});
        row.setContentDescription(title);
        row.setOnKeyListener((v,key,e)-> {if(e.getAction()==KeyEvent.ACTION_DOWN && key==KeyEvent.KEYCODE_DPAD_UP && parent.getChildAt(1)==row) {tabs.get(2).requestFocus();return true;}return false;});
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,px(44));lp.bottomMargin=px(6);parent.addView(row,lp);return row;
    }
    @Override public void onBackPressed() {
        if (overlay!=null) { closeOverlay(true); return; }
        if (!page.equals("home")) showPage("home",true);
        else if(minimalHome()){if(focusedTab()>=0&&!tiles.isEmpty())focusFirst();else focusMinimalNavigation();}
        else if (board!=null && board.index>0) {board.showPage(0);tabs.get(0).requestFocus();}
        else if (scroll!=null && scroll.getScrollY()>0) {scroll.smoothScrollTo(0,0);if(!tiles.isEmpty())tiles.get(0).requestFocus();}
        else tabs.get(0).requestFocus();
    }

    private final class Tile extends FrameLayout {
        final App app;
        final Art art;
        final FrameLayout face;
        final Shine light;
        final GradientDrawable rim;
        final TextView label;
        final int index;
        final TileMotion movement;
        Tile(App item,int number) {
            super(MainActivity.this);app=item;index=number;
            setClipChildren(false);setClipToPadding(false);setFocusable(true);setFocusableInTouchMode(true);setSoundEffectsEnabled(false);
            setContentDescription(app.label+". OK: open. Hold OK: organize app.");
            face=new FrameLayout(MainActivity.this);GradientDrawable faceBg=shape(app.color,16);faceBg.setStroke(Math.max(1,px(.6f)),0x1FFFFFFF);face.setBackground(faceBg);face.setClipToOutline(true);face.setElevation(px(2));face.setCameraDistance(px(900));
            art=new Art(app);face.addView(art,new FrameLayout.LayoutParams(-1,-1));
            light=new Shine();light.setAlpha(0);face.addView(light,new FrameLayout.LayoutParams(-1,-1));
            if(snowOnIcons()){
                View snow=new View(MainActivity.this);snow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                snow.setBackground(new SnowCap(false,app.pkg.hashCode()));face.addView(snow,new FrameLayout.LayoutParams(-1,-1));
            }
            rim=shape(Color.TRANSPARENT,16);rim.setStroke(px(1.2f),0xF0FFFFFF);rim.setAlpha(0);face.setForeground(rim);
            addView(face,pos(132,76,0,0));
            label=text(app.label,13.5f,ink(0xFF),"sans-serif-medium");label.setGravity(Gravity.CENTER);label.setSingleLine(true);label.setEllipsize(android.text.TextUtils.TruncateAt.END);label.setAlpha(0);shadow(label,6);
            addView(label,pos(160,22,-14,88));
            movement=new TileMotion(this);
            setOnFocusChangeListener((v,f)-> {
                movement.focus(f);
                face.setElevation(px(f?14:2));rim.setAlpha(f?210:0);
                label.animate().cancel();if(motion())label.animate().alpha(f?1:0).translationY(f?0:-px(3)).setDuration(f?260:140).setInterpolator(ease).start();else label.setAlpha(f?1:0);
                setTranslationZ(px(f?20:0));
                if(f) {
                    selectApp(app);wallpaper.follow(index);
                    if(index<6) scroll.post(()->scroll.smoothScrollTo(0,0));
                    else requestRectangleOnScreen(new Rect(-px(12),-px(14),getWidth()+px(12),getHeight()+px(5)),false);
                }
            });
            setOnClickListener(v->launch(app));
            setOnLongClickListener(v->{sound();appMenu(app);return true;});
            setOnKeyListener((v,key,e)-> {
                if(key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER) {
                    movement.press(e.getAction()==KeyEvent.ACTION_DOWN);return false;
                }
                if(e.getAction()!=KeyEvent.ACTION_DOWN) return false;
                if(compactHome()&&key==KeyEvent.KEYCODE_DPAD_RIGHT&&index==tiles.size()-1&&houseWidgets!=null){
                    houseWidgets.focusFirstScene();return true;
                }
                if(key==KeyEvent.KEYCODE_DPAD_UP && index<6){
                    if(minimalHome()){focusMinimalNavigation();return true;}
                    int[] l=new int[2];getLocationOnScreen(l);float x=l[0]+getWidth()/2f;
                    View above=!page.equals("home")||board==null?null:board.onHouse()?null:board.nearest(x);
                    if(page.equals("home")&&!compactHome()&&houseWidgets!=null&&(board==null||board.onHouse()))houseWidgets.focusNearest(x);
                    else if(above!=null)above.requestFocus();else tabs.get(pageTab()).requestFocus();
                    return true;}
                int next=-1;
                if(key==KeyEvent.KEYCODE_DPAD_LEFT && index%6>0) next=index-1;
                if(key==KeyEvent.KEYCODE_DPAD_RIGHT && index%6<5 && index+1<tiles.size()) next=index+1;
                if(key==KeyEvent.KEYCODE_DPAD_DOWN && index+6<tiles.size()) next=index+6;
                if(key==KeyEvent.KEYCODE_DPAD_UP && index>=6) next=index-6;
                if(next>=0){if(e.getRepeatCount()==0 || e.getRepeatCount()%2==0){homeGreeting=false;lastDirectionX=Integer.compare(next%6,index%6);lastDirectionY=Integer.compare(next/6,index/6);navigationSound(next);tiles.get(next).requestFocus();}return true;}
                return key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT || key==KeyEvent.KEYCODE_DPAD_DOWN;
            });
        }
        @Override protected void onDetachedFromWindow(){movement.stop();super.onDetachedFromWindow();}
    }

    /** Native property animations keep the static card artwork cached on the GPU. */
    private final class TileMotion {
        final Tile tile;
        boolean focused,pressed;
        TileMotion(Tile tile){this.tile=tile;}
        void focus(boolean value) {
            focused=value;pressed=false;
            if(value && motion()) {
                tile.face.animate().cancel();
                tile.face.setRotationY(-lastDirectionX*4.5f);tile.face.setRotationX(lastDirectionY*3f);
            }
            start();
            if(motion()) {
                tile.art.animate().cancel();
                float depthX=focused?px((tile.index%6-2.5f)*.7f):0;
                float depthY=focused?-px(1):0;
                if(focused){tile.art.setTranslationX(depthX-px(lastDirectionX*4.5f));tile.art.setTranslationY(depthY+px(lastDirectionY*3));tile.light.setTranslationX(px(lastDirectionX*12));}
                tile.art.animate().translationX(depthX).translationY(depthY).setDuration(520).setInterpolator(drift).start();
                tile.light.animate().translationX(focused?-depthX*2:0).alpha(focused?.6f:0).setDuration(580).setInterpolator(drift).start();
            }
        }
        void press(boolean down){pressed=down;start();}
        void start(){
            if(!motion()){snap();return;}
            tile.face.animate().cancel();tile.label.animate().cancel();tile.light.animate().cancel();
            float scale=(focused?1.11f:1)-(pressed?.03f:0);
            tile.face.animate().scaleX(scale).scaleY(scale).translationY(focused?-px(3):0).rotationX(0).rotationY(0).setDuration(pressed?65:420).setInterpolator(pressed?ease:spring).withLayer().start();
            tile.label.animate().scaleX(focused?1.025f:1).scaleY(focused?1.025f:1).setDuration(260).setInterpolator(ease).start();
            tile.light.animate().alpha(focused?.6f:0).setDuration(200).setInterpolator(ease).start();
        }
        void stop(){tile.face.animate().cancel();tile.art.animate().cancel();tile.label.animate().cancel();tile.light.animate().cancel();}
        void snap(){
            stop();pressed=false;
            float scale=focused?1.11f:1;
            tile.face.setScaleX(scale);tile.face.setScaleY(scale);tile.face.setTranslationY(focused?-px(3):0);tile.face.setRotationX(0);tile.face.setRotationY(0);
            tile.art.setTranslationX(0);tile.art.setTranslationY(0);tile.light.setTranslationX(0);tile.light.setAlpha(focused?.6f:0);
            tile.label.setScaleX(focused?1.025f:1);tile.label.setScaleY(focused?1.025f:1);
        }
    }

    private final class Art extends View {
        final App app; final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final RectF bounds=new RectF();Shader finish;
        Art(App app) {super(MainActivity.this);this.app=app;}
        @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
            finish=new LinearGradient(0,0,0,h,new int[]{0x20FFFFFF,0x00FFFFFF,0x14000000},new float[]{0,.46f,1},Shader.TileMode.CLAMP);
        }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(),h=getHeight();
            bounds.set(0,0,w,h);
            p.setColor(app.color);p.setShader(null);c.drawRoundRect(bounds,px(16),px(16),p);
            String pkg=app.pkg;
            if(pkg.equals("com.google.android.youtube.tv")) {
                float cx=w/2,cy=h/2;
                p.setColor(0xFFFF0033);bounds.set(cx-px(25),cy-px(17),cx+px(25),cy+px(17));c.drawRoundRect(bounds,px(10),px(10),p);
                p.setColor(Color.WHITE);Path path=new Path();path.moveTo(cx-px(5),cy-px(9));path.lineTo(cx+px(10),cy);path.lineTo(cx-px(5),cy+px(9));path.close();c.drawPath(path,p);
            } else if(pkg.equals("com.netflix.ninja")) {
                p.setTypeface(Typeface.create("sans-serif-black",Typeface.BOLD));p.setTextSize(px(54));p.setColor(0xFFE50914);p.setTextAlign(Paint.Align.CENTER);c.drawText("N",w/2,h/2+px(19),p);
            } else if(pkg.equals("com.soundcloud.android")) {
                drawIcon(c,app.icon,48);
            } else if(pkg.equals("com.ted.android.tv")) {
                p.setTypeface(Typeface.create("sans-serif-black",Typeface.BOLD));p.setTextSize(px(33));p.setTextAlign(Paint.Align.CENTER);p.setColor(0xFFFF302B);c.drawText("TED",w/2,h/2+px(12),p);
            } else if(pkg.equals("stream.tv.online")) {
                float cx=w/2,cy=h/2-px(2);
                p.setColor(Color.WHITE);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(px(2.5f));
                bounds.set(cx-px(27),cy-px(18),cx+px(27),cy+px(18));c.drawRoundRect(bounds,px(6),px(6),p);
                c.drawLine(cx,cy+px(18),cx,cy+px(25),p);c.drawLine(cx-px(10),cy+px(25),cx+px(10),cy+px(25),p);
                p.setStyle(Paint.Style.FILL);Path play=new Path();play.moveTo(cx-px(5),cy-px(9));play.lineTo(cx+px(10),cy);play.lineTo(cx-px(5),cy+px(9));play.close();c.drawPath(play,p);
            } else if(pkg.equals("com.phlox.tvwebbrowser")) {
                float cx=w/2,cy=h/2,r=px(26);
                p.setColor(0xF4FFFFFF);c.drawCircle(cx,cy,r,p);
                p.setColor(0xFFB4C6D6);p.setStrokeWidth(px(1));
                for(int tick=0;tick<24;tick++) {
                    double a=tick*Math.PI/12;float inner=r-px(tick%3==0?6:3);
                    c.drawLine(cx+(float)Math.cos(a)*inner,cy+(float)Math.sin(a)*inner,cx+(float)Math.cos(a)*(r-px(2)),cy+(float)Math.sin(a)*(r-px(2)),p);
                }
                c.save();c.rotate(38,cx,cy);
                Path needle=new Path();needle.moveTo(cx,cy-px(21));needle.lineTo(cx+px(5),cy);needle.lineTo(cx-px(5),cy);needle.close();p.setColor(0xFFE65E62);c.drawPath(needle,p);
                needle.reset();needle.moveTo(cx,cy+px(21));needle.lineTo(cx+px(5),cy);needle.lineTo(cx-px(5),cy);needle.close();p.setColor(0xFF42677F);c.drawPath(needle,p);c.restore();
            } else if(pkg.equals("com.google.android.vending") || pkg.equals("com.android.vending")) {
                drawIcon(c,app.icon,47);
            } else if(app.banner!=null) {
                float ratio=Math.min(w/app.banner.getWidth(),h/app.banner.getHeight());
                float bw=app.banner.getWidth()*ratio,bh=app.banner.getHeight()*ratio;
                bounds.set((w-bw)/2,(h-bh)/2,(w+bw)/2,(h+bh)/2);p.setAlpha(255);c.drawBitmap(app.banner,null,bounds,p);
            } else drawIcon(c,app.icon,48);
            p.setShader(finish);
            bounds.set(0,0,w,h);c.drawRoundRect(bounds,px(16),px(16),p);p.setShader(null);
        }
        private void drawIcon(Canvas c,Bitmap icon,float size) {float s=px(size);bounds.set((getWidth()-s)/2,(getHeight()-s)/2,(getWidth()+s)/2,(getHeight()+s)/2);p.setAlpha(255);c.drawBitmap(icon,null,bounds,p);}
    }

    /** A separate compositor layer keeps the icon display list static during focus. */
    private final class Shine extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Shine(){super(MainActivity.this);}
        @Override public boolean hasOverlappingRendering(){return false;}
        @Override protected void onSizeChanged(int w,int h,int ow,int oh){
            paint.setShader(new LinearGradient(-w*.4f,0,w*.95f,h,new int[]{0x00FFFFFF,0x40FFFFFF,0x00FFFFFF},new float[]{0,.5f,1},Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(Canvas canvas){canvas.drawRect(0,0,getWidth(),getHeight(),paint);}
    }

    /** Independent compositor surfaces: distant clouds drift behind the cut-out landscape. */
    private final class Wallpaper extends FrameLayout {
        final HandlerThread surfaceThread=new HandlerThread("Luma scenery",android.os.Process.THREAD_PRIORITY_BACKGROUND);
        final Handler surfaceHandler;
        final SceneLayer sky, terrain;
        final FrameLayout skyTrack;
        volatile boolean ambientRunning;
        volatile float ambientSeconds,cloudX,cloudY;
        long lastAmbientTick,ambientTicks;
        private final Runnable ambientTick=new Runnable(){public void run(){
            if(!ambientEligible()){syncAmbient();return;}
            long now=SystemClock.uptimeMillis();
            ambientSeconds+=Math.min(.25f,(now-lastAmbientTick)/1000f)/animationScale();lastAmbientTick=now;
            cloudX=px(14)*(float)Math.sin(ambientSeconds*Math.PI*2/112);
            cloudY=px(.65f)*(float)Math.sin(ambientSeconds*Math.PI*2/83);
            if(blend>=1){sky.drawSurface();terrain.drawSurface();ambientTicks++;}
            handler.postDelayed(this,100);
        }};
        /** Christmas snow: drawn by the sky surface, ticking at 30 fps only while visible and animated. */
        final Snowfall snow=new Snowfall(unit);
        final RectF snowArea=new RectF();
        final Fireworks fireworks=new Fireworks(unit);
        volatile boolean snowVisible;boolean snowRunning;volatile double snowSeconds,clockSeconds;volatile float fireworksBusy=-1;long lastSnowTick,snowFrames;
        private final Runnable snowTick=new Runnable(){public void run(){
            if(!snowRunning)return;
            // Snow and fireworks keep the animation clock, like everything else that moves (Android's animation scale).
            long now=SystemClock.uptimeMillis();double step=Math.min(.1,(now-lastSnowTick)/1000.0)/animationScale();snowSeconds+=step;clockSeconds+=step;lastSnowTick=now;
            sky.drawSurface();snowFrames++;
            handler.postDelayed(this,33);
        }};
        /** visible: snow falls; bursts: New Year fireworks, -1 for none; animate: keep ticking at 30 fps. */
        void setSnow(boolean visible,float bursts,boolean animate){
            boolean redraw=visible!=snowVisible||(bursts>=0)!=(fireworksBusy>=0);snowVisible=visible;fireworksBusy=bursts;if(animationScale()==1||clockSeconds==0)clockSeconds=now()/1000.0;
            if(animate!=snowRunning){snowRunning=animate;handler.removeCallbacks(snowTick);if(animate){lastSnowTick=SystemClock.uptimeMillis();handler.post(snowTick);}}
            if(redraw&&!animate)sky.drawSurface();
        }
        Bitmap skySource, terrainSource;
        volatile int requestedStyle=-1;
        volatile float blend=1;boolean firstScene=true;
        ValueAnimator sceneTransition;
        Wallpaper() {
            super(MainActivity.this);
            surfaceThread.start();surfaceHandler=new Handler(surfaceThread.getLooper());
            setClipChildren(false);setClipToPadding(false);
            sky=new SceneLayer(false);terrain=new SceneLayer(true);
            skyTrack=new FrameLayout(MainActivity.this);skyTrack.setClipChildren(false);skyTrack.setClipToPadding(false);
            skyTrack.addView(sky,new FrameLayout.LayoutParams(-1,-1));
            int margin=px(30);
            int width=getResources().getDisplayMetrics().widthPixels+margin*2;
            int height=getResources().getDisplayMetrics().heightPixels+margin*2;
            FrameLayout.LayoutParams back=new FrameLayout.LayoutParams(width,px(220)+margin);
            back.leftMargin=-margin;back.topMargin=-margin;addView(skyTrack,back);
            FrameLayout.LayoutParams front=new FrameLayout.LayoutParams(width,height);
            front.leftMargin=-margin;front.topMargin=-margin;addView(terrain,front);
            update();
        }
        void follow(int index) {
            if(wallpaperFixed(requestedStyle)){rest();return;}
            skyTrack.animate().cancel();terrain.animate().cancel();
            float position=(index%6-2.5f)/2.5f;
            float arc=1-position*position;
            if(motion()) {
                skyTrack.animate().translationX(-position*px(requestedStyle>=3?11:5)).translationY(px(arc*(requestedStyle>=3?2.2f:.7f))).setDuration(1000).setInterpolator(drift).start();
                terrain.animate().translationX(-position*px(22)).translationY(px(arc*3-Math.min(index/6,2)*2)).setDuration(680).setInterpolator(drift).start();
            } else rest();
        }
        void rest(){
            skyTrack.animate().cancel();terrain.animate().cancel();
            skyTrack.setTranslationX(0);skyTrack.setTranslationY(0);terrain.setTranslationX(0);terrain.setTranslationY(0);
        }
        private boolean ambientEligible() {
            return started && hasWindowFocus() && !page.equals("settings") && requestedStyle!=2 && !wallpaperFixed(requestedStyle)
                && motion() && prefs.getBoolean("ambient",true) && sky.scene!=null && terrain.scene!=null;
        }
        void syncAmbient() {
            if(ambientEligible()) {
                if(!ambientRunning){ambientRunning=true;lastAmbientTick=SystemClock.uptimeMillis();handler.postDelayed(ambientTick,100);}
            } else {
                pauseAmbient();
                if(!motion() || !prefs.getBoolean("ambient",true) || requestedStyle==2 || wallpaperFixed(requestedStyle)) {
                    cloudX=0;cloudY=0;sky.drawSurface();terrain.drawSurface();
                }
            }
        }
        void pauseAmbient(){ambientRunning=false;handler.removeCallbacks(ambientTick);}
        private Bitmap compose(Bitmap source,int style,boolean foreground,int width,int height) {
            Bitmap result=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas c=new Canvas(result);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            if(!foreground || style==2)c.drawColor(base(style));
            if(source!=null && style!=2) {
                // Shared destination bounds keep the horizon registered; only the terrain has alpha.
                // Normalize almost-opaque generated terrain pixels, preserving antialiased skyline edges.
                // Otherwise a moving sky faintly shines through the mountain interiors.
                if(foreground)paint.setColorFilter(new ColorMatrixColorFilter(new float[]{1,0,0,0,0, 0,1,0,0,0, 0,0,1,0,0, 0,0,0,1.04f,0}));
                c.drawBitmap(source,null,new RectF(0,0,width,height),paint);paint.setColorFilter(null);
                if(foreground)paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
                if(style==1){paint.setColor(0x504B3159);c.drawRect(0,0,width,height,paint);paint.setAlpha(255);}
            }
            if(foreground)paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
            if(pale(style)) {
                // A white veil behind the greeting and the favourites keeps dark text crisp on the pale silk.
                paint.setShader(new LinearGradient(0,0,width*.75f,0,new int[]{0x8CF6F6F8,0x33F6F6F8,0x00F6F6F8},new float[]{0,.5f,1},Shader.TileMode.CLAMP));c.drawRect(0,0,width,height,paint);
                paint.setShader(new LinearGradient(0,0,0,height,new int[]{0x00F2F2F5,0x00F2F2F5,0x59F2F2F5},new float[]{0,.55f,1},Shader.TileMode.CLAMP));c.drawRect(0,0,width,height,paint);
            } else if(holiday(style)) {
                // These compositions already reserve dark areas for the greeting and widgets; a light veil on the
                // left keeps the greeting and scene labels crisp over lit windows and lamps.
                paint.setShader(new LinearGradient(0,0,width,0,new int[]{0x73000000,0x2E000000,0x00000000},new float[]{0,.36f,.62f},Shader.TileMode.CLAMP));c.drawRect(0,0,width,height,paint);
                paint.setShader(new LinearGradient(0,0,0,height,new int[]{0x00000000,0x00000000,0x99000000},new float[]{0,.67f,1},Shader.TileMode.CLAMP));c.drawRect(0,0,width,height,paint);
            } else {
                // Silver's night picture is neutral graphite: its shading is black, not the blue of the older scenes.
                int tint=style>=SILVER?0x000000:0x080D18;
                paint.setShader(new LinearGradient(0,0,width*.88f,0,new int[]{0xA0000000|tint,0x30000000|tint,tint},new float[]{0,.5f,1},Shader.TileMode.CLAMP));c.drawRect(0,0,width,height,paint);
                paint.setShader(new LinearGradient(0,0,0,height,new int[]{0x40000000|tint,0x08000000|tint,0x88000000|tint,(style>=SILVER?0xC8000000:0xE8000000)|tint},new float[]{0,.3f,.68f,1},Shader.TileMode.CLAMP));c.drawRect(0,0,width,height,paint);
            }
            return result;
        }
        void update(){show(homeStyle());}
        /** Fill under the picture: pale silver, graphite, or the night blue of the original scenes. */
        int base(int style){return pale(style)?0xFFE4E5E8:style>=SILVER?0xFF0B0B0D:0xFF080C14;}
        /** Shows a wallpaper without saving it (the picker previews live). Silver resolves to its day or night picture. */
        void show(final int choice) {
            final int style=variant(choice);
            if(requestedStyle==style)return;
            requestedStyle=style;
            syncSnowfall();
            if(wallpaperFixed(style)){rest();cloudX=0;cloudY=0;}
            final int width=getResources().getDisplayMetrics().widthPixels;
            final int height=getResources().getDisplayMetrics().heightPixels;
            if(sky.scene==null&&style>=3){
                // A cold start shows a photo: size the surfaces for it now, so its quick picture needs no layout pass.
                terrain.setVisibility(View.GONE);
                FrameLayout.LayoutParams track=(FrameLayout.LayoutParams)skyTrack.getLayoutParams();track.height=height+px(60);skyTrack.setLayoutParams(track);
            }
            loader.execute(()-> {
                if(requestedStyle!=style)return;
                Bitmap back,front;
                if(style>=3) {
                    // Photographic and rendered wallpapers: one full-height layer, no cut-out terrain.
                    int res=holiday(style)?holidayArt(style).photo:PHOTOS[style-3];
                    loaderStartMs=SystemClock.uptimeMillis()-creationStarted;
                    if(sky.scene==null){
                        // A cold start: a quarter-size decode is on screen with Home's first frame (a full one takes
                        // ~300 ms on a TV stick, which showed the interface on black); the full picture replaces it unseen.
                        BitmapFactory.Options quick=new BitmapFactory.Options();quick.inSampleSize=4;
                        Bitmap small=BitmapFactory.decodeResource(getResources(),res,quick);
                        if(small!=null&&requestedStyle==style&&sky.scene==null){
                            // Composed at a quarter size (the surface scales it up) and handed straight to the surface's
                            // own thread: the main thread is busy building Home at this point.
                            Bitmap preview=compose(small,style,false,width/4,height/4);small.recycle();
                            quickScene=preview;firstScene=false;blend=1;sky.scene=preview;sky.drawSurface();
                            quickReadyMs=wallpaperMillis=SystemClock.uptimeMillis()-creationStarted;
                        }
                    }
                    BitmapFactory.Options full=new BitmapFactory.Options();full.inPreferredConfig=Bitmap.Config.ARGB_8888;
                    Bitmap photo=BitmapFactory.decodeResource(getResources(),res,full);
                    back=compose(photo,style,false,width,height);photo.recycle();
                    front=Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888);
                } else {
                    if(skySource==null) {
                        BitmapFactory.Options rgb=new BitmapFactory.Options();rgb.inPreferredConfig=Bitmap.Config.RGB_565;
                        skySource=BitmapFactory.decodeResource(getResources(),R.drawable.fjord_sky,rgb);
                        terrainSource=BitmapFactory.decodeResource(getResources(),R.drawable.fjord_terrain);
                    }
                    back=compose(skySource,style,false,width,height);
                    front=compose(terrainSource,style,true,width,height);
                }
                runOnUiThread(()->present(back,front,style,true));
            });
        }
        /** The quick picture of the style currently shown, which the full one replaces without a transition. */
        private volatile Bitmap quickScene;
        private void present(Bitmap back,Bitmap front,int style,boolean complete){
            if(isDestroyed() || requestedStyle!=style){back.recycle();front.recycle();return;}
            if(complete&&quickScene!=null&&sky.scene==quickScene){
                // The sharp picture takes the quick one's place; any fade in progress carries on with it.
                quickScene=null;sky.scene=back;terrain.scene=front;sky.drawSurface();return;
            }
            if(wallpaperMillis==0)wallpaperMillis=SystemClock.uptimeMillis()-creationStarted;
            // Photos and renders have no cut-out terrain: drop its full-screen surface (about 28 MB of buffers).
            terrain.setVisibility(style>=3?View.GONE:View.VISIBLE);
            FrameLayout.LayoutParams track=(FrameLayout.LayoutParams)skyTrack.getLayoutParams();int depth=style>=3?getResources().getDisplayMetrics().heightPixels+px(60):px(220)+px(30);
            if(track.height!=depth){track.height=depth;skyTrack.setLayoutParams(track);}
            if(sceneTransition!=null)sceneTransition.cancel();
            sky.previous=sky.scene;terrain.previous=terrain.scene;sky.scene=back;terrain.scene=front;
            // The very first picture fades in over the base colour instead of popping in after Home has drawn.
            if(motion() && (sky.previous!=null || firstScene)) {
                firstScene=false;
                sceneTransition=ValueAnimator.ofFloat(0,1);sceneTransition.setDuration(complete?420:300);sceneTransition.setInterpolator(ease);
                sceneTransition.addUpdateListener(a->{blend=(float)a.getAnimatedValue();sky.drawSurface();terrain.drawSurface();});
                sceneTransition.addListener(new AnimatorListenerAdapter(){@Override public void onAnimationEnd(Animator a){sky.previous=null;terrain.previous=null;blend=1;sky.drawSurface();terrain.drawSurface();}});
                blend=0;sceneTransition.start();
            } else {firstScene=false;sky.previous=null;terrain.previous=null;blend=1;sky.drawSurface();terrain.drawSurface();}
            syncAmbient();
        }
        private final class SceneLayer extends SurfaceView implements SurfaceHolder.Callback {
            final boolean foreground;
            volatile Bitmap scene,previous;
            final java.util.concurrent.atomic.AtomicBoolean drawPending=new java.util.concurrent.atomic.AtomicBoolean();
            final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            final RectF bounds=new RectF();
            WaterMesh water;
            int waterWidth,waterHeight;
            SceneLayer(boolean front) {
                super(MainActivity.this);foreground=front;
                if(front){setZOrderMediaOverlay(true);getHolder().setFormat(PixelFormat.TRANSLUCENT);}
                getHolder().addCallback(this);
            }
            @Override public void surfaceCreated(SurfaceHolder holder){drawSurface();}
            @Override public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){drawSurface();}
            @Override public void surfaceDestroyed(SurfaceHolder holder){animate().cancel();}
            void drawSurface() {
                if(!drawPending.compareAndSet(false,true))return;
                surfaceHandler.post(()->{try{drawSurfaceNow();}finally{drawPending.set(false);}});
            }
            void drawSurfaceNow() {
                if(!getHolder().getSurface().isValid())return;
                Canvas c=null;
                try {
                    c=getHolder().lockHardwareCanvas();if(c==null)return;
                    c.drawColor(foreground && scene!=null?Color.TRANSPARENT:base(requestedStyle),PorterDuff.Mode.SRC);
                    if(!foreground)c.translate(cloudX,cloudY);
                    // Sky uses a shallow surface, but the same virtual full-scene crop as terrain.
                    bounds.set(0,0,c.getWidth(),getResources().getDisplayMetrics().heightPixels+px(60));
                    if(previous!=null && blend<1) {
                        paint.setAlpha(Math.round(255*(1-blend)));c.drawBitmap(previous,null,bounds,paint);
                        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));paint.setAlpha(Math.round(255*blend));
                    } else if(blend<1) paint.setAlpha(Math.round(255*blend));
                    if(scene!=null) {
                        if(foreground && ambientRunning && previous==null && blend>=1 && requestedStyle<2) {
                            if(water==null || waterWidth!=c.getWidth() || waterHeight!=(int)bounds.height()) {
                                waterWidth=c.getWidth();waterHeight=(int)bounds.height();water=new WaterMesh(waterWidth,waterHeight,unit);
                            }
                            water.draw(c,scene,ambientSeconds,paint);
                        } else c.drawBitmap(scene,null,bounds,paint);
                    }
                    paint.setXfermode(null);paint.setAlpha(255);
                    HolidayArt art=holidayArt(requestedStyle);
                    if(!foreground&&snowVisible&&art!=null&&art.snow!=SNOW_NONE){
                        if(art.snow==SNOW_GLASS)snowArea.set(art.glass.left*bounds.width(),art.glass.top*bounds.height(),art.glass.right*bounds.width(),art.glass.bottom*bounds.height());
                        else snowArea.set(bounds);
                        snow.draw(c,snowArea,snowSeconds,art.snow==SNOW_GLASS);
                    }
                    float sky=fireworksBusy;
                    if(!foreground&&sky>=0&&art!=null&&art.snow!=SNOW_NONE){
                        // Over the city through the window, or in the open sky right of the greeting.
                        if(art.snow==SNOW_GLASS)snowArea.set(art.glass.left*bounds.width(),art.glass.top*bounds.height(),art.glass.right*bounds.width(),(art.glass.top+art.glass.height()*.55f)*bounds.height());
                        else snowArea.set(bounds.width()*.5f,bounds.height()*.15f,bounds.width()*.95f,bounds.height()*.42f);
                        fireworks.draw(c,snowArea,clockSeconds,sky);
                    }
                } catch(IllegalStateException|IllegalArgumentException ignored){/* Surface may disappear while the TV sleeps. */}
                finally{if(c!=null)try{getHolder().unlockCanvasAndPost(c);if(!foreground&&scene!=null&&!revealed)handler.postDelayed(revealUi,80); /* the compositor shows this buffer a frame or two later */}catch(RuntimeException ignored){}}
            }
        }
    }
    private static final String WALLPAPER_DESCRIPTION="Choose a background for Home. Silver is light by day and dark after sunset.";
    static final String[] WALLPAPERS={"Fjord","Dusk","Graphite","Milky Way","Calm Sea","Dawn","Silk","Silver"};
    /** Silver is one choice with two pictures: SILVER by day, SILVER_NIGHT after sunset (see variant()). */
    static final int SILVER=7,SILVER_NIGHT=WALLPAPERS.length;
    static final int[] PHOTOS={R.drawable.wp_milkyway,R.drawable.wp_sea,R.drawable.wp_dawn,R.drawable.wp_silk,R.drawable.wp_silver_day,R.drawable.wp_silver_night};
    static final int[] THUMBS={R.drawable.thumb_0,R.drawable.thumb_1,R.drawable.thumb_2,R.drawable.thumb_3,R.drawable.thumb_4,
        R.drawable.thumb_5,R.drawable.thumb_6,R.drawable.thumb_7};

    /** Christmas mode's own wallpapers. They never replace the everyday one: turning the mode off brings it back. */
    static final int HOLIDAY=32;
    static boolean holiday(int style){return style>=HOLIDAY;}
    /** Where snow may fall on a picture: everywhere, only behind a window's glass, or nowhere (an interior). */
    static final int SNOW_SKY=0,SNOW_GLASS=1,SNOW_NONE=2;
    /** Which Home layouts leave the picture's subject in view; Automatic picks among them. */
    static final int FITS_FULL=1,FITS_SIX=2,FITS_THREE=4,FITS_OPEN=8;
    static final class HolidayArt {
        final String name;final int photo,thumb,snow,fits;final RectF glass;
        /** A winter or New Year picture rather than a Christmas one: Automatic prefers these after Christmas. */
        final boolean winter;
        /** A daylight picture, where fireworks would not show. */
        final boolean dawn;
        HolidayArt(String name,int photo,int thumb,int snow,RectF glass,int fits){this.name=name;this.photo=photo;this.thumb=thumb;this.snow=snow;this.glass=glass;this.fits=fits;
            dawn=name.equals("Frosted Pines");
            winter=name.equals("Christmas Chalet")||name.equals("Northern Lights")||name.equals("New Year by the River")||name.equals("Frosted Pines");}
    }
    // Glass rectangles: safe areas inside each window, normalised to the photograph before display overscan.
    static final HolidayArt[] HOLIDAYS={
        new HolidayArt("Christmas Chalet",R.drawable.wp_christmas_chalet,R.drawable.thumb_christmas_chalet,SNOW_SKY,null,FITS_SIX|FITS_OPEN),
        new HolidayArt("Northern Lights",R.drawable.wp_aurora_cabin,R.drawable.thumb_aurora_cabin,SNOW_SKY,null,FITS_SIX|FITS_THREE|FITS_OPEN),
        new HolidayArt("Christmas Market",R.drawable.wp_christmas_market,R.drawable.thumb_christmas_market,SNOW_SKY,null,FITS_SIX|FITS_OPEN),
        new HolidayArt("Christmas City Lights",R.drawable.wp_city_lights,R.drawable.thumb_city_lights,SNOW_GLASS,new RectF(.647f,.17f,.99f,.615f),FITS_THREE|FITS_OPEN),
        new HolidayArt("Alpine Fireside",R.drawable.wp_alpine_fireside,R.drawable.thumb_alpine_fireside,SNOW_GLASS,new RectF(.822f,.20f,.981f,.645f),FITS_SIX),
        new HolidayArt("Christmas by the Window",R.drawable.wp_christmas_window,R.drawable.thumb_christmas_window,SNOW_NONE,null,FITS_SIX|FITS_OPEN),
        new HolidayArt("Christmas in Paris",R.drawable.wp_eiffel_christmas,R.drawable.thumb_eiffel_christmas,SNOW_SKY,null,FITS_THREE|FITS_OPEN),
        new HolidayArt("Christmas in New York",R.drawable.wp_liberty_christmas,R.drawable.thumb_liberty_christmas,SNOW_SKY,null,FITS_SIX|FITS_THREE|FITS_OPEN),
        new HolidayArt("New Year by the River",R.drawable.wp_new_year_river,R.drawable.thumb_new_year_river,SNOW_SKY,null,FITS_FULL),
        new HolidayArt("Frosted Pines",R.drawable.wp_frosted_pines,R.drawable.thumb_frosted_pines,SNOW_SKY,null,FITS_FULL|FITS_THREE),
    };
    static HolidayArt holidayArt(int style){return holiday(style)?HOLIDAYS[Math.max(0,Math.min(HOLIDAYS.length-1,style-HOLIDAY))]:null;}
    private static RectF wallpaperGlass(int style){HolidayArt art=holidayArt(style);return art!=null&&art.snow==SNOW_GLASS?art.glass:null;}
    /** Pictures whose window must line up with the snow: no parallax and no drifting. */
    private static boolean wallpaperFixed(int style){HolidayArt art=holidayArt(style);return art!=null&&art.snow!=SNOW_SKY;}
    private static int wallpaperThumb(int style){HolidayArt art=holidayArt(style);return art!=null?art.thumb:THUMBS[Math.min(style,SILVER)];}
    private static String wallpaperName(int style){HolidayArt art=holidayArt(style);return art!=null?art.name:WALLPAPERS[Math.min(style,SILVER)];}
    static final class App {String pkg,label,description,tag;Bitmap icon,banner;int color;long updatedAt;}
    private int colorFor(String pkg) {
        if(pkg.contains("youtube.tv"))return 0xFFF6F5F5;
        if(pkg.contains("netflix"))return 0xFF141414;
        if(pkg.contains("soundcloud"))return 0xFFFF6900;
        if(pkg.contains("ted.android"))return 0xFFF5F5F5;
        if(pkg.contains("phlox"))return 0xFF304B6C;
        if(pkg.contains("stream.tv"))return 0xFF265EAF;
        if(pkg.contains("tvmusic"))return 0xFF26131B;
        if(pkg.contains("amazon"))return 0xFF142C3E;
        return 0xFF293341;
    }
    private String tagFor(String pkg) {
        if(pkg.contains("youtube.tv"))return "WATCH YOUR WAY";
        if(pkg.contains("netflix"))return "TIME FOR A GREAT STORY";
        if(pkg.contains("soundcloud")||pkg.contains("tvmusic"))return "THE SOUND OF YOUR EVENING";
        if(pkg.contains("ted.android"))return "IDEAS WORTH EXPLORING";
        if(pkg.contains("phlox"))return "A WINDOW TO YOUR WORLD";
        return "YOUR SPACE";
    }
    private String descriptionFor(String pkg) {
        if(pkg.contains("youtube.tv"))return "Favorite creators. New discoveries. A bigger screen.";
        if(pkg.contains("netflix"))return "Great stories. Even better evenings.";
        if(pkg.contains("soundcloud"))return "Find your sound. Set the mood.";
        if(pkg.contains("tvmusic"))return "The artists you love. The mood you are in.";
        if(pkg.contains("ted.android"))return "A new perspective can change everything.";
        if(pkg.contains("phlox"))return "The web, from the comfort of your sofa.";
        if(pkg.contains("disney"))return "Stories for every age, all in one place.";
        if(pkg.contains("spotify"))return "Your music and podcasts, on the big speakers.";
        if(pkg.contains("amazon"))return "Movies and series for your next great evening.";
        return "Your apps. Always within reach.";
    }
}

package dev.luma.tv;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.animation.ValueAnimator;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.PathInterpolator;
import org.json.JSONException;
import org.json.JSONObject;

/** "Luma Phone Remote" in the TV's Accessibility settings: what the phone remote needs to act in any app. It
 *  draws the pointer, taps and scrolls with gestures, types into the focused text field and presses Back, Home
 *  and the arrows. It does nothing while no phone is connected: it then asks for no accessibility events at all,
 *  and its only window, the pointer, is hidden. */
public final class RemoteControl extends AccessibilityService {
    static volatile RemoteControl live;
    private final Handler main=new Handler(Looper.getMainLooper());
    private WindowManager windows;
    private Pointer pointer;
    private WindowManager.LayoutParams layout;
    private float x=-1,y=-1,pendingX,pendingY,scrollX,scrollY;
    private boolean framePending,scrolling,fingerDown;
    private final Runnable hide=()->{if(pointer!=null)pointer.fade();};
    private final Runnable fieldCheck=this::checkField;
    private final Choreographer.FrameCallback frame=t->applyMove();

    static boolean enabled(Context c){
        String list=Settings.Secure.getString(c.getContentResolver(),Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if(list==null)return false;ComponentName me=new ComponentName(c,RemoteControl.class);
        for(String s:list.split(":")){ComponentName n=ComponentName.unflattenFromString(s);if(me.equals(n))return true;}
        return false;
    }

    @Override protected void onServiceConnected(){
        Diag.init(this);
        Lang.init(this);
        windows=(WindowManager)getSystemService(WINDOW_SERVICE);
        live=this;
        filterKeys();
        Remote remote=Remote.get(this);
        watch(remote.phones()>0);
        remote.sync();remote.accessChanged();
    }
    @Override public boolean onUnbind(android.content.Intent intent){gone();return super.onUnbind(intent);}
    @Override public void onDestroy(){gone();super.onDestroy();}
    private void gone(){
        if(live!=this)return;live=null;main.removeCallbacksAndMessages(null);
        if(pointer!=null){try{windows.removeView(pointer);}catch(RuntimeException ignored){}pointer=null;}
        Remote.get(this).accessChanged();
    }
    @Override public void onInterrupt(){}

    /* ---------- Voice ---------- */

    /** While Luma's voice owns the mic button: sees the remote's keys (remotes that send Search), and windows opening
     *  (remotes that hand their microphone straight to Google Assistant). Otherwise every key goes straight to apps. */
    void filterKeys(){
        main.post(()->{
            AccessibilityServiceInfo info=getServiceInfo();if(info==null)return;
            int flags=Voice.get(this).ownsMic()?info.flags|AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS:info.flags&~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            if(info.flags!=flags){info.flags=flags;setServiceInfo(info);}
            watch(watching);
        });
    }
    /** Google TV's remotes (the Xiaomi stick's among them) send no key for the mic button: the TV's remote service
     *  opens Google Assistant with the remote's audio. When Assistant's voice window opens, Luma closes it at once and
     *  listens itself; the remote's microphone is then Luma's for the TV's own speech recognizer. */
    private static final String ASSISTANT="com.google.android.katniss";
    private long assistantSeen;
    private boolean assistantOpened(AccessibilityEvent e){
        if(e.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED||!ASSISTANT.contentEquals(String.valueOf(e.getPackageName())))return false;
        Voice voice=Voice.get(this);
        if(!voice.ownsMic())return false;
        long now=SystemClock.uptimeMillis();if(now-assistantSeen<1500)return true;assistantSeen=now;
        android.util.Log.i("LumaVoice","Assistant opened ("+e.getClassName()+"): Luma listens instead");
        performGlobalAction(GLOBAL_ACTION_BACK);
        // Assistant lets go of the remote's microphone as its window closes.
        main.postDelayed(()->{if(!voice.listening())voice.toggle();},260);
        return true;
    }
    /** The mic button opens Luma's voice in any app; Back while it listens stops it. Every other key passes. */
    @Override protected boolean onKeyEvent(KeyEvent e){
        int key=e.getKeyCode();Voice voice=Voice.get(this);
        if(Voice.micKey(key)&&voice.ownsMic()){if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)voice.toggle();return true;}
        if(key==KeyEvent.KEYCODE_BACK&&voice.listening()){if(e.getAction()==KeyEvent.ACTION_UP)voice.cancel();return true;}
        return false;
    }

    /** Accessibility events only while a phone is connected, and only those that may move the text focus. */
    private boolean watching;
    void watch(boolean on){
        main.post(()->{
            watching=on;
            AccessibilityServiceInfo info=getServiceInfo();if(info==null)return;
            int types=(on?AccessibilityEvent.TYPE_VIEW_FOCUSED|AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED:0)|(Voice.get(this).ownsMic()?AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED:0);
            if(info.eventTypes!=types){info.eventTypes=types;setServiceInfo(info);}
            if(on)checkField();else{fingerDown=false;hide.run();}
        });
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event){
        if(assistantOpened(event)||!watching)return;
        main.removeCallbacks(fieldCheck);main.postDelayed(fieldCheck,120);
    }
    /** Tells phones whether a text field has the focus, so they can offer the keyboard with its text. */
    private void checkField(){
        AccessibilityNodeInfo f=editable(false);
        try{
            JSONObject o=new JSONObject().put("edit",f!=null);
            if(f!=null){
                CharSequence text=Build.VERSION.SDK_INT>=26&&f.isShowingHintText()?null:f.getText();
                CharSequence hint=Build.VERSION.SDK_INT>=26?f.getHintText():null;
                o.put("text",f.isPassword()||text==null?"":text.toString()).put("hint",hint==null?"":hint.toString()).put("password",f.isPassword());
            }
            Remote.get(this).field(o.toString());
        }catch(JSONException ignored){}
    }
    /** The focused editable field; with search, the first one on screen when nothing editable has the focus. */
    private AccessibilityNodeInfo editable(boolean search){
        AccessibilityNodeInfo f=findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if(f!=null&&f.isEditable())return f;
        if(!search)return null;
        AccessibilityNodeInfo root=getRootInActiveWindow();
        return root==null?null:firstEditable(root,0);
    }
    private static AccessibilityNodeInfo firstEditable(AccessibilityNodeInfo n,int depth){
        if(n.isEditable()&&n.isVisibleToUser())return n;
        if(depth>30)return null;
        for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c==null)continue;AccessibilityNodeInfo e=firstEditable(c,depth+1);if(e!=null)return e;}
        return null;
    }

    /* ---------- Pointer ---------- */

    private Point screen(){DisplayMetrics m=new DisplayMetrics();windows.getDefaultDisplay().getRealMetrics(m);return new Point(m.widthPixels,m.heightPixels);}
    /** Called from the phone's thread: moves add up and are drawn once per frame. */
    void move(float dx,float dy){
        synchronized(this){pendingX+=dx;pendingY+=dy;if(framePending)return;framePending=true;}
        main.post(()->Choreographer.getInstance().postFrameCallback(frame));
    }
    private void applyMove(){
        float dx,dy;synchronized(this){dx=pendingX;dy=pendingY;pendingX=pendingY=0;framePending=false;}
        Point s=screen();float scale=s.x/1000f;
        if(x<0){x=s.x/2f;y=s.y/2f;}
        x=clamp(x+dx*scale,s.x);y=clamp(y+dy*scale,s.y);
        show();
    }
    /** Air Mouse's Center: the pointer to the middle of the screen, where the phone is now pointing. */
    void center(){main.post(()->{Point s=screen();synchronized(this){pendingX=pendingY=0;}x=s.x/2f;y=s.y/2f;show();});}
    private static float clamp(float v,int size){return Math.max(0,Math.min(size-1,v));}
    private void show(){
        if(pointer==null){
            pointer=new Pointer(this,screen().x/960f);
            int box=pointer.box;
            layout=new WindowManager.LayoutParams(box,box,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    |WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS|WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,PixelFormat.TRANSLUCENT);
            layout.gravity=Gravity.TOP|Gravity.LEFT;layout.setTitle("Luma pointer");
            if(Build.VERSION.SDK_INT>=28)layout.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            place();
            try{windows.addView(pointer,layout);}catch(RuntimeException e){pointer=null;return;}
        }else{place();windows.updateViewLayout(pointer,layout);}
        pointer.appear();
        main.removeCallbacks(hide);if(!fingerDown)main.postDelayed(hide,1500);
    }
    /** A finger on the phone's touchpad shows the pointer where it is, before it moves, and keeps it there; once the
     *  finger lifts it fades after a moment. A finger resting on the pad for long still lets it go after 8 s. */
    void touch(boolean down){
        main.post(()->{
            fingerDown=down;
            if(down){if(x<0)applyMove();else show();main.removeCallbacks(hide);main.postDelayed(hide,8000);}
            else if(pointer!=null&&pointer.isShown()){main.removeCallbacks(hide);main.postDelayed(hide,1500);}
        });
    }
    private void place(){layout.x=Math.round(x)-pointer.box/2;layout.y=Math.round(y)-pointer.box/2;}

    /** Gestures are real touches, so they work in any app. Some TVs (a TCL with Android 12 among them) accept a
     *  gesture and then cancel it at once (a TV has no real touches that could interrupt one): they never install the system's touch injector. Then taps and scrolls go through
     *  accessibility instead: the control under the pointer is clicked, held or scrolled. */
    private boolean touchless;
    void tap(boolean hold){
        main.post(()->{
            if(x<0)applyMove();
            show();pointer.press(hold);
            final float px=x,py=y;
            if(touchless){Adb adb=Adb.get(this);if(adb.ready())adb.tap(px,py,hold);else pressAt(px,py,hold);return;}
            // TV apps often take a first touch as focus only (focusable in touch mode): focus what is under the
            // pointer first, so one tap clicks it, as it would with a remote's OK.
            if(!hold){AccessibilityNodeInfo n=nodeAt(px,py,AccessibilityNodeInfo.ACTION_CLICK);if(n!=null&&n.isFocusable()&&!n.isFocused())n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);}
            Path p=new Path();p.moveTo(px,py);final int duration=hold?650:45;
            boolean ok;
            try{ok=dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p,0,duration)).build(),new GestureResultCallback(){
                @Override public void onCancelled(GestureDescription g){touchless=true;pressAt(px,py,hold);}},main);}
            catch(RuntimeException e){ok=false;}
            if(!ok){touchless=true;pressAt(px,py,hold);}
        });
    }
    /** Clicks (or long-clicks) the innermost control on screen under the point. */
    private void pressAt(float px,float py,boolean hold){
        AccessibilityNodeInfo n=nodeAt(px,py,hold?AccessibilityNodeInfo.ACTION_LONG_CLICK:AccessibilityNodeInfo.ACTION_CLICK);
        if(n==null)return;
        if(!hold&&n.isFocusable()&&!n.isFocused())n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        n.performAction(hold?AccessibilityNodeInfo.ACTION_LONG_CLICK:AccessibilityNodeInfo.ACTION_CLICK);
    }
    /** The innermost node under the point that offers the action (a clickable or scrollable ancestor of what is
     *  there), in the windows on screen from the top one down. */
    private AccessibilityNodeInfo nodeAt(float px,float py,int action){
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> list=getWindows();
        Rect r=new Rect();
        if(list!=null)for(android.view.accessibility.AccessibilityWindowInfo w:list){
            w.getBoundsInScreen(r);if(!r.contains((int)px,(int)py))continue;
            AccessibilityNodeInfo root=w.getRoot();if(root==null)continue;
            AccessibilityNodeInfo hit=deepest(root,px,py,0);
            for(AccessibilityNodeInfo n=hit;n!=null;n=n.getParent())if(offers(n,action))return n;
            if(w.getType()==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION)break;
        }
        AccessibilityNodeInfo root=getRootInActiveWindow();if(root==null)return null;
        for(AccessibilityNodeInfo n=deepest(root,px,py,0);n!=null;n=n.getParent())if(offers(n,action))return n;
        return null;
    }
    private static boolean offers(AccessibilityNodeInfo n,int action){
        if(action==AccessibilityNodeInfo.ACTION_CLICK&&n.isClickable())return true;
        if(action==AccessibilityNodeInfo.ACTION_LONG_CLICK&&n.isLongClickable())return true;
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD&&n.isScrollable())return true;
        return (n.getActions()&action)!=0;
    }
    private static AccessibilityNodeInfo deepest(AccessibilityNodeInfo n,float px,float py,int depth){
        if(depth>40)return n;Rect r=new Rect();
        // The last child drawn on top wins, as it would for a touch.
        for(int i=n.getChildCount()-1;i>=0;i--){
            AccessibilityNodeInfo c=n.getChild(i);if(c==null||!c.isVisibleToUser())continue;
            c.getBoundsInScreen(r);if(r.contains((int)px,(int)py))return deepest(c,px,py,depth+1);
        }
        return n;
    }

    /** Two-finger scrolling: each gesture carries what the fingers moved while the previous one ran. Every gesture
     *  is a new touch, and apps ignore a touch's first few pixels (touch slop); the swipe starts that much earlier,
     *  so what the content moves matches what the fingers moved. Without touches it scrolls the list under the
     *  pointer a step at a time. */
    void scroll(float dx,float dy){main.post(()->{Point s=screen();scrollX+=dx*s.x/1000f;scrollY+=dy*s.x/1000f;nextScroll();});}
    private long lastStep;
    private void nextScroll(){
        if(scrolling||Math.abs(scrollX)+Math.abs(scrollY)<6)return;
        if(x<0)applyMove();
        Point s=screen();
        show();
        Adb adb=Adb.get(this);
        if(touchless&&!adb.ready()){stepScroll(s);return;}
        if(touchless&&!listUnder()){keyScroll(s);return;}
        float max=s.y*.45f;
        float lx=Math.max(-max,Math.min(max,scrollX)),ly=Math.max(-max,Math.min(max,scrollY));scrollX=scrollY=0;
        float length=(float)Math.hypot(lx,ly),slop=ViewConfiguration.get(this).getScaledTouchSlop()+2;
        float ux=lx/length,uy=ly/length;
        // Start where the whole swipe stays on screen, near the pointer.
        float sx=x-ux*slop,sy=y-uy*slop,ex=x+lx,ey=y+ly;
        float shiftX=Math.min(0,s.x-2-Math.max(sx,ex))+Math.max(0,1-Math.min(sx,ex)),shiftY=Math.min(0,s.y-2-Math.max(sy,ey))+Math.max(0,1-Math.min(sy,ey));
        sx+=shiftX;ex+=shiftX;sy+=shiftY;ey+=shiftY;
        if(touchless){
            // The shell's touches are real ones: the same swipe, and the next one once it has run.
            adb.swipe(clamp(sx,s.x),clamp(sy,s.y),clamp(ex,s.x),clamp(ey,s.y),110);
            scrolling=true;main.postDelayed(()->{scrolling=false;nextScroll();},140);return;
        }
        Path p=new Path();p.moveTo(clamp(sx,s.x),clamp(sy,s.y));p.lineTo(clamp(ex,s.x),clamp(ey,s.y));
        try{
            scrolling=dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p,0,110)).build(),new GestureResultCallback(){
                @Override public void onCompleted(GestureDescription g){scrolling=false;nextScroll();}
                @Override public void onCancelled(GestureDescription g){scrolling=false;touchless=true;scrollX+=lxSaved;scrollY+=lySaved;nextScroll();}
                final float lxSaved=lx,lySaved=ly;
            },main);
        }catch(RuntimeException e){scrolling=false;}
        if(!scrolling){touchless=true;scrollX+=lx;scrollY+=ly;nextScroll();}
    }
    /** Whether there is a list to drag under the pointer (or around the focus); apps that draw everything themselves
     *  (YouTube) show none, and don't scroll by touch either. */
    private boolean listUnder(){
        if(nodeAt(x,y,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)!=null)return true;
        for(AccessibilityNodeInfo n=findFocus(AccessibilityNodeInfo.FOCUS_INPUT);n!=null;n=n.getParent())if(n.isScrollable())return true;
        return false;
    }
    /** Scrolling as arrows, for those apps: one press per eighth of the screen the fingers travel, at most eight a second. */
    private void keyScroll(Point s){
        float step=s.y*.125f;
        if(Math.abs(scrollX)<step&&Math.abs(scrollY)<step)return;
        long now=SystemClock.uptimeMillis();
        if(now-lastStep<120){main.postDelayed(this::nextScroll,120-(now-lastStep));return;}
        boolean vertical=Math.abs(scrollY)>=Math.abs(scrollX);
        boolean forward=vertical?scrollY<0:scrollX<0;
        if(vertical){scrollY-=Math.signum(scrollY)*step;scrollX=0;}else{scrollX-=Math.signum(scrollX)*step;scrollY=0;}
        lastStep=now;
        Adb.get(this).key(vertical?(forward?KeyEvent.KEYCODE_DPAD_DOWN:KeyEvent.KEYCODE_DPAD_UP):(forward?KeyEvent.KEYCODE_DPAD_RIGHT:KeyEvent.KEYCODE_DPAD_LEFT));
        main.post(this::nextScroll);
    }
    /** One page of the list under the pointer per quarter of the screen the fingers travel, at most four a second. */
    private void stepScroll(Point s){
        float step=s.y*.22f;
        if(Math.abs(scrollX)<step&&Math.abs(scrollY)<step)return;
        long now=SystemClock.uptimeMillis();
        if(now-lastStep<240){main.postDelayed(this::nextScroll,240-(now-lastStep));return;}
        boolean vertical=Math.abs(scrollY)>=Math.abs(scrollX);
        // Fingers moving up bring what is below into view, as on a phone: the list scrolls forward.
        boolean forward=vertical?scrollY<0:scrollX<0;
        if(vertical){scrollY-=Math.signum(scrollY)*step;scrollX=0;}else{scrollX-=Math.signum(scrollX)*step;scrollY=0;}
        lastStep=now;
        AccessibilityNodeInfo n=nodeAt(x,y,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        if(n==null){AccessibilityNodeInfo f=findFocus(AccessibilityNodeInfo.FOCUS_INPUT);for(n=f;n!=null&&!n.isScrollable();n=n.getParent());}
        if(n!=null){
            AccessibilityNodeInfo.AccessibilityAction directed=vertical?(forward?AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN:AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                :(forward?AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT:AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT);
            if(!(n.getActionList().contains(directed)&&n.performAction(directed.getId())))
                n.performAction(forward?AccessibilityNodeInfo.ACTION_SCROLL_FORWARD:AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        main.post(this::nextScroll);
    }

    /* ---------- Keys and text ---------- */

    void key(String key,Remote.Phone from){
        main.post(()->{
            // Keys mean the focus is in charge again: the pointer steps aside at once.
            main.removeCallbacks(hide);if(pointer!=null&&pointer.isShown()&&!key.equals("ok"))pointer.fade();
            switch(key){
                case "back":performGlobalAction(GLOBAL_ACTION_BACK);return;
                case "home":performGlobalAction(GLOBAL_ACTION_HOME);return;
                case "recents":performGlobalAction(GLOBAL_ACTION_RECENTS);return;
                case "settings":performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);return;
            }
            int global=-1,direction=0,code;
            switch(key){
                case "up":global=16;direction=View.FOCUS_UP;code=KeyEvent.KEYCODE_DPAD_UP;break;
                case "down":global=17;direction=View.FOCUS_DOWN;code=KeyEvent.KEYCODE_DPAD_DOWN;break;
                case "left":global=18;direction=View.FOCUS_LEFT;code=KeyEvent.KEYCODE_DPAD_LEFT;break;
                case "right":global=19;direction=View.FOCUS_RIGHT;code=KeyEvent.KEYCODE_DPAD_RIGHT;break;
                case "ok":global=20;code=KeyEvent.KEYCODE_DPAD_CENTER;break;
                default:return;
            }
            // Android 13 presses the arrows itself (GLOBAL_ACTION_DPAD_*); before it, Luma's keyboard presses them.
            if(Build.VERSION.SDK_INT>=33&&performGlobalAction(global))return;
            Adb adb=Adb.get(this);
            if(adb.ready()){adb.key(code);return;}
            // Without the TV's debug shell, the focus moves through accessibility, which only some apps follow.
            if(Adb.useful()&&!adb.approved())Remote.get(this).keysMissing(from);
            AccessibilityNodeInfo focus=findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if(focus==null){
                AccessibilityNodeInfo root=getRootInActiveWindow();
                if(root!=null&&direction!=0){AccessibilityNodeInfo first=firstFocusable(root,0);if(first!=null&&first.performAction(AccessibilityNodeInfo.ACTION_FOCUS))return;}
                if(key.equals("ok")&&pointer!=null&&pointer.isShown()){tap(false);return;}
                Remote.get(this).notice(from,"This app doesn't take arrows from the phone. Use the touchpad.");return;
            }
            if(direction==0){if(!focus.performAction(AccessibilityNodeInfo.ACTION_CLICK))clickAt(focus);return;}
            AccessibilityNodeInfo next=focus.focusSearch(direction);
            if(next!=null&&next.performAction(AccessibilityNodeInfo.ACTION_FOCUS))return;
            // At the edge of a list, scroll it the arrow's way so the next items can take the focus.
            for(AccessibilityNodeInfo n=focus.getParent();n!=null;n=n.getParent())
                if(n.isScrollable()&&n.performAction(direction==View.FOCUS_DOWN||direction==View.FOCUS_RIGHT?AccessibilityNodeInfo.ACTION_SCROLL_FORWARD:AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))return;
        });
    }
    private static AccessibilityNodeInfo firstFocusable(AccessibilityNodeInfo n,int depth){
        if(n.isFocusable()&&n.isVisibleToUser())return n;
        if(depth>30)return null;
        for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c==null)continue;AccessibilityNodeInfo f=firstFocusable(c,depth+1);if(f!=null)return f;}
        return null;
    }
    private void clickAt(AccessibilityNodeInfo node){
        Rect r=new Rect();node.getBoundsInScreen(r);if(r.isEmpty())return;
        Path p=new Path();p.moveTo(r.exactCenterX(),r.exactCenterY());
        try{dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p,0,45)).build(),null,null);}catch(RuntimeException ignored){}
    }
    /** The phone sends the whole text of its field; it replaces the TV field's text. */
    void text(String value,Remote.Phone from){
        main.post(()->{
            AccessibilityNodeInfo f=editable(true);
            if(f==null){Remote.get(this).notice(from,"Select a text field on the TV first.");return;}
            Bundle args=new Bundle();args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);
            if(!f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args)){Remote.get(this).notice(from,"This text field doesn't accept text from the phone.");return;}
            Bundle end=new Bundle();end.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,value.length());end.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,value.length());
            f.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION,end);
        });
    }
    /** The keyboard's Go/Search key. */
    void enter(Remote.Phone from){
        main.post(()->{
            AccessibilityNodeInfo f=editable(true);
            if(f!=null&&Build.VERSION.SDK_INT>=30&&f.performAction(android.R.id.accessibilityActionImeEnter))return;
            Remote.get(this).notice(from,"Press Search on the TV's keyboard.");
        });
    }
    /** Puts the TV to sleep; false when this TV doesn't let a service do that. */
    boolean sleep(){return Build.VERSION.SDK_INT>=28&&performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);}

    /** The pointer: a soft white disc, like iPadOS's, that dips when it taps and rings when it holds. */
    static final class Pointer extends View {
        final int box;final float radius;
        private final Paint fill=new Paint(Paint.ANTI_ALIAS_FLAG),ring=new Paint(Paint.ANTI_ALIAS_FLAG),pulse=new Paint(Paint.ANTI_ALIAS_FLAG);
        private float press=1,wave=1;private boolean hold,fading;
        private ValueAnimator pressAnim;
        private final PathInterpolator ease=new PathInterpolator(.22f,1f,.36f,1f);
        Pointer(Context c,float unit){
            super(c);radius=8.5f*unit;box=Math.round(radius*5);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            fill.setColor(0xF5FFFFFF);fill.setShadowLayer(4*unit,0,1.2f*unit,0x59000000);
            ring.setStyle(Paint.Style.STROKE);ring.setStrokeWidth(Math.max(1,.75f*unit));ring.setColor(0x26000000);
            pulse.setStyle(Paint.Style.STROKE);
        }
        void appear(){
            if(getVisibility()!=VISIBLE||fading){fading=false;animate().cancel();setVisibility(VISIBLE);setAlpha(getAlpha()>.9f?getAlpha():0);animate().alpha(1).setDuration(140).setListener(null).start();}
        }
        void fade(){
            fading=true;
            animate().alpha(0).setDuration(450).withEndAction(()->{if(fading)setVisibility(INVISIBLE);}).start();
        }
        void press(boolean held){
            hold=held;if(pressAnim!=null)pressAnim.cancel();
            pressAnim=ValueAnimator.ofFloat(0,1);pressAnim.setDuration(held?750:420);pressAnim.setInterpolator(ease);
            pressAnim.addUpdateListener(a->{float t=(float)a.getAnimatedValue();
                // Dips to 72% in the first third, springs back; a ring spreads out and fades.
                press=t<.25f?1-.28f*(t/.25f):.72f+.28f*(float)(1-Math.pow(1-(t-.25f)/.75f,3));wave=t;invalidate();});
            pressAnim.start();
        }
        @Override protected void onDraw(Canvas c){
            float cx=getWidth()/2f,cy=getHeight()/2f;
            if(wave<1){
                pulse.setStrokeWidth(radius*.22f*(1-wave)+1);pulse.setColor(hold?0xFF8E7CFF:0xFFFFFFFF);pulse.setAlpha(Math.round(200*(1-wave)));
                c.drawCircle(cx,cy,radius*(1+wave*1.25f),pulse);
            }
            float r=radius*press;
            c.drawCircle(cx,cy,r,fill);c.drawCircle(cx,cy,r,ring);
        }
        @Override protected void onDetachedFromWindow(){if(pressAnim!=null)pressAnim.cancel();super.onDetachedFromWindow();}
    }
}

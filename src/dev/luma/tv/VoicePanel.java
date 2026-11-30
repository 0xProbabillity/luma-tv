package dev.luma.tv;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

/** Luma's voice, on screen: a dark glass capsule low in the middle of the TV. A glowing orb breathes with your voice
 *  while it listens and turns while it works; beside it, what it heard and then what it did. It never takes the
 *  focus or a touch: the app underneath keeps the remote. */
final class VoicePanel extends FrameLayout {
    enum State {LISTENING,THINKING,DONE,FAILED}
    private final float unit;
    private final Orb orb;
    private final TextView caption,line;
    private final PathInterpolator ease=new PathInterpolator(.22f,1f,.36f,1f),spring=new PathInterpolator(.3f,1.35f,.4f,1f);
    final int width,height,margin;

    VoicePanel(Context c,float unit){
        super(c);this.unit=unit;
        setClipChildren(false);setClipToPadding(false);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        width=px(560);height=px(84);margin=px(28); // room around the capsule for its shadow
        FrameLayout capsule=new FrameLayout(c);
        GradientDrawable glass=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xF2232329,0xF5141418});
        glass.setCornerRadius(px(42));glass.setStroke(Math.max(1,px(.8f)),0x24FFFFFF);
        capsule.setBackground(glass);capsule.setElevation(px(18));capsule.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        LayoutParams lp=new LayoutParams(width,height);lp.gravity=Gravity.CENTER;addView(capsule,lp);
        orb=new Orb(c);capsule.addView(orb,at(64,64,14,10));
        caption=label(c,12.5f,0x99FFFFFF,"sans-serif-medium");capsule.addView(caption,at(452,18,92,17));
        line=label(c,19,0xFFFFFFFF,"sans-serif-medium");capsule.addView(line,at(452,28,92,38));
    }
    private int px(float v){return Math.round(v*unit);}
    private LayoutParams at(float w,float h,float x,float y){LayoutParams p=new LayoutParams(px(w),px(h));p.setMarginStart(px(x));p.topMargin=px(y);return p;}
    private TextView label(Context c,float size,int color,String family){
        TextView t=new TextView(c);t.setTextColor(color);t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));t.setTypeface(Typeface.create(family,Typeface.NORMAL));
        t.setIncludeFontPadding(false);t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);return t;
    }
    int windowWidth(){return width+margin*2;}
    int windowHeight(){return height+margin*2;}

    /** The capsule rises into place; with reduced motion it simply appears. */
    void enter(boolean motion){
        View capsule=getChildAt(0);
        if(!motion){setAlpha(1);return;}
        setAlpha(0);animate().alpha(1).setDuration(200).setInterpolator(ease).start();
        capsule.setTranslationY(px(26));capsule.setScaleX(.92f);capsule.setScaleY(.92f);
        capsule.animate().translationY(0).scaleX(1).scaleY(1).setDuration(520).setInterpolator(spring).start();
    }
    void leave(boolean motion,Runnable done){
        View capsule=getChildAt(0);
        if(!motion){done.run();return;}
        capsule.animate().translationY(px(16)).scaleX(.96f).scaleY(.96f).setDuration(260).setInterpolator(ease).start();
        animate().alpha(0).setDuration(240).setInterpolator(ease).withEndAction(done).start();
    }

    void show(State state,String top,String main){
        orb.set(state);
        swap(caption,top);swap(line,main);
        line.setTextColor(state==State.FAILED?0xFFFFB4AB:0xFFFFFFFF);
    }
    /** New words fade in where the old ones were; live transcription only replaces the text. */
    private void swap(TextView t,String text){
        if(text==null)text="";
        if(text.contentEquals(t.getText()))return;
        boolean grow=t.getText().length()>0&&text.startsWith(t.getText().toString());
        t.setText(text);
        if(!grow){t.animate().cancel();t.setAlpha(.0f);t.setTranslationY(px(4));t.animate().alpha(1).translationY(0).setDuration(240).setInterpolator(ease).start();}
    }
    /** The voice's loudness, from the recognizer (about -2…10 dB). */
    void level(float rms){orb.level(rms);}

    /** A sphere of indigo, violet and rose light that slowly turns. Listening, it swells with the voice; working,
     *  it spins and pulses; done, it settles into a calm glow; failed, it dims. */
    static final class Orb extends View {
        private final Paint glow=new Paint(Paint.ANTI_ALIAS_FLAG),body=new Paint(Paint.ANTI_ALIAS_FLAG),sheen=new Paint(Paint.ANTI_ALIAS_FLAG),ring=new Paint(Paint.ANTI_ALIAS_FLAG);
        private State state=State.LISTENING;
        private float target,level,angle,ringPhase;
        private long last;
        private final Matrix spin=new Matrix();
        private SweepGradient sweep;
        Orb(Context c){super(c);ring.setStyle(Paint.Style.STROKE);setLayerType(LAYER_TYPE_HARDWARE,null);}
        void set(State s){state=s;if(s!=State.LISTENING)target=0;invalidate();}
        void level(float rms){target=Math.max(0,Math.min(1,(rms+1)/9f));}
        @Override protected void onSizeChanged(int w,int h,int ow,int oh){
            sweep=new SweepGradient(w/2f,h/2f,new int[]{0xFF5B5BFF,0xFF9B5CFF,0xFFFF6FB5,0xFF5FA8FF,0xFF5B5BFF},null);
            body.setShader(sweep);
            sheen.setShader(new RadialGradient(w*.38f,h*.32f,w*.36f,0xB3FFFFFF,0x00FFFFFF,Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(Canvas c){
            long now=SystemClock.uptimeMillis();float dt=last==0?0:Math.min(.05f,(now-last)/1000f);last=now;
            level+=(target-level)*Math.min(1,dt*14);
            float speed=state==State.THINKING?300:state==State.LISTENING?40+level*160:18;
            angle=(angle+speed*dt)%360;ringPhase=(ringPhase+dt)%1.6f;
            float w=getWidth(),h=getHeight(),cx=w/2f,cy=h/2f,base=Math.min(w,h)*.30f;
            float breathe=state==State.THINKING?(float)Math.sin(now/180.0)*.05f:state==State.DONE?0:(float)Math.sin(now/520.0)*.025f;
            float r=base*(1+level*.28f+breathe);
            boolean dim=state==State.FAILED;
            // Soft halo, brighter with the voice.
            glow.setShader(new RadialGradient(cx,cy,r*1.9f,dim?0x40FF6B6B:Color.argb(Math.round(90+level*110),130,110,255),0x00000000,Shader.TileMode.CLAMP));
            c.drawCircle(cx,cy,r*1.9f,glow);
            spin.setRotate(angle,cx,cy);sweep.setLocalMatrix(spin);body.setAlpha(dim?120:255);
            c.drawCircle(cx,cy,r,body);
            c.drawCircle(cx,cy,r,sheen);
            // Listening: a ring goes out with each breath, so the TV visibly hears.
            if(state==State.LISTENING){
                float t=ringPhase/1.6f;ring.setStrokeWidth(Math.max(1,base*.07f*(1-t)));ring.setColor(Color.argb(Math.round(150*(1-t)),200,190,255));
                c.drawCircle(cx,cy,r*(1+t*.75f),ring);
            }
            if(state!=State.DONE||Math.abs(target-level)>.01f||speed>0)postInvalidateOnAnimation();
        }
        @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();last=0;}
    }
}

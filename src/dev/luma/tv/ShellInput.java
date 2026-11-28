package dev.luma.tv;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/** Runs as the TV's debug shell (started by Luma through its own ADB connection, see Adb), not as the app: the
 *  shell may press keys and touch the screen in any app, which an app can't before Android 13. Reads one command
 *  per line from Luma and exits when Luma closes the stream.
 *  k CODE (press a key) · t X Y (tap) · l X Y (long press) · w X1 Y1 X2 Y2 MS (swipe). Points are screen pixels. */
public final class ShellInput {
    private static Object manager;
    private static Method inject;

    public static void main(String[] args) throws Exception {
        try{
            Class<?> global=Class.forName("android.hardware.input.InputManagerGlobal"); // Android 14+
            manager=global.getMethod("getInstance").invoke(null);inject=global.getMethod("injectInputEvent",InputEvent.class,int.class);
        }catch(ClassNotFoundException e){
            Class<?> im=Class.forName("android.hardware.input.InputManager");
            manager=im.getMethod("getInstance").invoke(null);inject=im.getMethod("injectInputEvent",InputEvent.class,int.class);
        }
        System.out.println("ready");System.out.flush();
        BufferedReader in=new BufferedReader(new InputStreamReader(System.in));
        for(String line;(line=in.readLine())!=null;){
            try{run(line.trim().split(" "));}catch(Exception e){System.out.println("error "+e);System.out.flush();}
        }
    }

    private static void run(String[] a) throws Exception {
        switch(a[0]){
            case "k":key(Integer.parseInt(a[1]));break;
            case "t":touch(f(a[1]),f(a[2]),f(a[1]),f(a[2]),45);break;
            case "l":touch(f(a[1]),f(a[2]),f(a[1]),f(a[2]),650);break;
            case "w":touch(f(a[1]),f(a[2]),f(a[3]),f(a[4]),Math.max(20,Math.min(2000,Integer.parseInt(a[5]))));break;
        }
    }
    private static float f(String s){return Float.parseFloat(s);}

    private static void key(int code) throws Exception {
        boolean dpad=code>=KeyEvent.KEYCODE_DPAD_UP&&code<=KeyEvent.KEYCODE_DPAD_CENTER;
        int source=dpad?InputDevice.SOURCE_DPAD:InputDevice.SOURCE_KEYBOARD;
        long now=SystemClock.uptimeMillis();
        send(new KeyEvent(now,now,KeyEvent.ACTION_DOWN,code,0,0,KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,source));
        send(new KeyEvent(now,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,code,0,0,KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,source));
    }
    /** A finger from one point to another over the time given (the same point for a tap or a long press). */
    private static void touch(float x1,float y1,float x2,float y2,int ms) throws Exception {
        long down=SystemClock.uptimeMillis();
        send(motion(down,down,MotionEvent.ACTION_DOWN,x1,y1));
        boolean moves=x1!=x2||y1!=y2;
        int steps=moves?Math.max(2,ms/8):1;
        for(int i=1;i<=steps;i++){
            Thread.sleep(Math.max(1,ms/steps));
            if(moves){float k=i/(float)steps;send(motion(down,SystemClock.uptimeMillis(),MotionEvent.ACTION_MOVE,x1+(x2-x1)*k,y1+(y2-y1)*k));}
        }
        send(motion(down,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,x2,y2));
    }
    private static MotionEvent motion(long down,long at,int action,float x,float y){
        MotionEvent e=MotionEvent.obtain(down,at,action,x,y,0);e.setSource(InputDevice.SOURCE_TOUCHSCREEN);return e;
    }
    private static void send(InputEvent e) throws Exception {inject.invoke(manager,e,0);}
}

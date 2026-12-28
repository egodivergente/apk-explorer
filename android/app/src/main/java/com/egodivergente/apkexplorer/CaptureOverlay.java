package com.egodivergente.apkexplorer;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Service;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.util.List;

/**
 * The floating capture button of a manual session, its menu and its short messages. Each is a small window of its own that
 * never takes the focus and leaves every touch outside it to the app underneath. {@link TriggerGate} decides what a touch
 * means; the service decides when any of this exists. Main thread only.
 */
@SuppressLint({"RtlHardcoded","ClickableViewAccessibility"})
final class CaptureOverlay implements ComponentCallbacks {
    interface Listener { void capture(); void finish(); }
    enum Effect { NONE, CAPTURED, REFUSED }
    static final long SHUTTER_MS=110, SUCCESS_MS=200;
    private static final long NOTICE_MS=3500;
    private static final int SIZE=56, EDGE=8;

    private final Context window, look;
    private final WindowManager wm;
    private final TriggerGate gate;
    private final Listener listener;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Trigger button;
    private final WindowManager.LayoutParams place;
    private final Runnable hideNotice=this::hideNotice;
    private View menu, notice;
    private boolean shown, closed;
    private Rect area;
    /** Where the button is within the free area, from 0 to 1, so it keeps its place when the phone turns. */
    private float across=1, down=.6f;

    CaptureOverlay(Service service,TriggerGate gate,Listener listener){
        this.gate=gate;this.listener=listener;
        window=service.createWindowContext(service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null);
        look=new ContextThemeWrapper(window,R.style.ExplorerTheme);
        wm=window.getSystemService(WindowManager.class);
        button=new Trigger(look);place=params(dp(SIZE),dp(SIZE));
        window.registerComponentCallbacks(this);
    }

    // ---------- what the service asks for ----------
    /** False when Android does not let the button be drawn: the notification still works. */
    boolean show(int count,Effect effect){
        if(closed)return false;
        button.count(count);
        if(!shown){locate();shown=add(button,place);}
        if(shown&&effect!=Effect.NONE)button.post(()->{if(shown)button.play(effect);});
        return shown;
    }
    void shutter(){if(shown)button.shutter();}
    /** A line next to the button that leaves by itself. Tapping it takes it away. */
    void say(String text){
        hideNotice();if(!shown||closed)return;
        TextView t=GalleryView.label(look,text,14,Color.WHITE);t.setPadding(dp(14),dp(10),dp(14),dp(10));t.setBackground(panel(16));t.setOnClickListener(v->hideNotice());
        if(add(t,beside(t))){notice=t;handler.postDelayed(hideNotice,NOTICE_MS);}
    }
    /** Everything off the screen now, without waiting for any animation. */
    void hide(){
        hideNotice();hideMenu();button.still();
        if(shown){shown=false;remove(button);}
    }
    void close(){
        if(closed)return;
        closed=true;hide();handler.removeCallbacksAndMessages(null);window.unregisterComponentCallbacks(this);
    }

    // ---------- windows ----------
    private int dp(int n){return GalleryView.dp(look,n);}
    private GradientDrawable panel(int radius){GradientDrawable d=GalleryView.shape(look,GalleryView.SURFACE,radius);d.setStroke(Math.max(1,dp(1)),0x66d9b98a);return d;}
    private static WindowManager.LayoutParams params(int w,int h){
        WindowManager.LayoutParams p=new WindowManager.LayoutParams(w,h,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
        p.gravity=Gravity.TOP|Gravity.LEFT;p.setFitInsetsTypes(0);p.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.windowAnimations=0;p.setTitle("APK Explorer");return p;
    }
    private boolean add(View v,WindowManager.LayoutParams p){try{wm.addView(v,p);return true;}catch(RuntimeException e){return false;}}
    private void remove(View v){try{wm.removeViewImmediate(v);}catch(RuntimeException ignored){}}
    /** The screen without bars or camera cutout, whether they are visible right now or not. */
    private Rect free(){
        WindowMetrics m=wm.getCurrentWindowMetrics();
        Insets i=m.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
        int edge=dp(EDGE);
        return new Rect(i.left+edge,i.top+edge,m.getBounds().width()-i.right-edge,m.getBounds().height()-i.bottom-edge);
    }
    private static int clamp(int v,int low,int high){return Math.max(low,Math.min(v,Math.max(low,high)));}
    private void locate(){
        Rect r=free();place.width=place.height=dp(SIZE);
        place.x=clamp(r.left+Math.round((r.width()-place.width)*across),r.left,r.right-place.width);
        place.y=clamp(r.top+Math.round((r.height()-place.height)*down),r.top,r.bottom-place.height);
    }
    private void moveTo(int x,int y){
        Rect r=area;
        place.x=clamp(x,r.left,r.right-place.width);place.y=clamp(y,r.top,r.bottom-place.height);
        across=(place.x-r.left)/(float)Math.max(1,r.width()-place.width);down=(place.y-r.top)/(float)Math.max(1,r.height()-place.height);
        update();
    }
    private void update(){if(shown)try{wm.updateViewLayout(button,place);}catch(RuntimeException ignored){}}
    /** Next to the button, on the side with more room. */
    private WindowManager.LayoutParams beside(View v){
        Rect r=free();int gap=dp(EDGE),after=place.x+place.width+gap;
        boolean left=place.x+place.width/2>r.centerX();
        int room=Math.max(1,Math.min(dp(280),left?place.x-gap-r.left:r.right-after));
        v.measure(View.MeasureSpec.makeMeasureSpec(room,View.MeasureSpec.AT_MOST),View.MeasureSpec.makeMeasureSpec(Math.max(1,r.height()),View.MeasureSpec.AT_MOST));
        int w=v.getMeasuredWidth(),h=v.getMeasuredHeight();
        WindowManager.LayoutParams p=params(w,h);
        p.x=left?place.x-gap-w:after;p.y=clamp(place.y+(place.height-h)/2,r.top,r.bottom-h);
        return p;
    }
    private void hideNotice(){handler.removeCallbacks(hideNotice);if(notice!=null){View v=notice;notice=null;remove(v);}}

    // ---------- menu ----------
    private void openMenu(){
        hideNotice();
        LinearLayout box=new LinearLayout(look);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(10),dp(10),dp(10),dp(10));box.setBackground(panel(22));
        Button finish=GalleryView.button(look,look.getString(R.string.finish_and_save));finish.setTextColor(GalleryView.BG);finish.setBackground(GalleryView.touchable(look,GalleryView.ACCENT,16));
        Button cancel=GalleryView.button(look,look.getString(R.string.cancel));cancel.setBackground(GalleryView.touchable(look,GalleryView.RAISED,16));
        for(Button b:new Button[]{finish,cancel}){b.setPadding(dp(16),dp(8),dp(16),dp(8));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);if(b==cancel)lp.topMargin=dp(8);box.addView(b,lp);}
        finish.setOnClickListener(v->{GalleryView.press(v);listener.finish();});
        cancel.setOnClickListener(v->closeMenu(0));
        box.setOnTouchListener((v,e)->{if(e.getActionMasked()!=MotionEvent.ACTION_OUTSIDE)return false;closeMenu(e.getEventTime());return true;});
        WindowManager.LayoutParams p=beside(box);p.flags|=WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        if(add(box,p))menu=box;else gate.dismiss(0);
    }
    private void hideMenu(){if(menu!=null){View v=menu;menu=null;remove(v);}}
    private void closeMenu(long touch){gate.dismiss(touch);hideMenu();}

    // ---------- the phone turned, or changed its text size ----------
    @Override public void onConfigurationChanged(Configuration now){
        if(closed)return;
        hideNotice();if(gate.menuOpen())closeMenu(0);button.letGo();
        locate();update();
    }
    @Override public void onLowMemory(){}

    /** A translucent disc with the number of captures inside a ring that closes like a shutter. */
    private final class Trigger extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG), text=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable hold=this::performLongClick;
        private final int slop;
        private ValueAnimator motion;
        private String count="0";
        private float closing, success=1, fromX, fromY;
        private int startX, startY;

        Trigger(Context c){
            super(c);slop=ViewConfiguration.get(c).getScaledTouchSlop();
            text.setColor(Color.WHITE);text.setTextAlign(Paint.Align.CENTER);text.setTypeface(GalleryView.medium());
            setClickable(true);setLongClickable(true);
        }
        void count(int n){
            count=String.valueOf(n);
            setContentDescription(getContext().getString(R.string.capture)+", "+getResources().getQuantityString(R.plurals.captures,n,n));
            invalidate();
        }
        void shutter(){
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            run(SHUTTER_MS,v->closing=v);
        }
        void play(Effect effect){
            boolean done=effect==Effect.CAPTURED;
            performHapticFeedback(done?HapticFeedbackConstants.CONFIRM:HapticFeedbackConstants.REJECT);
            if(done)run(SUCCESS_MS,v->success=v);
        }
        private void run(long ms,java.util.function.Consumer<Float> step){
            still();
            motion=ValueAnimator.ofFloat(0,1).setDuration(ms);
            motion.addUpdateListener(a->{step.accept((Float)a.getAnimatedValue());invalidate();});
            motion.start();
        }
        /** Back to rest, with nothing pending. */
        void still(){
            if(motion!=null){motion.removeAllUpdateListeners();motion.cancel();motion=null;}
            letGo();closing=0;success=1;invalidate();
        }
        void letGo(){removeCallbacks(hold);setPressed(false);gate.release();}

        @Override protected void onDraw(Canvas c){
            float m=getWidth()/2f,unit=getWidth()/(float)SIZE,edge=m-unit,ring=edge-5*unit;
            paint.setStyle(Paint.Style.FILL);paint.setColor(isPressed()?0xf01f242c:0xc71f242c);c.drawCircle(m,m,edge,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setColor(0x66d9b98a);paint.setStrokeWidth(unit);c.drawCircle(m,m,edge-unit/2,paint);
            float thick=2*unit+(ring-2*unit)*closing;
            paint.setColor(GalleryView.ACCENT);paint.setStrokeWidth(thick);c.drawCircle(m,m,ring-thick/2,paint);
            text.setTextSize(Math.min(18*unit*getResources().getConfiguration().fontScale,24*unit));
            text.setAlpha(Math.round(255*(1-closing)));c.drawText(count,m,m-(text.ascent()+text.descent())/2,text);
            if(success<1){
                float left=1-success;
                paint.setStyle(Paint.Style.FILL);paint.setColor(Color.WHITE);paint.setAlpha(Math.round(190*left*left));c.drawCircle(m,m,edge,paint);
                paint.setStyle(Paint.Style.STROKE);paint.setColor(GalleryView.ACCENT);paint.setAlpha(Math.round(255*left));paint.setStrokeWidth(3*unit);c.drawCircle(m,m,(edge-2*unit)*(.35f+.65f*success),paint);
            }
        }
        /** The button may sit where Android listens for the back gesture. */
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){super.onLayout(changed,l,t,r,b);setSystemGestureExclusionRects(List.of(new Rect(0,0,r-l,b-t)));}

        @Override public boolean onTouchEvent(MotionEvent e){
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    if(!gate.down(e.getEventTime())){if(gate.menuOpen())closeMenu(e.getEventTime());return true;}
                    fromX=e.getRawX();fromY=e.getRawY();startX=place.x;startY=place.y;
                    setPressed(true);invalidate();postDelayed(hold,ViewConfiguration.getLongPressTimeout());return true;
                case MotionEvent.ACTION_MOVE:
                    float dx=e.getRawX()-fromX,dy=e.getRawY()-fromY;
                    if(!gate.dragging()){
                        if(Math.hypot(dx,dy)<=slop||!gate.drag())return true;
                        removeCallbacks(hold);hideNotice();area=free();
                    }
                    moveTo(startX+Math.round(dx),startY+Math.round(dy));return true;
                case MotionEvent.ACTION_UP:
                    boolean tap=gate.tap();letGo();invalidate();
                    if(tap)performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL: case MotionEvent.ACTION_POINTER_DOWN:
                    letGo();invalidate();return true;
                default:return true;
            }
        }
        @Override public boolean performClick(){
            super.performClick();
            if(gate.menuOpen())closeMenu(0);else listener.capture();
            return true;
        }
        /** Holding never captures nor finishes: it only asks. */
        @Override public boolean performLongClick(){
            removeCallbacks(hold);
            if(!gate.hold())return false;
            setPressed(false);invalidate();performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            openMenu();return true;
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);info.setClassName(Button.class.getName());
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK,getContext().getString(R.string.finish_and_save)));
        }
    }
}

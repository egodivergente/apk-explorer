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
import java.util.Locale;

/**
 * The floating capture button of a manual session, its menu, its short messages and the control that stops a long capture.
 * Each is a small window of its own that never takes the focus and leaves every touch outside it to the app underneath.
 * {@link TriggerGate} decides what a touch means; the service decides when any of this exists. Main thread only.
 */
@SuppressLint({"RtlHardcoded","ClickableViewAccessibility"})
final class CaptureOverlay implements ComponentCallbacks {
    interface Listener { void capture(); void captureLong(); void endLong(); void video(); void stopVideo(); void putAway(); void finish(); }
    enum Effect { NONE, CAPTURED, REFUSED }
    static final long SHUTTER_MS=110, SUCCESS_MS=200;
    private static final long NOTICE_MS=3500;
    private static final int SIZE=56, EDGE=8, REC=0xffff5a52;

    private final Context window, look;
    private final WindowManager wm;
    private final TriggerGate gate;
    private final Listener listener;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Trigger button;
    private final WindowManager.LayoutParams place;
    private final Runnable hideNotice=this::hideNotice, settle=this::settle;
    private View menu, notice;
    private TextView stop;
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
    /** The red dot and the time instead of the number, or back; a negative time while nothing is stored yet. */
    void recording(boolean on,long ms){button.recording(on,ms);}
    /** Paints the whole button one solid colour, 0 to go back: what is recorded must never contain it. */
    void mark(int color){button.mark(color);}
    /** The middle of the button, always inside that colour, in pixels of the screen. */
    Rect spot(){int half=dp(6),x=place.x+place.width/2,y=place.y+place.height/2;return new Rect(x-half,y-half,x+half,y+half);}
    boolean isShown(){return shown;}

    /**
     * The control that stops a long capture, at the top, where the engine never drags nor reads. Any touch of the person
     * outside it stops the capture too; the touches of the engine come from no device.
     */
    void showStop(){
        if(closed||stop!=null)return;
        TextView t=GalleryView.label(look,look.getString(R.string.long_stop),15,Color.WHITE);
        t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));t.setPadding(dp(20),dp(8),dp(20),dp(8));t.setMaxLines(2);t.setTypeface(GalleryView.medium());
        GradientDrawable back=GalleryView.shape(look,GalleryView.SURFACE,24);back.setStroke(Math.max(1,dp(2)),GalleryView.ACCENT);t.setBackground(back);
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        t.setOnClickListener(v->{if(!t.isEnabled())return;GalleryView.press(v);t.setEnabled(false);t.setText(R.string.long_stopping);listener.endLong();});
        t.setOnTouchListener((v,e)->{if(e.getActionMasked()!=MotionEvent.ACTION_OUTSIDE)return false;if(e.getDeviceId()>0)v.performClick();return true;});
        Rect r=free();
        t.measure(View.MeasureSpec.makeMeasureSpec(Math.min(dp(360),r.width()),View.MeasureSpec.AT_MOST),View.MeasureSpec.makeMeasureSpec(Math.max(1,r.height()/4),View.MeasureSpec.AT_MOST));
        WindowManager.LayoutParams p=params(t.getMeasuredWidth(),t.getMeasuredHeight());p.flags|=WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        p.x=r.left+(r.width()-p.width)/2;p.y=r.top;
        if(add(t,p))stop=t;
    }
    void hideStop(){if(stop!=null){View v=stop;stop=null;remove(v);}}

    /** Everything off the screen now, without waiting for any animation. */
    void hide(){
        handler.removeCallbacks(settle);hideNotice();hideMenu();hideStop();button.still();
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

    // ---------- one, two or three taps ----------
    private void tapped(long time){
        TriggerGate.Gesture g=gate.tapped(time);
        button.tapped();
        if(g==TriggerGate.Gesture.NONE)handler.postDelayed(settle,TriggerGate.TAPS_MS);else act(g);
    }
    /** No other tap came: now it is known what they were. */
    private void settle(){handler.removeCallbacks(settle);act(gate.settled());button.invalidate();}
    private void act(TriggerGate.Gesture g){
        if(closed)return;
        switch(g){
            case SHOT:listener.capture();return;
            case LONG:listener.captureLong();return;
            case VIDEO:listener.video();return;
            case STOP:listener.stopVideo();return;
            default:
        }
    }

    // ---------- menu ----------
    private void openMenu(){
        handler.removeCallbacks(settle);hideNotice();
        LinearLayout box=new LinearLayout(look);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(10),dp(10),dp(10),dp(10));box.setBackground(panel(22));
        Button finish=GalleryView.button(look,look.getString(R.string.finish_and_save));finish.setTextColor(GalleryView.BG);finish.setBackground(GalleryView.touchable(look,GalleryView.ACCENT,16));
        Button away=GalleryView.button(look,look.getString(R.string.hide_button)),cancel=GalleryView.button(look,look.getString(R.string.cancel));
        for(Button b:new Button[]{away,cancel})b.setBackground(GalleryView.touchable(look,GalleryView.RAISED,16));
        for(Button b:new Button[]{finish,away,cancel}){b.setPadding(dp(16),dp(8),dp(16),dp(8));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);if(b!=finish)lp.topMargin=dp(8);box.addView(b,lp);}
        finish.setOnClickListener(v->{GalleryView.press(v);listener.finish();});
        away.setOnClickListener(v->{GalleryView.press(v);closeMenu(0);listener.putAway();});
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
        hideNotice();hideStop();if(gate.menuOpen())closeMenu(0);button.letGo();
        locate();update();
    }
    @Override public void onLowMemory(){}

    /**
     * A translucent disc with the number of captures inside a ring that closes like a shutter. The taps so far are the dots
     * under the number; while a video is recorded there is a red dot and its time.
     */
    private final class Trigger extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG), text=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable hold=this::performLongClick;
        private final int slop;
        private ValueAnimator motion;
        private String count="0", time="";
        private int mark;
        private boolean rec;
        private float closing, success=1, fromX, fromY;
        private int startX, startY;

        Trigger(Context c){
            super(c);slop=ViewConfiguration.get(c).getScaledTouchSlop();
            text.setColor(Color.WHITE);text.setTextAlign(Paint.Align.CENTER);text.setTypeface(GalleryView.medium());
            setClickable(true);setLongClickable(true);
        }
        void count(int n){
            count=String.valueOf(n);describe();invalidate();
        }
        private void describe(){
            int n=Integer.parseInt(count);
            CharSequence said=rec?getContext().getString(R.string.rec_button):getContext().getString(R.string.capture)+", "+getResources().getQuantityString(R.plurals.captures,n,n);
            if(!said.equals(getContentDescription()))setContentDescription(said);
        }
        void recording(boolean on,long ms){
            rec=on;time=ms<0?"…":String.format(Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60);
            describe();invalidate();
        }
        void mark(int color){mark=color;if(color!=0)letGo();invalidate();}
        /** Seen and felt at once, although what it means may still depend on the next one. */
        void tapped(){performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);invalidate();}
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
            if(mark!=0){paint.setStyle(Paint.Style.FILL);paint.setColor(mark);c.drawCircle(m,m,edge,paint);return;}
            paint.setStyle(Paint.Style.FILL);paint.setColor(isPressed()?0xf01f242c:0xc71f242c);c.drawCircle(m,m,edge,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setColor(0x66d9b98a);paint.setStrokeWidth(unit);c.drawCircle(m,m,edge-unit/2,paint);
            float thick=2*unit+(ring-2*unit)*closing;
            paint.setColor(GalleryView.ACCENT);paint.setStrokeWidth(thick);c.drawCircle(m,m,ring-thick/2,paint);
            if(rec){
                paint.setStyle(Paint.Style.FILL);paint.setColor(REC);c.drawCircle(m-12*unit,m-8*unit,3*unit,paint);
                text.setAlpha(255);text.setTextSize(10*unit);text.setColor(REC);c.drawText("REC",m+4*unit,m-8*unit-(text.ascent()+text.descent())/2,text);
                text.setColor(Color.WHITE);text.setTextSize(14*unit);c.drawText(time,m,m+7*unit-(text.ascent()+text.descent())/2,text);
                return;
            }
            int taps=gate.taps();
            paint.setStyle(Paint.Style.FILL);
            for(int i=0;i<taps;i++)c.drawCircle(m+(i-(taps-1)/2f)*7*unit,m+14*unit,2*unit,paint);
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
                    if(mark!=0)return true;
                    if(gate.overdue(e.getEventTime()))settle();
                    handler.removeCallbacks(settle);
                    if(!gate.down(e.getEventTime())){if(gate.menuOpen())closeMenu(e.getEventTime());return true;}
                    fromX=e.getRawX();fromY=e.getRawY();startX=place.x;startY=place.y;
                    setPressed(true);invalidate();postDelayed(hold,TriggerGate.HOLD_MS);return true;
                case MotionEvent.ACTION_MOVE:
                    float dx=e.getRawX()-fromX,dy=e.getRawY()-fromY;
                    if(!gate.dragging()){
                        if(Math.hypot(dx,dy)<=slop||!gate.drag())return true;
                        removeCallbacks(hold);hideNotice();area=free();
                    }
                    moveTo(startX+Math.round(dx),startY+Math.round(dy));return true;
                case MotionEvent.ACTION_UP:
                    boolean tap=gate.tap();letGo();invalidate();
                    if(tap)CaptureOverlay.this.tapped(e.getEventTime());
                    return true;
                case MotionEvent.ACTION_CANCEL: case MotionEvent.ACTION_POINTER_DOWN:
                    letGo();invalidate();return true;
                default:return true;
            }
        }
        /** Only from an accessibility service, which needs no taps to be told apart: the rest are actions with a name. */
        @Override public boolean performClick(){
            super.performClick();
            if(gate.menuOpen())closeMenu(0);else if(gate.recording())listener.stopVideo();else listener.capture();
            return true;
        }
        @Override public boolean performAccessibilityAction(int action,Bundle args){
            if(action==R.id.capture_long){listener.captureLong();return true;}
            if(action==R.id.record_video){listener.video();return true;}
            return super.performAccessibilityAction(action,args);
        }
        /** Holding never captures nor finishes: it only opens the menu. */
        @Override public boolean performLongClick(){
            removeCallbacks(hold);
            if(!gate.hold())return false;
            setPressed(false);invalidate();performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            openMenu();return true;
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);info.setClassName(Button.class.getName());
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK,getContext().getString(R.string.controls_menu)));
            if(rec)return;
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.capture_long,getContext().getString(R.string.capture_long)));
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.record_video,getContext().getString(R.string.record_video)));
        }
    }
}

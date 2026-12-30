package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.*;
import android.provider.Settings;
import android.view.Display;
import android.widget.Toast;
import java.io.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/**
 * Lives exactly as long as a session the person started. It owns its notification and, when capturing by hand, the floating
 * button, and it takes both away on every way out: finished by hand, error, app closed or service destroyed. A video
 * is recorded here, with the permission Android gives for it, and handed to the engine like any other capture.
 */
public final class CaptureControlsService extends Service {
    static volatile IExplorer engine;
    static volatile String savedSession="";
    static volatile File savedArchive;
    static volatile String lastError="";
    static volatile boolean saving, alive;
    static final String CAPTURE="com.egodivergente.apkexplorer.CAPTURE", STOP="com.egodivergente.apkexplorer.STOP", SHOW="com.egodivergente.apkexplorer.SHOW",
        STOP_VIDEO="com.egodivergente.apkexplorer.STOP_VIDEO", STOP_LONG="com.egodivergente.apkexplorer.STOP_LONG",
        ASK_VIDEO="com.egodivergente.apkexplorer.ASK_VIDEO", ASKING="com.egodivergente.apkexplorer.ASKING", ANSWER="com.egodivergente.apkexplorer.ANSWER";
    private static final String CHANNEL="inspection_controls";
    private static final int NOTIFICATION=50;
    /** Time for the removed windows to leave the screen; the engine checks it again before looking. */
    private static final long GONE_MS=120;
    private static final long GIVE_UP_MS=30000;
    /** An audit goes on after the captures end: it studies them before it can be saved. */
    private volatile boolean analyzing;
    /** Time for a video to be closed and handed over before the session ends without it. */
    private static final long VIDEO_WAIT_MS=25000;
    private static final long WATCH_LONG_MS=180;

    private final ExecutorService io=Executors.newSingleThreadExecutor();
    /** Apart from io: a capture may take seconds and must not hold up finding out that the session ended. */
    private final ExecutorService shots=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable refresh=this::poll, giveUp=this::giveUp, withoutVideo=()->{android.util.Log.w("APKExplorer","the video did not arrive in time");dropVideo();closeEngine();}, tick=this::tick;
    private TriggerGate gate=new TriggerGate();
    private CaptureOverlay overlay;
    private Toast toast;
    private String lastNotification="";
    private volatile String session="";
    private int activeStartId, run, count;
    private boolean foreground, observe, closing, busy, destroyed;
    private ScreenRecorder recorder;
    private long rolling;
    /** Android's question is on screen; a clip is on its way to the engine; a long capture is scrolling; hide the button once it is saved. */
    private boolean asking, delivering, scrolling, awayAfter;

    @Override public void onCreate(){super.onCreate();alive=true;
        notifications().createNotificationChannel(new NotificationChannel(CHANNEL,getString(R.string.capture_controls),NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        activeStartId=id;
        String action=intent==null?null:intent.getAction(),mode=intent==null?null:intent.getStringExtra("mode");
        // While an audit studies what it has, stopping again means not waiting for all of it.
        if(STOP.equals(action)&&foreground&&closing&&analyzing)stopEngine();
        else if(STOP.equals(action)&&foreground)finishSession();
        else if(CAPTURE.equals(action)&&foreground)capture(false,false);
        else if(SHOW.equals(action)&&foreground)showAgain();
        else if(STOP_VIDEO.equals(action)&&foreground)stopVideo();
        else if(STOP_LONG.equals(action)&&foreground)endLong();
        else if(ASKING.equals(action)&&foreground)videoAsked();
        else if(ANSWER.equals(action)&&foreground)videoAnswered(intent.getIntExtra("code",0),intent.getParcelableExtra("data",Intent.class));
        else if(action==null&&mode!=null)begin(mode);
        else if(!foreground)stopSelf(id);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent i){return null;}

    // ---------- the session ----------
    private void begin(String mode){
        handler.removeCallbacksAndMessages(null);removeControls();dropVideo();
        run++;asking=delivering=scrolling=awayAfter=analyzing=false;gate=new TriggerGate();observe="observe".equals(mode);closing=busy=false;count=0;session="";
        lastNotification=getString(R.string.preparing);foreground=true;
        try{startForeground(NOTIFICATION,notification(lastNotification,true),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);}
        catch(RuntimeException e){lastError=getString(R.string.unknown_error);stopEngine();end();return;}
        handler.post(refresh);
    }
    private void pollIn(long ms){handler.removeCallbacks(refresh);handler.postDelayed(refresh,ms);}
    private void poll(){
        if(destroyed||!foreground)return;
        if(!busy){busy=true;final int mine=run;final IExplorer e=engine;io.execute(()->{
            try{
                if(e==null)throw new IOException(getString(R.string.link_lost));
                JSONObject state=new JSONObject(e.statusData());session=state.optString("session_id");
                analyzing=state.optBoolean("analyzing");
                if(state.optBoolean("running")){onMain(mine,()->{busy=false;follow(state);});return;}
                onMain(mine,()->{removeControls();dropVideo();});
                saving=true;try{saveFinished(e,state);}finally{saving=false;}
            }catch(Exception ex){
                lastError=ex.getMessage()==null?getString(R.string.unknown_error):ex.getMessage();
                try{if(e!=null)e.stop();}catch(Exception ignored){}
            }
            onMain(mine,this::end);
        });}
        pollIn(closing?200:1200);
    }
    /** Runs on the main thread only while that same session goes on. */
    private void onMain(int mine,Runnable what){handler.post(()->{if(!destroyed&&foreground&&mine==run)what.run();});}
    private void follow(JSONObject state){
        if(closing){if(analyzing)notifyState(state.optString("message"));return;}
        if("stopping".equals(state.optString("state"))){finishSession();return;}
        count=Math.max(count,state.optInt("captures"));
        notifyState(state.optString("message"));
        if(!observe)return;
        if(!Settings.canDrawOverlays(this)){if(gate.recording())stopVideo();if(overlay!=null)overlay.hide();gate.hide();}
        else if("waiting".equals(state.optString("state"))&&!asking&&gate.show()&&showButton(CaptureOverlay.Effect.NONE))explainOnce();
    }
    /** Whatever ends the session goes through here: controls away at once, then what was captured is saved, a video under way included. */
    private void finishSession(){
        if(!foreground||closing)return;
        closing=true;removeControls();handler.removeCallbacks(tick);
        notifications().notify(NOTIFICATION,notification(getString(R.string.stopping),false));
        if(recorder!=null||delivering){if(recorder!=null)recorder.stop();handler.postDelayed(withoutVideo,VIDEO_WAIT_MS);}
        else closeEngine();
    }
    private void closeEngine(){
        handler.removeCallbacks(withoutVideo);stopEngine();
        if(observe)handler.postDelayed(giveUp,GIVE_UP_MS);
        pollIn(100);
    }
    /** The engine never answered. What it stored stays in its folder and the app recovers it later. */
    private void giveUp(){if(saving||analyzing)handler.postDelayed(giveUp,GIVE_UP_MS);else end();}
    private void stopEngine(){final IExplorer e=engine;if(e!=null)new Thread(()->{try{e.stop();}catch(Exception ex){lastError=getString(R.string.link_lost);}},"inspection-stop").start();}
    private void end(){
        if(!foreground)return;
        foreground=false;handler.removeCallbacksAndMessages(null);removeControls();dropVideo();
        stopForeground(STOP_FOREGROUND_REMOVE);notifications().cancel(NOTIFICATION);stopSelf(activeStartId);
    }
    /** Closed for good: an answer that arrives later finds the gate shut. */
    private void removeControls(){
        gate.close();
        if(overlay!=null){overlay.close();overlay=null;}
        if(toast!=null){toast.cancel();toast=null;}
    }
    /** Closing APK Explorer from the recent apps ends a manual session; an automatic run keeps its notification, as always. */
    @Override public void onTaskRemoved(Intent root){
        ComponentName closed=root==null?null:root.getComponent();
        String name=closed==null?"":closed.getClassName();
        if(observe&&!name.equals(CaptureActionActivity.class.getName())&&!name.equals(RecordActivity.class.getName()))finishSession();
    }
    @Override public void onDestroy(){
        boolean unfinished=foreground;
        destroyed=true;alive=false;foreground=false;handler.removeCallbacksAndMessages(null);removeControls();dropVideo();
        if(unfinished){stopEngine();notifications().cancel(NOTIFICATION);}
        io.shutdown();shots.shutdown();super.onDestroy();
    }
    private void saveFinished(IExplorer e,JSONObject state)throws Exception {
        if(session.isEmpty()||session.equals(savedSession))return;
        if(state.optInt("captures")==0){savedArchive=null;lastError=state.optString("message",getString(R.string.nothing_to_retrieve));savedSession=session;return;}
        ParcelFileDescriptor pipe=e.exportZip();if(pipe==null)throw new IOException(getString(R.string.nothing_to_retrieve));
        SessionStore store=SessionStore.forFiles(getFilesDir());
        try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(pipe)){savedArchive=store.importArchive(in);}
        savedSession=session;lastError="";
        settle(e,store,savedArchive);
    }
    /** Tells the engine that a manual session is already in the app. If it does not get there, the app says it again when it next connects. */
    static void settle(IExplorer e,SessionStore store,File saved){
        SessionStore.Session x=store.session(saved);
        if(x!=null&&x.mode.equals("observe"))try{e.kept(x.pkg,x.createdAt);}catch(Exception ignored){}
    }

    // ---------- one capture ----------
    /** From the button or from the notification; the gate lets only one through at a time. */
    private void capture(boolean fromButton,boolean whole){
        if(!observe||closing||asking||delivering)return;
        final long token=gate.capture();if(token==0)return;
        if(fromButton&&overlay!=null){overlay.shutter();handler.postDelayed(()->clear(token,whole),CaptureOverlay.SHUTTER_MS);}else clear(token,whole);
    }
    /** Nothing of ours on screen while the engine reads it. */
    private void clear(long token,boolean whole){
        if(!gate.capturing(token))return;
        if(overlay!=null)overlay.hide();
        if(toast!=null){toast.cancel();toast=null;}
        handler.postDelayed(()->shoot(token,whole),GONE_MS);
    }
    private void shoot(long token,boolean whole){
        if(!gate.capturing(token))return;
        final int mine=run,before=count;final IExplorer e=engine;
        shots.execute(()->{
            String answer="";JSONObject state=null;
            try{if(e!=null){answer=whole?e.captureLong():e.capture();state=new JSONObject(e.statusData());}}catch(Exception ex){state=null;}
            final String said=answer;final JSONObject now=state;
            onMain(mine,()->answered(token,before,said,now,whole));
        });
        if(whole)watchLong(token);
    }
    /** The control that stops a long capture appears when the engine is about to scroll, not before: the first look is without it. */
    private void watchLong(long token){
        if(!gate.capturing(token))return;
        final int mine=run;final IExplorer e=engine;
        io.execute(()->{
            boolean now;
            try{now=e!=null&&"scrolling".equals(new JSONObject(e.statusData()).optString("state"));}catch(Exception ex){now=false;}
            final boolean moving=now;
            onMain(mine,()->{
                if(!gate.capturing(token))return;
                if(moving!=scrolling){scrolling=moving;refreshNotification();}
                if(!moving)hideStop();
                else if(Settings.canDrawOverlays(this))try{overlay().showStop();}catch(RuntimeException ignored){}
                handler.postDelayed(()->watchLong(token),WATCH_LONG_MS);
            });
        });
    }
    private void hideStop(){if(overlay!=null)overlay.hideStop();}
    private void endLong(){final IExplorer e=engine;if(e!=null)new Thread(()->{try{e.endLong();}catch(Exception ignored){}},"long-stop").start();}
    private void answered(long token,int before,String answer,JSONObject state,boolean explain){
        if(!gate.finish(token))return;
        hideStop();
        if(scrolling){scrolling=false;refreshNotification();}
        shown(before,answer,state,explain);
    }
    /** What came of a capture, a long capture or a video; explain also says it when it went well. */
    private void shown(int before,String answer,JSONObject state,boolean explain){
        if(state==null){pollIn(0);return;}
        int now=state.optInt("captures");boolean captured=Engine.isCaptured(answer)&&now>before;
        count=Math.max(count,now);
        if(!state.optBoolean("running")){pollIn(0);return;}
        if(Settings.canDrawOverlays(this)&&gate.show()&&showButton(captured?CaptureOverlay.Effect.CAPTURED:CaptureOverlay.Effect.REFUSED)){if(!captured||explain)overlay.say(answer);}
        else say(answer);
        notifyState(state.optString("message"));
    }

    // ---------- a video ----------
    /** Android asks each time, and only then. The question needs the button on screen to be opened from here; it leaves right after. */
    private void askVideo(){
        if(!observe||closing||asking||delivering||recorder!=null||gate.state()!=TriggerGate.State.IDLE)return;
        asking=true;
        try{startActivity(new Intent(this,RecordActivity.class).setAction(ASK_VIDEO).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_NO_ANIMATION));}
        catch(RuntimeException e){asking=false;if(overlay!=null)overlay.say(getString(R.string.rec_failed));return;}
        // If Android did not open it nothing else would ever say so.
        final int mine=run;handler.postDelayed(()->{if(mine==run&&asking&&gate.state()!=TriggerGate.State.HIDDEN){asking=false;if(overlay!=null)overlay.say(getString(R.string.rec_failed));}},4000);
    }
    private void videoAsked(){
        if(closing||!observe)return;
        asking=true;if(overlay!=null)overlay.hide();gate.hide();
    }
    private void videoAnswered(int code,Intent data){
        if(!asking)return;
        asking=false;
        if(closing||!observe)return;
        if(code!=android.app.Activity.RESULT_OK||data==null){backTo(getString(R.string.rec_denied),CaptureOverlay.Effect.NONE);return;}
        try{
            startForeground(NOTIFICATION,notification(lastNotification,true),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE|ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            MediaProjection projection=getSystemService(MediaProjectionManager.class).getMediaProjection(code,data);
            IExplorer e=engine;
            if(projection==null||e==null||!Settings.canDrawOverlays(this)||!(gate.show()&&showButton(CaptureOverlay.Effect.NONE))){if(projection!=null)projection.stop();throw new IllegalStateException();}
            Point size=new Point();getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size);
            rolling=0;gate.recording(true);overlay.recording(true,-1);
            recorder=new ScreenRecorder(projection,e,getCacheDir(),size.x,size.y,getResources().getConfiguration().densityDpi,handler,new Recording(run));
            recorder.start();refreshNotification();
        }catch(RuntimeException e){
            android.util.Log.w("APKExplorer","video: "+e);
            recorder=null;videoOver();backTo(getString(R.string.rec_failed),CaptureOverlay.Effect.REFUSED);
        }
    }
    /** What the recorder tells; nothing if that session is over. */
    private final class Recording implements ScreenRecorder.Listener {
        private final int mine;
        Recording(int mine){this.mine=mine;}
        private boolean valid(){return !destroyed&&foreground&&mine==run&&recorder!=null;}
        public Rect mark(int color){
            if(!valid()||closing||overlay==null||!overlay.isShown())return null;
            overlay.mark(color);return overlay.spot();
        }
        public void rolling(){if(!valid()||closing)return;rolling=SystemClock.elapsedRealtime();tick();refreshNotification();}
        public void done(ScreenRecorder.Clip clip){
            if(!valid()){clip.video.delete();clip.cover.delete();return;}
            recorder=null;delivering=true;videoOver();
            if(overlay!=null)overlay.hide();
            gate.hide();
            deliver(clip,mine);
        }
        public void failed(ScreenRecorder.Why why){
            if(!valid())return;
            recorder=null;videoOver();
            if(closing){closeEngine();return;}
            backTo(getString(why==ScreenRecorder.Why.WHOLE_SCREEN?R.string.rec_whole_screen:why==ScreenRecorder.Why.OTHER_APP?R.string.rec_other_app:why==ScreenRecorder.Why.NOTHING?R.string.rec_nothing:R.string.rec_failed),CaptureOverlay.Effect.REFUSED);
        }
    }
    private void tick(){
        if(recorder==null||rolling==0||overlay==null)return;
        overlay.recording(true,SystemClock.elapsedRealtime()-rolling);handler.postDelayed(tick,500);
    }
    private void stopVideo(){if(recorder!=null)recorder.stop();}
    /** Forgets a recording that can no longer be saved. */
    private void dropVideo(){if(recorder!=null){recorder.abandon();recorder=null;}gate.recording(false);}
    /** The permission is used up: the notification and the service go back to what they were. */
    private void videoOver(){
        rolling=0;handler.removeCallbacks(tick);gate.recording(false);
        if(overlay!=null){overlay.mark(0);overlay.recording(false,0);}
        if(!foreground)return;
        try{startForeground(NOTIFICATION,notification(closing?getString(R.string.stopping):lastNotification,!closing),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);}catch(RuntimeException ignored){}
    }
    private void deliver(ScreenRecorder.Clip clip,int mine){
        final int before=count;final IExplorer e=engine;
        shots.execute(()->{
            String answer="";JSONObject state=null;
            try{
                if(e!=null){
                    JSONObject about=new JSONObject().put("duration_ms",clip.ms).put("width",clip.w).put("height",clip.h).put("ended",clip.ended)
                        .put("ended_ago_ms",Math.max(0,(System.nanoTime()-clip.end)/1000000));
                    ParcelFileDescriptor pipe=e.receiveVideo(about.toString());
                    if(pipe!=null)try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(pipe),64*1024))){send(clip.cover,out);send(clip.video,out);}
                    answer=e.videoResult();state=new JSONObject(e.statusData());
                }
            }catch(Exception ex){android.util.Log.w("APKExplorer","video not stored: "+ex);try{if(e!=null){answer=e.videoResult();state=new JSONObject(e.statusData());}}catch(Exception again){state=null;}}
            finally{clip.video.delete();clip.cover.delete();}
            final String said=answer;final JSONObject now=state;
            onMain(mine,()->delivered(before,said+why(clip.ended),now));
        });
    }
    private String why(String ended){
        switch(ended){
            case "limit":return " · "+getString(R.string.rec_limit);
            case "rotated":return " · "+getString(R.string.rec_rotated);
            case "left_app":return " · "+getString(R.string.rec_left);
            case "system":return " · "+getString(R.string.rec_system);
            case "error":return " · "+getString(R.string.rec_cut);
            default:return "";
        }
    }
    private static void send(File f,DataOutputStream out)throws IOException{
        out.writeLong(f.length());
        try(InputStream in=new FileInputStream(f)){byte[] b=new byte[64*1024];int n;while((n=in.read(b))>0)out.write(b,0,n);}
    }
    private void delivered(int before,String answer,JSONObject state){
        if(!delivering)return;
        delivering=false;
        if(closing){closeEngine();return;}
        if(awayAfter)away();
        shown(before,answer,state,true);
    }
    /** The button is back with a word about what happened. */
    private void backTo(String text,CaptureOverlay.Effect effect){
        if(awayAfter)away();
        if(Settings.canDrawOverlays(this)&&(gate.show()||gate.state()==TriggerGate.State.IDLE)&&showButton(effect))overlay.say(text);else say(text);
    }

    // ---------- floating button ----------
    private final CaptureOverlay.Listener touches=new CaptureOverlay.Listener(){
        public void capture(){CaptureControlsService.this.capture(true,false);}
        public void captureLong(){CaptureControlsService.this.capture(true,true);}
        public void endLong(){CaptureControlsService.this.endLong();}
        public void video(){askVideo();}
        public void stopVideo(){CaptureControlsService.this.stopVideo();}
        public void putAway(){if(recorder!=null){awayAfter=true;CaptureControlsService.this.stopVideo();}else if(!asking){away();say(getString(R.string.button_hidden));}}
        public void finish(){finishSession();}
    };
    /** Only the button leaves: the session goes on and the notification can bring it back. */
    private void away(){
        awayAfter=false;gate.putAway(true);
        if(overlay!=null)overlay.hide();
        refreshNotification();
    }
    private void showAgain(){
        if(!observe||closing||!gate.isPutAway())return;
        gate.putAway(false);refreshNotification();
        if(!Settings.canDrawOverlays(this))say(getString(R.string.overlay_needed));
        // While something else is going on the button comes back by itself when it is over.
        else if(!asking&&!delivering&&gate.show())showButton(CaptureOverlay.Effect.NONE);
    }
    private CaptureOverlay overlay(){if(overlay==null)overlay=new CaptureOverlay(this,gate,touches);return overlay;}
    private boolean showButton(CaptureOverlay.Effect effect){
        try{
            if(overlay().show(count,effect))return true;
        }catch(RuntimeException ignored){}
        gate.hide();return false;
    }
    private void explainOnce(){
        SharedPreferences seen=getSharedPreferences("controls",MODE_PRIVATE);
        if(seen.getBoolean("explained2",false))return;
        seen.edit().putBoolean("explained2",true).apply();overlay.say(getString(R.string.trigger_hint));
    }
    private void say(String text){if(toast!=null)toast.cancel();toast=Toast.makeText(this,text,Toast.LENGTH_LONG);toast.show();}

    // ---------- notification ----------
    private NotificationManager notifications(){return getSystemService(NotificationManager.class);}
    private void notifyState(String message){
        if(message.equals(lastNotification))return;
        lastNotification=message;refreshNotification();
    }
    /** The same message with the actions that make sense now. */
    private void refreshNotification(){if(foreground&&(!closing||analyzing))notifications().notify(NOTIFICATION,notification(lastNotification,!closing));}
    /** Colorized: Android keeps it first in the shade, so Capture is one swipe away however many notifications there are. */
    private Notification notification(String message,boolean actions){
        Intent open=new Intent(this,MainActivity.class);
        PendingIntent view=PendingIntent.getActivity(this,50,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        int cut=message.lastIndexOf(" · ");if(cut+4>message.length())cut=-1;
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(GalleryView.SURFACE).setColorized(true).setContentTitle(cut<0?message:message.substring(0,cut))
            .setContentText(cut<0?null:Character.toUpperCase(message.charAt(cut+3))+message.substring(cut+4)).setContentIntent(view).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE);
        if(!actions)return b.build();
        if(observe){
            if(recorder!=null)b.setContentTitle(getString(R.string.rec_notification)).setContentText(null).addAction(own(53,STOP_VIDEO,R.string.rec_stop));
            else if(scrolling)b.addAction(own(54,STOP_LONG,R.string.long_stop_action));
            else{
                if(gate.isPutAway())b.addAction(closingShade(55,SHOW,R.string.show_button));
                b.addAction(closingShade(51,CAPTURE,R.string.capture));
            }
        }
        Intent stop=new Intent(this,CaptureControlsService.class).setAction(STOP);
        b.addAction(new Notification.Action.Builder(null,getString(observe?R.string.finish_and_save:R.string.finish),PendingIntent.getService(this,52,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build());
        return b.build();
    }
    private Notification.Action own(int id,String action,int label){
        return new Notification.Action.Builder(null,getString(label),PendingIntent.getService(this,id,new Intent(this,CaptureControlsService.class).setAction(action),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build();
    }
    private Notification.Action closingShade(int id,String action,int label){
        Intent i=new Intent(this,CaptureActionActivity.class).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return new Notification.Action.Builder(null,getString(label),PendingIntent.getActivity(this,id,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build();
    }
}

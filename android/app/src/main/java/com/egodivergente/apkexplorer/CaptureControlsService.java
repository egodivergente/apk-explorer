package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/**
 * Lives exactly as long as a session the person started. It owns its notification and, when capturing by hand, the floating
 * button, and it takes both away on every way out: finished by hand, limit, error, app closed or service destroyed.
 */
public final class CaptureControlsService extends Service {
    static volatile IExplorer engine;
    static volatile String savedSession="";
    static volatile File savedArchive;
    static volatile String lastError="";
    static volatile boolean saving, alive;
    static final String CAPTURE="com.egodivergente.apkexplorer.CAPTURE", STOP="com.egodivergente.apkexplorer.STOP";
    private static final String CHANNEL="inspection_controls";
    private static final int NOTIFICATION=50;
    /** Time for the removed windows to leave the screen; the engine checks it again before looking. */
    private static final long GONE_MS=120;
    private static final long GIVE_UP_MS=30000;

    private final ExecutorService io=Executors.newSingleThreadExecutor();
    /** Apart from io: a capture may take seconds and must not hold up finding out that the session ended. */
    private final ExecutorService shots=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable refresh=this::poll, giveUp=this::giveUp;
    private TriggerGate gate=new TriggerGate();
    private CaptureOverlay overlay;
    private Toast toast;
    private String lastNotification="";
    private volatile String session="";
    private int activeStartId, run, count;
    private boolean foreground, observe, closing, busy, destroyed;

    @Override public void onCreate(){super.onCreate();alive=true;
        notifications().createNotificationChannel(new NotificationChannel(CHANNEL,getString(R.string.capture_controls),NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        activeStartId=id;
        String action=intent==null?null:intent.getAction(),mode=intent==null?null:intent.getStringExtra("mode");
        if(STOP.equals(action)&&foreground)finishSession();
        else if(CAPTURE.equals(action)&&foreground)capture(false);
        else if(action==null&&mode!=null)begin(mode);
        else if(!foreground)stopSelf(id);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent i){return null;}

    // ---------- the session ----------
    private void begin(String mode){
        handler.removeCallbacksAndMessages(null);removeControls();
        run++;gate=new TriggerGate();observe="observe".equals(mode);closing=busy=false;count=0;session="";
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
                if(state.optBoolean("running")){onMain(mine,()->{busy=false;follow(state);});return;}
                onMain(mine,this::removeControls);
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
        if(closing)return;
        if("stopping".equals(state.optString("state"))){finishSession();return;}
        count=Math.max(count,state.optInt("captures"));
        notifyState(state.optString("message"));
        if(!observe)return;
        if(!Settings.canDrawOverlays(this)){if(overlay!=null)overlay.hide();gate.hide();}
        else if("waiting".equals(state.optString("state"))&&gate.show()&&showButton(CaptureOverlay.Effect.NONE))explainOnce();
    }
    /** Whatever ends the session goes through here: controls away at once, then what was captured is saved. */
    private void finishSession(){
        if(!foreground||closing)return;
        closing=true;removeControls();stopEngine();
        notifications().notify(NOTIFICATION,notification(getString(R.string.stopping),false));
        if(observe)handler.postDelayed(giveUp,GIVE_UP_MS);
        pollIn(100);
    }
    /** The engine never answered. What it stored stays in its folder and the app recovers it later. */
    private void giveUp(){if(saving)handler.postDelayed(giveUp,GIVE_UP_MS);else end();}
    private void stopEngine(){final IExplorer e=engine;if(e!=null)new Thread(()->{try{e.stop();}catch(Exception ex){lastError=getString(R.string.link_lost);}},"inspection-stop").start();}
    private void end(){
        if(!foreground)return;
        foreground=false;handler.removeCallbacksAndMessages(null);removeControls();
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
        if(observe&&(closed==null||!closed.getClassName().equals(CaptureActionActivity.class.getName())))finishSession();
    }
    @Override public void onDestroy(){
        boolean unfinished=foreground;
        destroyed=true;alive=false;foreground=false;handler.removeCallbacksAndMessages(null);removeControls();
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
    }

    // ---------- one capture ----------
    /** From the button or from the notification; the gate lets only one through at a time. */
    private void capture(boolean fromButton){
        if(!observe||closing)return;
        final long token=gate.capture();if(token==0)return;
        if(fromButton&&overlay!=null){overlay.shutter();handler.postDelayed(()->clear(token),CaptureOverlay.SHUTTER_MS);}else clear(token);
    }
    /** Nothing of ours on screen while the engine reads it. */
    private void clear(long token){
        if(!gate.capturing(token))return;
        if(overlay!=null)overlay.hide();
        if(toast!=null){toast.cancel();toast=null;}
        handler.postDelayed(()->shoot(token),GONE_MS);
    }
    private void shoot(long token){
        if(!gate.capturing(token))return;
        final int mine=run,before=count;final IExplorer e=engine;
        shots.execute(()->{
            String answer="";JSONObject state=null;
            try{if(e!=null){answer=e.capture();state=new JSONObject(e.statusData());}}catch(Exception ex){state=null;}
            final String said=answer;final JSONObject now=state;
            onMain(mine,()->answered(token,before,said,now));
        });
    }
    private void answered(long token,int before,String answer,JSONObject state){
        if(!gate.finish(token))return;
        if(state==null){pollIn(0);return;}
        int now=state.optInt("captures");boolean captured=Engine.isCaptured(answer)&&now>before;
        count=Math.max(count,now);
        if(captured&&now>=state.optInt("max")){
            // Last one: its number is seen for a moment, the button takes no more touches and the session closes itself.
            boolean seen=Settings.canDrawOverlays(this)&&showButton(CaptureOverlay.Effect.CAPTURED);
            if(!seen)say(answer);
            pollIn(seen?CaptureOverlay.SUCCESS_MS+250:2000);return;
        }
        if(!state.optBoolean("running")){pollIn(0);return;}
        if(Settings.canDrawOverlays(this)&&gate.show()&&showButton(captured?CaptureOverlay.Effect.CAPTURED:CaptureOverlay.Effect.REFUSED)){if(!captured)overlay.say(answer);}
        else say(answer);
        notifyState(state.optString("message"));
    }

    // ---------- floating button ----------
    private final CaptureOverlay.Listener touches=new CaptureOverlay.Listener(){
        public void capture(){CaptureControlsService.this.capture(true);}
        public void finish(){finishSession();}
    };
    private boolean showButton(CaptureOverlay.Effect effect){
        try{
            if(overlay==null)overlay=new CaptureOverlay(this,gate,touches);
            if(overlay.show(count,effect))return true;
        }catch(RuntimeException ignored){}
        gate.hide();return false;
    }
    private void explainOnce(){
        SharedPreferences seen=getSharedPreferences("controls",MODE_PRIVATE);
        if(seen.getBoolean("explained",false))return;
        seen.edit().putBoolean("explained",true).apply();overlay.say(getString(R.string.trigger_hint));
    }
    private void say(String text){if(toast!=null)toast.cancel();toast=Toast.makeText(this,text,Toast.LENGTH_LONG);toast.show();}

    // ---------- notification ----------
    private NotificationManager notifications(){return getSystemService(NotificationManager.class);}
    private void notifyState(String message){
        if(message.equals(lastNotification))return;
        lastNotification=message;notifications().notify(NOTIFICATION,notification(message,true));
    }
    /** Colorized: Android keeps it first in the shade, so Capture is one swipe away however many notifications there are. */
    private Notification notification(String message,boolean actions){
        Intent open=new Intent(this,MainActivity.class);
        PendingIntent view=PendingIntent.getActivity(this,50,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        int cut=message.lastIndexOf(" · ");if(cut+4>message.length())cut=-1;
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(GalleryView.SURFACE).setColorized(true).setContentTitle(cut<0?message:message.substring(0,cut))
            .setContentText(cut<0?null:Character.toUpperCase(message.charAt(cut+3))+message.substring(cut+4)).setContentIntent(view).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE);
        if(!actions)return b.build();
        if(observe){
            Intent capture=new Intent(this,CaptureActionActivity.class).setAction(CAPTURE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            b.addAction(new Notification.Action.Builder(null,getString(R.string.capture),PendingIntent.getActivity(this,51,capture,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build());
        }
        Intent stop=new Intent(this,CaptureControlsService.class).setAction(STOP);
        b.addAction(new Notification.Action.Builder(null,getString(observe?R.string.finish_and_save:R.string.finish),PendingIntent.getService(this,52,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build());
        return b.build();
    }
}

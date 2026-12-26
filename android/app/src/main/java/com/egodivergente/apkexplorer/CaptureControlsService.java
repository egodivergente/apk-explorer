package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Local session lifetime and explicit notification actions, no interaction with target controls. */
public final class CaptureControlsService extends Service {
    static volatile IExplorer engine;
    static volatile String savedSession="";
    static volatile File savedArchive;
    static volatile String lastError="";
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private volatile boolean destroyed, busy;
    static volatile boolean saving, alive;
    private String session="", lastNotification="";
    private int activeStartId;
    private boolean foreground;
    private static final String CHANNEL="inspection_controls";
    static final String CAPTURE="com.egodivergente.apkexplorer.CAPTURE", STOP="com.egodivergente.apkexplorer.STOP";
    private final Runnable refresh=new Runnable(){public void run(){
        if(destroyed)return;
        if(!busy){busy=true;final int token=activeStartId;io.execute(()->{try{
            IExplorer e=engine;if(e==null)throw new IOException(getString(R.string.link_lost));
            JSONObject state=new JSONObject(e.statusData());
            session=state.optString("session_id");
            if(!state.optBoolean("running")){
                saving=true;try{saveFinished(e,state);}finally{saving=false;}
                handler.post(()->{if(activeStartId!=token)return;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(token);});
            }else handler.post(()->notifyState(state));
        }catch(Exception ex){lastError=ex.getMessage()==null?getString(R.string.unknown_error):ex.getMessage();handler.post(()->{if(activeStartId!=token)return;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(token);});}
        finally{busy=false;}});}
        handler.postDelayed(this,1200);
    }};
    @Override public void onCreate(){super.onCreate();alive=true;
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,getString(R.string.capture_controls),NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        activeStartId=id;
        String action=intent==null?"":intent.getAction();
        if(STOP.equals(action)){
            if(!foreground){stopSelf(id);return START_NOT_STICKY;}
            new Thread(()->{try{if(engine!=null)engine.stop();}catch(Exception e){lastError=getString(R.string.link_lost);}},"inspection-stop").start();
            return START_NOT_STICKY;
        }
        if(CAPTURE.equals(action)){
            if(!foreground){stopSelf(id);return START_NOT_STICKY;}
            io.execute(()->{try{
                String result=engine==null?getString(R.string.link_lost):engine.capture();
                handler.post(()->android.widget.Toast.makeText(this,result,android.widget.Toast.LENGTH_LONG).show());
            }catch(Exception e){lastError=getString(R.string.link_lost);}});
            return START_NOT_STICKY;
        }
        foreground=true;
        startForeground(50,notification(getString(R.string.preparing),intent!=null&&"observe".equals(intent.getStringExtra("mode"))),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        handler.removeCallbacks(refresh);handler.post(refresh);return START_NOT_STICKY;
    }
    private void saveFinished(IExplorer e,JSONObject state)throws Exception {
        if(session.isEmpty()||session.equals(savedSession))return;
        if(state.optInt("captures")==0){savedArchive=null;lastError=state.optString("message",getString(R.string.nothing_to_retrieve));savedSession=session;return;}
        ParcelFileDescriptor pipe=e.exportZip();if(pipe==null)throw new IOException(getString(R.string.nothing_to_retrieve));
        SessionStore store=SessionStore.forFiles(getFilesDir());
        try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(pipe)){savedArchive=store.importArchive(in);}
        savedSession=session;lastError="";
    }
    private void notifyState(JSONObject state){
        String message=state.optString("message");
        if(!message.equals(lastNotification)){getSystemService(NotificationManager.class).notify(50,notification(message,"observe".equals(state.optString("mode"))));lastNotification=message;}
    }
    /** Colorized: Android keeps it first in the shade, so Capture is one swipe away however many notifications there are. */
    private Notification notification(String message,boolean observe){
        Intent open=new Intent(this,MainActivity.class);
        PendingIntent view=PendingIntent.getActivity(this,50,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        int cut=message.lastIndexOf(" · ");if(cut+4>message.length())cut=-1;
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(GalleryView.SURFACE).setColorized(true).setContentTitle(cut<0?message:message.substring(0,cut))
            .setContentText(cut<0?null:Character.toUpperCase(message.charAt(cut+3))+message.substring(cut+4)).setContentIntent(view).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE);
        if(observe){
            Intent capture=new Intent(this,CaptureActionActivity.class).setAction(CAPTURE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            b.addAction(new Notification.Action.Builder(null,getString(R.string.capture),PendingIntent.getActivity(this,51,capture,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build());
        }
        Intent stop=new Intent(this,CaptureControlsService.class).setAction(STOP);
        b.addAction(new Notification.Action.Builder(null,getString(R.string.finish),PendingIntent.getService(this,52,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build());
        return b.build();
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onDestroy(){destroyed=true;alive=false;foreground=false;handler.removeCallbacksAndMessages(null);io.shutdown();super.onDestroy();}
}

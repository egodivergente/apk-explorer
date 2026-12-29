package com.egodivergente.apkexplorer;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.media.AudioManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

/** Plays one video of a session over its still image. The clip is copied out of the ZIP only while it is on screen. */
final class VideoPane {
    static final String PREFIX="play-";
    final FrameLayout stage; final LinearLayout bar;
    private final Activity a; private final View poster; private final Runnable failed;
    private final VideoView player; private final Button toggle; private final SeekBar position;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable follow=this::follow;
    private ZipFile zip; private String name=""; private Executor io; private File clip;
    private int turn; private long from; private boolean opening,ready,dragging;
    /** Slow motion only changes how it is played. */
    private static final float[] SPEEDS={1f,.5f,.25f,.1f};
    private final Button pace; private int speed; private android.media.MediaPlayer media;

    VideoPane(Activity a,View poster,Runnable failed){
        this.a=a;this.poster=poster;this.failed=failed;
        stage=new FrameLayout(a);stage.addView(poster,new FrameLayout.LayoutParams(-1,-1));
        player=new VideoView(a);player.setVisibility(View.GONE);player.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE);
        stage.addView(player,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        bar=new LinearLayout(a);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setVisibility(View.GONE);bar.setPadding(0,GalleryView.dp(a,8),0,0);
        toggle=GalleryView.button(a,a.getString(R.string.play));toggle.setMinWidth(GalleryView.dp(a,128));bar.addView(toggle,new LinearLayout.LayoutParams(-2,-2));
        position=new SeekBar(a);position.setEnabled(false);position.setMinimumHeight(GalleryView.dp(a,48));position.setContentDescription(a.getString(R.string.video_position));
        position.setProgressTintList(ColorStateList.valueOf(GalleryView.ACCENT));position.setThumbTintList(ColorStateList.valueOf(GalleryView.ACCENT));
        bar.addView(position,new LinearLayout.LayoutParams(0,-2,1));
        pace=GalleryView.button(a,"");pace.setMinWidth(GalleryView.dp(a,72));bar.addView(pace,new LinearLayout.LayoutParams(-2,-2));
        pace.setOnClickListener(v->{GalleryView.tick(v);speed=(speed+1)%SPEEDS.length;slow();});slow();
        toggle.setOnClickListener(v->{GalleryView.press(v);toggle();});
        player.setOnClickListener(v->toggle());
        position.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int at,boolean person){if(person&&ready)player.seekTo(at);}
            public void onStartTrackingTouch(SeekBar b){dragging=true;}
            public void onStopTrackingTouch(SeekBar b){dragging=false;}
        });
        player.setOnPreparedListener(m->{
            media=m;ready=true;position.setMax(Math.max(1,player.getDuration()));position.setEnabled(true);
            if(from>0){player.seekTo((int)Math.min(from,Math.max(0,player.getDuration()-1)));from=0;}
            player.start();slow();label();follow();
        });
        player.setOnCompletionListener(m->{position.setProgress(position.getMax());label();});
        player.setOnErrorListener((m,what,extra)->{stop();failed.run();return true;});
    }

    void load(ZipFile zip,String name,Executor io){load(zip,name,io,0);}
    /** Gets ready for a capture; without a video the controls stay hidden. Copying runs on {@code io}. @param from moment it starts at, in ms */
    void load(ZipFile zip,String name,Executor io,long from){
        stop();
        this.from=Math.max(0,from);this.zip=zip;this.name=name;this.io=io;
        bar.setVisibility(name.isEmpty()?View.GONE:View.VISIBLE);
    }

    private void toggle(){
        if(opening||name.isEmpty())return;
        if(clip!=null){
            if(!ready)return;
            if(player.isPlaying())player.pause();else{player.start();slow();}
            label();follow();return;
        }
        opening=true;toggle.setEnabled(false);
        final int mine=turn;final ZipFile from=zip;final String entry=name;final File cache=a.getCacheDir();
        try{io.execute(()->{
            File f=null;
            try{f=copy(from,entry,cache);}catch(Exception e){android.util.Log.w("APKExplorer","video: "+e);}
            final File done=f;
            ui.post(()->{
                if(mine!=turn){if(done!=null)done.delete();return;}
                opening=false;toggle.setEnabled(true);
                if(done==null){failed.run();return;}
                clip=done;player.setVisibility(View.VISIBLE);poster.setVisibility(View.INVISIBLE);player.setVideoPath(done.getPath());
            });
        });}catch(RejectedExecutionException e){opening=false;}
    }

    /** Back to the still image; the copy goes away. */
    void stop(){
        turn++;ui.removeCallbacks(follow);opening=ready=dragging=false;media=null;
        if(clip!=null){player.stopPlayback();clip.delete();clip=null;}
        player.setVisibility(View.GONE);poster.setVisibility(View.VISIBLE);
        toggle.setEnabled(true);position.setEnabled(false);position.setProgress(0);label();
    }

    /** Applied only while it plays: setting a speed on a paused video starts it. */
    private void slow(){
        String shown=speed==0?"1×":speed==1?"0,5×":speed==2?"0,25×":"0,1×";
        if(!a.getResources().getConfiguration().getLocales().get(0).getLanguage().equals("es"))shown=shown.replace(',','.');
        pace.setText(shown);pace.setContentDescription(a.getString(R.string.video_speed,shown));
        if(media!=null&&ready&&player.isPlaying())try{media.setPlaybackParams(new android.media.PlaybackParams().setSpeed(SPEEDS[speed]));}catch(IllegalArgumentException|IllegalStateException e){android.util.Log.w("APKExplorer","speed: "+e);}
    }
    private void label(){toggle.setText(ready&&player.isPlaying()?R.string.pause:R.string.play);}
    private void follow(){
        ui.removeCallbacks(follow);
        if(!ready||!player.isPlaying())return;
        if(!dragging)position.setProgress(player.getCurrentPosition());
        ui.postDelayed(follow,200);
    }

    static File copy(ZipFile zip,String name,File cache)throws IOException{
        ZipEntry e=name.endsWith(".mp4")&&ArchiveValidator.safeName(name)?zip.getEntry(name):null;
        if(e==null||e.isDirectory())throw new FileNotFoundException(name);
        File f=File.createTempFile(PREFIX,".mp4",cache);
        boolean whole=false;
        try(InputStream in=zip.getInputStream(e);OutputStream out=new FileOutputStream(f)){
            byte[] b=new byte[64*1024];long size=0;int r;
            while((r=in.read(b))!=-1){size+=r;if(size>ArchiveValidator.MAX_VIDEO_BYTES)throw new IOException("too large");out.write(b,0,r);}
            whole=true;
        }finally{if(!whole)f.delete();}
        return f;
    }

    /** "0:07", "2:41". */
    static String clock(long ms){long s=Math.max(0,Math.round(ms/1000.0));return s/60+String.format(Locale.ROOT,":%02d",s%60);}
}

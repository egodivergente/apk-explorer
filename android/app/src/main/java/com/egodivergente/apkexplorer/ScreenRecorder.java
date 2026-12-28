package com.egodivergente.apkexplorer;

import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.*;
import android.media.projection.MediaProjection;
import android.os.Handler;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Records the audited app into an MP4 without sound, with the permission Android asks for each time. Android delivers only
 * the app the person chose; on top of that no frame is stored unless the engine saw the audited app in front before and
 * after it, and its text fields are painted black. If the person shared the whole screen instead, nothing is recorded.
 */
final class ScreenRecorder {
    /** Everything arrives on the main thread. */
    interface Listener {
        /** Paint the button that colour, 0 to go back; the answer is where it is on the screen, null if it is not. */
        Rect mark(int color);
        /** The first frame has just been stored. */
        void rolling();
        void done(Clip clip);
        /** Nothing to keep, and why. */
        void failed(Why why);
    }
    enum Why { NOTHING, WHOLE_SCREEN, OTHER_APP, ERROR }
    /** ended is person, limit, rotated, left_app, system or error. */
    static final class Clip { File video, cover; long ms, end; int w, h; String ended; }

    static final long MAX_MS=180_000, MAX_BYTES=44L*1024*1024;
    private static final long MS=1_000_000L, WAIT_APP=30_000*MS, AWAY=6_000*MS, MARKED=450*MS, SPACING=45*MS, DRAIN=700*MS;
    private static final int RED=0xffe5484d, DARK=0xff1f242c, IMAGES=10, BIT_RATE=4_000_000, FPS=20;

    private static final class Frame { final Image image; final long at; Frame(Image image,long at){this.image=image;this.at=at;} }

    private final MediaProjection projection; private final IExplorer engine; private final Handler main; private final Listener listener;
    private final File video, cover;
    private final int screenW, screenH, dpi;
    private final MaskTrack track=new MaskTrack();
    private final ArrayDeque<Frame> pending=new ArrayDeque<>();
    private volatile boolean stop, over, visible=true, abandoned;
    private volatile String ended="person";

    private ImageReader reader; private VirtualDisplay display; private MediaCodec codec; private MediaMuxer muxer;
    private VideoFrame frame;
    private int trackIndex=-1;
    private long first, last, written;
    private boolean muxing;

    ScreenRecorder(MediaProjection projection,IExplorer engine,File dir,int screenW,int screenH,int dpi,Handler main,Listener listener){
        this.projection=projection;this.engine=engine;this.main=main;this.listener=listener;this.screenW=screenW;this.screenH=screenH;this.dpi=dpi;
        video=new File(dir,"recording.mp4");cover=new File(dir,"recording.png");
    }
    void start(){
        projection.registerCallback(new MediaProjection.Callback(){
            @Override public void onStop(){end("system");}
            @Override public void onCapturedContentVisibilityChanged(boolean now){visible=now;}
            /** An app that does not fill the screen would leave the painted fields somewhere else. */
            @Override public void onCapturedContentResize(int w,int h){if(w>0&&h>0&&Math.abs(w*(double)screenH/(h*(double)screenW)-1)>.05)end("rotated");}
        },main);
        new Thread(this::look,"recorder-look").start();
        new Thread(this::run,"recorder").start();
    }
    /** Ends it and keeps what there is; the answer comes to the listener. */
    void stop(){end("person");}
    private void end(String why){if(!stop){ended=why;stop=true;}}
    /** Ends it and forgets everything, without any answer. */
    void abandon(){abandoned=true;end("person");}

    // ---------- what is on the screen ----------
    private void look(){
        while(!over){
            long at=System.nanoTime();
            boolean ok=false;int w=0,h=0;int[][] rects=new int[0][];
            try{
                JSONObject o=new JSONObject(engine.watch());
                w=o.optInt("w");h=o.optInt("h");
                JSONArray list=o.optJSONArray("rects");
                if(list!=null){
                    rects=new int[list.length()][];
                    for(int i=0;i<rects.length;i++){JSONArray r=list.getJSONArray(i);rects[i]=new int[]{r.getInt(0),r.getInt(1),r.getInt(2),r.getInt(3)};}
                    ok=o.optBoolean("ok")&&w==screenW&&h==screenH;
                }
            }catch(Exception e){ok=false;}
            track.add(new MaskTrack.Look(at,ok&&visible,w,h,rects));
            pause(Math.max(20,80-(System.nanoTime()-at)/MS));
        }
    }
    private static void pause(long ms){try{Thread.sleep(ms);}catch(InterruptedException e){Thread.currentThread().interrupt();}}

    // ---------- the recording ----------
    private void run(){
        Why why=Why.NOTHING;
        try{
            int[] size=VideoFrame.size(screenW,screenH);
            frame=new VideoFrame(size[0],size[1]);
            open();
            reader=ImageReader.newInstance(frame.w,frame.h,PixelFormat.RGBA_8888,IMAGES);
            display=projection.createVirtualDisplay("APK Explorer",frame.w,frame.h,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader.getSurface(),null,main);
            why=findApp();
            if(why==null){
                why=Why.ERROR;
                long stopping=0;
                while(true){
                    take();
                    boolean more=store();
                    drain(false);
                    long now=System.nanoTime();
                    if(!stop)check(now);
                    if(stop){
                        if(stopping==0)stopping=now;
                        // The frames already here still wait for the look that comes after them.
                        if(!more||now-stopping>DRAIN)break;
                    }
                    pause(8);
                }
                if(first==0)why=ended.equals("left_app")?Why.OTHER_APP:Why.NOTHING;
                else{
                    encode(Math.max(last+MS,System.nanoTime()));
                    int i=input(2000);
                    if(i>=0)codec.queueInputBuffer(i,0,0,(last-first)/1000+1000,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    drain(i>=0);
                    why=null;
                }
            }
        }catch(Exception|OutOfMemoryError e){
            android.util.Log.w("APKExplorer","recording: "+e);
            // What was written before the failure is still a clip if it can be closed.
            ended="error";why=first>0&&muxing?null:Why.ERROR;
        }
        over=true;
        boolean closed=close();
        if(why==null&&!closed)why=Why.ERROR;
        if(why!=null||abandoned){video.delete();cover.delete();}
        if(abandoned)return;
        final Why bad=why;
        final Clip clip=new Clip();clip.video=video;clip.cover=cover;clip.ms=(last-first)/MS;clip.end=last;clip.w=frame==null?0:frame.w;clip.h=frame==null?0:frame.h;clip.ended=ended;
        main.post(()->{if(bad==null)listener.done(clip);else listener.failed(bad);});
    }
    private void check(long now){
        MaskTrack.Look seen=track.last();
        if(first>0&&now-first>MAX_MS*MS||written>MAX_BYTES)end("limit");
        else if(seen!=null&&seen.w>0&&(seen.w!=screenW||seen.h!=screenH))end("rotated");
        else if(now-track.lastOk()>AWAY)end("left_app");
    }

    /**
     * Waits for the audited app and makes sure that its frames come alone: the button is painted in two colours that a
     * recording of the whole screen would show. Null when it can be recorded.
     */
    private Why findApp()throws Exception{
        long until=System.nanoTime()+WAIT_APP;
        for(boolean good=false;!good;){
            take();
            if(stop)return Why.NOTHING;
            if(System.nanoTime()>until)return Why.OTHER_APP;
            // Frames of whatever was there before; an app that never stands still is known by the older ones.
            while(pending.size()>1&&track.at(pending.peekFirst().at).answer==MaskTrack.Answer.NO)pending.removeFirst().image.close();
            for(Frame f:pending)good|=track.at(f.at).answer==MaskTrack.Answer.YES;
            if(!good&&!pending.isEmpty())good=track.still(pending.getLast().at).answer==MaskTrack.Answer.YES;
            if(!good)pause(20);
        }
        boolean shown=true;
        for(int color:new int[]{RED,DARK}){
            Rect spot=mark(color);
            if(spot==null){mark(0);return Why.ERROR;}
            long at=System.nanoTime();
            while(System.nanoTime()-at<MARKED&&!stop){take();pause(10);}
            int[] r=VideoFrame.place(new int[]{spot.left,spot.top,spot.right,spot.bottom},screenW,screenH,frame.w,frame.h);
            // Back from the margin that place adds: only pixels that are the button for sure.
            int cx=(r[0]+r[2])/2,cy=(r[1]+r[3])/2;
            if(pending.isEmpty()){mark(0);return stop?Why.NOTHING:Why.OTHER_APP;}
            Image.Plane p=pending.getLast().image.getPlanes()[0];
            shown&=VideoFrame.shows(p.getBuffer(),p.getRowStride(),new int[]{Math.max(0,cx-3),Math.max(0,cy-3),Math.min(frame.w,cx+3),Math.min(frame.h,cy+3)},color);
        }
        mark(0);
        return shown?Why.WHOLE_SCREEN:null;
    }
    private Rect mark(int color)throws Exception{
        java.util.concurrent.FutureTask<Rect> ask=new java.util.concurrent.FutureTask<>(()->listener.mark(color));
        main.post(ask);
        return ask.get(3,java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Keeps the frames that just arrived, never closer than the video needs, and always the newest. */
    private void take(){
        for(Image i;(i=reader.acquireNextImage())!=null;){
            long now=System.nanoTime();
            if(!visible){i.close();continue;}
            if(!pending.isEmpty()){
                Frame newest=pending.removeLast();
                long before=pending.isEmpty()?last:pending.peekLast().at;
                if(newest.at-before<SPACING||pending.size()>=IMAGES-3)newest.image.close();else pending.addLast(newest);
            }
            pending.addLast(new Frame(i,now));
        }
        // A frame of an app that is no longer on the screen says nothing about what is there now.
        if(!visible)drop();
    }
    private void drop(){for(Frame f:pending)f.image.close();pending.clear();}

    /** Stores the frames already known to be good. True while the oldest one waits for an answer. */
    private boolean store()throws Exception{
        while(!pending.isEmpty()){
            Frame f=pending.peekFirst();
            MaskTrack.Verdict v=track.at(f.at);
            if(v.answer==MaskTrack.Answer.WAIT)return true;
            if(v.answer==MaskTrack.Answer.NO&&pending.size()==1){
                v=track.still(f.at);
                // Covered for now: it is still the newest, and good as soon as the app is alone again.
                if(v.answer!=MaskTrack.Answer.YES)return false;
            }
            pending.removeFirst();
            try{if(v.answer==MaskTrack.Answer.YES)store(f,v);}finally{f.image.close();}
        }
        return false;
    }
    private void store(Frame f,MaskTrack.Verdict v)throws Exception{
        int[][] covered=new int[v.rects.length][];
        for(int i=0;i<covered.length;i++)covered[i]=VideoFrame.place(v.rects[i],screenW,screenH,frame.w,frame.h);
        Image.Plane p=f.image.getPlanes()[0];
        long at=Math.max(last+MS,v.at);
        if(first>0)frame.take(p.getBuffer(),p.getRowStride(),covered,null);
        else{
            try(PngStream png=new PngStream(cover,frame.w,false)){frame.take(p.getBuffer(),p.getRowStride(),covered,png::row);png.finish();}
            first=at;main.post(()->{if(!abandoned)listener.rolling();});
        }
        encode(at);
    }

    // ---------- encoder ----------
    private void open()throws Exception{
        MediaFormat f=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,frame.w,frame.h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        f.setInteger(MediaFormat.KEY_BIT_RATE,BIT_RATE);f.setInteger(MediaFormat.KEY_FRAME_RATE,FPS);f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT709);f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO);f.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
        codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();
        video.delete();cover.delete();
        muxer=new MediaMuxer(video.getPath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }
    private int input(long ms)throws Exception{
        for(long until=System.nanoTime()+ms*MS;;){
            int i=codec.dequeueInputBuffer(5000);
            if(i>=0||System.nanoTime()>until)return i;
            drain(false);
        }
    }
    /** The frame as it is now, at that moment. */
    private void encode(long at)throws Exception{
        int i=input(2000);
        if(i<0)throw new java.io.IOException("encoder stalled");
        ByteBuffer raw=codec.getInputBuffer(i);
        int bytes=raw==null?frame.w*frame.h*3/2:raw.capacity();
        Image image=codec.getInputImage(i);
        if(image==null)throw new java.io.IOException("encoder without images");
        Image.Plane[] p=image.getPlanes();
        VideoFrame.put(frame.y,frame.w,frame.h,p[0].getBuffer(),p[0].getRowStride(),p[0].getPixelStride());
        VideoFrame.put(frame.u,frame.w/2,frame.h/2,p[1].getBuffer(),p[1].getRowStride(),p[1].getPixelStride());
        VideoFrame.put(frame.v,frame.w/2,frame.h/2,p[2].getBuffer(),p[2].getRowStride(),p[2].getPixelStride());
        codec.queueInputBuffer(i,0,bytes,(at-first)/1000,0);
        last=at;
    }
    private void drain(boolean toTheEnd)throws Exception{
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        long until=System.nanoTime()+3000*MS;
        while(true){
            int i=codec.dequeueOutputBuffer(info,toTheEnd?10_000:0);
            if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){trackIndex=muxer.addTrack(codec.getOutputFormat());muxer.start();muxing=true;continue;}
            if(i<0){if(!toTheEnd||System.nanoTime()>until)return;continue;}
            ByteBuffer b=codec.getOutputBuffer(i);
            if(b!=null&&info.size>0&&muxing&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){b.position(info.offset);b.limit(info.offset+info.size);muxer.writeSampleData(trackIndex,b,info);written+=info.size;}
            boolean end=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
            codec.releaseOutputBuffer(i,false);
            if(end)return;
        }
    }
    /** True when the file was closed as a whole video. */
    private boolean close(){
        boolean whole=false;
        drop();
        try{if(display!=null)display.release();}catch(RuntimeException ignored){}
        try{projection.stop();}catch(RuntimeException ignored){}
        try{if(reader!=null)reader.close();}catch(RuntimeException ignored){}
        try{if(codec!=null)codec.stop();}catch(RuntimeException ignored){}
        try{if(codec!=null)codec.release();}catch(RuntimeException ignored){}
        try{if(muxing){muxer.stop();whole=written>0;}}catch(RuntimeException ignored){}
        try{if(muxer!=null)muxer.release();}catch(RuntimeException ignored){}
        return whole;
    }
}

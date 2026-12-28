package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.*;

/** Native gallery that reads screenshots straight from the ZIP, one at a time. */
public final class GalleryView {
    static final int BG=0xff171a20, SURFACE=0xff1f242c, RAISED=0xff2a303a, MUTED=0xffa3a9b4, ACCENT=0xffd9b98a, ERROR=0xffffb4ab;

    static final class Shot {
        final int index; final String image, title, section;
        /** Set when the shot lives in another session than the rest of the viewer. */
        ZipFile from;
        /** "shot", "long" or "video", as the engine wrote it; empty in older sessions. */
        String kind="",video=""; long ms;
        /** Moment of its video to open at. */
        long at;
        Shot(int index,String image,String title,String section){this.index=index;this.image=image;this.title=title;this.section=section;}
        Shot(ZipFile from,String image,String title){this(0,image,title,"");this.from=from;}
        Shot of(JSONObject state){kind=state.optString("kind");video=state.optString("video");ms=state.optLong("duration_ms");return this;}
    }

    private GalleryView(){}

    /** What a capture is besides a plain screenshot: "Long", "Video 0:12" or nothing. */
    static String kind(Context a,String kind,long ms){return kind.equals("video")?a.getString(R.string.kind_video,VideoPane.clock(ms)):kind.equals("long")?a.getString(R.string.kind_long):"";}
    static String named(Context a,Shot s){String kind=kind(a,s.kind,s.ms);return kind.isEmpty()?s.title:s.kind.equals("video")?kind:kind+" · "+s.title;}

    /** Groups states by section in capture order; replay and manual captures form one section. */
    static LinkedHashMap<String,List<Shot>> sections(JSONObject agent){
        String mode=ArchiveValidator.modeOf(agent);
        LinkedHashMap<String,List<Shot>> out=new LinkedHashMap<>();
        JSONArray states=agent.optJSONArray("states");
        if(states==null)return out;
        for(int i=0;i<states.length();i++){
            JSONObject s=states.optJSONObject(i);
            if(s==null)continue;
            String section=mode.equals("explore")?s.optString("section",""):mode.equals("replay")?Txt.t("Repetición","Repeated run"):Txt.t("Capturas","Captures");
            if(section.isEmpty())section="General";
            String title=s.optString("title","");
            if(title.isEmpty())title=mode.equals("replay")?step(s.optInt("route_step",i)):Txt.t("Captura ","Capture ")+(i+1);
            out.computeIfAbsent(section,k->new ArrayList<>()).add(new Shot(i,s.optString("image"),title,section).of(s));
        }
        return out;
    }

    /** Step 0 is the screen the run starts from. */
    static String step(int n){return n==0?Txt.t("Inicio","Start"):Txt.t("Paso ","Step ")+n;}

    public static void show(Activity a,File archive){
        Dialog dialog=fullScreen(a);
        LinearLayout root=column(a);
        TextView title=label(a,a.getString(R.string.gallery_title),24,Color.WHITE);title.setTypeface(medium());title.setAccessibilityHeading(true);root.addView(title);
        TextView info=label(a,a.getString(R.string.checking),14,MUTED);root.addView(info);
        ListView list=new ListView(a);list.setDivider(null);list.setDividerHeight(dp(a,8));list.setSelector(new ColorDrawable(Color.TRANSPARENT));list.setVerticalScrollBarEnabled(false);list.setVisibility(View.GONE);
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(closeButton(a,dialog));
        dialog.setContentView(root);
        ExecutorService io=Executors.newSingleThreadExecutor();
        Handler main=new Handler(Looper.getMainLooper());
        ZipFile[] open=new ZipFile[1];
        dialog.setOnDismissListener(d->{io.shutdownNow();closeQuietly(open[0]);});
        dialog.show();
        try{io.execute(()->{
            try{
                JSONObject report=ArchiveValidator.validate(archive);
                if(!report.optBoolean("ok")){main.post(()->{info.setTextColor(ERROR);info.setText(report.optJSONArray("errors").optString(0,ArchiveValidator.invalid()));});return;}
                ZipFile zip=new ZipFile(archive);open[0]=zip;
                JSONObject agent=readAgent(zip);
                LinkedHashMap<String,List<Shot>> sections=sections(agent);
                List<Shot> flat=new ArrayList<>();
                for(List<Shot> shots:sections.values())flat.addAll(shots);
                int count=report.optInt("captures");String version=report.optString("app_version");
                String summary=appName(a,report.optString("package"))+(version.isEmpty()?"":" "+version)+" · "+a.getResources().getQuantityString(R.plurals.captures,count,count);
                JSONArray warnings=report.optJSONArray("warnings");
                main.post(()->{
                    if(!dialog.isShowing())return;
                    info.setText(warnings!=null&&warnings.length()>0?summary+"\n"+warnings.optString(0):summary);
                    Runnable fill=()->{int columns=columns(a);list.setAdapter(new Rows(a,zip,rows(sections,columns),columns,io,shot->viewer(a,zip,flat,flat.indexOf(shot))));};
                    fill.run();list.setVisibility(View.VISIBLE);
                    list.addOnLayoutChangeListener((v,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
                        if(oldRight==oldLeft||right-left==oldRight-oldLeft)return;
                        Shot seen=firstShot(((Rows)list.getAdapter()).rows,list.getFirstVisiblePosition());
                        list.post(()->{if(!dialog.isShowing())return;fill.run();list.setSelection(rowOf(((Rows)list.getAdapter()).rows,seen));});
                    });
                });
            }catch(Exception e){main.post(()->{info.setTextColor(ERROR);info.setText(R.string.session_unreadable);});}
        });}catch(RejectedExecutionException ignored){}
    }

    /** Three captures across on a phone, more on wider screens. */
    static int columns(Activity a){return Math.max(3,a.getResources().getConfiguration().screenWidthDp/150);}

    /** A heading per section, then its captures split into rows of the given width. */
    static List<Object> rows(LinkedHashMap<String,List<Shot>> sections,int columns){
        List<Object> rows=new ArrayList<>();
        for(Map.Entry<String,List<Shot>> e:sections.entrySet()){
            List<Shot> shots=e.getValue();rows.add(e.getKey()+" · "+shots.size());
            for(int i=0;i<shots.size();i+=columns)rows.add(new ArrayList<>(shots.subList(i,Math.min(shots.size(),i+columns))));
        }
        return rows;
    }

    /** The first capture at or below a row. */
    static Shot firstShot(List<Object> rows,int from){
        for(int i=Math.max(0,from);i<rows.size();i++)if(rows.get(i) instanceof List)return (Shot)((List<?>)rows.get(i)).get(0);
        return null;
    }

    /** The row holding a capture, or its heading when it opens a section, so turning the phone keeps the place. */
    static int rowOf(List<Object> rows,Shot shot){
        for(int i=0;i<rows.size();i++)if(rows.get(i) instanceof List){int at=((List<?>)rows.get(i)).indexOf(shot);if(at>=0)return at==0&&i>0&&!(rows.get(i-1) instanceof List)?i-1:i;}
        return 0;
    }

    private static final class Rows extends BaseAdapter {
        private final Activity a; private final ZipFile zip; private final List<Object> rows; private final int columns; private final ExecutorService io; private final java.util.function.Consumer<Shot> open;
        private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(32*1024*1024){protected int sizeOf(String k,Bitmap b){return b.getByteCount();}};
        private final Set<String> loading=new HashSet<>();
        Rows(Activity a,ZipFile zip,List<Object> rows,int columns,ExecutorService io,java.util.function.Consumer<Shot> open){this.a=a;this.zip=zip;this.rows=rows;this.columns=columns;this.io=io;this.open=open;}
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int i){return rows.get(i) instanceof List?1:0;}
        public boolean areAllItemsEnabled(){return false;}
        public boolean isEnabled(int i){return false;}
        public View getView(int i,View old,ViewGroup parent){
            Object row=rows.get(i);
            if(!(row instanceof List)){
                TextView t=old instanceof TextView?(TextView)old:label(a,"",11,ACCENT);
                t.setText(String.valueOf(row).toUpperCase(Locale.ROOT));t.setLetterSpacing(.12f);t.setPadding(0,dp(a,20),0,dp(a,6));t.setAccessibilityHeading(true);
                return t;
            }
            List<?> shots=(List<?>)row;
            LinearLayout line=old instanceof LinearLayout?(LinearLayout)old:shotRow(a,columns);
            for(int c=0;c<columns;c++){
                View cell=line.getChildAt(c);
                if(c>=shots.size()){cell.setVisibility(View.INVISIBLE);continue;}
                cell.setVisibility(View.VISIBLE);bind((LinearLayout)cell,(Shot)shots.get(c));
            }
            return line;
        }
        private void bind(LinearLayout cell,Shot s){
            ImageView thumb=(ImageView)cell.getChildAt(0);TextView text=(TextView)cell.getChildAt(1);
            text.setText((s.index+1)+". "+named(a,s));cell.setContentDescription(a.getString(R.string.open_capture,s.index+1,named(a,s)));
            cell.setOnClickListener(v->{press(v);open.accept(s);});
            thumb.setTag(s.image);
            Bitmap b=cache.get(s.image);thumb.setImageBitmap(b);
            if(b!=null||!loading.add(s.image))return;
            int side=thumb.getLayoutParams().height;
            try{io.execute(()->{
                Bitmap decoded=thumb(zip,s.image,side);
                a.runOnUiThread(()->{loading.remove(s.image);if(decoded!=null){cache.put(s.image,decoded);notifyDataSetChanged();}});
            });}catch(RejectedExecutionException ignored){}
        }
    }

    private static LinearLayout shotRow(Activity a,int columns){
        LinearLayout line=new LinearLayout(a);line.setBaselineAligned(false);
        Rect screen=a.getWindowManager().getMaximumWindowMetrics().getBounds();
        float ratio=Math.max(1.4f,Math.min(2.3f,Math.max(screen.width(),screen.height())/(float)Math.max(1,Math.min(screen.width(),screen.height()))));
        int gap=dp(a,8),width=(a.getResources().getDisplayMetrics().widthPixels-dp(a,32)-gap*(columns-1))/columns;
        for(int c=0;c<columns;c++){
            LinearLayout cell=new LinearLayout(a);cell.setOrientation(LinearLayout.VERTICAL);cell.setFocusable(true);cell.setBackground(touchable(a,BG,14));
            ImageView thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);thumb.setBackground(shape(a,SURFACE,14));thumb.setClipToOutline(true);thumb.setForeground(edge(a));
            thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cell.addView(thumb,new LinearLayout.LayoutParams(-1,Math.round(width*ratio)));
            TextView text=label(a,"",13,MUTED);text.setMaxLines(2);text.setEllipsize(android.text.TextUtils.TruncateAt.END);text.setPadding(dp(a,4),dp(a,6),dp(a,4),dp(a,8));cell.addView(text);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);if(c>0)lp.setMarginStart(gap);line.addView(cell,lp);
        }
        return line;
    }

    /** A hairline, so dark captures do not melt into the background. */
    private static Drawable edge(Activity a){GradientDrawable d=shape(a,Color.TRANSPARENT,14);d.setStroke(Math.max(1,dp(a,1)),0x1fffffff);return d;}

    /** Full-screen viewer with pinch and double-tap zoom, previous and next. */
    static void viewer(Activity a,ZipFile zip,List<Shot> shots,int start){
        if(start<0||start>=shots.size())return;
        Dialog dialog=fullScreen(a);
        LinearLayout root=column(a);
        TextView title=label(a,"",16,Color.WHITE);title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);root.addView(title);
        ZoomImageView image=new ZoomImageView(a);
        VideoPane video=new VideoPane(a,image,()->title.setText(R.string.video_failed));
        root.addView(video.stage,new LinearLayout.LayoutParams(-1,0,1));root.addView(video.bar);
        LinearLayout bar=new LinearLayout(a);root.addView(bar);
        Button prev=button(a,a.getString(R.string.previous)),next=button(a,a.getString(R.string.next)),close=button(a,a.getString(R.string.close));
        if(shots.size()<2){prev.setVisibility(View.GONE);next.setVisibility(View.GONE);}
        for(Button b:new Button[]{prev,next,close}){b.setMinHeight(dp(a,56));b.setPadding(dp(a,6),0,dp(a,6),0);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(a,3),dp(a,8),dp(a,3),0);bar.addView(b,lp);}
        int[] at={start};
        ExecutorService io=Executors.newSingleThreadExecutor();
        Runnable[] load=new Runnable[1];
        load[0]=()->{
            Shot s=shots.get(at[0]);
            title.setText(shots.size()<2?named(a,s):(at[0]+1)+"/"+shots.size()+" · "+named(a,s));
            prev.setEnabled(at[0]>0);next.setEnabled(at[0]<shots.size()-1);
            image.setImageDrawable(null);image.setContentDescription(named(a,s));video.load(s.from==null?zip:s.from,s.video,io,s.at);
            int wanted=at[0];
            try{io.execute(()->{Drawable b=full(a,s.from==null?zip:s.from,s.image);a.runOnUiThread(()->{if(at[0]!=wanted||!dialog.isShowing())return;if(b==null)title.setText(R.string.image_failed);else image.setImageDrawable(b);});});}catch(RejectedExecutionException ignored){}
        };
        image.turn=step->{int to=at[0]+step;if(to<0||to>=shots.size())return;at[0]=to;tick(image);load[0].run();};
        prev.setOnClickListener(v->image.turn.accept(-1));
        next.setOnClickListener(v->image.turn.accept(1));
        close.setOnClickListener(v->{press(v);dialog.dismiss();});
        dialog.setOnDismissListener(d->{video.stop();io.shutdownNow();});
        dialog.setContentView(root);dialog.show();load[0].run();
    }

    static JSONObject readAgent(ZipFile zip)throws IOException,JSONException{
        ZipEntry e=zip.getEntry("agent.json");
        if(e==null)throw new IOException(Txt.t("Falta agent.json.","agent.json is missing."));
        try(InputStream in=zip.getInputStream(e)){
            byte[] b=in.readNBytes((int)ArchiveValidator.MAX_JSON_BYTES+1);
            if(b.length>ArchiveValidator.MAX_JSON_BYTES)throw new IOException(Txt.t("agent.json demasiado grande.","agent.json is too large."));
            return new JSONObject(new String(b,StandardCharsets.UTF_8));
        }
    }

    static final int MAX_SIDE=32768, STRIP=2048;
    static final long MAX_PIXELS=40_000_000L;

    /** Size of a PNG entry this app is willing to open, or null. */
    private static BitmapFactory.Options bounds(ZipFile zip,String name)throws IOException{
        if(!ArchiveValidator.safeName(name)||!name.endsWith(".png"))return null;
        ZipEntry e=zip.getEntry(name);if(e==null)return null;
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        try(InputStream in=zip.getInputStream(e)){BitmapFactory.decodeStream(in,null,o);}
        return o.outWidth<=0||o.outHeight<=0||o.outWidth>MAX_SIDE||o.outHeight>MAX_SIDE||(long)o.outWidth*o.outHeight>MAX_PIXELS?null:o;
    }

    /** Width and height of the stored image, or null. */
    static int[] size(ZipFile zip,String name){try{BitmapFactory.Options o=bounds(zip,name);return o==null?null:new int[]{o.outWidth,o.outHeight};}catch(IOException e){return null;}}

    /** A thumbnail. Of a long capture only the top is shown: whole it would be a line. */
    static Bitmap thumb(ZipFile zip,String name,int side){
        try{
            BitmapFactory.Options size=bounds(zip,name);if(size==null)return null;
            if(size.outHeight<size.outWidth*3)return decode(zip,name,side);
            int high=size.outWidth*2;
            BitmapRegionDecoder part;try(InputStream in=zip.getInputStream(zip.getEntry(name))){part=BitmapRegionDecoder.newInstance(in);}
            if(part==null)return null;
            BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=1;while(high/(o.inSampleSize*2)>=side)o.inSampleSize*=2;
            try{return part.decodeRegion(new Rect(0,0,size.outWidth,high),o);}finally{part.recycle();}
        }catch(Exception|OutOfMemoryError ex){return null;}
    }

    /** The image to look at closely. A long capture keeps its real width, in strips no taller than a screen can draw. */
    static Drawable full(Context a,ZipFile zip,String name){
        try{
            BitmapFactory.Options size=bounds(zip,name);if(size==null)return null;
            if(size.outHeight<=4096){Bitmap b=decode(zip,name,4096);return b==null?null:new BitmapDrawable(a.getResources(),b);}
            BitmapRegionDecoder parts;try(InputStream in=zip.getInputStream(zip.getEntry(name))){parts=BitmapRegionDecoder.newInstance(in);}
            if(parts==null)return null;
            try{
                List<Bitmap> strips=new ArrayList<>();
                BitmapFactory.Options o=new BitmapFactory.Options();o.inPreferredConfig=Bitmap.Config.RGB_565;
                // One shared row between strips, so no gap shows between them when they are drawn smaller.
                for(int y=0;y<size.outHeight;y+=STRIP){
                    if(Thread.currentThread().isInterrupted())return null;
                    Bitmap b=parts.decodeRegion(new Rect(0,y,size.outWidth,Math.min(size.outHeight,y+STRIP+1)),o);
                    if(b==null)return null;
                    strips.add(b);
                }
                return new Strips(strips,size.outWidth,size.outHeight);
            }finally{parts.recycle();}
        }catch(Exception|OutOfMemoryError ex){return null;}
    }

    private static final class Strips extends Drawable {
        private final List<Bitmap> strips; private final int w,h; private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        Strips(List<Bitmap> strips,int w,int h){this.strips=strips;this.w=w;this.h=h;setBounds(0,0,w,h);}
        public void draw(Canvas c){for(int i=0;i<strips.size();i++)if(!c.quickReject(0,i*STRIP,w,(i+1)*STRIP+1))c.drawBitmap(strips.get(i),null,new Rect(0,i*STRIP,w,i*STRIP+strips.get(i).getHeight()),paint);}
        public int getIntrinsicWidth(){return w;}
        public int getIntrinsicHeight(){return h;}
        public void setAlpha(int alpha){paint.setAlpha(alpha);}
        public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
        public int getOpacity(){return PixelFormat.OPAQUE;}
    }

    /** Decodes one PNG entry so that its longest side is at most maxSide, smoothly scaled. */
    static Bitmap decode(ZipFile zip,String name,int maxSide){
        try{
            BitmapFactory.Options bounds=bounds(zip,name);if(bounds==null)return null;
            ZipEntry e=zip.getEntry(name);
            BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;
            while(Math.max(bounds.outWidth,bounds.outHeight)/(options.inSampleSize*2)>=maxSide)options.inSampleSize*=2;
            Bitmap b;try(InputStream in=zip.getInputStream(e)){b=BitmapFactory.decodeStream(in,null,options);}
            int longest=b==null?0:Math.max(b.getWidth(),b.getHeight());
            if(longest<=maxSide)return b;
            Bitmap fit=Bitmap.createScaledBitmap(b,Math.max(1,Math.round(b.getWidth()*(float)maxSide/longest)),Math.max(1,Math.round(b.getHeight()*(float)maxSide/longest)),true);
            if(fit!=b)b.recycle();
            return fit;
        }catch(Exception ex){return null;}
    }

    static final class ZoomImageView extends ImageView {
        private final Matrix matrix=new Matrix();
        private float scale=1f;
        private final OverScroller glide; private int glideX,glideY;
        private final ScaleGestureDetector pinch;
        private final GestureDetector gestures;
        /** Asks for the previous (-1) or next (1) image after a sideways swipe on an image that is not zoomed. */
        java.util.function.IntConsumer turn=step->{};
        /** Drawn above the picture, in its own coordinates; the picture itself is never touched. */
        interface Above { void draw(Canvas c,RectF picture); }
        Above above;
        protected void onDraw(Canvas c){
            super.onDraw(c);
            if(above==null||getDrawable()==null)return;
            RectF r=new RectF(0,0,getDrawable().getIntrinsicWidth(),getDrawable().getIntrinsicHeight());getImageMatrix().mapRect(r);above.draw(c,r);
        }
        ZoomImageView(Activity a){
            super(a);setScaleType(ScaleType.MATRIX);glide=new OverScroller(a);
            pinch=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                public boolean onScale(ScaleGestureDetector d){zoom(d.getScaleFactor(),d.getFocusX(),d.getFocusY());return true;}
            });
            gestures=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
                public boolean onDown(MotionEvent e){glide.forceFinished(true);return true;}
                public boolean onScroll(MotionEvent e1,MotionEvent e2,float dx,float dy){if(scale>1f){matrix.postTranslate(-dx,-dy);clamp();}return true;}
                public boolean onFling(MotionEvent e1,MotionEvent e2,float vx,float vy){
                    if(e1==null||pinch.isInProgress()||e2.getPointerCount()>1)return false;
                    if(scale>1f){glideX=glideY=0;glide.fling(0,0,Math.round(vx),Math.round(vy),-MAX_SIDE*4,MAX_SIDE*4,-MAX_SIDE*4,MAX_SIDE*4);postInvalidateOnAnimation();return true;}
                    float dx=e2.getX()-e1.getX();
                    if(Math.abs(dx)<dp(a,56)||Math.abs(dx)<Math.abs(e2.getY()-e1.getY())*1.5f)return false;
                    turn.accept(dx<0?1:-1);return true;
                }
                public boolean onDoubleTap(MotionEvent e){if(scale>1f)whole();else zoom(tall()?wide():2.5f,e.getX(),e.getY());return true;}
            });
        }
        public void setImageBitmap(Bitmap b){super.setImageBitmap(b);post(this::fit);}
        public void setImageDrawable(Drawable d){super.setImageDrawable(d);post(this::fit);}
        public void computeScroll(){
            if(!glide.computeScrollOffset())return;
            matrix.postTranslate(glide.getCurrX()-glideX,glide.getCurrY()-glideY);glideX=glide.getCurrX();glideY=glide.getCurrY();
            clamp();postInvalidateOnAnimation();
        }
        protected void onSizeChanged(int w,int h,int ow,int oh){super.onSizeChanged(w,h,ow,oh);fit();}
        public boolean onTouchEvent(MotionEvent e){
            pinch.onTouchEvent(e);gestures.onTouchEvent(e);
            if(scale>1f)getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        /** A long capture opens at the width of the screen, from its top; anything else opens whole. */
        private void fit(){whole();if(tall()&&wide()>1.2f){zoom(wide(),getWidth()/2f,0);matrix.postTranslate(0,MAX_SIDE*4f);clamp();}}
        private boolean tall(){return getDrawable()!=null&&getDrawable().getIntrinsicHeight()>=3f*getDrawable().getIntrinsicWidth();}
        /** Zoom at which the image takes the whole width. */
        private float wide(){float dw=getDrawable().getIntrinsicWidth(),dh=getDrawable().getIntrinsicHeight();return getWidth()==0||getHeight()==0?1f:Math.max(1f,getWidth()*dh/(dw*getHeight()));}
        private void whole(){
            glide.forceFinished(true);matrix.reset();scale=1f;
            if(getDrawable()==null||getWidth()==0){setImageMatrix(matrix);return;}
            float dw=getDrawable().getIntrinsicWidth(),dh=getDrawable().getIntrinsicHeight();
            float s=Math.min(getWidth()/dw,getHeight()/dh);
            matrix.postScale(s,s);matrix.postTranslate((getWidth()-dw*s)/2f,(getHeight()-dh*s)/2f);
            setImageMatrix(matrix);
        }
        private void zoom(float factor,float x,float y){
            float target=Math.max(1f,Math.min(getDrawable()==null?1f:Math.max(6f,3f*wide()),scale*factor));
            if(target==1f){whole();return;}
            matrix.postScale(target/scale,target/scale,x,y);scale=target;clamp();
        }
        private void clamp(){
            if(getDrawable()==null)return;
            RectF r=new RectF(0,0,getDrawable().getIntrinsicWidth(),getDrawable().getIntrinsicHeight());matrix.mapRect(r);
            float dx=r.width()<=getWidth()?(getWidth()-r.width())/2f-r.left:Math.min(0,-r.left)+Math.max(0,getWidth()-r.right);
            float dy=r.height()<=getHeight()?(getHeight()-r.height())/2f-r.top:Math.min(0,-r.top)+Math.max(0,getHeight()-r.bottom);
            matrix.postTranslate(dx,dy);setImageMatrix(matrix);
        }
    }

    // ---------- shared look, matching ExplorerUi ----------
    static int dp(Context a,int n){return Math.round(a.getResources().getDisplayMetrics().density*n);}
    static GradientDrawable shape(Context a,int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(a,radius));return d;}
    static Drawable touchable(Context a,int color,int radius){return new RippleDrawable(ColorStateList.valueOf(0x33d9b98a),shape(a,color,radius),shape(a,Color.WHITE,radius));}
    static Typeface medium(){return Typeface.create("sans-serif-medium",Typeface.NORMAL);}
    static void tick(View v){v.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK);}
    static void press(View v){v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);}
    static String appName(Activity a,String pkg){try{return a.getPackageManager().getApplicationLabel(a.getPackageManager().getApplicationInfo(pkg,0)).toString();}catch(Exception e){return pkg;}}
    static TextView label(Context a,String value,int size,int color){TextView t=new TextView(a);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setLineSpacing(0,1.12f);t.setPadding(0,dp(a,6),0,dp(a,6));return t;}
    static Button button(Context a,String text){
        Button b=new Button(a);b.setText(text);b.setAllCaps(false);b.setTextSize(15);b.setTypeface(medium());b.setStateListAnimator(null);b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{0xff6b717c,Color.WHITE}));b.setBackground(touchable(a,SURFACE,18));b.setMinimumHeight(dp(a,48));return b;
    }
    static Button closeButton(Activity a,Dialog dialog){
        Button b=button(a,a.getString(R.string.close));b.setMinHeight(dp(a,56));b.setOnClickListener(v->{press(v);dialog.dismiss();});
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(a,12);b.setLayoutParams(lp);return b;
    }
    static LinearLayout column(Activity a){
        LinearLayout root=new LinearLayout(a);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BG);
        int pad=dp(a,16);
        root.setOnApplyWindowInsetsListener((v,insets)->{Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left+pad,bars.top+pad,bars.right+pad,bars.bottom+pad);return insets;});
        root.setPadding(pad,pad,pad,pad);
        return root;
    }
    static Dialog fullScreen(Activity a){
        Dialog d=new Dialog(a,android.R.style.Theme_DeviceDefault_NoActionBar);
        Window w=d.getWindow();
        if(w!=null){w.setLayout(-1,-1);w.setBackgroundDrawable(new ColorDrawable(BG));}
        return d;
    }
    static void closeQuietly(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
}

package com.egodivergente.apkexplorer;

import android.app.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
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
    static final int BG=0xff101115, SURFACE=0xff1b1d24, MUTED=0xffa2a6b5, ACCENT=0xffc9bdff, ERROR=0xffffb4ab;

    static final class Shot {
        final int index; final String image, title, section;
        Shot(int index,String image,String title,String section){this.index=index;this.image=image;this.title=title;this.section=section;}
    }

    private GalleryView(){}

    /** Groups states by section in capture order; replay and manual captures form one section. */
    static LinkedHashMap<String,List<Shot>> sections(JSONObject agent){
        String mode=ArchiveValidator.modeOf(agent);
        LinkedHashMap<String,List<Shot>> out=new LinkedHashMap<>();
        JSONArray states=agent.optJSONArray("states");
        if(states==null)return out;
        for(int i=0;i<states.length();i++){
            JSONObject s=states.optJSONObject(i);
            if(s==null)continue;
            String section=mode.equals("explore")?s.optString("section",""):mode.equals("replay")?"Repetición":"Capturas";
            if(section.isEmpty())section="General";
            String title=s.optString("title","");
            if(title.isEmpty())title=mode.equals("replay")?"Paso "+s.optInt("route_step",i):"Captura "+(i+1);
            out.computeIfAbsent(section,k->new ArrayList<>()).add(new Shot(i,s.optString("image"),title,section));
        }
        return out;
    }

    public static void show(Activity a,File archive){
        Dialog dialog=fullScreen(a);
        LinearLayout root=column(a);
        TextView title=label(a,"Capturas",24,Color.WHITE);root.addView(title);
        TextView info=label(a,"Comprobando el ZIP…",13,MUTED);root.addView(info);
        ListView list=new ListView(a);list.setDivider(null);list.setVisibility(View.GONE);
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
                if(!report.optBoolean("ok")){main.post(()->{info.setTextColor(ERROR);info.setText(report.optJSONArray("errors").optString(0,"ZIP no válido."));});return;}
                ZipFile zip=new ZipFile(archive);open[0]=zip;
                JSONObject agent=readAgent(zip);
                LinkedHashMap<String,List<Shot>> sections=sections(agent);
                List<Object> rows=new ArrayList<>();List<Shot> flat=new ArrayList<>();
                for(Map.Entry<String,List<Shot>> e:sections.entrySet()){rows.add(e.getKey()+" · "+e.getValue().size());rows.addAll(e.getValue());flat.addAll(e.getValue());}
                String summary=report.optInt("captures")+" capturas · "+report.optString("package")+(report.optString("app_version").isEmpty()?"":" "+report.optString("app_version"));
                JSONArray warnings=report.optJSONArray("warnings");
                main.post(()->{
                    if(!dialog.isShowing())return;
                    info.setText(warnings!=null&&warnings.length()>0?summary+"\n"+warnings.optString(0):summary);
                    list.setAdapter(new Rows(a,zip,rows,io));list.setVisibility(View.VISIBLE);
                    list.setOnItemClickListener((p,v,pos,id)->{Object row=rows.get(pos);if(row instanceof Shot)viewer(a,zip,flat,flat.indexOf(row));});
                });
            }catch(Exception e){main.post(()->{info.setTextColor(ERROR);info.setText("No se pudo abrir la galería: "+e.getMessage());});}
        });}catch(RejectedExecutionException ignored){}
    }

    private static final class Rows extends BaseAdapter {
        private final Activity a; private final ZipFile zip; private final List<Object> rows; private final ExecutorService io;
        private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(12*1024*1024){protected int sizeOf(String k,Bitmap b){return b.getByteCount();}};
        private final Set<String> loading=new HashSet<>();
        Rows(Activity a,ZipFile zip,List<Object> rows,ExecutorService io){this.a=a;this.zip=zip;this.rows=rows;this.io=io;}
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int i){return rows.get(i) instanceof Shot?1:0;}
        public boolean isEnabled(int i){return rows.get(i) instanceof Shot;}
        public View getView(int i,View old,ViewGroup parent){
            Object row=rows.get(i);
            if(!(row instanceof Shot)){
                TextView t=old instanceof TextView?(TextView)old:label(a,"",11,ACCENT);
                t.setText(String.valueOf(row).toUpperCase(Locale.ROOT));t.setLetterSpacing(.12f);t.setPadding(0,dp(a,20),0,dp(a,6));
                return t;
            }
            Shot s=(Shot)row;
            LinearLayout card=old instanceof LinearLayout?(LinearLayout)old:shotRow(a);
            ImageView thumb=(ImageView)card.getChildAt(0);TextView text=(TextView)card.getChildAt(1);
            text.setText((s.index+1)+". "+s.title);card.setContentDescription("Abrir captura "+(s.index+1)+": "+s.title);
            thumb.setTag(s.image);
            Bitmap b=cache.get(s.image);thumb.setImageBitmap(b);
            if(b==null&&loading.add(s.image)){
                try{io.execute(()->{
                    Bitmap decoded=decode(zip,s.image,240);
                    a.runOnUiThread(()->{loading.remove(s.image);if(decoded!=null){cache.put(s.image,decoded);if(s.image.equals(thumb.getTag()))thumb.setImageBitmap(decoded);}});
                });}catch(RejectedExecutionException ignored){}
            }
            return card;
        }
    }

    private static LinearLayout shotRow(Activity a){
        LinearLayout card=new LinearLayout(a);card.setGravity(Gravity.CENTER_VERTICAL);card.setPadding(dp(a,12),dp(a,8),dp(a,12),dp(a,8));card.setBackground(shape(a,SURFACE,18));
        card.setLayoutParams(new AbsListView.LayoutParams(-1,dp(a,136)));
        ImageView thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);card.addView(thumb,new LinearLayout.LayoutParams(dp(a,56),dp(a,120)));
        TextView text=label(a,"",15,Color.WHITE);text.setMaxLines(3);text.setPadding(dp(a,16),0,0,0);card.addView(text,new LinearLayout.LayoutParams(0,-2,1));
        return card;
    }

    /** Full-screen viewer with pinch and double-tap zoom, previous and next. */
    static void viewer(Activity a,ZipFile zip,List<Shot> shots,int start){
        if(start<0||start>=shots.size())return;
        Dialog dialog=fullScreen(a);
        LinearLayout root=column(a);
        TextView title=label(a,"",16,Color.WHITE);root.addView(title);
        ZoomImageView image=new ZoomImageView(a);root.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bar=new LinearLayout(a);root.addView(bar);
        Button prev=button(a,"Anterior"),next=button(a,"Siguiente"),close=button(a,"Cerrar");
        for(Button b:new Button[]{prev,next,close}){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(a,56),1);lp.setMargins(dp(a,3),dp(a,8),dp(a,3),0);bar.addView(b,lp);}
        int[] at={start};
        ExecutorService io=Executors.newSingleThreadExecutor();
        Runnable[] load=new Runnable[1];
        load[0]=()->{
            Shot s=shots.get(at[0]);
            title.setText((at[0]+1)+"/"+shots.size()+" · "+s.section+" · "+s.title);
            prev.setEnabled(at[0]>0);next.setEnabled(at[0]<shots.size()-1);
            image.setImageBitmap(null);image.setContentDescription(s.title);
            int wanted=at[0];
            try{io.execute(()->{Bitmap b=decode(zip,s.image,2048);a.runOnUiThread(()->{if(at[0]!=wanted||!dialog.isShowing())return;if(b==null)title.setText("No se pudo abrir "+s.image);else image.setImageBitmap(b);});});}catch(RejectedExecutionException ignored){}
        };
        prev.setOnClickListener(v->{if(at[0]>0){at[0]--;load[0].run();}});
        next.setOnClickListener(v->{if(at[0]<shots.size()-1){at[0]++;load[0].run();}});
        close.setOnClickListener(v->dialog.dismiss());
        dialog.setOnDismissListener(d->io.shutdownNow());
        dialog.setContentView(root);dialog.show();load[0].run();
    }

    static void viewer(Activity a,ZipFile zip,String entry,String title){viewer(a,zip,Collections.singletonList(new Shot(0,entry,title,"")),0);}

    static JSONObject readAgent(ZipFile zip)throws IOException,JSONException{
        ZipEntry e=zip.getEntry("agent.json");
        if(e==null)throw new IOException("Falta agent.json.");
        try(InputStream in=zip.getInputStream(e)){
            byte[] b=in.readNBytes((int)ArchiveValidator.MAX_JSON_BYTES+1);
            if(b.length>ArchiveValidator.MAX_JSON_BYTES)throw new IOException("agent.json demasiado grande.");
            return new JSONObject(new String(b,StandardCharsets.UTF_8));
        }
    }

    /** Decodes one PNG entry downsampled so its longest side stays near maxSide. */
    static Bitmap decode(ZipFile zip,String name,int maxSide){
        if(!ArchiveValidator.safeName(name)||!name.endsWith(".png"))return null;
        try{
            ZipEntry e=zip.getEntry(name);if(e==null)return null;
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            try(InputStream in=zip.getInputStream(e)){BitmapFactory.decodeStream(in,null,bounds);}
            if(bounds.outWidth<=0||bounds.outHeight<=0||bounds.outWidth>8192||bounds.outHeight>8192)return null;
            BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;
            while(Math.max(bounds.outWidth,bounds.outHeight)/(options.inSampleSize*2)>=maxSide)options.inSampleSize*=2;
            try(InputStream in=zip.getInputStream(e)){return BitmapFactory.decodeStream(in,null,options);}
        }catch(Exception ex){return null;}
    }

    static final class ZoomImageView extends ImageView {
        private final Matrix matrix=new Matrix();
        private float scale=1f;
        private final ScaleGestureDetector pinch;
        private final GestureDetector gestures;
        ZoomImageView(Activity a){
            super(a);setScaleType(ScaleType.MATRIX);
            pinch=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                public boolean onScale(ScaleGestureDetector d){zoom(d.getScaleFactor(),d.getFocusX(),d.getFocusY());return true;}
            });
            gestures=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
                public boolean onDown(MotionEvent e){return true;}
                public boolean onScroll(MotionEvent e1,MotionEvent e2,float dx,float dy){if(scale>1f){matrix.postTranslate(-dx,-dy);clamp();}return true;}
                public boolean onDoubleTap(MotionEvent e){if(scale>1f)fit();else zoom(2.5f,e.getX(),e.getY());return true;}
            });
        }
        public void setImageBitmap(Bitmap b){super.setImageBitmap(b);post(this::fit);}
        protected void onSizeChanged(int w,int h,int ow,int oh){super.onSizeChanged(w,h,ow,oh);fit();}
        public boolean onTouchEvent(MotionEvent e){
            pinch.onTouchEvent(e);gestures.onTouchEvent(e);
            if(scale>1f)getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        private void fit(){
            matrix.reset();scale=1f;
            if(getDrawable()==null||getWidth()==0){setImageMatrix(matrix);return;}
            float dw=getDrawable().getIntrinsicWidth(),dh=getDrawable().getIntrinsicHeight();
            float s=Math.min(getWidth()/dw,getHeight()/dh);
            matrix.postScale(s,s);matrix.postTranslate((getWidth()-dw*s)/2f,(getHeight()-dh*s)/2f);
            setImageMatrix(matrix);
        }
        private void zoom(float factor,float x,float y){
            float target=Math.max(1f,Math.min(6f,scale*factor));
            if(target==1f){fit();return;}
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
    static int dp(Activity a,int n){return Math.round(a.getResources().getDisplayMetrics().density*n);}
    static GradientDrawable shape(Activity a,int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(a,radius));return d;}
    static TextView label(Activity a,String value,int size,int color){TextView t=new TextView(a);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(a,6),0,dp(a,6));return t;}
    static Button button(Activity a,String text){
        Button b=new Button(a);b.setText(text);b.setAllCaps(false);b.setTextColor(Color.WHITE);b.setBackground(shape(a,SURFACE,18));b.setMinimumHeight(dp(a,48));return b;
    }
    static Button closeButton(Activity a,Dialog dialog){
        Button b=button(a,"Cerrar");b.setTextColor(BG);b.setBackground(shape(a,ACCENT,18));b.setOnClickListener(v->dialog.dismiss());
        b.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(a,56)));return b;
    }
    static LinearLayout column(Activity a){
        LinearLayout root=new LinearLayout(a);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BG);
        int pad=dp(a,16);
        root.setOnApplyWindowInsetsListener((v,insets)->{Insets bars=insets.getInsets(WindowInsets.Type.systemBars());v.setPadding(bars.left+pad,bars.top+pad,bars.right+pad,bars.bottom+pad);return insets;});
        root.setPadding(pad,pad,pad,pad);
        return root;
    }
    static Dialog fullScreen(Activity a){
        Dialog d=new Dialog(a,android.R.style.Theme_DeviceDefault_NoActionBar);
        Window w=d.getWindow();
        if(w!=null){w.setLayout(-1,-1);w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));}
        return d;
    }
    static void closeQuietly(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
}

package com.egodivergente.apkexplorer;

import android.app.*;
import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.*;

/** Before/after viewer. Screens are paired only when the same route reached them; anything else is listed unpaired. */
public final class ComparisonView {
    private static final String[] ENV={"width","height","density_dpi","render_density_dpi","font_scale","night_mode","locale","sdk","model"};

    static final class Pair { final int before, after, step; Pair(int b,int a,int s){before=b;after=a;step=s;} }

    static final class Plan {
        final List<String> errors=new ArrayList<>(), warnings=new ArrayList<>();
        final List<Pair> pairs=new ArrayList<>();
        final List<Integer> unpairedBefore=new ArrayList<>(), unpairedAfter=new ArrayList<>();
        boolean manual;
        String reason="";
    }

    private ComparisonView(){}

    static Plan plan(JSONObject before,JSONObject after){
        Plan p=new Plan();
        String pb=before.optString("package"),pa=after.optString("package");
        if(pb.isEmpty()||!pb.equals(pa)){p.errors.add(Txt.t("Las capturas son de apps distintas (","The captures are from different apps (")+pb+Txt.t(" y "," and ")+pa+Txt.t("). No se comparan.","). They are not compared."));return p;}
        JSONObject eb=before.optJSONObject("environment"),ea=after.optJSONObject("environment");
        if(eb==null||ea==null)p.warnings.add(Txt.t("Una de las capturas no indica su entorno.","One of the captures does not state its environment."));
        boolean geometry=false;
        if(eb!=null&&ea!=null)for(String k:ENV){
            boolean drawn=k.equals("render_density_dpi");
            if(drawn&&!eb.has(k)&&!ea.has(k))continue;
            // Captures without it were drawn at the density they state.
            String vb=String.valueOf(eb.opt(drawn&&!eb.has(k)?"density_dpi":k)),va=String.valueOf(ea.opt(drawn&&!ea.has(k)?"density_dpi":k));
            if(vb.equals(va))continue;
            p.warnings.add(Txt.t("Entorno distinto · ","Different environment · ")+setting(k)+": "+vb+" → "+va);
            if(k.equals("width")||k.equals("height")||k.equals("density_dpi"))geometry=true;
        }
        String vb=before.optString("app_version"),va=after.optString("app_version");
        long cb=before.optLong("app_version_code",-1),ca=after.optLong("app_version_code",-1);
        if(!vb.equals(va)||cb!=ca)p.warnings.add(Txt.t("Versión distinta · ","Different version · ")+(vb.isEmpty()?"?":vb)+" ("+cb+") → "+(va.isEmpty()?"?":va)+" ("+ca+")");
        else if(!vb.isEmpty())p.warnings.add(Txt.t("Misma versión de la app en ambas capturas (","Same app version in both captures (")+vb+").");
        JSONArray sb=before.optJSONArray("states"),sa=after.optJSONArray("states");
        int nb=sb==null?0:sb.length(),na=sa==null?0:sa.length();
        JSONArray rb=steps(before),ra=steps(after);
        truncation(before,Txt.t("Antes","Before"),p);truncation(after,Txt.t("Después","After"),p);
        if(ArchiveValidator.modeOf(before).equals("observe")||ArchiveValidator.modeOf(after).equals("observe"))p.reason=Txt.t("Captura manual: no hay recorrido con el que alinear pantallas.","Manual capture: there is no run to line the screens up with.");
        else if(rb==null||ra==null)p.reason=Txt.t("Falta el recorrido en alguna captura.","One of the captures has no run.");
        else if(geometry)p.reason=Txt.t("Tamaño o densidad de pantalla distintos: los pasos no son comparables de forma fiable.","Different screen size or density: the steps cannot be compared reliably.");
        if(!p.reason.isEmpty()){p.manual=true;for(int i=0;i<nb;i++)p.unpairedBefore.add(i);for(int i=0;i<na;i++)p.unpairedAfter.add(i);return p;}
        Map<Integer,List<Integer>> byB=byStep(sb),byA=byStep(sa);
        Set<Integer> used=new HashSet<>();
        for(Map.Entry<Integer,List<Integer>> e:byB.entrySet()){
            int step=e.getKey();List<Integer> other=byA.get(step);
            if(step<0||other==null||e.getValue().size()!=1||other.size()!=1)continue;
            if(!samePrefix(rb,ra,step))continue;
            p.pairs.add(new Pair(e.getValue().get(0),other.get(0),step));used.add(other.get(0));
        }
        Set<Integer> pairedB=new HashSet<>();for(Pair x:p.pairs)pairedB.add(x.before);
        for(int i=0;i<nb;i++)if(!pairedB.contains(i))p.unpairedBefore.add(i);
        for(int i=0;i<na;i++)if(!used.contains(i))p.unpairedAfter.add(i);
        if(p.pairs.isEmpty())p.reason=Txt.t("Los recorridos no llegan a ninguna pantalla por el mismo camino.","The runs do not reach any screen by the same path.");
        return p;
    }

    private static String setting(String key){switch(key){
        case "width":return Txt.t("ancho","width");
        case "height":return Txt.t("alto","height");
        case "density_dpi":return Txt.t("densidad","density");
        case "render_density_dpi":return Txt.t("densidad de dibujo","drawing density");
        case "font_scale":return Txt.t("tamaño de letra","font size");
        case "night_mode":return Txt.t("tema oscuro","dark theme");
        case "locale":return Txt.t("idioma","language");
        case "sdk":return Txt.t("versión de Android","Android version");
        default:return Txt.t("modelo","model");
    }}

    private static JSONArray steps(JSONObject agent){JSONObject r=agent.optJSONObject("route");return r==null?null:r.optJSONArray("steps");}

    /** samePrefix already refuses steps beyond the kept prefix; this only tells the person why those screens stay unpaired. */
    private static void truncation(JSONObject agent,String side,Plan p){
        JSONObject r=agent.optJSONObject("route");
        if(!agent.optBoolean("route_truncated")&&(r==null||!r.optBoolean("truncated")))return;
        JSONArray kept=steps(agent);
        Object total=agent.has("route_total_steps")?agent.opt("route_total_steps"):r==null?null:r.opt("total_steps");
        p.warnings.add(side+Txt.t(": recorrido truncado a ",": run cut short at ")+(kept==null?0:kept.length())+(total instanceof Integer?Txt.t(" de "," of ")+total:"")+Txt.t(" pasos; solo se emparejan pantallas dentro de ese tramo."," steps; only screens within that part are matched."));
    }

    private static Map<Integer,List<Integer>> byStep(JSONArray states){
        Map<Integer,List<Integer>> out=new TreeMap<>();
        if(states==null)return out;
        for(int i=0;i<states.length();i++){JSONObject s=states.optJSONObject(i);Object step=s==null?null:s.opt("route_step");if(step instanceof Integer)out.computeIfAbsent((Integer)step,k->new ArrayList<>()).add(i);}
        return out;
    }

    static boolean samePrefix(JSONArray a,JSONArray b,int length){
        if(length>a.length()||length>b.length())return false;
        for(int i=0;i<length;i++)if(!key(a.optJSONObject(i)).equals(key(b.optJSONObject(i))))return false;
        return true;
    }

    private static String key(JSONObject step){
        if(step==null)return "?";
        String kind=step.optString("kind","?");
        if(!kind.equals("click"))return kind;
        return kind+"\u0000"+step.optString("label")+"\u0000"+step.optString("resource_id")+"\u0000"+step.optString("class");
    }

    static String titleOf(JSONObject agent,int index){
        JSONObject s=agent.optJSONArray("states").optJSONObject(index);
        String t=s==null?"":s.optString("title","");
        return (index+1)+". "+(t.isEmpty()?GalleryView.step(s==null?index:s.optInt("route_step",index)):t);
    }

    private static String image(JSONObject agent,int index){return agent.optJSONArray("states").optJSONObject(index).optString("image");}

    public static void show(Activity a,File before,File after){
        Dialog dialog=GalleryView.fullScreen(a);
        LinearLayout root=GalleryView.column(a);
        TextView heading=GalleryView.label(a,a.getString(R.string.title_compare),24,Color.WHITE);heading.setTypeface(GalleryView.medium());heading.setAccessibilityHeading(true);root.addView(heading);
        TextView info=GalleryView.label(a,a.getString(R.string.checking),14,GalleryView.MUTED);root.addView(info);
        FrameLayout body=new FrameLayout(a);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(GalleryView.closeButton(a,dialog));
        dialog.setContentView(root);
        ExecutorService io=Executors.newFixedThreadPool(2);
        ZipFile[] open=new ZipFile[2];
        dialog.setOnDismissListener(d->{io.shutdownNow();GalleryView.closeQuietly(open[0]);GalleryView.closeQuietly(open[1]);});
        dialog.show();
        Handler main=new Handler(Looper.getMainLooper());
        try{io.execute(()->{
            try{
                JSONObject vb=ArchiveValidator.validate(before),va=ArchiveValidator.validate(after);
                List<String> fatal=new ArrayList<>();
                if(!vb.optBoolean("ok"))fatal.add(a.getString(R.string.problem,a.getString(R.string.before),vb.optJSONArray("errors").optString(0,ArchiveValidator.invalid())));
                if(!va.optBoolean("ok"))fatal.add(a.getString(R.string.problem,a.getString(R.string.after),va.optJSONArray("errors").optString(0,ArchiveValidator.invalid())));
                if(!fatal.isEmpty()){main.post(()->error(info,String.join("\n",fatal)));return;}
                ZipFile zb=new ZipFile(before),za=new ZipFile(after);open[0]=zb;open[1]=za;
                JSONObject ab=GalleryView.readAgent(zb),aa=GalleryView.readAgent(za);
                Plan plan=plan(ab,aa);
                main.post(()->{
                    if(!dialog.isShowing())return;
                    if(!plan.errors.isEmpty()){error(info,String.join("\n",plan.errors));return;}
                    String head=a.getString(R.string.compare_summary,GalleryView.appName(a,ab.optString("package")),version(a,ab),version(a,aa));
                    int pairs=plan.pairs.size(),alone=plan.unpairedBefore.size()+plan.unpairedAfter.size();String counts=a.getResources().getQuantityString(R.plurals.pairs,pairs,pairs);
                    info.setText(plan.manual?head:head+"\n"+(alone==0?counts:a.getString(R.string.compare_counts,counts,alone)));
                    LinearLayout content=new LinearLayout(a);content.setOrientation(LinearLayout.VERTICAL);body.addView(content,new FrameLayout.LayoutParams(-1,-1));
                    for(String w:plan.warnings){TextView t=GalleryView.label(a,w,13,GalleryView.ACCENT);content.addView(t);}
                    if(plan.manual)manual(a,content,zb,za,ab,aa,plan.reason,io);
                    else routed(a,content,zb,za,ab,aa,plan,io);
                });
            }catch(Exception e){main.post(()->error(info,a.getString(R.string.session_unreadable)));}
        });}catch(RejectedExecutionException ignored){}
    }

    private static String version(Activity a,JSONObject agent){String v=agent.optString("app_version");return v.isEmpty()?a.getString(R.string.unknown_version):v;}
    private static String side(Activity a,boolean before,JSONObject agent,int index){return a.getString(R.string.side_capture,a.getString(before?R.string.before:R.string.after),titleOf(agent,index));}
    private static void error(TextView info,String message){info.setTextColor(GalleryView.ERROR);info.setText(message);}

    private static void routed(Activity a,LinearLayout content,ZipFile zb,ZipFile za,JSONObject ab,JSONObject aa,Plan plan,ExecutorService io){
        if(plan.pairs.isEmpty()){
            content.addView(GalleryView.label(a,plan.reason,15,Color.WHITE));
            Button manual=GalleryView.button(a,a.getString(R.string.pair_by_hand));manual.setMinHeight(GalleryView.dp(a,56));content.addView(manual,new LinearLayout.LayoutParams(-1,-2));
            manual.setOnClickListener(v->{GalleryView.press(v);content.removeAllViews();manual(a,content,zb,za,ab,aa,plan.reason,io);});
            return;
        }
        List<Object> rows=new ArrayList<>(plan.pairs);
        if(!plan.unpairedBefore.isEmpty()||!plan.unpairedAfter.isEmpty()){
            rows.add(a.getString(R.string.compare_unpaired));
            for(int i:plan.unpairedBefore)rows.add(side(a,true,ab,i));
            for(int i:plan.unpairedAfter)rows.add(side(a,false,aa,i));
        }
        content.addView(sideNames(a));
        ListView list=new ListView(a);list.setDivider(null);list.setDividerHeight(GalleryView.dp(a,8));list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));list.setVerticalScrollBarEnabled(false);
        LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(16*1024*1024){protected int sizeOf(String k,Bitmap b){return b.getByteCount();}};
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return rows.size();}
            public Object getItem(int i){return rows.get(i);}
            public long getItemId(int i){return i;}
            public int getViewTypeCount(){return 2;}
            public int getItemViewType(int i){return rows.get(i) instanceof Pair?1:0;}
            public boolean isEnabled(int i){return false;}
            public View getView(int i,View old,ViewGroup parent){
                Object row=rows.get(i);
                if(!(row instanceof Pair)){TextView t=old instanceof TextView?(TextView)old:GalleryView.label(a,"",13,GalleryView.MUTED);t.setText(String.valueOf(row));return t;}
                Pair p=(Pair)row;
                LinearLayout card=old instanceof LinearLayout?(LinearLayout)old:pairRow(a);
                ((TextView)card.getChildAt(0)).setText(pairTitle(a,p,ab,aa));
                LinearLayout sides=(LinearLayout)card.getChildAt(1);
                pair(a,(ImageView)sides.getChildAt(0),(ImageView)sides.getChildAt(1),zb,za,ab,aa,p.before,p.after,320,cache,io);
                return card;
            }
        });
        content.addView(list,new LinearLayout.LayoutParams(-1,0,1));
    }

    /** Which side is which, once for the whole list. */
    private static LinearLayout sideNames(Activity a){
        LinearLayout names=new LinearLayout(a);names.setPadding(GalleryView.dp(a,12),GalleryView.dp(a,6),GalleryView.dp(a,12),GalleryView.dp(a,4));
        for(int id:new int[]{R.string.before,R.string.after}){TextView t=GalleryView.label(a,a.getString(id).toUpperCase(Locale.ROOT),11,GalleryView.ACCENT);t.setLetterSpacing(.12f);t.setGravity(Gravity.CENTER_HORIZONTAL);names.addView(t,new LinearLayout.LayoutParams(0,-2,1));}
        return names;
    }

    /** One name when the screen kept its title, both when it changed. */
    private static String pairTitle(Activity a,Pair p,JSONObject before,JSONObject after){
        String b=plain(before,p.before),f=plain(after,p.after),step=GalleryView.step(p.step),names=b.equals(f)?b:b+" → "+f;
        return names.equals(step)?step:step+" · "+names;
    }

    private static String plain(JSONObject agent,int index){return titleOf(agent,index).replaceFirst("^\\d+\\. ","");}

    private static LinearLayout pairRow(Activity a){
        LinearLayout card=new LinearLayout(a);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(GalleryView.dp(a,12),GalleryView.dp(a,8),GalleryView.dp(a,12),GalleryView.dp(a,12));
        card.setBackground(GalleryView.shape(a,GalleryView.SURFACE,18));
        TextView t=GalleryView.label(a,"",14,Color.WHITE);t.setMaxLines(2);card.addView(t);
        LinearLayout sides=new LinearLayout(a);card.addView(sides,new LinearLayout.LayoutParams(-1,GalleryView.dp(a,320)));
        for(int i=0;i<2;i++){ImageView v=new ImageView(a);v.setScaleType(ImageView.ScaleType.FIT_CENTER);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);lp.setMargins(GalleryView.dp(a,3),0,GalleryView.dp(a,3),0);sides.addView(v,lp);}
        card.setLayoutParams(new AbsListView.LayoutParams(-1,-2));
        return card;
    }

    /** Both sides open the same viewer, so one swipe flips between before and after. */
    private static void pair(Activity a,ImageView left,ImageView right,ZipFile zb,ZipFile za,JSONObject ab,JSONObject aa,int b,int f,int height,LruCache<String,Bitmap> cache,ExecutorService io){
        GalleryView.Shot x=new GalleryView.Shot(zb,image(ab,b),a.getString(R.string.before)+": "+plain(ab,b)),y=new GalleryView.Shot(za,image(aa,f),a.getString(R.string.after)+": "+plain(aa,f));
        List<GalleryView.Shot> both=Arrays.asList(x,y);
        bind(a,left,"b:",x,()->GalleryView.viewer(a,zb,both,0),height,cache,io);
        bind(a,right,"a:",y,()->GalleryView.viewer(a,za,both,1),height,cache,io);
    }

    private static void bind(Activity a,ImageView view,String side,GalleryView.Shot shot,Runnable open,int height,LruCache<String,Bitmap> cache,ExecutorService io){
        String key=side+shot.image;
        view.setTag(key);view.setContentDescription(shot.title);
        view.setOnClickListener(v->{GalleryView.press(v);open.run();});
        Bitmap b=cache.get(key);view.setImageBitmap(b);
        if(b!=null)return;
        try{io.execute(()->{Bitmap d=GalleryView.decode(shot.from,shot.image,GalleryView.dp(a,height));a.runOnUiThread(()->{if(d==null)return;cache.put(key,d);if(key.equals(view.getTag()))view.setImageBitmap(d);});});}catch(RejectedExecutionException ignored){}
    }

    private static void manual(Activity a,LinearLayout content,ZipFile zb,ZipFile za,JSONObject ab,JSONObject aa,String reason,ExecutorService io){
        content.addView(GalleryView.label(a,reason,14,GalleryView.MUTED));
        Spinner pickB=spinner(a,ab),pickA=spinner(a,aa);
        content.addView(GalleryView.label(a,a.getString(R.string.before),12,GalleryView.MUTED));content.addView(pickB);
        content.addView(GalleryView.label(a,a.getString(R.string.after),12,GalleryView.MUTED));content.addView(pickA);
        TextView notice=GalleryView.label(a,a.getString(R.string.pair_by_hand_note),13,GalleryView.ACCENT);content.addView(notice);
        LinearLayout sides=new LinearLayout(a);content.addView(sides,new LinearLayout.LayoutParams(-1,0,1));
        ImageView left=new ImageView(a),right=new ImageView(a);
        for(ImageView v:new ImageView[]{left,right}){v.setScaleType(ImageView.ScaleType.FIT_CENTER);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);lp.setMargins(GalleryView.dp(a,3),GalleryView.dp(a,8),GalleryView.dp(a,3),0);sides.addView(v,lp);}
        LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(8*1024*1024){protected int sizeOf(String k,Bitmap b){return b.getByteCount();}};
        AdapterView.OnItemSelectedListener update=new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id){
                int b=pickB.getSelectedItemPosition(),f=pickA.getSelectedItemPosition();
                if(b>=0&&f>=0)pair(a,left,right,zb,za,ab,aa,b,f,420,cache,io);
            }
            public void onNothingSelected(AdapterView<?> p){}
        };
        pickB.setOnItemSelectedListener(update);pickA.setOnItemSelectedListener(update);
    }

    private static Spinner spinner(Activity a,JSONObject agent){
        List<String> titles=new ArrayList<>();
        JSONArray states=agent.optJSONArray("states");
        for(int i=0;i<states.length();i++)titles.add(titleOf(agent,i));
        Spinner s=new Spinner(a);
        ArrayAdapter<String> adapter=new ArrayAdapter<String>(a,android.R.layout.simple_spinner_item,titles){
            public View getView(int i,View old,ViewGroup parent){View v=super.getView(i,old,parent);if(v instanceof TextView)((TextView)v).setTextColor(Color.WHITE);return v;}
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(adapter);s.setBackground(GalleryView.shape(a,GalleryView.SURFACE,14));s.setMinimumHeight(GalleryView.dp(a,48));
        return s;
    }
}

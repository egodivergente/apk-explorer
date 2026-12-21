package com.egodivergente.apkexplorer;

import android.app.*;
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
import java.util.regex.*;
import java.util.zip.*;
import org.json.*;

/** Lets the user choose which captures leave the device and rebuilds a minimal ZIP from them. */
final class ExportReview {
    interface Callback { void ready(File reviewed); }

    static final int MAX_ENTRIES=4000, MAX_STATES=1000, MAX_ROUTE_STEPS=ActionPolicy.MAX_ROUTE_STEPS, MAX_NAME=200;
    static final long MAX_ENTRY_BYTES=15L*1024*1024, MAX_TOTAL_BYTES=60L*1024*1024, MAX_JSON_BYTES=ActionPolicy.MAX_JSON_BYTES, MAX_SOURCE_BYTES=200L*1024*1024;
    static final long MAX_PIXELS=10_000_000L, MAX_SCAN_BYTES=2L*1024*1024;
    private static final Pattern IMAGE=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,5}-[a-z0-9-]{1,80}\\.png|screen-[0-9]{4}\\.png");
    private static final Pattern XML=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,5}-[a-z0-9-]{1,80}\\.xml|screen-[0-9]{4}\\.xml");
    private static final Pattern PACKAGE=Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern TOKEN=Pattern.compile("[a-z_]{1,40}"), VERSION=Pattern.compile("[\\w .+()-]{1,64}"), ENV_TEXT=Pattern.compile("[\\w .,+()-]{0,64}");
    private static final Set<String> STATUSES=new HashSet<>(Arrays.asList("finished_partial","finished_complete","stopped","external_boundary","replay_complete","observed","error"));
    private static final Set<String> KINDS=new HashSet<>(Arrays.asList("back","click","restart","scroll"));
    private static final String[] ENV_INTS={"width","height","density_dpi","sdk","night_mode"}, ENV_TEXTS={"model","locale","font_scale"};
    private static final byte[] PNG={(byte)0x89,'P','N','G',0x0d,0x0a,0x1a,0x0a};

    private ExportReview(){}

    static final class Item {
        final String image, xml; final int routeStep; final List<String> risks=new ArrayList<>();
        Item(String image,String xml,int routeStep){this.image=image;this.xml=xml;this.routeStep=routeStep;}
    }

    static final class ExportPlan {
        String pkg="", appVersion="", status="", mode="";
        boolean replay, failed, routeTruncated;
        int routeTotal=-1;
        JSONObject environment=new JSONObject();
        JSONObject route;
        final List<Item> items=new ArrayList<>();
        int flagged(){int n=0;for(Item i:items)if(!i.risks.isEmpty())n++;return n;}
    }

    // ---------- archive logic (no Android types, unit tested) ----------

    static ExportPlan inspect(ZipFile zip)throws IOException{
        if(zip.size()>MAX_ENTRIES)throw new IOException("El ZIP tiene demasiados archivos.");
        JSONObject agent;
        try{agent=new JSONObject(new String(read(zip,"agent.json",MAX_JSON_BYTES),StandardCharsets.UTF_8));}
        catch(JSONException e){throw new IOException("agent.json no es válido.");}
        if(agent.optInt("schema",0)!=2)throw new IOException("Versión de captura no admitida. Haz una nueva exploración.");
        ExportPlan s=new ExportPlan();
        s.pkg=agent.optString("package","");
        if(s.pkg.length()>MAX_NAME||!PACKAGE.matcher(s.pkg).matches())throw new IOException("Paquete no válido en la captura.");
        String status=agent.optString("status","");
        if(!STATUSES.contains(status))throw new IOException("Estado de captura desconocido.");
        s.status=status;
        s.failed=status.equals("error");
        String version=agent.optString("app_version","");
        s.appVersion=VERSION.matcher(version).matches()?version:"";
        String mode=agent.optString("mode","");
        s.mode=TOKEN.matcher(mode).matches()?mode:"";
        s.replay=agent.optBoolean("replay",false);
        s.environment=environment(agent.optJSONObject("environment"));
        JSONArray states=agent.optJSONArray("states");
        if(states==null||states.length()==0)throw new IOException("La captura no contiene pantallas.");
        if(states.length()>MAX_STATES)throw new IOException("Demasiadas pantallas en la captura.");
        s.routeTruncated=agent.optBoolean("route_truncated");
        Object total=agent.opt("route_total_steps");
        if(s.routeTruncated&&total instanceof Integer&&(Integer)total>MAX_ROUTE_STEPS)s.routeTotal=(Integer)total;
        int stepLimit=s.routeTruncated?(s.routeTotal<0?Integer.MAX_VALUE:s.routeTotal):MAX_ROUTE_STEPS;
        Set<String> seen=new HashSet<>();
        for(int i=0;i<states.length();i++){
            JSONObject state=states.optJSONObject(i);
            String label="Pantalla "+(i+1)+": ";
            if(state==null)throw new IOException(label+"no válida.");
            String image=state.optString("image",""), xml=state.optString("xml","");
            if(!IMAGE.matcher(image).matches()||!seen.add(image))throw new IOException(label+"imagen no admitida.");
            ZipEntry entry=zip.getEntry(image);
            if(entry==null||entry.isDirectory())throw new IOException(label+"falta la imagen.");
            if(entry.getSize()>MAX_ENTRY_BYTES)throw new IOException(label+"imagen demasiado grande.");
            try(InputStream in=zip.getInputStream(entry)){checkPng(in.readNBytes(24),label);}
            if(!xml.isEmpty()){
                ZipEntry tree=zip.getEntry(xml);
                if(!XML.matcher(xml).matches()||tree==null||tree.isDirectory())throw new IOException(label+"falta el árbol de elementos.");
                if(tree.getSize()>MAX_ENTRY_BYTES)throw new IOException(label+"árbol demasiado grande.");
            }
            Object step=state.opt("route_step");
            int routeStep=step instanceof Integer&&(Integer)step>=0&&(Integer)step<=stepLimit?(Integer)step:-1;
            Item item=new Item(image,xml,routeStep);
            if(!xml.isEmpty())try(InputStream in=zip.getInputStream(zip.getEntry(xml))){item.risks.addAll(risks(new String(in.readNBytes((int)MAX_SCAN_BYTES),StandardCharsets.UTF_8)));}
            s.items.add(item);
        }
        s.route=s.failed?null:route(zip,s);
        return s;
    }

    private static JSONObject environment(JSONObject in){
        JSONObject out=new JSONObject();
        if(in==null)return out;
        try{
            for(String k:ENV_INTS){Object v=in.opt(k);if(v instanceof Integer)out.put(k,v);}
            for(String k:ENV_TEXTS){Object v=in.opt(k);if(v instanceof String&&ENV_TEXT.matcher((String)v).matches())out.put(k,v);}
        }catch(JSONException e){throw new IllegalStateException(e);}
        return out;
    }

    /** The original route only travels with a complete selection, and only when it can be verified. A truncated one keeps its marker. */
    private static JSONObject route(ZipFile zip,ExportPlan s){
        String pkg=s.pkg;List<Item> items=s.items;
        try{
            ZipEntry entry=zip.getEntry("route.json");
            if(entry==null||entry.isDirectory())return null;
            JSONObject route=new JSONObject(new String(read(zip,"route.json",MAX_JSON_BYTES),StandardCharsets.UTF_8));
            if(!(route.opt("schema") instanceof Integer)||route.getInt("schema")!=1||!pkg.equals(route.optString("package")))return null;
            JSONArray steps=route.optJSONArray("steps");
            if(steps==null||steps.length()==0||steps.length()>MAX_ROUTE_STEPS)return null;
            for(int i=0;i<steps.length();i++){
                JSONObject step=steps.optJSONObject(i);
                if(step==null||!KINDS.contains(step.optString("kind")))return null;
                if(step.optString("kind").equals("click")&&!(step.opt("label") instanceof String&&step.opt("resource_id") instanceof String&&step.opt("class") instanceof String))return null;
            }
            if(route.optBoolean("truncated")){
                s.routeTruncated=true;
                Object total=route.opt("total_steps");
                if(s.routeTotal<0&&total instanceof Integer&&(Integer)total>MAX_ROUTE_STEPS)s.routeTotal=(Integer)total;
            }
            if(s.routeTruncated&&steps.length()!=MAX_ROUTE_STEPS)return null;
            for(Item item:items)if(item.routeStep<0||!s.routeTruncated&&item.routeStep>steps.length()||s.routeTotal>=0&&item.routeStep>s.routeTotal)return null;
            return route;
        }catch(IOException|JSONException e){return null;}
    }

    static boolean routeIncluded(ExportPlan s,boolean[] selected,boolean technical){return technical&&s.route!=null&&count(selected)==s.items.size();}

    static int count(boolean[] selected){int n=0;for(boolean b:selected)if(b)n++;return n;}

    /** Writes only the chosen captures under neutral names. Nothing else from the source is copied verbatim. */
    static void write(ZipFile zip,ExportPlan s,boolean[] selected,boolean technical,File out)throws IOException{
        if(selected.length!=s.items.size())throw new IllegalArgumentException("selection size");
        int n=count(selected);
        if(n==0)throw new IOException("Selecciona al menos una captura.");
        boolean withRoute=routeIncluded(s,selected,technical);
        long[] total={0};
        try(ZipOutputStream z=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))){
            JSONArray states=new JSONArray();
            int k=0;
            for(int i=0;i<selected.length;i++){
                if(!selected[i])continue;
                Item item=s.items.get(i);
                String stem=String.format(Locale.ROOT,"screen-%04d",++k);
                copy(zip,item.image,stem+".png",z,total,true);
                JSONObject state=new JSONObject().put("image",stem+".png");
                if(technical&&!item.xml.isEmpty()){copy(zip,item.xml,stem+".xml",z,total,false);state.put("xml",stem+".xml");}
                if(withRoute)state.put("route_step",item.routeStep);
                states.put(state);
            }
            JSONObject agent=new JSONObject().put("schema",2).put("package",s.pkg).put("app_version",s.appVersion).put("status",s.status)
                .put("environment",new JSONObject(s.environment.toString())).put("states",states)
                .put("coverage_complete",false).put("export_reviewed",true);
            if(!s.mode.isEmpty())agent.put("mode",s.mode);
            if(s.replay)agent.put("replay",true);
            if(withRoute){
                JSONObject plan=new JSONObject().put("schema",1).put("package",s.pkg).put("steps",new JSONArray(s.route.getJSONArray("steps").toString()));
                if(s.routeTruncated){
                    plan.put("truncated",true);agent.put("route_truncated",true);
                    if(s.routeTotal>=0){plan.put("total_steps",s.routeTotal);agent.put("route_total_steps",s.routeTotal);}
                }
                agent.put("route",plan);
                entry(z,"route.json",plan.toString(2).getBytes(StandardCharsets.UTF_8),total);
            }
            if(technical)entry(z,"REPORT.md",report(s,n,withRoute).getBytes(StandardCharsets.UTF_8),total);
            entry(z,"agent.json",agent.toString(2).getBytes(StandardCharsets.UTF_8),total);
        }catch(JSONException e){throw new IOException("No se pudo preparar agent.json.");}
        verify(out,n,technical,withRoute);
    }

    static String report(ExportPlan s,int n,boolean withRoute){
        return "# Exportación revisada\n\n"
            +"- App: "+s.pkg+(s.appVersion.isEmpty()?"":" "+s.appVersion)+"\n"
            +(s.failed?"- Resultado: la exploración terminó con error; evidencia parcial\n":"")
            +"- Capturas incluidas: "+n+" (screen-0001.png…)\n"
            +"- Árboles de elementos: solo de las capturas incluidas\n"
            +"- Recorrido: "+(!withRoute?"no incluido":s.routeTruncated?"truncado (route.json: "+prefix(s)+"); no se puede repetir completo":"incluido (route.json)")+"\n\n"
            +"La cobertura es parcial. Las imágenes y los árboles pueden mostrar datos de la app; no se han ocultado ni difuminado.\n";
    }

    static String prefix(ExportPlan s){
        int kept=s.route==null?0:s.route.optJSONArray("steps").length();
        return "primeros "+kept+(s.routeTotal<0?"":" de "+s.routeTotal)+" pasos";
    }

    private static void entry(ZipOutputStream z,String name,byte[] bytes,long[] total)throws IOException{
        total[0]+=bytes.length;
        if(total[0]>MAX_TOTAL_BYTES)throw new IOException("La exportación supera 60 MB. Selecciona menos capturas.");
        z.putNextEntry(new ZipEntry(name));z.write(bytes);z.closeEntry();
    }

    private static void copy(ZipFile zip,String from,String to,ZipOutputStream z,long[] total,boolean png)throws IOException{
        ZipEntry e=zip.getEntry(from);
        if(e==null||e.isDirectory())throw new IOException("Falta "+to+" en la captura original.");
        z.putNextEntry(new ZipEntry(to));
        CRC32 crc=new CRC32();long size=0;byte[] head=new byte[24];int headLen=0;
        try(InputStream in=zip.getInputStream(e)){
            byte[] b=new byte[16384];int r;
            while((r=in.read(b))!=-1){
                if(headLen<head.length){int c=Math.min(r,head.length-headLen);System.arraycopy(b,0,head,headLen,c);headLen+=c;if(png&&headLen==head.length)checkPng(head,to+": ");}
                size+=r;total[0]+=r;
                if(size>MAX_ENTRY_BYTES)throw new IOException(to+": archivo demasiado grande.");
                if(total[0]>MAX_TOTAL_BYTES)throw new IOException("La exportación supera 60 MB. Selecciona menos capturas.");
                crc.update(b,0,r);z.write(b,0,r);
            }
        }
        if(png&&headLen<head.length)checkPng(Arrays.copyOf(head,headLen),to+": ");
        if(e.getCrc()!=-1&&crc.getValue()!=e.getCrc())throw new IOException(to+": la captura original está dañada.");
        z.closeEntry();
    }

    private static void checkPng(byte[] head,String label)throws IOException{
        if(head.length<24)throw new IOException(label+"la imagen no es un PNG válido.");
        for(int i=0;i<PNG.length;i++)if(head[i]!=PNG[i])throw new IOException(label+"la imagen no es un PNG válido.");
        long w=((head[16]&0xffL)<<24)|((head[17]&0xff)<<16)|((head[18]&0xff)<<8)|(head[19]&0xff);
        long h=((head[20]&0xffL)<<24)|((head[21]&0xff)<<16)|((head[22]&0xff)<<8)|(head[23]&0xff);
        if(w<=0||h<=0||w*h>MAX_PIXELS)throw new IOException(label+"dimensiones de imagen no admitidas.");
    }

    /** Re-reads the written file so the caller only ever receives a ZIP whose contents match the selection. */
    static void verify(File out,int n,boolean technical,boolean withRoute)throws IOException{
        try(ZipFile zip=new ZipFile(out)){
            Set<String> names=new HashSet<>();
            Enumeration<? extends ZipEntry> all=zip.entries();
            while(all.hasMoreElements())if(!names.add(all.nextElement().getName()))throw new IOException("Exportación inválida: entrada duplicada.");
            JSONObject agent=new JSONObject(new String(read(zip,"agent.json",MAX_JSON_BYTES),StandardCharsets.UTF_8));
            JSONArray states=agent.getJSONArray("states");
            if(states.length()!=n||!agent.getBoolean("export_reviewed"))throw new IOException("Exportación inválida.");
            Set<String> expected=new HashSet<>(Collections.singleton("agent.json"));
            if(technical)expected.add("REPORT.md");
            if(withRoute)expected.add("route.json");
            for(int i=0;i<n;i++){
                JSONObject s=states.getJSONObject(i);
                String stem=String.format(Locale.ROOT,"screen-%04d",i+1);
                if(!s.getString("image").equals(stem+".png"))throw new IOException("Exportación inválida.");
                expected.add(stem+".png");
                if(s.has("xml")){if(!technical||!s.getString("xml").equals(stem+".xml"))throw new IOException("Exportación inválida.");expected.add(stem+".xml");}
            }
            if(!names.equals(expected))throw new IOException("Exportación inválida: contenido inesperado.");
        }catch(JSONException e){throw new IOException("Exportación inválida.");}
    }

    static byte[] read(ZipFile zip,String name,long limit)throws IOException{
        ZipEntry e=zip.getEntry(name);
        if(e==null||e.isDirectory())throw new IOException("Falta "+name+" en la captura.");
        if(e.getSize()>limit)throw new IOException(name+" es demasiado grande.");
        try(InputStream in=zip.getInputStream(e)){
            byte[] b=in.readNBytes((int)limit+1);
            if(b.length>limit)throw new IOException(name+" es demasiado grande.");
            return b;
        }
    }

    // ---------- local risk review of the on-screen text ----------

    private static final Pattern NODE=Pattern.compile("<node\\b[^>]*>"), ATTR=Pattern.compile("\\s(text|content-desc|class)=\"([^\"]{0,2000})\"");
    private static final Pattern EMAIL=Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}");
    private static final Pattern DIGITS=Pattern.compile("(?<![\\w+])\\+?\\d(?:[ .-]?\\d){8,18}(?!\\w)");
    private static final Pattern IBAN=Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){3,7}(?: ?[A-Z0-9]{1,3})?\\b");
    private static final Pattern ID=Pattern.compile("\\b(?:\\d{8}|[XYZ]\\d{7})-?[A-Z]\\b");
    private static final Pattern ENTITY=Pattern.compile("&#(x?)([0-9A-Fa-f]{1,6});");

    /** Labels for personal data visible in the accessibility tree. Pixels are never inspected. */
    static List<String> risks(String xml){
        Set<String> found=new LinkedHashSet<>();
        Matcher node=NODE.matcher(xml);
        while(node.find()&&found.size()<6){
            String text="",desc="",cls="";
            Matcher a=ATTR.matcher(node.group());
            while(a.find()){String v=unescape(a.group(2));switch(a.group(1)){case "text":text=v;break;case "content-desc":desc=v;break;default:cls=v;}}
            if(cls.contains("EditText")&&!text.trim().isEmpty())found.add("texto escrito");
            for(String v:new String[]{text,desc})if(!v.isEmpty())scan(v,found);
        }
        return new ArrayList<>(found);
    }

    private static void scan(String v,Set<String> found){
        if(EMAIL.matcher(v).find())found.add("correo");
        if(IBAN.matcher(v).find())found.add("cuenta bancaria");
        Matcher id=ID.matcher(v);
        while(id.find())if(validId(id.group()))found.add("documento de identidad");
        Matcher d=DIGITS.matcher(v);
        while(d.find()){
            String digits=d.group().replaceAll("[^0-9]","");
            if(digits.length()>=13&&luhn(digits))found.add("tarjeta");
            else if(digits.length()>=9&&digits.length()<=15)found.add("teléfono");
        }
    }

    private static boolean validId(String raw){
        String s=raw.replace("-","");
        String body=s.substring(0,8).replace('X','0').replace('Y','1').replace('Z','2');
        return "TRWAGMYFPDXBNJZSQVHLCKE".charAt((int)(Long.parseLong(body)%23))==s.charAt(8);
    }

    private static boolean luhn(String digits){
        int sum=0;boolean dbl=false;
        for(int i=digits.length()-1;i>=0;i--){int d=digits.charAt(i)-'0';if(dbl){d*=2;if(d>9)d-=9;}sum+=d;dbl=!dbl;}
        return sum%10==0;
    }

    private static String unescape(String v){
        if(v.indexOf('&')<0)return v;
        Matcher m=ENTITY.matcher(v.replace("&quot;","\"").replace("&apos;","'").replace("&lt;","<").replace("&gt;",">"));
        StringBuffer b=new StringBuffer();
        while(m.find()){int c;try{c=Integer.parseInt(m.group(2),m.group(1).isEmpty()?10:16);}catch(NumberFormatException e){c='?';}m.appendReplacement(b,Matcher.quoteReplacement(Character.isValidCodePoint(c)?new String(Character.toChars(c)):"?"));}
        m.appendTail(b);
        return b.toString().replace("&amp;","&");
    }

    // ---------- interface ----------

    private static final int BG=0xff171a20, SURFACE=0xff1f242c, RAISED=0xff2a303a, MUTED=0xffa3a9b4, ACCENT=0xffd9b98a, WARN=0xffffb4a8;

    /** Call on the UI thread. {@code cb} runs on the UI thread with a new, verified ZIP in the cache dir that the caller owns. */
    static void show(Activity a,File source,Callback cb){new Screen(a,source,cb).open();}

    private static final class Screen {
        final Activity a; final File source; final Callback cb;
        final ExecutorService worker=Executors.newSingleThreadExecutor();
        final Handler ui=new Handler(Looper.getMainLooper());
        final LruCache<Integer,Bitmap> thumbs=new LruCache<Integer,Bitmap>(12*1024*1024){protected int sizeOf(Integer k,Bitmap b){return b.getByteCount();}};
        final Set<Integer> loading=new HashSet<>();
        Dialog dialog; ZipFile zip; ExportPlan data; boolean[] selected;
        boolean technical, busy; volatile boolean closed;
        TextView subtitle, partial, risk, note, error; CheckBox all; Switch tech; Button export; ListView list; ProgressBar progress; BaseAdapter adapter;

        Screen(Activity a,File source,Callback cb){this.a=a;this.source=source;this.cb=cb;}
        int dp(int n){return Math.round(a.getResources().getDisplayMetrics().density*n);}
        GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
        TextView text(ViewGroup p,String value,int size,int color){TextView t=new TextView(a);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(4),0,dp(4));p.addView(t);return t;}
        LinearLayout top(LinearLayout frame,String label,int color,int size,Dialog owner){
            LinearLayout top=new LinearLayout(a);top.setGravity(Gravity.CENTER_VERTICAL);frame.addView(top);
            TextView brand=new TextView(a);brand.setText(label);brand.setTextSize(size);brand.setTextColor(color);brand.setGravity(Gravity.CENTER_VERTICAL);top.addView(brand,new LinearLayout.LayoutParams(0,dp(48),1));
            if(color==ACCENT)brand.setLetterSpacing(.12f);
            TextView close=new TextView(a);close.setText("✕");close.setTextSize(20);close.setTextColor(MUTED);close.setGravity(Gravity.CENTER);close.setContentDescription("Cerrar");top.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));close.setOnClickListener(v->owner.dismiss());
            return top;
        }
        void insets(View frame,int side){frame.setOnApplyWindowInsetsListener((v,in)->{Insets b=in.getInsets(WindowInsets.Type.systemBars());v.setPadding(dp(side)+b.left,dp(8)+b.top,dp(side)+b.right,dp(16)+b.bottom);return in;});}

        void open(){
            dialog=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
            LinearLayout frame=new LinearLayout(a);frame.setOrientation(LinearLayout.VERTICAL);frame.setBackgroundColor(BG);frame.setPadding(dp(24),dp(8),dp(24),dp(16));insets(frame,24);
            top(frame,"◈  EXPORTAR",ACCENT,13,dialog);
            text(frame,"Elige qué compartir",28,Color.WHITE).setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            subtitle=text(frame,"Revisando el archivo…",15,MUTED);
            partial=text(frame,"La exploración terminó con un error: se exportan como evidencia parcial.",13,WARN);partial.setVisibility(View.GONE);
            risk=text(frame,"",13,WARN);risk.setVisibility(View.GONE);risk.setMinHeight(dp(48));risk.setGravity(Gravity.CENTER_VERTICAL);
            progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);progress.setIndeterminate(true);progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));frame.addView(progress,new LinearLayout.LayoutParams(-1,dp(4)));

            all=new CheckBox(a);all.setText("Seleccionar todas");all.setTextColor(Color.WHITE);all.setTextSize(15);all.setButtonTintList(ColorStateList.valueOf(ACCENT));all.setMinHeight(dp(48));all.setEnabled(false);
            frame.addView(all,new LinearLayout.LayoutParams(-1,-2));
            all.setOnClickListener(v->{if(data==null||busy)return;Arrays.fill(selected,all.isChecked());refresh();});

            list=new ListView(a);list.setDivider(new ColorDrawable(Color.TRANSPARENT));list.setDividerHeight(dp(8));list.setSelector(new ColorDrawable(Color.TRANSPARENT));
            frame.addView(list,new LinearLayout.LayoutParams(-1,0,1));

            tech=new Switch(a);tech.setText("Incluir árboles y recorrido (pueden contener texto privado)");tech.setTextColor(Color.WHITE);tech.setTextSize(15);tech.setMinHeight(dp(56));
            tech.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{ACCENT,MUTED}));tech.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{0x66d9b98a,RAISED}));
            tech.setEnabled(false);frame.addView(tech,new LinearLayout.LayoutParams(-1,-2));
            tech.setOnCheckedChangeListener((v,on)->{technical=on;refresh();});
            note=text(frame,"",13,MUTED);note.setVisibility(View.GONE);
            error=text(frame,"",14,WARN);error.setVisibility(View.GONE);

            export=new Button(a);export.setAllCaps(false);export.setTextSize(15);export.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));export.setTextColor(BG);export.setText("Exportar");
            export.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888),shape(ACCENT,18),null));export.setMinHeight(dp(56));export.setEnabled(false);export.setAlpha(.55f);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);frame.addView(export,lp);
            export.setOnClickListener(v->confirm());

            dialog.setContentView(frame);
            Window w=dialog.getWindow();
            if(w!=null){w.setLayout(-1,-1);w.setBackgroundDrawable(new ColorDrawable(BG));}
            dialog.setOnDismissListener(d->{closed=true;worker.execute(()->{try{if(zip!=null)zip.close();}catch(IOException ignored){}});worker.shutdown();});
            dialog.show();
            worker.execute(this::load);
        }

        /** Runs on the worker; {@code zip} is only touched from the worker after this point. */
        void load(){
            try{
                if(source==null||!source.isFile())throw new IOException("No hay capturas guardadas.");
                if(source.length()>MAX_SOURCE_BYTES)throw new IOException("El ZIP es demasiado grande.");
                ZipFile z=new ZipFile(source);
                ExportPlan s;
                try{s=inspect(z);}catch(IOException|RuntimeException e){z.close();throw e;}
                zip=z;
                ui.post(()->{if(!closed)loaded(s);});
            }catch(ZipException e){fail("El ZIP está dañado o no se puede leer.",true);}
            catch(Exception e){fail(e.getMessage()==null?"No se pudo leer la captura.":e.getMessage(),true);}
        }

        void loaded(ExportPlan s){
            data=s;selected=new boolean[s.items.size()];Arrays.fill(selected,true);
            progress.setVisibility(View.GONE);all.setEnabled(true);tech.setEnabled(true);
            if(s.failed)partial.setVisibility(View.VISIBLE);
            int flagged=s.flagged();
            if(flagged>0){
                risk.setText((flagged==1?"1 captura muestra":flagged+" capturas muestran")+" posibles datos personales · Quitar marcadas");risk.setVisibility(View.VISIBLE);
                risk.setOnClickListener(v->{if(busy)return;for(int i=0;i<selected.length;i++)if(!data.items.get(i).risks.isEmpty())selected[i]=false;refresh();});
            }
            adapter=new BaseAdapter(){
                public int getCount(){return data.items.size();}
                public Object getItem(int i){return data.items.get(i);}
                public long getItemId(int i){return i;}
                public View getView(int i,View recycled,ViewGroup parent){return row(i,recycled);}
            };
            list.setAdapter(adapter);
            refresh();
        }

        View row(int i,View recycled){
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(12),dp(12),dp(12));row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888),shape(SURFACE,20),null));
                ImageView thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);thumb.setBackground(shape(BG,12));thumb.setClipToOutline(true);row.addView(thumb,new LinearLayout.LayoutParams(dp(64),dp(120)));
                LinearLayout texts=new LinearLayout(a);texts.setOrientation(LinearLayout.VERTICAL);texts.setPadding(dp(16),0,dp(8),0);row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
                TextView title=text(texts,"",17,Color.WHITE);TextView hint=text(texts,"",13,WARN);
                TextView open=text(texts,"Ver imagen",13,ACCENT);open.setMinHeight(dp(48));open.setGravity(Gravity.CENTER_VERTICAL);
                CheckBox box=new CheckBox(a);box.setButtonTintList(ColorStateList.valueOf(ACCENT));box.setClickable(false);box.setFocusable(false);box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(box,new LinearLayout.LayoutParams(dp(48),dp(48)));
                row.setTag(new View[]{thumb,title,hint,open,box});
            }
            View[] v=(View[])row.getTag();
            ImageView thumb=(ImageView)v[0];CheckBox box=(CheckBox)v[4];
            Item item=data.items.get(i);
            String name="Captura "+(i+1);
            ((TextView)v[1]).setText(name);
            TextView hint=(TextView)v[2];hint.setText(item.risks.isEmpty()?"":"Revisa: "+String.join(", ",item.risks));hint.setVisibility(item.risks.isEmpty()?View.GONE:View.VISIBLE);
            box.setChecked(selected[i]);
            row.setContentDescription(name+(selected[i]?", incluida":", excluida"));
            thumb.setContentDescription("Abrir "+name);
            Bitmap cached=thumbs.get(i);
            thumb.setImageBitmap(cached);
            if(cached==null)thumb(i);
            thumb.setOnClickListener(x->viewer(i));v[3].setOnClickListener(x->viewer(i));
            row.setOnClickListener(x->{if(busy)return;selected[i]=!selected[i];refresh();});
            return row;
        }

        void thumb(int i){
            if(closed||!loading.add(i))return;
            String image=data.items.get(i).image;int target=dp(120);
            submit(()->{
                Bitmap b=closed?null:decode(image,target,target);
                ui.post(()->{loading.remove(i);if(b!=null&&!closed){thumbs.put(i,b);adapter.notifyDataSetChanged();}});
            });
        }

        boolean submit(Runnable r){try{worker.execute(r);return true;}catch(RejectedExecutionException e){return false;}}

        /** Worker only. Decodes one entry straight from the ZIP at a reduced size; nothing is extracted to disk. */
        Bitmap decode(String image,int maxW,int maxH){
            try{
                ZipEntry e=zip.getEntry(image);if(e==null)return null;
                BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
                try(InputStream in=zip.getInputStream(e)){BitmapFactory.decodeStream(in,null,o);}
                if(o.outWidth<=0||o.outHeight<=0||(long)o.outWidth*o.outHeight>MAX_PIXELS)return null;
                int sample=1;while(o.outWidth/(sample*2)>=maxW||o.outHeight/(sample*2)>=maxH)sample*=2;
                BitmapFactory.Options d=new BitmapFactory.Options();d.inSampleSize=sample;
                try(InputStream in=zip.getInputStream(e)){return BitmapFactory.decodeStream(in,null,d);}
            }catch(IOException|RuntimeException e){return null;}
        }

        void viewer(int i){
            Dialog view=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
            LinearLayout frame=new LinearLayout(a);frame.setOrientation(LinearLayout.VERTICAL);frame.setBackgroundColor(Color.BLACK);frame.setPadding(dp(16),dp(8),dp(16),dp(16));insets(frame,16);
            top(frame,"Captura "+(i+1),Color.WHITE,17,view);
            ImageView image=new ImageView(a);image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setContentDescription("Captura "+(i+1));frame.addView(image,new LinearLayout.LayoutParams(-1,0,1));
            TextView status=text(frame,"Abriendo…",13,MUTED);status.setGravity(Gravity.CENTER);
            CheckBox keep=new CheckBox(a);keep.setText("Incluir esta captura");keep.setTextColor(Color.WHITE);keep.setTextSize(15);keep.setButtonTintList(ColorStateList.valueOf(ACCENT));keep.setMinHeight(dp(56));keep.setChecked(selected[i]);keep.setEnabled(!busy);frame.addView(keep);
            keep.setOnCheckedChangeListener((v,on)->{if(busy)return;selected[i]=on;refresh();});
            view.setContentView(frame);
            Window w=view.getWindow();if(w!=null){w.setLayout(-1,-1);w.setBackgroundDrawable(new ColorDrawable(Color.BLACK));}
            view.show();
            String entry=data.items.get(i).image;
            int maxW=a.getResources().getDisplayMetrics().widthPixels, maxH=a.getResources().getDisplayMetrics().heightPixels;
            if(!submit(()->{
                Bitmap b=closed?null:decode(entry,maxW,maxH);
                ui.post(()->{if(!view.isShowing())return;if(b==null)status.setText("No se pudo abrir la imagen.");else{image.setImageBitmap(b);status.setVisibility(View.GONE);}});
            }))view.dismiss();
        }

        void refresh(){
            if(data==null)return;
            int n=count(selected), total=selected.length;
            all.setChecked(n==total);
            subtitle.setText(n+" de "+total+(total==1?" captura seleccionada":" capturas seleccionadas"));
            if(!technical)note.setVisibility(View.GONE);
            else{
                note.setVisibility(View.VISIBLE);
                note.setText(n<total?"Con capturas excluidas solo se añaden los árboles de las elegidas; el recorrido no."
                    :data.failed?"La exploración falló; se añaden solo los árboles, sin recorrido."
                    :data.route==null?"El recorrido original no se pudo verificar; se añaden solo los árboles."
                    :data.routeTruncated?"Se añaden los árboles y solo el tramo inicial del recorrido ("+prefix(data)+"): sirve para comparar ese tramo, no para repetirlo completo."
                    :"Se añaden los árboles de cada captura y el recorrido para comparar versiones.");
            }
            boolean ready=n>0&&!busy;
            export.setEnabled(ready);export.setAlpha(ready?1f:.55f);
            export.setText(busy?"Preparando ZIP…":n==0?"Selecciona al menos una captura":n==1?"Exportar 1 captura":"Exportar "+n+" capturas");
            if(adapter!=null)adapter.notifyDataSetChanged();
        }

        void confirm(){
            int n=count(selected);
            String message="Las imágenes pueden mostrar datos personales, tuyos o de otras personas. No se ocultan ni se difuminan: compártelas solo si las has revisado.";
            if(data.failed)message+="\n\nLa exploración terminó con un error: el ZIP es evidencia parcial.";
            if(technical)message+="\n\nLos árboles"+(routeIncluded(data,selected,true)?" y el recorrido incluyen":" incluyen")+" los textos que aparecen en pantalla.";
            AlertDialog d=new AlertDialog.Builder(a,android.R.style.Theme_Material_Dialog_Alert).setTitle(n==1?"¿Exportar 1 captura?":"¿Exportar "+n+" capturas?").setMessage(message)
                .setPositiveButton("Exportar",(x,y)->build()).setNegativeButton("Revisar",null).create();
            d.show();
            Window w=d.getWindow();if(w!=null)w.setBackgroundDrawable(shape(SURFACE,28));
            for(int b:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE}){Button button=d.getButton(b);button.setAllCaps(false);button.setTextColor(ACCENT);}
        }

        void build(){
            if(busy||data==null||closed)return;
            busy=true;error.setVisibility(View.GONE);tech.setEnabled(false);all.setEnabled(false);progress.setVisibility(View.VISIBLE);refresh();
            boolean[] chosen=selected.clone();boolean withTrees=technical;ExportPlan s=data;File cache=a.getCacheDir();
            if(!submit(()->{
                File out=null;
                try{
                    out=File.createTempFile("export-review-",".zip",cache);
                    write(zip,s,chosen,withTrees,out);
                    File done=out;
                    ui.post(()->{
                        if(closed||a.isFinishing()||a.isDestroyed()){done.delete();return;}
                        dialog.dismiss();cb.ready(done);
                    });
                }catch(Exception e){
                    if(out!=null)out.delete();
                    fail(e instanceof IOException&&e.getMessage()!=null?e.getMessage():"No se pudo preparar la exportación.",false);
                }
            }))busy=false;
        }

        void fail(String message,boolean fatal){
            ui.post(()->{
                if(closed)return;
                busy=false;progress.setVisibility(View.GONE);
                error.setText(message);error.setVisibility(View.VISIBLE);
                if(fatal){subtitle.setText("No se puede exportar esta captura");export.setText("Cerrar");export.setEnabled(true);export.setAlpha(1f);export.setOnClickListener(v->dialog.dismiss());return;}
                tech.setEnabled(true);all.setEnabled(true);refresh();
            });
        }
    }
}

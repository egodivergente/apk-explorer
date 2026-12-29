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

    static final int MAX_ENTRIES=ArchiveValidator.MAX_ENTRIES, MAX_STATES=ArchiveValidator.MAX_STATES, MAX_ROUTE_STEPS=ActionPolicy.MAX_ROUTE_STEPS, MAX_NAME=200;
    static final long MAX_ENTRY_BYTES=ArchiveValidator.MAX_ENTRY_BYTES, MAX_VIDEO_BYTES=ArchiveValidator.MAX_VIDEO_BYTES, MAX_TOTAL_BYTES=ArchiveValidator.MAX_TOTAL_BYTES-10L*1024*1024, MAX_JSON_BYTES=ActionPolicy.MAX_JSON_BYTES, MAX_SOURCE_BYTES=ArchiveValidator.MAX_TOTAL_BYTES;
    static final long MAX_PIXELS=10_000_000L, MAX_LONG_PIXELS=GalleryView.MAX_PIXELS, MAX_SCAN_BYTES=2L*1024*1024;
    private static final Pattern IMAGE=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,6}-[a-z0-9-]{1,80}\\.png|screen-[0-9]{4,6}\\.png");
    private static final Pattern XML=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,6}-[a-z0-9-]{1,80}\\.xml|screen-[0-9]{4,6}\\.xml");
    private static final Pattern VIDEO=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,6}-[a-z0-9-]{1,80}\\.mp4|screen-[0-9]{4,6}\\.mp4");
    private static final Pattern PACKAGE=Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern TOKEN=Pattern.compile("[a-z_]{1,40}"), VERSION=Pattern.compile("[\\w .+()-]{1,64}"), ENV_TEXT=Pattern.compile("[\\w .,+()-]{0,64}");
    private static final Set<String> STATUSES=new HashSet<>(Arrays.asList("finished_partial","finished_complete","stopped","external_boundary","replay_complete","observed","error"));
    private static final Set<String> KINDS=new HashSet<>(Arrays.asList("back","click","restart","scroll"));
    private static final String[] ENV_INTS={"width","height","density_dpi","render_density_dpi","sdk","night_mode"}, ENV_TEXTS={"model","locale","font_scale"};
    private static final byte[] PNG={(byte)0x89,'P','N','G',0x0d,0x0a,0x1a,0x0a};

    private ExportReview(){}

    static final class Item {
        final String image, xml; final int routeStep; String title="", kind="", video=""; long ms; final List<String> risks=new ArrayList<>();
        Item(String image,String xml,int routeStep){this.image=image;this.xml=xml;this.routeStep=routeStep;}
    }

    static final class ExportPlan {
        String pkg="", appVersion="", status="", mode="";
        boolean replay, failed, routeTruncated;
        int routeTotal=-1;
        JSONObject environment=new JSONObject();
        JSONObject route;
        /** What was done and what followed; null when the capture has none or it cannot be trusted. */
        JSONObject log;
        /** The technical files of a full audit, by name; empty when the capture was not audited. */
        Map<String,JSONObject> audit=Collections.emptyMap();
        final List<Item> items=new ArrayList<>();
        boolean hasVideo(boolean[] selected){for(int i=0;i<items.size();i++)if(selected[i]&&!items.get(i).video.isEmpty())return true;return false;}
        int flagged(){int n=0;for(Item i:items)if(!i.risks.isEmpty())n++;return n;}
    }

    // ---------- archive logic (no Android types, unit tested) ----------

    static ExportPlan inspect(ZipFile zip)throws IOException{
        if(zip.size()>MAX_ENTRIES)throw new IOException(Txt.t("El ZIP tiene demasiados archivos.","The ZIP has too many files."));
        JSONObject agent;
        try{agent=new JSONObject(new String(read(zip,"agent.json",MAX_JSON_BYTES),StandardCharsets.UTF_8));}
        catch(JSONException e){throw new IOException(Txt.t("agent.json no es válido.","agent.json is not valid."));}
        if(agent.optInt("schema",0)!=2)throw new IOException(Txt.t("Versión de captura no admitida. Haz una nueva exploración.","Capture version not supported. Run a new session."));
        ExportPlan s=new ExportPlan();
        s.pkg=agent.optString("package","");
        if(s.pkg.length()>MAX_NAME||!PACKAGE.matcher(s.pkg).matches())throw new IOException(Txt.t("Paquete no válido en la captura.","Invalid package in the capture."));
        String status=agent.optString("status","");
        if(!STATUSES.contains(status))throw new IOException(Txt.t("Estado de captura desconocido.","Unknown capture status."));
        s.status=status;
        s.failed=status.equals("error");
        String version=agent.optString("app_version","");
        s.appVersion=VERSION.matcher(version).matches()?version:"";
        String mode=agent.optString("mode","");
        s.mode=TOKEN.matcher(mode).matches()?mode:"";
        s.replay=agent.optBoolean("replay",false);
        s.environment=environment(agent.optJSONObject("environment"));
        JSONArray states=agent.optJSONArray("states");
        if(states==null||states.length()==0)throw new IOException(Txt.t("La captura no contiene pantallas.","The capture has no screens."));
        if(states.length()>MAX_STATES)throw new IOException(Txt.t("Demasiadas pantallas en la captura.","Too many screens in the capture."));
        s.routeTruncated=agent.optBoolean("route_truncated");
        Object total=agent.opt("route_total_steps");
        if(s.routeTruncated&&total instanceof Integer&&(Integer)total>ArchiveValidator.LEGACY_ROUTE_STEPS)s.routeTotal=(Integer)total;
        int stepLimit=s.routeTruncated?(s.routeTotal<0?Integer.MAX_VALUE:s.routeTotal):MAX_ROUTE_STEPS;
        Set<String> seen=new HashSet<>();
        for(int i=0;i<states.length();i++){
            JSONObject state=states.optJSONObject(i);
            String label=Txt.t("Pantalla ","Screen ")+(i+1)+": ";
            if(state==null)throw new IOException(label+Txt.t("no válida.","not valid."));
            String image=state.optString("image",""), xml=state.optString("xml","");
            if(!IMAGE.matcher(image).matches()||!seen.add(image))throw new IOException(label+Txt.t("imagen no admitida.","image not supported."));
            ZipEntry entry=zip.getEntry(image);
            if(entry==null||entry.isDirectory())throw new IOException(label+Txt.t("falta la imagen.","the image is missing."));
            if(entry.getSize()>MAX_ENTRY_BYTES)throw new IOException(label+Txt.t("imagen demasiado grande.","image too large."));
            try(InputStream in=zip.getInputStream(entry)){checkPng(in.readNBytes(24),label);}
            if(!xml.isEmpty()){
                ZipEntry tree=zip.getEntry(xml);
                if(!XML.matcher(xml).matches()||tree==null||tree.isDirectory())throw new IOException(label+Txt.t("falta el árbol de elementos.","the element tree is missing."));
                if(tree.getSize()>MAX_ENTRY_BYTES)throw new IOException(label+Txt.t("árbol demasiado grande.","element tree too large."));
            }
            Object step=state.opt("route_step");
            int routeStep=step instanceof Integer&&(Integer)step>=0&&(Integer)step<=stepLimit?(Integer)step:-1;
            Item item=new Item(image,xml,routeStep);
            String title=state.optString("title","").trim();
            item.title=title.length()>80?title.substring(0,80)+"…":title;
            String kind=state.optString("kind","");item.kind=kind.equals("long")||kind.equals("video")?kind:"";
            item.video=state.optString("video","");item.ms=Math.max(0,Math.min(3_600_000L,state.optLong("duration_ms")));
            if(!item.video.isEmpty()){
                ZipEntry clip=zip.getEntry(item.video);
                if(!VIDEO.matcher(item.video).matches()||!seen.add(item.video)||clip==null||clip.isDirectory())throw new IOException(label+Txt.t("falta el vídeo.","the video is missing."));
                if(clip.getSize()>MAX_VIDEO_BYTES)throw new IOException(label+Txt.t("vídeo demasiado grande.","video too large."));
            }
            if(item.kind.equals("video")==item.video.isEmpty())throw new IOException(label+Txt.t("falta el vídeo.","the video is missing."));
            if(!xml.isEmpty())try(InputStream in=zip.getInputStream(zip.getEntry(xml))){item.risks.addAll(risks(new String(in.readNBytes((int)MAX_SCAN_BYTES),StandardCharsets.UTF_8)));}
            s.items.add(item);
        }
        s.route=s.failed?null:route(zip,s);
        s.log=log(zip,s.pkg);
        s.audit=AuditFiles.read(zip,s.pkg);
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
                if(s.routeTotal<0&&total instanceof Integer&&(Integer)total>steps.length())s.routeTotal=(Integer)total;
            }
            if(s.routeTruncated&&steps.length()!=MAX_ROUTE_STEPS&&steps.length()!=ArchiveValidator.LEGACY_ROUTE_STEPS)return null;
            for(Item item:items)if(item.routeStep<0||!s.routeTruncated&&item.routeStep>steps.length()||s.routeTotal>=0&&item.routeStep>s.routeTotal)return null;
            return route;
        }catch(IOException|JSONException e){return null;}
    }

    /** The log is an extra: a capture without one, or with one that does not hold up, is exported all the same. */
    private static JSONObject log(ZipFile zip,String pkg){
        try{
            ZipEntry entry=zip.getEntry(InteractionReport.FILE);
            if(entry==null||entry.isDirectory())return null;
            JSONObject log=new JSONObject(new String(read(zip,InteractionReport.FILE,MAX_JSON_BYTES),StandardCharsets.UTF_8));
            Set<String> names=new HashSet<>();
            for(Enumeration<? extends ZipEntry> all=zip.entries();all.hasMoreElements();)names.add(all.nextElement().getName());
            return pkg.equals(log.optString("package"))&&InteractionReport.problem(log,names).isEmpty()?log:null;
        }catch(IOException|JSONException e){return null;}
    }

    private static String tooLarge(){return Txt.t("La exportación supera "+MAX_TOTAL_BYTES/1048576+" MB. Selecciona menos capturas.","The export is over "+MAX_TOTAL_BYTES/1048576+" MB. Select fewer captures.");}
    static boolean routeIncluded(ExportPlan s,boolean[] selected,boolean technical){return technical&&s.route!=null&&count(selected)==s.items.size();}

    static final long MIN_FREE_BYTES=100L*1024*1024;
    /** At most what the ZIP of a selection takes: what is chosen, before compressing. */
    static long size(ZipFile zip,ExportPlan s,boolean[] selected,boolean technical){
        long n=0;
        for(int i=0;i<selected.length;i++)if(selected[i]){
            Item x=s.items.get(i);
            for(String name:new String[]{x.image,technical?x.xml:"",x.video}){ZipEntry e=name.isEmpty()?null:zip.getEntry(name);if(e!=null)n+=Math.max(0,e.getSize());}
        }
        return n;
    }
    static int count(boolean[] selected){int n=0;for(boolean b:selected)if(b)n++;return n;}

    /** Writes only the chosen captures under neutral names. Nothing else from the source is copied verbatim. */
    static void write(ZipFile zip,ExportPlan s,boolean[] selected,boolean technical,File out)throws IOException{
        if(selected.length!=s.items.size())throw new IllegalArgumentException("selection size");
        int n=count(selected);
        if(n==0)throw new IOException(Txt.t("Selecciona al menos una captura.","Select at least one capture."));
        boolean withRoute=routeIncluded(s,selected,technical);
        boolean withLog=false;
        Map<String,JSONObject> audit=new LinkedHashMap<>();
        long[] total={0};
        try(ZipOutputStream z=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))){
            JSONArray states=new JSONArray();
            Map<String,String> files=new HashMap<>();
            int k=0,videos=0;
            for(int i=0;i<selected.length;i++){
                if(!selected[i])continue;
                Item item=s.items.get(i);
                String stem=String.format(Locale.ROOT,"screen-%04d",++k);
                copy(zip,item.image,stem+".png",z,total,MAX_ENTRY_BYTES,true);
                files.put(item.image,stem+".png");
                JSONObject state=new JSONObject().put("image",stem+".png");
                if(technical&&!item.xml.isEmpty()){copy(zip,item.xml,stem+".xml",z,total,MAX_ENTRY_BYTES,false);state.put("xml",stem+".xml");files.put(item.xml,stem+".xml");}
                if(!item.kind.isEmpty())state.put("kind",item.kind);
                if(!item.video.isEmpty()){copy(zip,item.video,stem+".mp4",z,total,MAX_VIDEO_BYTES,false);state.put("video",stem+".mp4").put("duration_ms",item.ms);files.put(item.video,stem+".mp4");videos++;}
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
            JSONObject log=technical&&s.log!=null?InteractionReport.exported(s.log,files,n==s.items.size(),s.pkg):null;
            byte[] logged=log==null?null:InteractionReport.bytes(log);
            if(logged!=null){entry(z,InteractionReport.FILE,logged,total);agent.put("interactions",InteractionReport.declared(log));withLog=true;}
            if(technical&&!s.audit.isEmpty()){
                List<String> reports=new ArrayList<>();if(withRoute)reports.add("route.json");if(withLog)reports.add(InteractionReport.FILE);
                for(Map.Entry<String,byte[]> f:AuditFiles.chosen(s.audit,files,reports,n==s.items.size(),audit).entrySet())entry(z,f.getKey(),f.getValue(),total);
                if(!audit.isEmpty())agent.put("audit",AuditFiles.declared(audit.keySet()));
            }
            if(technical)entry(z,"REPORT.md",report(s,n,videos,withRoute,withLog?log:null,audit).getBytes(StandardCharsets.UTF_8),total);
            entry(z,"agent.json",agent.toString(2).getBytes(StandardCharsets.UTF_8),total);
        }catch(JSONException e){throw new IOException(Txt.t("No se pudo preparar agent.json.","agent.json could not be prepared."));}
        verify(out,n,technical,withRoute,withLog,audit.keySet());
    }

    static String report(ExportPlan s,int n,int videos,boolean withRoute,JSONObject log,Map<String,JSONObject> audit){
        return Txt.t("# Exportación revisada\n\n","# Reviewed export\n\n")
            +"- App: "+s.pkg+(s.appVersion.isEmpty()?"":" "+s.appVersion)+"\n"
            +(s.failed?Txt.t("- Resultado: la exploración terminó con error; evidencia parcial\n","- Result: the run ended with an error; partial evidence\n"):"")
            +Txt.t("- Capturas incluidas: ","- Captures included: ")+n+" (screen-0001.png…)\n"
            +(videos==0?"":Txt.t("- De ellas, vídeos sin sonido: ","- Of those, videos without sound: ")+videos+" (.mp4)\n")
            +Txt.t("- Árboles de elementos: solo de las capturas incluidas\n","- Element trees: only for the captures included\n")
            +Txt.t("- Recorrido: ","- Run: ")+(!withRoute?Txt.t("no incluido","not included"):s.routeTruncated?Txt.t("truncado (route.json: ","cut short (route.json: ")+prefix(s)+Txt.t("); no se puede repetir completo","); it cannot be repeated whole"):Txt.t("incluido (route.json)","included (route.json)"))+"\n"
            +(log==null?"":Txt.t("- Acciones y resultados: ","- Actions and results: ")+log.optJSONArray("interactions").length()+" ("+InteractionReport.FILE+")\n")+"\n"
            +Txt.t("La cobertura es parcial. Las imágenes, los vídeos y los árboles pueden mostrar datos de la app; revísalos antes de compartirlos.\n","Coverage is partial. Images, videos and trees can show data from the app; review them before sharing.\n")
            +InteractionReport.markdown(log)+(audit.isEmpty()?"":AuditMarkdown.of(audit));
    }

    static String prefix(ExportPlan s){
        int kept=s.route==null?0:s.route.optJSONArray("steps").length();
        return Txt.t("primeros ","first ")+kept+(s.routeTotal<0?"":Txt.t(" de "," of ")+s.routeTotal)+Txt.t(" pasos"," steps");
    }

    private static void entry(ZipOutputStream z,String name,byte[] bytes,long[] total)throws IOException{
        total[0]+=bytes.length;
        if(total[0]>MAX_TOTAL_BYTES)throw new IOException(tooLarge());
        z.putNextEntry(new ZipEntry(name));z.write(bytes);z.closeEntry();
    }

    private static void copy(ZipFile zip,String from,String to,ZipOutputStream z,long[] total,long limit,boolean png)throws IOException{
        ZipEntry e=zip.getEntry(from);
        if(e==null||e.isDirectory())throw new IOException(Txt.t("Falta ","Missing ")+to+Txt.t(" en la captura original."," in the original capture."));
        z.putNextEntry(new ZipEntry(to));
        CRC32 crc=new CRC32();long size=0;byte[] head=new byte[24];int headLen=0;
        try(InputStream in=zip.getInputStream(e)){
            byte[] b=new byte[16384];int r;
            while((r=in.read(b))!=-1){
                if(headLen<head.length){int c=Math.min(r,head.length-headLen);System.arraycopy(b,0,head,headLen,c);headLen+=c;if(png&&headLen==head.length)checkPng(head,to+": ");}
                size+=r;total[0]+=r;
                if(size>limit)throw new IOException(to+Txt.t(": archivo demasiado grande.",": file too large."));
                if(total[0]>MAX_TOTAL_BYTES)throw new IOException(tooLarge());
                crc.update(b,0,r);z.write(b,0,r);
            }
        }
        if(png&&headLen<head.length)checkPng(Arrays.copyOf(head,headLen),to+": ");
        if(e.getCrc()!=-1&&crc.getValue()!=e.getCrc())throw new IOException(to+Txt.t(": la captura original está dañada.",": the original capture is damaged."));
        z.closeEntry();
    }

    private static void checkPng(byte[] head,String label)throws IOException{
        if(head.length<24)throw new IOException(label+Txt.t("la imagen no es un PNG válido.","the image is not a valid PNG."));
        for(int i=0;i<PNG.length;i++)if(head[i]!=PNG[i])throw new IOException(label+Txt.t("la imagen no es un PNG válido.","the image is not a valid PNG."));
        long w=((head[16]&0xffL)<<24)|((head[17]&0xff)<<16)|((head[18]&0xff)<<8)|(head[19]&0xff);
        long h=((head[20]&0xffL)<<24)|((head[21]&0xff)<<16)|((head[22]&0xff)<<8)|(head[23]&0xff);
        if(w<=0||h<=0||w*h>(h>=2*w?MAX_LONG_PIXELS:MAX_PIXELS))throw new IOException(label+Txt.t("dimensiones de imagen no admitidas.","image size not supported."));
    }

    /** Re-reads the written file so the caller only ever receives a ZIP whose contents match the selection. */
    static void verify(File out,int n,boolean technical,boolean withRoute,boolean withLog,Set<String> audit)throws IOException{
        try(ZipFile zip=new ZipFile(out)){
            Set<String> names=new HashSet<>();
            Enumeration<? extends ZipEntry> all=zip.entries();
            while(all.hasMoreElements())if(!names.add(all.nextElement().getName()))throw new IOException(Txt.t("Exportación inválida: entrada duplicada.","Invalid export: duplicate entry."));
            JSONObject agent=new JSONObject(new String(read(zip,"agent.json",MAX_JSON_BYTES),StandardCharsets.UTF_8));
            JSONArray states=agent.getJSONArray("states");
            if(states.length()!=n||!agent.getBoolean("export_reviewed"))throw new IOException(Txt.t("Exportación inválida.","Invalid export."));
            Set<String> expected=new HashSet<>(Collections.singleton("agent.json"));
            if(technical)expected.add("REPORT.md");
            if(withRoute)expected.add("route.json");
            if(withLog!=agent.has("interactions"))throw new IOException(Txt.t("Exportación inválida.","Invalid export."));
            if(withLog){
                expected.add(InteractionReport.FILE);
                if(!technical||!InteractionReport.problem(new JSONObject(new String(read(zip,InteractionReport.FILE,MAX_JSON_BYTES),StandardCharsets.UTF_8)),names).isEmpty())throw new IOException(Txt.t("Exportación inválida.","Invalid export."));
            }
            if(agent.has("audit")==audit.isEmpty()||!technical&&!audit.isEmpty())throw new IOException(Txt.t("Exportación inválida.","Invalid export."));
            for(String name:audit){
                expected.add(name);
                if(!AuditFiles.problem(name,AuditFiles.parse(read(zip,name,MAX_JSON_BYTES)),agent.getString("package"),names).isEmpty())throw new IOException(Txt.t("Exportación inválida.","Invalid export."));
            }
            for(int i=0;i<n;i++){
                JSONObject s=states.getJSONObject(i);
                String stem=String.format(Locale.ROOT,"screen-%04d",i+1);
                if(!s.getString("image").equals(stem+".png"))throw new IOException(Txt.t("Exportación inválida.","Invalid export."));
                expected.add(stem+".png");
                if(s.has("xml")){if(!technical||!s.getString("xml").equals(stem+".xml"))throw new IOException(Txt.t("Exportación inválida.","Invalid export."));expected.add(stem+".xml");}
                if(s.has("video")){if(!s.getString("video").equals(stem+".mp4"))throw new IOException(Txt.t("Exportación inválida.","Invalid export."));expected.add(stem+".mp4");}
            }
            if(!names.equals(expected))throw new IOException(Txt.t("Exportación inválida: contenido inesperado.","Invalid export: unexpected content."));
        }catch(JSONException e){throw new IOException(Txt.t("Exportación inválida.","Invalid export."));}
    }

    static byte[] read(ZipFile zip,String name,long limit)throws IOException{
        ZipEntry e=zip.getEntry(name);
        if(e==null||e.isDirectory())throw new IOException(Txt.t("Falta ","Missing ")+name+Txt.t(" en la captura."," in the capture."));
        if(e.getSize()>limit)throw new IOException(name+Txt.t(" es demasiado grande."," is too large."));
        try(InputStream in=zip.getInputStream(e)){
            byte[] b=in.readNBytes((int)limit+1);
            if(b.length>limit)throw new IOException(name+Txt.t(" es demasiado grande."," is too large."));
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
            if(cls.contains("EditText")&&!text.trim().isEmpty())found.add(Txt.t("texto escrito","typed text"));
            for(String v:new String[]{text,desc})if(!v.isEmpty())scan(v,found);
        }
        return new ArrayList<>(found);
    }

    /** Whether the text holds any of that personal data. */
    static boolean personal(String v){Set<String> found=new LinkedHashSet<>();scan(v,found);return !found.isEmpty();}

    private static void scan(String v,Set<String> found){
        if(EMAIL.matcher(v).find())found.add(Txt.t("correo","email"));
        if(IBAN.matcher(v).find())found.add(Txt.t("cuenta bancaria","bank account"));
        Matcher id=ID.matcher(v);
        while(id.find())if(validId(id.group()))found.add(Txt.t("documento de identidad","ID number"));
        Matcher d=DIGITS.matcher(v);
        while(d.find()){
            String digits=d.group().replaceAll("[^0-9]","");
            if(digits.length()>=13&&luhn(digits))found.add(Txt.t("tarjeta","card"));
            else if(digits.length()>=9&&digits.length()<=15)found.add(Txt.t("teléfono","phone"));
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

    private static final int BG=GalleryView.BG, SURFACE=GalleryView.SURFACE, MUTED=GalleryView.MUTED, ACCENT=GalleryView.ACCENT, WARN=GalleryView.ERROR;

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
        LinearLayout above, below; View[] head, foot;
        TextView subtitle, partial, risk, note, error; CheckBox all; Switch tech; Button export; ListView list; ProgressBar progress; BaseAdapter adapter;

        Screen(Activity a,File source,Callback cb){this.a=a;this.source=source;this.cb=cb;}
        int dp(int n){return GalleryView.dp(a,n);}
        GradientDrawable shape(int color,int radius){return GalleryView.shape(a,color,radius);}
        String str(int id,Object... args){return args.length==0?a.getString(id):a.getString(id,args);}
        String captures(int n){return a.getResources().getQuantityString(R.plurals.captures,n,n);}
        TextView text(ViewGroup p,String value,int size,int color){TextView t=new TextView(a);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setLineSpacing(0,1.12f);t.setPadding(0,dp(4),0,dp(4));p.addView(t);return t;}
        LinearLayout top(LinearLayout frame,String label,int color,int size,Dialog owner){
            LinearLayout top=new LinearLayout(a);top.setGravity(Gravity.CENTER_VERTICAL);frame.addView(top);
            TextView brand=new TextView(a);brand.setText(label);brand.setTextSize(size);brand.setTextColor(color);brand.setGravity(Gravity.CENTER_VERTICAL);brand.setMaxLines(1);brand.setEllipsize(android.text.TextUtils.TruncateAt.END);top.addView(brand,new LinearLayout.LayoutParams(0,dp(48),1));
            if(color==ACCENT)brand.setLetterSpacing(.12f);
            ImageButton close=new ImageButton(a);close.setImageResource(R.drawable.ic_close);close.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33d9b98a),null,shape(Color.WHITE,24)));close.setContentDescription(str(R.string.close));LinearLayout.LayoutParams corner=new LinearLayout.LayoutParams(dp(48),dp(48));corner.setMarginEnd(-dp(12));top.addView(close,corner);close.setOnClickListener(v->{GalleryView.press(v);owner.dismiss();});
            return top;
        }
        void insets(View frame,int side){frame.setOnApplyWindowInsetsListener((v,in)->{Insets b=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(dp(side)+b.left,dp(8)+b.top,dp(side)+b.right,dp(16)+b.bottom);return in;});}

        void open(){
            dialog=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
            LinearLayout frame=new LinearLayout(a);frame.setOrientation(LinearLayout.VERTICAL);frame.setBackgroundColor(BG);frame.setPadding(dp(24),dp(8),dp(24),dp(16));insets(frame,24);
            top(frame,str(R.string.export_brand),ACCENT,13,dialog);
            TextView heading=text(frame,str(R.string.export_title),28,Color.WHITE);heading.setTypeface(GalleryView.medium());heading.setAccessibilityHeading(true);
            subtitle=text(frame,str(R.string.checking),15,MUTED);
            partial=text(frame,str(R.string.export_partial),13,WARN);partial.setVisibility(View.GONE);
            risk=text(frame,"",13,WARN);risk.setVisibility(View.GONE);risk.setMinHeight(dp(48));risk.setGravity(Gravity.CENTER_VERTICAL);risk.setPadding(dp(16),dp(8),dp(16),dp(8));risk.setBackground(GalleryView.touchable(a,SURFACE,16));
            progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);progress.setIndeterminate(true);progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));frame.addView(progress,new LinearLayout.LayoutParams(-1,dp(4)));

            all=new CheckBox(a);all.setText(str(R.string.select_all));all.setTextColor(Color.WHITE);all.setTextSize(15);all.setButtonTintList(ColorStateList.valueOf(ACCENT));all.setMinHeight(dp(48));all.setEnabled(false);
            frame.addView(all,new LinearLayout.LayoutParams(-1,-2));
            all.setOnClickListener(v->{if(data==null||busy)return;GalleryView.tick(v);Arrays.fill(selected,all.isChecked());refresh();});

            list=new ListView(a);list.setDivider(new ColorDrawable(Color.TRANSPARENT));list.setDividerHeight(dp(8));list.setSelector(new ColorDrawable(Color.TRANSPARENT));list.setVerticalScrollBarEnabled(false);
            frame.addView(list,new LinearLayout.LayoutParams(-1,0,1));
            above=new LinearLayout(a);above.setOrientation(LinearLayout.VERTICAL);below=new LinearLayout(a);below.setOrientation(LinearLayout.VERTICAL);
            list.setHeaderDividersEnabled(false);list.setFooterDividersEnabled(false);list.addHeaderView(above,null,false);list.addFooterView(below,null,false);

            tech=new Switch(a);tech.setText(str(R.string.include_trees));tech.setTextColor(Color.WHITE);tech.setTextSize(15);tech.setMinHeight(dp(56));
            tech.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{ACCENT,MUTED}));tech.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{0x66d9b98a,0xff59616f}));
            tech.setEnabled(false);frame.addView(tech,new LinearLayout.LayoutParams(-1,-2));
            tech.setOnCheckedChangeListener((v,on)->{GalleryView.tick(v);technical=on;refresh();});
            note=text(frame,"",13,MUTED);note.setVisibility(View.GONE);
            error=text(frame,"",14,WARN);error.setVisibility(View.GONE);

            export=new Button(a);export.setAllCaps(false);export.setTextSize(15);export.setTypeface(GalleryView.medium());export.setStateListAnimator(null);export.setTextColor(BG);export.setText(R.string.export);
            export.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888),shape(ACCENT,18),null));export.setMinHeight(dp(56));export.setEnabled(false);export.setAlpha(.55f);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);frame.addView(export,lp);
            export.setOnClickListener(v->{GalleryView.press(v);confirm();});

            head=new View[]{heading,subtitle,partial,risk,all};foot=new View[]{tech,note};
            arrange(frame);
            frame.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(b-t!=ob-ot)frame.post(()->arrange(frame));});
            dialog.setContentView(frame);
            Window w=dialog.getWindow();
            if(w!=null){w.setLayout(-1,-1);w.setBackgroundDrawable(new ColorDrawable(BG));}
            dialog.setOnDismissListener(d->{closed=true;worker.execute(()->{try{if(zip!=null)zip.close();}catch(IOException ignored){}});worker.shutdown();});
            dialog.show();
            worker.execute(this::load);
        }

        /** With the phone on its side there is no room for a fixed heading: it scrolls with the captures and only the button stays. */
        void arrange(LinearLayout frame){
            boolean low=a.getResources().getConfiguration().screenHeightDp<480;
            if(low==(head[0].getParent()==above))return;
            for(View v:head){((ViewGroup)v.getParent()).removeView(v);if(low)above.addView(v);}
            for(View v:foot){((ViewGroup)v.getParent()).removeView(v);if(low)below.addView(v);}
            if(low)return;
            for(int i=0;i<4;i++)frame.addView(head[i],1+i);
            frame.addView(all,frame.indexOfChild(list));
            for(int i=0;i<foot.length;i++)frame.addView(foot[i],frame.indexOfChild(list)+1+i);
        }

        /** Runs on the worker; {@code zip} is only touched from the worker after this point. */
        void load(){
            try{
                if(source==null||!source.isFile())throw new IOException(str(R.string.no_captures_saved));
                if(source.length()>MAX_SOURCE_BYTES)throw new IOException(Txt.t("El ZIP es demasiado grande.","The ZIP is too large."));
                ZipFile z=new ZipFile(source);
                ExportPlan s;
                try{s=inspect(z);}catch(IOException|RuntimeException e){z.close();throw e;}
                zip=z;
                ui.post(()->{if(!closed)loaded(s);});
            }catch(ZipException e){fail(str(R.string.capture_unreadable),true);}
            catch(Exception e){fail(e.getMessage()==null?str(R.string.capture_unreadable):e.getMessage(),true);}
        }

        void loaded(ExportPlan s){
            data=s;selected=new boolean[s.items.size()];
            // A video cannot be looked over in the list, so it only goes out when the person adds it.
            for(int i=0;i<selected.length;i++)selected[i]=s.items.get(i).video.isEmpty();
            progress.setVisibility(View.GONE);all.setEnabled(true);tech.setEnabled(true);
            if(s.failed)partial.setVisibility(View.VISIBLE);
            int flagged=s.flagged();
            if(flagged>0){
                risk.setText(a.getResources().getQuantityString(R.plurals.flagged,flagged,flagged));risk.setVisibility(View.VISIBLE);
                risk.setOnClickListener(v->{if(busy)return;GalleryView.press(v);for(int i=0;i<selected.length;i++)if(!data.items.get(i).risks.isEmpty())selected[i]=false;refresh();});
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
                row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(12),dp(12),dp(12));row.setBackground(GalleryView.touchable(a,SURFACE,20));
                ImageView thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);thumb.setBackground(shape(BG,12));thumb.setClipToOutline(true);row.addView(thumb,new LinearLayout.LayoutParams(dp(64),dp(120)));
                LinearLayout texts=new LinearLayout(a);texts.setOrientation(LinearLayout.VERTICAL);texts.setPadding(dp(16),0,dp(8),0);row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
                TextView title=text(texts,"",17,Color.WHITE);title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);TextView hint=text(texts,"",13,WARN);
                TextView open=text(texts,str(R.string.see_image),13,ACCENT);open.setMinHeight(dp(48));open.setGravity(Gravity.CENTER_VERTICAL);
                CheckBox box=new CheckBox(a);box.setButtonTintList(ColorStateList.valueOf(ACCENT));box.setClickable(false);box.setFocusable(false);box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(box,new LinearLayout.LayoutParams(dp(48),dp(48)));
                row.setTag(new View[]{thumb,title,hint,open,box});
            }
            View[] v=(View[])row.getTag();
            ImageView thumb=(ImageView)v[0];CheckBox box=(CheckBox)v[4];
            Item item=data.items.get(i);
            String name=name(i);
            ((TextView)v[1]).setText(name);
            TextView hint=(TextView)v[2];String warn=!item.video.isEmpty()?str(R.string.check_video):item.risks.isEmpty()?"":str(R.string.check_risks,String.join(", ",item.risks));hint.setText(warn);hint.setVisibility(warn.isEmpty()?View.GONE:View.VISIBLE);
            box.setChecked(selected[i]);
            row.setContentDescription(str(selected[i]?R.string.capture_included:R.string.capture_excluded,name));
            int look=item.video.isEmpty()?R.string.see_image:R.string.see_video;((TextView)v[3]).setText(look);thumb.setContentDescription(str(look)+": "+name);
            Bitmap cached=thumbs.get(i);
            thumb.setImageBitmap(cached);
            if(cached==null)thumb(i);
            thumb.setOnClickListener(x->viewer(i));v[3].setOnClickListener(x->viewer(i));
            row.setOnClickListener(x->{if(busy)return;GalleryView.tick(x);selected[i]=!selected[i];refresh();});
            return row;
        }

        /** Same name as in the gallery. It is only shown here: the list of captures never carries titles (the log does, with the technical data). */
        String name(int i){Item item=data.items.get(i);String t=item.title,kind=GalleryView.kind(a,item.kind,item.ms);return t.isEmpty()?str(R.string.capture_number,i+1)+(kind.isEmpty()?"":" · "+kind):(i+1)+". "+(kind.isEmpty()?t:item.kind.equals("video")?kind:kind+" · "+t);}

        void thumb(int i){
            if(closed||!loading.add(i))return;
            String image=data.items.get(i).image;int target=dp(120);
            submit(()->{
                Bitmap b=closed?null:GalleryView.thumb(zip,image,target);
                ui.post(()->{loading.remove(i);if(b!=null&&!closed){thumbs.put(i,b);adapter.notifyDataSetChanged();}});
            });
        }

        boolean submit(Runnable r){try{worker.execute(r);return true;}catch(RejectedExecutionException e){return false;}}

        void viewer(int i){
            Dialog view=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
            LinearLayout frame=new LinearLayout(a);frame.setOrientation(LinearLayout.VERTICAL);frame.setBackgroundColor(Color.BLACK);frame.setPadding(dp(16),dp(8),dp(16),dp(16));insets(frame,16);
            top(frame,name(i),Color.WHITE,17,view);
            GalleryView.ZoomImageView image=new GalleryView.ZoomImageView(a);image.setContentDescription(name(i));
            TextView status=new TextView(a);
            VideoPane video=new VideoPane(a,image,()->{status.setText(R.string.video_failed);status.setVisibility(View.VISIBLE);});
            frame.addView(video.stage,new LinearLayout.LayoutParams(-1,0,1));frame.addView(video.bar);
            status.setText(R.string.checking);status.setTextSize(13);status.setTextColor(MUTED);status.setPadding(0,dp(4),0,dp(4));status.setGravity(Gravity.CENTER);frame.addView(status);
            CheckBox keep=new CheckBox(a);keep.setText(str(R.string.include_capture));keep.setTextColor(Color.WHITE);keep.setTextSize(15);keep.setButtonTintList(ColorStateList.valueOf(ACCENT));keep.setMinHeight(dp(56));keep.setChecked(selected[i]);keep.setEnabled(!busy);frame.addView(keep);
            keep.setOnCheckedChangeListener((v,on)->{if(busy)return;GalleryView.tick(v);selected[i]=on;refresh();});
            view.setContentView(frame);
            Window w=view.getWindow();if(w!=null){w.setLayout(-1,-1);w.setBackgroundDrawable(new ColorDrawable(Color.BLACK));}
            view.setOnDismissListener(d->video.stop());
            view.show();
            String entry=data.items.get(i).image;video.load(zip,data.items.get(i).video,worker);
            if(!submit(()->{
                Drawable b=closed?null:GalleryView.full(a,zip,entry);
                ui.post(()->{if(!view.isShowing())return;if(b==null)status.setText(R.string.image_failed);else{image.setImageDrawable(b);status.setVisibility(View.GONE);}});
            }))view.dismiss();
        }

        void refresh(){
            if(data==null)return;
            int n=count(selected), total=selected.length;
            all.setChecked(n==total);
            subtitle.setText(str(R.string.selected_count,n,captures(total)));
            if(!technical)note.setVisibility(View.GONE);
            else{
                note.setVisibility(View.VISIBLE);
                note.setText((n<total?str(R.string.trees_some)
                    :data.failed?str(R.string.trees_failed)
                    :data.route==null?str(R.string.trees_no_route)
                    :data.routeTruncated?str(R.string.trees_prefix,prefix(data))
                    :str(R.string.trees_all))+(data.log==null?"":" "+str(R.string.trees_log)));
            }
            boolean ready=n>0&&!busy;
            export.setEnabled(ready);export.setAlpha(ready?1f:.55f);
            export.setText(busy?str(R.string.preparing_zip):n==0?str(R.string.select_one):str(R.string.export_count,captures(n)));
            if(adapter!=null)adapter.notifyDataSetChanged();
        }

        void confirm(){
            int n=count(selected);
            String message=str(R.string.export_warning);
            if(data.failed)message+="\n\n"+str(R.string.export_partial);
            if(data.hasVideo(selected))message+="\n\n"+str(R.string.export_warning_video);
            if(technical)message+="\n\n"+str(R.string.export_warning_trees)+(data.log==null?"":" "+str(R.string.export_warning_log));
            new AlertDialog.Builder(a).setTitle(str(R.string.export_count_question,captures(n))).setMessage(message)
                .setPositiveButton(R.string.export,(x,y)->build()).setNegativeButton(R.string.review_again,null).show();
        }

        void build(){
            if(busy||data==null||closed)return;
            busy=true;error.setVisibility(View.GONE);tech.setEnabled(false);all.setEnabled(false);progress.setVisibility(View.VISIBLE);refresh();
            boolean[] chosen=selected.clone();boolean withTrees=technical;ExportPlan s=data;File cache=a.getCacheDir();
            if(!submit(()->{
                File out=null;
                try{
                    if(cache.getUsableSpace()<size(zip,s,chosen,withTrees)+MIN_FREE_BYTES)throw new IOException(str(R.string.export_no_space));
                    out=File.createTempFile("export-review-",".zip",cache);
                    write(zip,s,chosen,withTrees,out);
                    File done=out;
                    ui.post(()->{
                        if(closed||a.isFinishing()||a.isDestroyed()){done.delete();return;}
                        dialog.dismiss();cb.ready(done);
                    });
                }catch(Exception e){
                    if(out!=null)out.delete();
                    fail(e instanceof IOException&&e.getMessage()!=null?e.getMessage():str(R.string.export_prepare_failed),false);
                }
            }))busy=false;
        }

        void fail(String message,boolean fatal){
            ui.post(()->{
                if(closed)return;
                busy=false;progress.setVisibility(View.GONE);
                error.setText(message);error.setVisibility(View.VISIBLE);
                if(fatal){subtitle.setText(R.string.cannot_export);export.setText(R.string.close);export.setEnabled(true);export.setAlpha(1f);export.setOnClickListener(v->dialog.dismiss());return;}
                tech.setEnabled(true);all.setEnabled(true);refresh();
            });
        }
    }
}

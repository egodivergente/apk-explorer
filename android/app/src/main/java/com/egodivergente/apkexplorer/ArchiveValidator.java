package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import org.json.*;

/** Checks an exported ZIP before the app trusts it. Never extracts anything to disk. */
public final class ArchiveValidator {
    static final int MAX_ENTRIES=30000, MAX_NAME=200, MAX_STATES=9999, MAX_ROUTE_STEPS=ActionPolicy.MAX_ROUTE_STEPS;
    static final long MAX_ENTRY_BYTES=40L*1024*1024, MAX_VIDEO_BYTES=48L*1024*1024, MAX_TOTAL_BYTES=2000L*1024*1024, MAX_JSON_BYTES=ActionPolicy.MAX_JSON_BYTES;
    /** Where versions up to 1.1.0 cut a long run short: their archives are still valid. */
    static final int LEGACY_ROUTE_STEPS=160;
    static final int AGENT_SCHEMA=2, ROUTE_SCHEMA=1;
    private static final Pattern NAME=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,6}-[a-z0-9-]{1,80}\\.(png|xml|mp4)|screen-[0-9]{4,6}\\.(png|xml|mp4)|agent\\.json|route\\.json|interactions\\.json|(performance|navigation|errors|accessibility|environment|issues)\\.json|exploration\\.json|AUDIT\\.md|REPORT\\.md|index\\.html");
    private static final Pattern PACKAGE=Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Set<String> STATUSES=new HashSet<>(Arrays.asList("finished_partial","finished_complete","stopped","external_boundary","replay_complete","observed","error"));
    private static final Set<String> KINDS=new HashSet<>(Arrays.asList("back","click","restart","scroll"));

    private ArchiveValidator(){}

    static String invalid(){return Txt.t("El archivo no es una sesión válida.","The file is not a valid session.");}

    /** Rejects absolute, traversal, backslash, empty-segment or otherwise unexpected names. */
    static boolean safeName(String name){
        if(name==null||name.isEmpty()||name.length()>MAX_NAME)return false;
        for(int i=0;i<name.length();i++){char c=name.charAt(i);if(c<0x20||c==0x7f||c=='\\'||c==':')return false;}
        if(name.startsWith("/"))return false;
        for(String part:name.split("/",-1))if(part.isEmpty()||part.equals(".")||part.equals(".."))return false;
        return NAME.matcher(name).matches();
    }

    public static JSONObject validate(File file){
        JSONObject r=new JSONObject();
        List<String> errors=new ArrayList<>(), warnings=new ArrayList<>();
        try{
            r.put("ok",false).put("package","").put("app_version","").put("status","").put("mode","").put("schema",0)
                .put("created_at",0L).put("captures",0).put("entries",0).put("has_route",false).put("route_ok",false).put("route_steps",0).put("route_truncated",false);
            check(file,r,errors,warnings);
            r.put("ok",errors.isEmpty()).put("errors",new JSONArray(errors)).put("warnings",new JSONArray(warnings));
        }catch(JSONException e){throw new IllegalStateException(e);}
        return r;
    }

    private static long limitOf(String name){return name.endsWith(".json")?MAX_JSON_BYTES:name.endsWith(".mp4")?MAX_VIDEO_BYTES:MAX_ENTRY_BYTES;}
    private static void check(File file,JSONObject r,List<String> errors,List<String> warnings)throws JSONException{
        if(file==null||!file.isFile()){errors.add(Txt.t("No se encuentra el ZIP.","The ZIP was not found."));return;}
        if(file.length()>MAX_TOTAL_BYTES){errors.add(Txt.t("El ZIP es demasiado grande.","The ZIP is too large."));return;}
        Map<String,byte[]> json=new HashMap<>();
        Set<String> names=new HashSet<>();
        try(ZipFile zip=new ZipFile(file)){
            Set<String> folded=new HashSet<>();
            long total=0;int count=0;
            Enumeration<? extends ZipEntry> all=zip.entries();
            while(all.hasMoreElements()){
                ZipEntry e=all.nextElement();
                if(++count>MAX_ENTRIES){errors.add(Txt.t("El ZIP tiene demasiados archivos.","The ZIP has too many files."));return;}
                String name=e.getName();
                if(e.isDirectory()){errors.add(Txt.t("Carpeta inesperada en el ZIP: ","Unexpected folder in the ZIP: ")+printable(name));continue;}
                if(!safeName(name)){errors.add(Txt.t("Ruta no admitida en el ZIP: ","Path not allowed in the ZIP: ")+printable(name));continue;}
                if(!names.add(name)||!folded.add(name.toLowerCase(Locale.ROOT))){errors.add(Txt.t("Ruta duplicada o ambigua en el ZIP: ","Duplicate or ambiguous path in the ZIP: ")+name);continue;}
                if(e.getSize()>limitOf(name)){errors.add(Txt.t("Archivo demasiado grande: ","File too large: ")+name);continue;}
                long limit=limitOf(name);
                ByteArrayOutputStream keep=name.endsWith(".json")&&!name.equals("exploration.json")?new ByteArrayOutputStream():null;
                CRC32 crc=new CRC32();long n=0;
                try(InputStream in=zip.getInputStream(e)){
                    byte[] b=new byte[8192];int k;
                    while((k=in.read(b))!=-1){
                        n+=k;total+=k;
                        if(n>limit){errors.add(Txt.t("Archivo demasiado grande: ","File too large: ")+name);break;}
                        if(total>MAX_TOTAL_BYTES){errors.add(Txt.t("El contenido del ZIP es demasiado grande.","The contents of the ZIP are too large."));return;}
                        crc.update(b,0,k);if(keep!=null)keep.write(b,0,k);
                    }
                }
                if(n>limit)continue;
                if(e.getCrc()==-1||crc.getValue()!=e.getCrc()){errors.add(Txt.t("CRC incorrecto: ","Damaged file: ")+name);continue;}
                if(e.getSize()!=-1&&e.getSize()!=n){errors.add(Txt.t("Tamaño incorrecto: ","Wrong size: ")+name);continue;}
                if(keep!=null)json.put(name,keep.toByteArray());
            }
            r.put("entries",count);
        }catch(IOException e){errors.add(Txt.t("El ZIP está dañado o no se puede leer.","The ZIP is damaged or cannot be read."));return;}
        if(!errors.isEmpty())return;
        byte[] agentBytes=json.get("agent.json");
        if(agentBytes==null){errors.add(Txt.t("Falta agent.json.","agent.json is missing."));return;}
        JSONObject agent;
        try{agent=new JSONObject(new String(agentBytes,StandardCharsets.UTF_8));}catch(JSONException e){errors.add(Txt.t("agent.json no es válido.","agent.json is not valid."));return;}
        int schema=agent.optInt("schema",0);r.put("schema",schema);
        if(schema!=AGENT_SCHEMA){errors.add(Txt.t("Versión de captura no admitida: ","Capture version not supported: ")+schema);return;}
        String pkg=agent.optString("package","");
        if(!PACKAGE.matcher(pkg).matches()){errors.add(Txt.t("Paquete no válido en agent.json.","Invalid package in agent.json."));return;}
        r.put("package",pkg).put("app_version",agent.optString("app_version","")).put("created_at",agent.optLong("started_at",0));
        String status=agent.optString("status","");r.put("status",status);
        if(!STATUSES.contains(status))errors.add(Txt.t("Estado desconocido en agent.json: ","Unknown status in agent.json: ")+printable(status));
        else if(status.equals("error"))warnings.add(Txt.t("Captura parcial. ","Partial capture. ")+printable(agent.optString("error",Txt.t("sin detalle","no details"))));
        r.put("mode",modeOf(agent));
        if(!(agent.opt("environment") instanceof JSONObject))warnings.add(Txt.t("La captura no indica su entorno.","The capture does not state its environment."));
        JSONArray states=agent.optJSONArray("states");
        if(states==null||states.length()==0){errors.add(Txt.t("La captura no contiene pantallas.","The capture has no screens."));return;}
        if(states.length()>MAX_STATES){errors.add(Txt.t("Demasiadas pantallas en agent.json.","Too many screens in agent.json."));return;}
        boolean truncated=agent.optBoolean("route_truncated");
        JSONObject ran=agent.optJSONObject("route");JSONArray ranSteps=ran==null?null:ran.optJSONArray("steps");
        int stepLimit=truncated?Integer.MAX_VALUE:ranSteps!=null&&ranSteps.length()>0?Math.min(MAX_ROUTE_STEPS,ranSteps.length()):MAX_ROUTE_STEPS;
        Object total=agent.opt("route_total_steps");
        if(total!=null){
            if(!(total instanceof Integer)||(Integer)total<0||(truncated?(Integer)total<=LEGACY_ROUTE_STEPS:(Integer)total>stepLimit)){errors.add(Txt.t("agent.json: total de pasos del recorrido no válido.","agent.json: invalid total of run steps."));return;}
            stepLimit=(Integer)total;r.put("route_total_steps",total);
        }
        Set<String> images=new HashSet<>();
        for(int i=0;i<states.length();i++){
            JSONObject s=states.optJSONObject(i);
            if(s==null){errors.add(Txt.t("Pantalla ","Screen ")+(i+1)+Txt.t(" no válida."," is not valid."));continue;}
            String image=s.optString("image",""),xml=s.optString("xml","");
            if(!image.endsWith(".png")||!names.contains(image)){errors.add(Txt.t("Pantalla ","Screen ")+(i+1)+Txt.t(": falta la imagen.",": the image is missing."));continue;}
            if(!images.add(image))errors.add(Txt.t("Pantalla ","Screen ")+(i+1)+Txt.t(": imagen repetida.",": repeated image."));
            if(!xml.isEmpty()&&(!xml.endsWith(".xml")||!names.contains(xml)))errors.add(Txt.t("Pantalla ","Screen ")+(i+1)+Txt.t(": falta el XML.",": the XML is missing."));
            String video=s.optString("video","");
            if(!video.isEmpty()&&(!video.endsWith(".mp4")||!names.contains(video)))errors.add(Txt.t("Pantalla ","Screen ")+(i+1)+Txt.t(": falta el vídeo.",": the video is missing."));
            Object step=s.opt("route_step");
            if(step!=null&&!(step instanceof Integer&&(Integer)step>=0&&(Integer)step<=stepLimit))errors.add(Txt.t("Pantalla ","Screen ")+(i+1)+Txt.t(": paso de recorrido no válido.",": invalid run step."));
        }
        r.put("captures",states.length());
        byte[] logBytes=json.get(InteractionReport.FILE);
        if(logBytes==null){
            if(agent.has("interactions"))errors.add(Txt.t("Falta interactions.json.","interactions.json is missing."));
        }else{
            JSONObject log;
            try{log=new JSONObject(new String(logBytes,StandardCharsets.UTF_8));}catch(JSONException e){log=null;}
            String bad=log!=null&&!pkg.equals(log.optString("package"))?Txt.t("pertenece a otra app","it belongs to another app"):InteractionReport.problem(log,names);
            JSONObject declared=agent.optJSONObject("interactions");
            if(bad.isEmpty()&&(declared==null||declared.optInt("schema")!=InteractionReport.SCHEMA||!InteractionReport.FILE.equals(declared.optString("file"))||declared.optInt("count",-1)!=log.getJSONArray("interactions").length()))bad=Txt.t("no coincide con agent.json","it does not match agent.json");
            if(bad.isEmpty())r.put("interactions",log.getJSONArray("interactions").length());
            else errors.add(Txt.t("Registro de acciones: ","Action log: ")+bad+".");
        }
        JSONObject audit=agent.optJSONObject("audit");
        Set<String> announced=new HashSet<>();
        JSONArray listed=audit==null?null:audit.optJSONArray("files");
        for(int i=0;listed!=null&&i<listed.length();i++)announced.add(listed.optString(i));
        if(audit!=null&&audit.optInt("schema")!=AuditFiles.SCHEMA)errors.add(Txt.t("Versión de auditoría no admitida.","Audit version not supported."));
        else for(String f:AuditFiles.ALL){
            if(announced.contains(f)!=json.containsKey(f)){errors.add(Txt.t("Auditoría: ","Audit: ")+f+Txt.t(" no coincide con agent.json."," does not match agent.json."));continue;}
            if(!announced.contains(f))continue;
            String bad=AuditFiles.problem(f,AuditFiles.parse(json.get(f)),pkg,names);
            if(!bad.isEmpty())errors.add(Txt.t("Auditoría: ","Audit: ")+f+": "+bad+".");
        }
        if(!announced.isEmpty())r.put("audit",announced.size());
        byte[] routeBytes=json.get("route.json");
        if(routeBytes!=null){
            r.put("has_route",true);
            JSONObject route=validateRoute(new String(routeBytes,StandardCharsets.UTF_8));
            r.put("route_steps",route.optInt("steps"));
            truncated|=route.optBoolean("truncated");
            if(route.optBoolean("ok")){
                if(!route.optString("package").equals(pkg))errors.add(Txt.t("route.json pertenece a otra app.","route.json belongs to another app."));
                else if(status.equals("error"))warnings.add(Txt.t("El recorrido de una captura fallida no se puede repetir.","The run of a failed capture cannot be repeated."));
                else if(truncated)warnings.add(Txt.t("El recorrido está truncado: solo conserva los primeros ","The run is cut short: it only keeps the first ")+route.optInt("steps")+Txt.t(" pasos y no se puede repetir completo."," steps and cannot be repeated whole."));
                else r.put("route_ok",true);
            }else if(!r.getString("mode").equals("observe"))warnings.add(Txt.t("El recorrido no se puede repetir: ","The run cannot be repeated: ")+route.getJSONArray("errors").optString(0));
        }
        r.put("route_truncated",truncated);
    }

    static String modeOf(JSONObject agent){
        String mode=agent.optString("mode","");
        if(mode.equals("observe")||mode.equals("manual"))return "observe";
        return mode.equals("replay")||agent.optBoolean("replay")?"replay":"explore";
    }

    public static JSONObject validateRoute(String text){
        JSONObject r=new JSONObject();
        List<String> errors=new ArrayList<>();
        try{
            r.put("ok",false).put("package","").put("steps",0);
            routeChecks(text,r,errors);
            r.put("ok",errors.isEmpty()).put("errors",new JSONArray(errors));
        }catch(JSONException e){throw new IllegalStateException(e);}
        return r;
    }

    private static void routeChecks(String text,JSONObject r,List<String> errors)throws JSONException{
        if(text==null||text.isEmpty()){errors.add(Txt.t("No hay recorrido.","There is no run."));return;}
        if(text.getBytes(StandardCharsets.UTF_8).length>MAX_JSON_BYTES){errors.add(Txt.t("Recorrido demasiado grande.","The run is too large."));return;}
        JSONObject route;
        try{route=new JSONObject(text);}catch(JSONException e){errors.add(Txt.t("Recorrido no válido.","The run is not valid."));return;}
        if(!(route.opt("schema") instanceof Integer)||route.getInt("schema")!=ROUTE_SCHEMA){errors.add(Txt.t("Versión de recorrido no admitida.","Run version not supported."));return;}
        String mode=route.optString("mode","");
        if(mode.equals("observe")||mode.equals("manual")){errors.add(Txt.t("Una captura manual no se puede repetir.","A manual capture cannot be repeated."));return;}
        String pkg=route.optString("package","");
        if(!PACKAGE.matcher(pkg).matches()){errors.add(Txt.t("Paquete no válido en el recorrido.","Invalid package in the run."));return;}
        r.put("package",pkg);
        JSONArray steps=route.optJSONArray("steps");
        if(steps==null){errors.add(Txt.t("El recorrido no tiene pasos.","The run has no steps."));return;}
        r.put("steps",steps.length());
        if(steps.length()==0){errors.add(Txt.t("El recorrido no tiene pasos.","The run has no steps."));return;}
        if(steps.length()>MAX_ROUTE_STEPS){errors.add(Txt.t("El recorrido supera ","The run is longer than ")+MAX_ROUTE_STEPS+Txt.t(" pasos."," steps."));return;}
        for(int i=0;i<steps.length();i++){
            JSONObject step=steps.optJSONObject(i);
            String kind=step==null?"":step.optString("kind","");
            if(!KINDS.contains(kind)){errors.add(Txt.t("Paso ","Step ")+i+Txt.t(": acción desconocida.",": unknown action."));return;}
            if(kind.equals("click")&&!(step.opt("label") instanceof String&&step.opt("resource_id") instanceof String&&step.opt("class") instanceof String)){errors.add(Txt.t("Paso ","Step ")+i+Txt.t(": selector incompleto.",": incomplete selector."));return;}
        }
        Object marker=route.opt("truncated");
        if(marker!=null&&!Boolean.FALSE.equals(marker)){
            r.put("truncated",true);
            Object total=route.opt("total_steps");
            errors.add(Txt.t("El recorrido está truncado: solo conserva los primeros ","The run is cut short: it only keeps the first ")+steps.length()+(total instanceof Integer?Txt.t(" de "," of ")+total:"")+Txt.t(" pasos y no se puede repetir completo."," steps and cannot be repeated whole."));
        }
    }

    private static String printable(String s){
        StringBuilder b=new StringBuilder();
        for(int i=0;i<s.length()&&b.length()<80;i++){char c=s.charAt(i);b.append(c<0x20||c==0x7f?'?':c);}
        return b.toString();
    }
}

package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import org.json.*;

/** Checks an exported ZIP before the app trusts it. Never extracts anything to disk. */
public final class ArchiveValidator {
    static final int MAX_ENTRIES=4000, MAX_NAME=200, MAX_STATES=1000, MAX_ROUTE_STEPS=ActionPolicy.MAX_ROUTE_STEPS;
    static final long MAX_ENTRY_BYTES=20L*1024*1024, MAX_TOTAL_BYTES=200L*1024*1024, MAX_JSON_BYTES=ActionPolicy.MAX_JSON_BYTES;
    static final int AGENT_SCHEMA=2, ROUTE_SCHEMA=1;
    private static final Pattern NAME=Pattern.compile("screens/[a-z0-9-]{1,64}/[0-9]{3,5}-[a-z0-9-]{1,80}\\.(png|xml)|screen-[0-9]{4}\\.(png|xml)|agent\\.json|route\\.json|exploration\\.json|AUDIT\\.md|REPORT\\.md|index\\.html");
    private static final Pattern PACKAGE=Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Set<String> STATUSES=new HashSet<>(Arrays.asList("finished_partial","finished_complete","stopped","external_boundary","replay_complete","observed","error"));
    private static final Set<String> KINDS=new HashSet<>(Arrays.asList("back","click","restart","scroll"));

    private ArchiveValidator(){}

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

    private static void check(File file,JSONObject r,List<String> errors,List<String> warnings)throws JSONException{
        if(file==null||!file.isFile()){errors.add("No se encuentra el ZIP.");return;}
        if(file.length()>MAX_TOTAL_BYTES){errors.add("El ZIP es demasiado grande.");return;}
        Map<String,byte[]> json=new HashMap<>();
        Set<String> names=new HashSet<>();
        try(ZipFile zip=new ZipFile(file)){
            Set<String> folded=new HashSet<>();
            long total=0;int count=0;
            Enumeration<? extends ZipEntry> all=zip.entries();
            while(all.hasMoreElements()){
                ZipEntry e=all.nextElement();
                if(++count>MAX_ENTRIES){errors.add("El ZIP tiene demasiados archivos.");return;}
                String name=e.getName();
                if(e.isDirectory()){errors.add("Carpeta inesperada en el ZIP: "+printable(name));continue;}
                if(!safeName(name)){errors.add("Ruta no admitida en el ZIP: "+printable(name));continue;}
                if(!names.add(name)||!folded.add(name.toLowerCase(Locale.ROOT))){errors.add("Ruta duplicada o ambigua en el ZIP: "+name);continue;}
                if(e.getSize()>MAX_ENTRY_BYTES){errors.add("Archivo demasiado grande: "+name);continue;}
                long limit=name.endsWith(".json")?MAX_JSON_BYTES:MAX_ENTRY_BYTES;
                ByteArrayOutputStream keep=name.endsWith(".json")&&!name.equals("exploration.json")?new ByteArrayOutputStream():null;
                CRC32 crc=new CRC32();long n=0;
                try(InputStream in=zip.getInputStream(e)){
                    byte[] b=new byte[8192];int k;
                    while((k=in.read(b))!=-1){
                        n+=k;total+=k;
                        if(n>limit){errors.add("Archivo demasiado grande: "+name);break;}
                        if(total>MAX_TOTAL_BYTES){errors.add("El contenido del ZIP es demasiado grande.");return;}
                        crc.update(b,0,k);if(keep!=null)keep.write(b,0,k);
                    }
                }
                if(n>limit)continue;
                if(e.getCrc()==-1||crc.getValue()!=e.getCrc()){errors.add("CRC incorrecto: "+name);continue;}
                if(e.getSize()!=-1&&e.getSize()!=n){errors.add("Tamaño incorrecto: "+name);continue;}
                if(keep!=null)json.put(name,keep.toByteArray());
            }
            r.put("entries",count);
        }catch(IOException e){errors.add("El ZIP está dañado o no se puede leer.");return;}
        if(!errors.isEmpty())return;
        byte[] agentBytes=json.get("agent.json");
        if(agentBytes==null){errors.add("Falta agent.json.");return;}
        JSONObject agent;
        try{agent=new JSONObject(new String(agentBytes,StandardCharsets.UTF_8));}catch(JSONException e){errors.add("agent.json no es válido.");return;}
        int schema=agent.optInt("schema",0);r.put("schema",schema);
        if(schema!=AGENT_SCHEMA){errors.add("Versión de captura no admitida: "+schema);return;}
        String pkg=agent.optString("package","");
        if(!PACKAGE.matcher(pkg).matches()){errors.add("Paquete no válido en agent.json.");return;}
        r.put("package",pkg).put("app_version",agent.optString("app_version","")).put("created_at",agent.optLong("started_at",0));
        String status=agent.optString("status","");r.put("status",status);
        if(!STATUSES.contains(status))errors.add("Estado desconocido en agent.json: "+printable(status));
        else if(status.equals("error"))warnings.add("La captura terminó con error; evidencia parcial: "+printable(agent.optString("error","sin detalle")));
        r.put("mode",modeOf(agent));
        if(!(agent.opt("environment") instanceof JSONObject))warnings.add("La captura no indica su entorno.");
        JSONArray states=agent.optJSONArray("states");
        if(states==null||states.length()==0){errors.add("La captura no contiene pantallas.");return;}
        if(states.length()>MAX_STATES){errors.add("Demasiadas pantallas en agent.json.");return;}
        boolean truncated=agent.optBoolean("route_truncated");
        int stepLimit=truncated?Integer.MAX_VALUE:MAX_ROUTE_STEPS;
        Object total=agent.opt("route_total_steps");
        if(total!=null){
            if(!(total instanceof Integer)||(Integer)total<0||((Integer)total>MAX_ROUTE_STEPS)!=truncated){errors.add("agent.json: total de pasos del recorrido no válido.");return;}
            stepLimit=(Integer)total;r.put("route_total_steps",total);
        }
        Set<String> images=new HashSet<>();
        for(int i=0;i<states.length();i++){
            JSONObject s=states.optJSONObject(i);
            if(s==null){errors.add("Pantalla "+(i+1)+" no válida.");continue;}
            String image=s.optString("image",""),xml=s.optString("xml","");
            if(!image.endsWith(".png")||!names.contains(image)){errors.add("Pantalla "+(i+1)+": falta la imagen.");continue;}
            if(!images.add(image))errors.add("Pantalla "+(i+1)+": imagen repetida.");
            if(!xml.isEmpty()&&(!xml.endsWith(".xml")||!names.contains(xml)))errors.add("Pantalla "+(i+1)+": falta el XML.");
            Object step=s.opt("route_step");
            if(step!=null&&!(step instanceof Integer&&(Integer)step>=0&&(Integer)step<=stepLimit))errors.add("Pantalla "+(i+1)+": paso de recorrido no válido.");
        }
        r.put("captures",states.length());
        byte[] routeBytes=json.get("route.json");
        if(routeBytes!=null){
            r.put("has_route",true);
            JSONObject route=validateRoute(new String(routeBytes,StandardCharsets.UTF_8));
            r.put("route_steps",route.optInt("steps"));
            truncated|=route.optBoolean("truncated");
            if(route.optBoolean("ok")){
                if(!route.optString("package").equals(pkg))errors.add("route.json pertenece a otra app.");
                else if(status.equals("error"))warnings.add("El recorrido de una captura fallida no se puede repetir.");
                else if(truncated)warnings.add("El recorrido está truncado: solo conserva los primeros "+route.optInt("steps")+" pasos y no se puede repetir completo.");
                else r.put("route_ok",true);
            }else if(!r.getString("mode").equals("observe"))warnings.add("El recorrido no se puede repetir: "+route.getJSONArray("errors").optString(0));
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
        if(text==null||text.isEmpty()){errors.add("No hay recorrido.");return;}
        if(text.getBytes(StandardCharsets.UTF_8).length>MAX_JSON_BYTES){errors.add("Recorrido demasiado grande.");return;}
        JSONObject route;
        try{route=new JSONObject(text);}catch(JSONException e){errors.add("Recorrido no válido.");return;}
        if(!(route.opt("schema") instanceof Integer)||route.getInt("schema")!=ROUTE_SCHEMA){errors.add("Versión de recorrido no admitida.");return;}
        String mode=route.optString("mode","");
        if(mode.equals("observe")||mode.equals("manual")){errors.add("Una captura manual no se puede repetir.");return;}
        String pkg=route.optString("package","");
        if(!PACKAGE.matcher(pkg).matches()){errors.add("Paquete no válido en el recorrido.");return;}
        r.put("package",pkg);
        JSONArray steps=route.optJSONArray("steps");
        if(steps==null){errors.add("El recorrido no tiene pasos.");return;}
        r.put("steps",steps.length());
        if(steps.length()==0){errors.add("El recorrido no tiene pasos.");return;}
        if(steps.length()>MAX_ROUTE_STEPS){errors.add("El recorrido supera "+MAX_ROUTE_STEPS+" pasos.");return;}
        for(int i=0;i<steps.length();i++){
            JSONObject step=steps.optJSONObject(i);
            String kind=step==null?"":step.optString("kind","");
            if(!KINDS.contains(kind)){errors.add("Paso "+i+": acción desconocida.");return;}
            if(kind.equals("click")&&!(step.opt("label") instanceof String&&step.opt("resource_id") instanceof String&&step.opt("class") instanceof String)){errors.add("Paso "+i+": selector incompleto.");return;}
        }
        Object marker=route.opt("truncated");
        if(marker!=null&&!Boolean.FALSE.equals(marker)){
            r.put("truncated",true);
            Object total=route.opt("total_steps");
            errors.add("El recorrido está truncado: solo conserva los primeros "+steps.length()+(total instanceof Integer?" de "+total:"")+" pasos y no se puede repetir completo.");
        }
    }

    private static String printable(String s){
        StringBuilder b=new StringBuilder();
        for(int i=0;i<s.length()&&b.length()<80;i++){char c=s.charAt(i);b.append(c<0x20||c==0x7f?'?':c);}
        return b.toString();
    }
}

package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

/** Validated archives kept side by side under filesDir/sessions; a failed import never touches an existing one. */
public final class SessionStore {
    public static final class Session {
        public final String id, pkg, version, status, mode;
        public final File file;
        public final int captures;
        public final long createdAt;
        public final boolean hasRoute, reference;
        Session(String id,File file,JSONObject report,boolean reference){
            this.id=id;this.file=file;this.reference=reference;
            pkg=report.optString("package");version=report.optString("app_version");status=report.optString("status");mode=report.optString("mode");
            captures=report.optInt("captures");hasRoute=report.optBoolean("route_ok");
            long started=report.optLong("created_at");createdAt=started>0?started:file.lastModified();
        }
    }

    /** Bump when ArchiveValidator rules change so cached verdicts are recomputed. */
    static final int INDEX_VERSION=4;
    static final long MIN_FREE_BYTES=50L*1024*1024;
    static final long MAX_IMPORT_BYTES=ArchiveValidator.MAX_TOTAL_BYTES;
    private static final Pattern ID=Pattern.compile("[0-9]{8}-[0-9]{9}-[0-9a-z]{1,8}");
    private static final String[] LEGACY={"inspection.zip","baseline.zip"};
    private final File filesDir, dir;
    private final Map<String,JSONObject> reports=new HashMap<>();

    private static final Map<String,SessionStore> SHARED=new HashMap<>();

    /** One instance per folder, so the activity and the capture service share the same lock and index files. */
    public static synchronized SessionStore forFiles(File filesDir){
        String key;
        try{key=filesDir.getCanonicalPath();}catch(IOException e){key=filesDir.getAbsolutePath();}
        return SHARED.computeIfAbsent(key,k->new SessionStore(filesDir));
    }

    SessionStore(File filesDir){this.filesDir=filesDir;dir=new File(filesDir,"sessions");}

    private void ensureDir()throws IOException{if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException(Txt.t("No se pudo crear la carpeta de sesiones.","The sessions folder couldn't be created."));}

    public synchronized File importArchive(InputStream in)throws IOException{
        ensureDir();
        File tmp=File.createTempFile("import-",".tmp",dir);
        try{
            try(OutputStream out=new FileOutputStream(tmp)){
                byte[] b=new byte[65536];int n;long total=0,checked=0;
                while((n=in.read(b))!=-1){
                    total+=n;
                    if(total>checked){checked=total+16L*1024*1024;if(dir.getUsableSpace()<MIN_FREE_BYTES)throw new IOException(Txt.t("No queda espacio en el móvil para guardar esta sesión. Libera espacio y vuelve a probar.","There is no space left on the phone to save this session. Free some up and try again."));}
                    if(total>MAX_IMPORT_BYTES)throw new IOException(Txt.t("El archivo es demasiado grande.","The file is too large."));
                    out.write(b,0,n);
                }
            }
            return publish(tmp);
        }finally{if(tmp.exists())tmp.delete();}
    }

    private File publish(File tmp)throws IOException{
        JSONObject report=ArchiveValidator.validate(tmp);
        if(!report.optBoolean("ok"))throw new IOException(report.optJSONArray("errors").optString(0,ArchiveValidator.invalid()));
        String id=newId();
        File target=new File(dir,id+".zip");
        Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
        remember(id,target,report);
        return target;
    }

    private String newId(){
        String stamp=new SimpleDateFormat("yyyyMMdd-HHmmssSSS",Locale.ROOT).format(new Date());
        for(int i=0;;i++){String id=stamp+"-"+Integer.toString(i,36);if(!new File(dir,id+".zip").exists())return id;}
    }

    /** Copies inspection.zip and baseline.zip from 0.4 into the store once; the originals are left untouched. */
    public synchronized void migrateLegacy()throws IOException{
        ensureDir();
        File marks=new File(dir,"legacy.json");
        JSONObject done=readJson(marks);
        for(String name:LEGACY){
            File legacy=new File(filesDir,name);
            if(!legacy.isFile())continue;
            String stamp=legacy.length()+":"+legacy.lastModified();
            JSONObject mark=done.optJSONObject(name);
            if(mark!=null&&stamp.equals(mark.optString("stamp")))continue;
            File imported=null;String error="";
            try(InputStream in=new FileInputStream(legacy)){imported=importArchive(in);}catch(IOException e){error=e.getMessage()==null?"":e.getMessage();}
            try{
                done.put(name,new JSONObject().put("stamp",stamp).put("id",imported==null?"":idOf(imported)).put("error",error));
            }catch(JSONException e){throw new IOException(e);}
            writeJson(marks,done);
            if(imported!=null&&name.equals("baseline.zip")&&reference()==null)setReference(imported);
        }
    }

    public synchronized List<Session> list(){
        List<Session> out=new ArrayList<>();
        File[] files=dir.listFiles();
        if(files==null)return out;
        String ref=referenceId();
        for(File f:files){
            String id=idOf(f);
            if(id==null)continue;
            JSONObject report=report(id,f);
            if(report.optBoolean("ok"))out.add(new Session(id,f,report,id.equals(ref)));
        }
        out.sort((a,b)->{int c=Long.compare(b.createdAt,a.createdAt);return c!=0?c:b.id.compareTo(a.id);});
        return out;
    }

    public synchronized Session session(File file){
        String id=idOf(file);
        if(id==null)return null;
        for(Session s:list())if(s.id.equals(id))return s;
        return null;
    }

    /** No saved session of the same app and kind is newer: its working copy is the one still in use. */
    public synchronized boolean latestOfKind(Session x){
        for(Session o:list())if(o.pkg.equals(x.pkg)&&o.mode.equals(x.mode)&&o.createdAt>x.createdAt)return false;
        return true;
    }

    /** The manual session of that app that started at that moment is already here. */
    public synchronized boolean hasManual(String pkg,long started){
        for(Session o:list())if(o.pkg.equals(pkg)&&o.mode.equals("observe")&&o.createdAt==started)return true;
        return false;
    }

    public synchronized File latest(){List<Session> all=list();return all.isEmpty()?null:all.get(0).file;}

    public synchronized File byId(String id){
        if(id==null||!ID.matcher(id).matches())return null;
        File f=new File(dir,id+".zip");
        return f.isFile()&&report(id,f).optBoolean("ok")?f:null;
    }

    public synchronized File reference(){return byId(referenceId());}

    public synchronized void setReference(File file)throws IOException{
        String id=idOf(file);
        if(id==null||byId(id)==null)throw new IOException(Txt.t("La referencia tiene que ser una sesión guardada.","The reference has to be a saved session."));
        try{writeJson(new File(dir,"reference.json"),new JSONObject().put("id",id));}catch(JSONException e){throw new IOException(e);}
    }

    public synchronized void delete(File file)throws IOException{
        String id=idOf(file);
        if(id==null)throw new IOException(Txt.t("Solo se pueden borrar sesiones guardadas.","Only saved sessions can be deleted."));
        File target=new File(dir,id+".zip");
        if(id.equals(referenceId())&&!new File(dir,"reference.json").delete())throw new IOException(Txt.t("No se pudo quitar la referencia.","The reference couldn't be removed."));
        if(target.exists()&&!target.delete())throw new IOException(Txt.t("No se pudo borrar la sesión.","The session couldn't be deleted."));
        loadIndex();reports.remove(id);
        try{JSONObject index=new JSONObject();for(Map.Entry<String,JSONObject> e:reports.entrySet())index.put(e.getKey(),e.getValue());writeJson(new File(dir,"index.json"),index);}catch(Exception ignored){}
    }

    /** Deletes every session, the reference, the index and the 0.4 originals; fails if anything is left behind. */
    public synchronized void wipe()throws IOException{
        reports.clear();indexLoaded=true;
        boolean clean=true;
        File[] files=dir.listFiles();
        if(files!=null)for(File f:files)clean&=f.delete();
        for(String name:LEGACY){File f=new File(filesDir,name);clean&=!f.exists()||f.delete();}
        if(!clean)throw new IOException(Txt.t("No se pudo borrar todo. Vuelve a intentarlo.","Not everything could be deleted. Try again."));
    }

    /** Id of a file that lives directly in this store, or null. */
    String idOf(File file){
        if(file==null)return null;
        try{
            File canonical=file.getCanonicalFile();
            if(!dir.getCanonicalFile().equals(canonical.getParentFile()))return null;
            String name=canonical.getName();
            if(!name.endsWith(".zip"))return null;
            String id=name.substring(0,name.length()-4);
            return ID.matcher(id).matches()?id:null;
        }catch(IOException e){return null;}
    }

    private String referenceId(){return readJson(new File(dir,"reference.json")).optString("id","");}

    /** Validation is expensive: results persist in sessions/index.json keyed by length and mtime. */
    private JSONObject report(String id,File f){
        loadIndex();
        JSONObject cached=reports.get(id);
        if(cached!=null&&cached.optInt("_v")==INDEX_VERSION&&cached.optLong("_length")==f.length()&&cached.optLong("_modified")==f.lastModified())return cached;
        JSONObject r=ArchiveValidator.validate(f);
        remember(id,f,r);
        return r;
    }

    private void remember(String id,File f,JSONObject r){
        loadIndex();
        try{r.put("_v",INDEX_VERSION).put("_length",f.length()).put("_modified",f.lastModified());}catch(JSONException ignored){}
        reports.put(id,r);
        try{
            JSONObject index=new JSONObject();
            for(Map.Entry<String,JSONObject> e:reports.entrySet())if(new File(dir,e.getKey()+".zip").isFile())index.put(e.getKey(),e.getValue());
            ensureDir();writeJson(new File(dir,"index.json"),index);
        }catch(Exception ignored){}
    }

    private boolean indexLoaded;
    private void loadIndex(){
        if(indexLoaded)return;
        indexLoaded=true;
        File f=new File(dir,"index.json");
        if(!f.isFile()||f.length()>20L*1024*1024)return;
        try{
            JSONObject index=new JSONObject(new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
            for(Iterator<String> it=index.keys();it.hasNext();){String id=it.next();JSONObject r=index.optJSONObject(id);if(r!=null&&ID.matcher(id).matches())reports.putIfAbsent(id,r);}
        }catch(Exception ignored){}
    }

    private static JSONObject readJson(File f){
        if(!f.isFile()||f.length()>100000)return new JSONObject();
        try{return new JSONObject(new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));}catch(Exception e){return new JSONObject();}
    }

    private void writeJson(File f,JSONObject value)throws IOException{
        File tmp=new File(dir,f.getName()+".tmp");
        Files.write(tmp.toPath(),value.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(),f.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
}

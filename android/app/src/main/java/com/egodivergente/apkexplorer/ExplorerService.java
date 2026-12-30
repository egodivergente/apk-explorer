package com.egodivergente.apkexplorer;
import android.content.Context;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** Privileged Shizuku user service, never exported as an Android component. */
public final class ExplorerService extends IExplorer.Stub {
    private final Context context;
    /** Read without the monitor by capture() and statusData(): a capture may wait for seconds and must never hold up stop(). */
    private volatile Engine engine;
    public ExplorerService(Context context) { this.context=context; }
    private static boolean validRequest(String pkg,int max){return ActionPolicy.validPackage(pkg) && max>=1;}
    private static String alreadyRunning(){return Txt.t("Ya hay una sesión en marcha.","A session is already running.");}
    private static String invalidRequest(){return Txt.t("No se puede explorar esa app.","That app can't be explored.");}
    private static String noSession(){return Txt.t("Sin sesión","No session");}
    private boolean busy(){Engine e=engine;return e!=null && e.running;}
    public synchronized String start(String pkg,int max) {
        if(busy()) return alreadyRunning();
        if(!validRequest(pkg,max)) return invalidRequest();
        engine=new Engine(context,pkg,max);
        new Thread(engine,"explorer-worker").start();
        return Txt.t("Explorando en una pantalla virtual. Puedes usar otra app.","Exploring on a virtual screen. You can use another app.");
    }
    public synchronized String resume(String pkg,int max) {
        if(busy()) return alreadyRunning();
        if(!validRequest(pkg,max)) return invalidRequest();
        engine=new Engine(context,pkg,max,true);
        new Thread(engine,"explorer-resume").start();
        return Txt.t("Seguimos donde se quedó, en una pantalla virtual.","Picking up where it left off, on a virtual screen.");
    }
    public synchronized String startObserve(String pkg) {
        if(busy()) return alreadyRunning();
        if(!ActionPolicy.validPackage(pkg)) return invalidRequest();
        engine=Engine.observe(context,pkg);
        new Thread(engine,"explorer-observe").start();
        return Txt.t("Abre la app y pulsa Capturar en cada pantalla.","Open the app and tap Capture on each screen.");
    }
    /** What an audit of an app could measure on this phone. Only asks: nothing is opened or changed. */
    public String capabilities(String pkg) {
        if(!ActionPolicy.validPackage(pkg)) return "[]";
        return AuditProbe.capabilities(pkg,Engine.READER,android.os.Build.VERSION.SDK_INT).toString();
    }
    /** "" when it has started, or why it has not. @param request see AuditRequest */
    public synchronized String startAudit(String request) {
        if(busy()) return alreadyRunning();
        try {
            engine=Engine.audit(context,AuditRequest.parse(request));
            new Thread(engine,"explorer-audit").start();
            return "";
        }catch(Exception e){return e.getMessage()==null?invalidRequest():e.getMessage();}
    }
    public String capture() {
        Engine e=engine;
        return e==null ? Engine.refused(Txt.t("no hay ninguna sesión en marcha","no session is running")) : e.requestCapture();
    }
    /** Answers when it is saved, up to a few minutes later: never on a thread anyone else is waiting for. */
    public String captureLong() {
        Engine e=engine;
        return e==null ? Engine.refused(Txt.t("no hay ninguna sesión en marcha","no session is running")) : e.requestLong();
    }
    public void endLong() { Engine e=engine; if(e!=null)e.endLong(); }
    public String watch() { Engine e=engine; return e==null ? "{}" : e.watch(); }
    public ParcelFileDescriptor receiveVideo(String about) { Engine e=engine; return e==null ? null : e.receiveVideo(about); }
    public String videoResult() { Engine e=engine; return e==null ? Engine.refused(Txt.t("no hay ninguna sesión en marcha","no session is running")) : e.videoResult(); }
    /** "paquete|resumen|capturas|máximo" of the latest unfinished audit, or "". */
    public synchronized String resumable() {
        if(busy()) return "";
        String pkg=Engine.lastResumablePackage();
        return pkg.isEmpty() ? "" : pkg+"|"+Engine.resumable(pkg);
    }
    /** "package|when it started|captures" of the latest manual session that never got to the app, or "". */
    public synchronized String recoverable() { return busy() ? "" : Engine.recoverable(new File(Engine.ROOT)); }
    /** Makes that session the current one, ended, so exportZip() gives it. "" or why it cannot be done. */
    public synchronized String recover(String pkg,long started) {
        if(busy()) return alreadyRunning();
        // The engine that made it may still be closing it, or an agent may be running another one.
        try(EngineLock free=EngineLock.tryAcquire(new File(EngineLock.PATH))) { if(free==null) return Txt.t("Otra sesión se está cerrando o sigue en marcha. Inténtalo en unos segundos.","Another session is closing or still running. Try again in a few seconds."); engine=Engine.recover(context,new File(Engine.ROOT),pkg,started); return ""; }
        catch(Exception e){return Txt.t("No se pudo recuperar la sesión: ","The session couldn't be recovered: ")+e.getMessage();}
    }
    /** The app has saved that manual session: it is not offered again. */
    public synchronized void kept(String pkg,long started) { Engine.kept(new File(Engine.ROOT),pkg,started); }
    public String status() { Engine e=engine; return e==null ? noSession() : e.status; }
    public String statusData() {
        Engine e=engine;
        if(e!=null) return e.statusData().toString();
        return AuditReport.statusJson("","idle","","",noSession(),0,0,0,"","").toString();
    }
    public synchronized String replay(String plan) {
        if(busy())return alreadyRunning();
        try {
            String pkg=ActionPolicy.parsePlan(plan,null).getString("package");
            engine=new Engine(context,pkg,plan);
            new Thread(engine,"explorer-replay").start();
            return Txt.t("Repitiendo el recorrido guardado…","Repeating the saved run…");
        }catch(Exception e){return Txt.t("No se puede repetir: ","It can't be repeated: ")+e.getMessage();}
    }
    public void stop() { Engine e=engine; if(e!=null) e.halt(); }
    /** Reliable pipe: if writing fails the reader gets an error on close instead of a silently truncated ZIP. */
    public ParcelFileDescriptor exportZip() {
        Engine e=engine;
        if(e==null || e.running) return null;
        try {
            ParcelFileDescriptor[] pipe=ParcelFileDescriptor.createReliablePipe();
            new Thread(()->{
                ParcelFileDescriptor sink=pipe[1];
                try{
                    OutputStream out=new FileOutputStream(sink.getFileDescriptor());
                    e.writeZip(out);out.flush();sink.close();
                }catch(Exception ex){try{sink.closeWithError(Txt.t("No se pudo guardar la sesión: ","The session couldn't be saved: ")+ex.getMessage());}catch(IOException ignored){}}
            },"export").start();
            return pipe[0];
        }catch(Exception ex){return null;}
    }
    public void language(String tag){Txt.use(tag);}
    /** Removes the engine's working copies; refused while a session is running. */
    public synchronized boolean clear(){if(busy())return false;engine=null;return Engine.clearAll();}
    /** Removes the working copy of one deleted session. A run in progress keeps its folder: what was there before is already set aside. */
    public synchronized boolean forget(String pkg,String mode,boolean latest){
        Engine e=engine;boolean mine=e!=null&&e.belongsTo(pkg,mode),inUse=mine&&e.running;
        if(mine&&latest&&!inUse)engine=null;
        return Engine.forget(new File(Engine.ROOT),pkg,mode,latest&&!inUse);
    }
    public void destroy() { stop(); new Thread(()->{try{Thread.sleep(3000);}catch(Exception ignored){} System.exit(0);}).start(); }
}

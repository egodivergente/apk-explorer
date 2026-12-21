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
    private static boolean validRequest(String pkg,int max){return ActionPolicy.validPackage(pkg) && max>=1 && max<=20;}
    private boolean busy(){Engine e=engine;return e!=null && e.running;}
    public synchronized String start(String pkg,int max) {
        if(busy()) return "Ya hay una exploración en curso.";
        if(!validRequest(pkg,max)) return "Parámetros inválidos.";
        engine=new Engine(context,pkg,max);
        new Thread(engine,"explorer-worker").start();
        return "Explorando en pantalla virtual. Puedes usar otra app.";
    }
    public synchronized String resume(String pkg,int max) {
        if(busy()) return "Ya hay una exploración en curso.";
        if(!validRequest(pkg,max)) return "Parámetros inválidos.";
        engine=new Engine(context,pkg,max,true);
        new Thread(engine,"explorer-resume").start();
        return "Explorando en pantalla virtual (auditoría reanudada).";
    }
    public synchronized String startObserve(String pkg,int max) {
        if(busy()) return "Ya hay una exploración en curso.";
        if(!validRequest(pkg,max)) return "Parámetros inválidos.";
        engine=Engine.observe(context,pkg,max);
        new Thread(engine,"explorer-observe").start();
        return "Observando "+pkg+". Abre la app en tu pantalla y pulsa Capturar en cada pantalla.";
    }
    public String capture() {
        Engine e=engine;
        return e==null ? "No capturada: no hay observación en curso" : e.requestCapture();
    }
    /** "paquete|resumen" of the latest unfinished audit, or "". */
    public synchronized String resumable() {
        if(busy()) return "";
        String pkg=Engine.lastResumablePackage();
        return pkg.isEmpty() ? "" : pkg+"|"+Engine.resumable(pkg);
    }
    public String status() { Engine e=engine; return e==null ? "Sin sesión" : e.status; }
    public String statusData() {
        Engine e=engine;
        if(e!=null) return e.statusData().toString();
        return AuditReport.statusJson("","idle","","","Sin sesión",0,0,0,"","").toString();
    }
    public synchronized String replay(String plan) {
        if(busy())return "Ya hay una exploración en curso.";
        try {
            String pkg=ActionPolicy.parsePlan(plan,null).getString("package");
            engine=new Engine(context,pkg,20,plan);
            new Thread(engine,"explorer-replay").start();
            return "Repitiendo recorrido guardado…";
        }catch(Exception e){return "No se puede repetir: "+e.getMessage();}
    }
    public void stop() { Engine e=engine; if(e!=null) e.stop=true; }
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
                }catch(Exception ex){try{sink.closeWithError("Exportación fallida: "+ex.getMessage());}catch(IOException ignored){}}
            },"export").start();
            return pipe[0];
        }catch(Exception ex){return null;}
    }
    public void destroy() { stop(); new Thread(()->{try{Thread.sleep(3000);}catch(Exception ignored){} System.exit(0);}).start(); }
}

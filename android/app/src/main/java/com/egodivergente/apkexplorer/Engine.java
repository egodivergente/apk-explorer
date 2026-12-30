package com.egodivergente.apkexplorer;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.Xml;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.*;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;
import org.json.*;
import org.xmlpull.v1.XmlSerializer;

/**
 * Device side of the explorer. It owns the virtual display and the accessibility connection,
 * waits for the UI to settle, captures only screens that bring new information and writes
 * every step to disk so an interrupted audit can be resumed. All decisions come from
 * {@link ExplorationModel}.
 *
 * Observe mode never creates a display and never acts: it watches the physical display and only
 * captures the audited app's windows when the person asks for it. The one exception to never acting is a long capture, asked
 * for as such: it drags the content of that app upwards, and nothing else. What the person does in the app is only learnt
 * from the events that app reports to this same connection; no touch is ever intercepted.
 */
public final class Engine implements Runnable {
    public volatile boolean running=true, stop=false;
    public volatile String status=Txt.t("Preparando pantalla virtual…","Preparing the virtual display…");
    /** Frame of every capture, hierarchy and threshold; the virtual display is drawn at the density of the main one. */
    static final int W=720, H=1600, DPI=320;
    static final long CAPTURE_WAIT_MS=6000, CAPTURE_ANSWER_MS=20000, VANISH_MS=700;
    static final long SETTLE_MAX_MS=7000, SETTLE_LOADING_MS=6500;
    static final int MAX_EXITS=5;
    /** Repeating a route has a known length: this much per step, and never less than the first figure. */
    static final long REPLAY_MS=8*60*1000L, REPLAY_STEP_MS=20000L;
    /** There is no fixed size for a session: it ends where the phone, or the archive the app can open again, does. */
    static final long FREE_RESERVE=200L*1024*1024, SESSION_BYTES=ArchiveValidator.MAX_TOTAL_BYTES-64L*1024*1024;
    static final long LONG_ANSWER_MS=200000, LONG_MS=150000, STEP_SETTLE_MS=3500;
    static final int LONG_BYTES=14*1024*1024, LONG_ROWS=20000, LONG_STEPS=60, LONG_TREE=2*1024*1024;
    static final String ROOT="/data/local/tmp/apk-explorer";
    /** Working folders of one-shot runs started from a computer with {@link #main}. */
    static final String PC_ROOT="/data/local/tmp/apk-explorer-pc";
    /** Internal markers, never shown as they are. */
    private static final String NO_WINDOWS="\u0000no-windows", ON_TOP="\u0000on-top:";
    private static final String REFUSED_ES="No capturada: ", REFUSED_EN="Not captured: ";
    private static final String CAPTURED_ES="Capturada ", CAPTURED_EN="Captured ";

    private final Context context;
    private final String pkg;
    /** Captures to keep at most in the whole session, resumed or not; 0 in manual sessions, which have no maximum. */
    private final int limit;
    private final boolean resume;
    private boolean observe;
    private final String sessionId;
    private volatile String state="preparing", lastCapture="";
    private int screenW=W, screenH=H, captureRequests, captureRejected;
    private RenderFrame frame=RenderFrame.of(W,H,DPI,DPI);
    /** Copies of the model counters for binder threads: the model itself is only touched by the engine thread. */
    private volatile int shownCaptures, shownActions;
    private final Map<String,JSONObject> captureMeta=new LinkedHashMap<>();
    private final Object captureLock=new Object();
    private CaptureRequest pendingCapture;
    private boolean captureClosed;
    /** A long capture is under way: the control that stops it may be on screen, at the top. */
    private boolean stopControl;
    private int scrolls;
    private File dir;
    private final JSONObject report=new JSONObject();
    private JSONArray route=new JSONArray();
    private final Map<String,Integer> captureStep=new LinkedHashMap<>();
    private ExplorationModel model=new ExplorationModel();
    private JSONObject replay;
    private final List<JSONObject> replayStates=new ArrayList<>();
    private UiAutomation ui;
    private VirtualDisplay display;
    private android.os.PowerManager.WakeLock awake;
    private HandlerThread thread;
    private ImageReader reader;
    private int displayId=-1;
    private long diskBytes, startedAt, elapsedBefore;
    /** Rebuilt from its folder after the engine that made it was gone: its clock stays where that one left it. */
    private boolean recovered;
    /** The working folder is this session's. Until then it may hold another one that must not be written over. */
    private boolean ownsFolder;
    private double settleTotal, settleMax; private int settleCount;
    private String component="", resultReason="";
    /** What was done in the app and what was seen next (interactions.json). */
    private InteractionLog log=new InteractionLog(false);
    /** Held while looking at the app and during a whole capture, so neither spoils the other. */
    private final Object lookLock=new Object(), looksWake=new Object();
    private Thread looks;
    private volatile boolean looksOver;
    /** Events received whose control is still being read. */
    private int arriving;
    private volatile long watchedAt=Long.MIN_VALUE/2;
    private final Map<String,byte[]> replayFiles=new LinkedHashMap<>();
    /** Held from the start of run() until just before running turns false, so a new session never sees a stale holder. */
    private EngineLock lock;
    /** A full audit measures the app while it runs and studies what was captured once it has ended. */
    private boolean audit;
    private int rounds=1;
    private String scenario="normal";
    private AuditProbe probe;
    private volatile boolean analyzing, hurry;
    private final Map<String,JSONObject> auditFiles=new LinkedHashMap<>();

    private static final class Obs {
        List<UiNode> nodes=new ArrayList<>(), top=new ArrayList<>();
        List<AccessibilityNodeInfo> topLive=new ArrayList<>();
        List<Candidate> cands=new ArrayList<>();
        List<ActionPolicy.Win> wins=new ArrayList<>();
        ScreenSignature sig; int[] thumb; long[] hash; Bitmap bitmap; String xml="", foreignPkg="", title="", section="", block="";
        boolean owned,looseTitle; int windows, w=W, h=H; String heading=""; StabilityTracker.Verdict verdict;
        /** When it was looked at, what its text fields hold (only to leave it out of the log) and how the log sees it. */
        long from,at; final List<String> typed=new ArrayList<>(); InteractionLook look;
    }
    /** There is no room for this piece. What was saved stays; a smaller one may still fit. */
    private static final class DiskFull extends IOException {
        DiskFull(){super(Txt.t("no queda espacio suficiente en el móvil para guardarla","there is not enough space left on the phone to save it"));}
    }
    private static final class CaptureRequest {
        final long at=System.currentTimeMillis();
        final CountDownLatch done=new CountDownLatch(1);
        volatile String result="";
        volatile boolean abandoned;
        /** A long capture, the person asking for it to end where it is, or the video the app has just recorded. */
        boolean scroll; volatile boolean end; Clip clip;
    }
    /** A video on its way into the session. */
    private static final class Clip { File poster, video; long ms, end; int w, h; String ended=""; }

    public Engine(Context ctx,String packageName,int max){this(ctx,packageName,max,false);}
    public Engine(Context ctx,String packageName,int max,boolean resumeSession){
        context=ctx;pkg=packageName;limit=max;resume=resumeSession;
        dir=new File(ROOT+"/"+packageName+"/"+folder("explore"));
        sessionId="explore-"+System.currentTimeMillis();
    }
    private Engine(Context ctx,String packageName,String id,boolean observeOnly){
        context=ctx;pkg=packageName;limit=0;resume=false;observe=observeOnly;sessionId=id;
        dir=new File(ROOT+"/"+packageName+"/"+folder("observe"));
        status=Txt.t("Preparando observación…","Preparing to observe…");
    }
    /** Manual observation of the physical display: nothing is opened, restarted or pressed. */
    public static Engine observe(Context ctx,String packageName){return new Engine(ctx,packageName,"observe-"+System.currentTimeMillis(),true);}
    public Engine(Context ctx,String packageName,String plan)throws Exception {
        context=ctx;pkg=packageName;limit=0;resume=false;
        dir=new File(ROOT+"/"+packageName+"/"+folder("replay"));
        sessionId="replay-"+System.currentTimeMillis();
        try{replay=ActionPolicy.parsePlan(plan,pkg);}catch(IllegalArgumentException e){throw new IOException(e.getMessage());}
    }

    /** A session of any kind that also measures and studies the app. */
    static Engine audit(Context ctx,AuditRequest r)throws Exception{
        Engine e=r.mode.equals("observe")?observe(ctx,r.pkg):r.mode.equals("replay")?new Engine(ctx,r.pkg,r.plan):new Engine(ctx,r.pkg,r.max);
        e.audit=true;e.rounds=r.rounds;e.scenario=r.scenario;
        return e;
    }
    boolean isAudit(){return audit;}
    /** Ends the session and keeps what there is. Asking again while it is being studied leaves the rest of the captures unstudied. */
    void halt(){if(analyzing)hurry=true;stop=true;}

    public String mode(){return observe?"observe":replay!=null?"replay":"explore";}
    String id(){return sessionId;}
    String packageName(){return pkg;}
    int limit(){return limit;}
    File sessionFolder(){return dir;}
    /** Agent sessions keep a folder of their own, outside the app's, so neither side moves or deletes the other's files. Before run() only. */
    Engine inFolder(File folder){dir=folder;return this;}
    /** Machine-readable status for the UI (see AuditReport.statusJson). */
    public JSONObject statusData(){
        boolean live=running;
        // Terminal only once running is false, so a terminal state always means exportZip() is available.
        String st=live?(stop?"stopping":state):("error".equals(report.optString("status"))?"error":"finished");
        String reason=live?"":AuditReport.terminalReason(report.optString("status"),resultReason);
        JSONObject o=AuditReport.statusJson(sessionId,st,mode(),pkg,status,shownCaptures,shownActions,limit,reason,lastCapture);
        try{if(audit)o.put("audit",true).put("analyzing",analyzing);}catch(JSONException e){throw new IllegalStateException(e);}
        return o;
    }

    /** What an interrupted session has, for people, then how many captures it holds and the maximum it had, or "". */
    public static String resumable(String packageName){
        try{
            File f=new File(ROOT+"/"+packageName+"/session/session.json");
            if(!f.exists())return "";
            JSONObject o=new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
            if(o.optBoolean("complete"))return "";
            ExplorationModel m=ExplorationModel.fromJson(o.getJSONObject("model"));
            return Txt.captures(m.capturedCount())+" · "+Txt.actions(m.pendingCount())+(m.pendingCount()==1?Txt.t(" pendiente"," pending"):Txt.t(" pendientes"," pending"))+"|"+m.capturedCount()+"|"+o.optInt("max");
        }catch(Exception e){return "";}
    }
    /** Package of the most recent unfinished session on disk, or "". */
    public static String lastResumablePackage(){
        File[] pkgs=new File(ROOT).listFiles();
        if(pkgs==null)return "";
        String best="";long time=0;
        for(File p:pkgs){File s=new File(p,"session/session.json");if(s.exists()&&s.lastModified()>time&&!resumable(p.getName()).isEmpty()){time=s.lastModified();best=p.getName();}}
        return best;
    }

    // ---------- manual sessions nobody saved ----------
    /** The folder of the last manual session of an app and those set aside when another one started. */
    private static List<File> manualFolders(File root,String packageName){
        File[] found=ActionPolicy.validPackage(packageName)?new File(root,packageName).listFiles((parent,name)->name.matches("observe(-\\d+)?")):null;
        return found==null?new ArrayList<>():Arrays.asList(found);
    }
    /** What a manual session left written, only while the app has not kept it and there is something to get back; else null. */
    static JSONObject unsaved(File folder){
        File f=new File(folder,"session.json");
        if(!f.isFile())return null;
        try{
            JSONObject o=new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
            JSONObject about=o.optJSONObject("report");
            return about!=null&&"observe".equals(about.optString("mode"))&&about.optLong("started_at")>0&&whole(folder,o)>0?o:null;
        }catch(Exception e){return null;}
    }
    /** Captures with all their files in place. */
    private static int whole(File folder,JSONObject o)throws JSONException{
        JSONArray all=o.getJSONObject("model").getJSONArray("screens");JSONObject meta=o.optJSONObject("capture_meta");int n=0;
        for(int i=0;i<all.length();i++){JSONObject s=all.getJSONObject(i);if(s.optBoolean("captured")&&whole(folder,s.optString("image"),s.optString("xml"),meta==null?null:meta.optJSONObject(s.optString("id"))))n++;}
        return n;
    }
    private static boolean whole(File folder,String image,String xml,JSONObject about){
        String video=about==null?"":about.optString("video");
        return !image.isEmpty()&&!xml.isEmpty()&&whole(folder,image)&&whole(folder,xml)&&(video.isEmpty()||whole(folder,video));
    }
    /** A phone that went off at once may leave a file without anything in it. */
    private static boolean whole(File folder,String name){return new File(folder,name).length()>0;}
    /** "package|when it started|captures" of the latest manual session that was never saved, or "". */
    static String recoverable(File root){
        String[] apps=root.list();String best="";long last=0;
        if(apps!=null)for(String app:apps)for(File f:manualFolders(root,app)){
            JSONObject o=unsaved(f);
            if(o==null||o.optJSONObject("report").optLong("started_at")<=last)continue;
            last=o.optJSONObject("report").optLong("started_at");
            try{best=app+"|"+last+"|"+whole(f,o);}catch(JSONException e){best="";}
        }
        return best;
    }
    /** That session, ended and ready to be exported. It touches neither the app nor any display. */
    static Engine recover(Context ctx,File root,String packageName,long started)throws Exception{
        for(File f:manualFolders(root,packageName)){
            JSONObject o=unsaved(f);
            if(o==null||o.getJSONObject("report").optLong("started_at")!=started)continue;
            Engine e=new Engine(ctx,packageName,o.getJSONObject("report").optString("session_id"),true).inFolder(f);
            e.rebuild(o);
            return e;
        }
        throw new IOException(Txt.t("Esa sesión ya no está.","That session is no longer there."));
    }
    /** The app has its own copy of that session: from now on this one is like any other working copy. */
    static void kept(File root,String packageName,long started){
        for(File f:manualFolders(root,packageName)){
            JSONObject o=unsaved(f);
            if(o!=null&&o.optJSONObject("report").optLong("started_at")==started)new File(f,"session.json").delete();
        }
    }
    private void rebuild(JSONObject o)throws Exception{
        recovered=true;
        model=ExplorationModel.fromJson(o.getJSONObject("model"));
        JSONObject about=o.getJSONObject("report"),meta=o.optJSONObject("capture_meta"),steps=o.optJSONObject("capture_step"),env=about.optJSONObject("environment");
        for(Iterator<String> it=about.keys();it.hasNext();){String k=it.next();report.put(k,about.get(k));}
        int lost=0;
        for(ExplorationModel.Screen s:model.screens.values()){
            if(!s.captured)continue;
            JSONObject d=meta==null?null:meta.optJSONObject(s.id);
            if(!whole(dir,s.image,s.xml,d)){s.captured=false;lost++;continue;}
            if(d!=null)captureMeta.put(s.id,d);
            captureStep.put(s.id,steps==null?0:steps.optInt(s.id));
        }
        startedAt=about.optLong("started_at");elapsedBefore=o.optLong("elapsed_ms");
        captureRequests=o.optInt("capture_requests");captureRejected=o.optInt("capture_rejected");scrolls=o.optInt("scrolls");
        settleTotal=o.optDouble("settle_total",0);settleMax=o.optDouble("settle_max",0);settleCount=o.optInt("settle_count");
        if(env!=null){screenW=env.optInt("width",W);screenH=env.optInt("height",H);}
        log=new InteractionLog(true);
        if(!log.recover(o.optJSONObject("interactions"),name->whole(dir,name)))model.warn(Txt.t("No se pudo recuperar el registro de lo pulsado","The record of what was pressed could not be recovered"),model.current);
        if(lost>0)model.warn(Txt.t("Capturas a las que les faltaba algún archivo: ","Captures with some file missing: ")+lost,model.current);
        if(o.optBoolean("audit"))auditTrouble(Txt.t("auditoría","audit"),new IOException(Txt.t("la sesión se cortó antes de analizarla; solo se recuperan las capturas","the session was cut short before it was studied; only the captures are recovered")));
        // One that did end, and only missed being saved, keeps its own ending.
        if(report.optString("status").isEmpty())report.put("status","finished_partial").put("terminal_reason",Txt.t("la sesión se cortó y se recuperó lo capturado","the session was cut short and what it had was recovered"));
        report.put("recovered",true);
        resultReason=model.stopReason=report.optString("terminal_reason");
        shownCaptures=model.capturedCount();shownActions=scrolls;captureClosed=true;
        status=finalStatus(report.optString("status"));state="finished";running=false;
    }

    static String refused(String why){return Txt.t(REFUSED_ES,REFUSED_EN)+why;}
    static boolean isRefusal(String answer){return answer!=null&&(answer.startsWith(REFUSED_ES)||answer.startsWith(REFUSED_EN));}
    /** A new screen was stored. Neither a refusal nor "already captured" counts. */
    static boolean isCaptured(String answer){return answer!=null&&(answer.startsWith(CAPTURED_ES)||answer.startsWith(CAPTURED_EN));}

    /** Removes every working copy the engine keeps in Shizuku's folder. True when nothing is left. */
    static boolean clearAll(){File root=new File(ROOT);deleteTree(root);return !root.exists();}
    /**
     * Removes the working copy of a session the person deleted. The copy in use belongs to the latest session of each kind;
     * the ones set aside are older and nothing reads them, so they go in any case. A manual session that was never saved is
     * another one, not the deleted one: it stays.
     */
    static boolean forget(File root,String packageName,String mode,boolean latest){
        if(!ActionPolicy.validPackage(packageName))return false;
        String folder=folder(mode);File parent=new File(root,packageName);
        File[] copies=parent.listFiles((dir,name)->name.matches(folder+"-\\d+")||latest&&name.equals(folder));
        boolean clean=true;
        if(copies!=null)for(File f:copies){if(unsaved(f)!=null)continue;deleteTree(f);clean&=!f.exists();}
        String[] left=parent.list();if(left!=null&&left.length==0)parent.delete();
        return clean;
    }
    private static String folder(String mode){return mode.equals("observe")?"observe":mode.equals("replay")?"replay":"session";}
    boolean belongsTo(String packageName,String mode){return pkg.equals(packageName)&&mode().equals(mode);}
    private static void deleteTree(File f){
        if(!java.nio.file.Files.isSymbolicLink(f.toPath())){File[] kids=f.listFiles();if(kids!=null)for(File k:kids)deleteTree(k);}
        f.delete();
    }

    /** Name people know an app by; its package when Android does not tell. */
    private String appName(String packageName){
        if(NO_WINDOWS.equals(packageName))return Txt.t("ninguna ventana","no window");
        try{
            android.content.pm.PackageManager pm=context.getPackageManager();
            String name=String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(packageName,0))).trim();
            return name.isEmpty()?packageName:name;
        }catch(Exception e){return packageName;}
    }
    /** Messages of our own checks are already written for people; anything else is an internal failure. */
    private static String human(Throwable e){
        String m=e.getMessage();
        if(m!=null&&!m.trim().isEmpty()&&(e instanceof IOException||e instanceof IllegalArgumentException||e instanceof IllegalStateException))return m;
        return Txt.t("fallo inesperado del motor","unexpected engine failure")+" ("+e.getClass().getSimpleName()+")";
    }
    private static String firstLine(String s){
        for(String line:s.split("\\R"))if(!line.trim().isEmpty())return line.trim().length()>160?line.trim().substring(0,160)+"…":line.trim();
        return Txt.t("sin detalle","no details");
    }

    // ---------- device plumbing ----------
    private JSONObject selectorOf(UiNode n)throws Exception {
        return new JSONObject().put("label",ActionPolicy.identity(n.label)).put("resource_id",n.resId==null?"":n.resId).put("class",n.cls).put("kind","click");
    }
    private static boolean matches(UiNode n,JSONObject s)throws Exception {
        return ActionPolicy.identity(n.label).equals(s.getString("label")) && sameKind(n,s);
    }
    private static boolean sameKind(UiNode n,JSONObject s)throws Exception {
        return (n.resId==null?"":n.resId).equals(s.getString("resource_id")) && n.cls.equals(s.getString("class"));
    }
    /** What a reading command prints, whatever it says; null when it fails or takes longer than that. */
    private static String quiet(long wait,String... args){
        Process p=null;
        try{
            p=new ProcessBuilder(args).redirectErrorStream(true).start();
            Process run=p;ByteArrayOutputStream output=new ByteArrayOutputStream();
            Thread reader=new Thread(()->{try{run.getInputStream().transferTo(output);}catch(IOException ignored){} });
            reader.setDaemon(true);reader.start();
            if(!p.waitFor(wait,TimeUnit.MILLISECONDS))return null;
            reader.join(2000);
            return p.exitValue()==0&&!reader.isAlive()?output.toString("UTF-8"):null;
        }catch(IOException e){return null;}
        catch(InterruptedException e){Thread.currentThread().interrupt();return null;}
        finally{if(p!=null)p.destroyForcibly();}
    }
    /** Where the audit reads from: commands and /proc, and the web content of an app that lets it be inspected. */
    static final AuditProbe.Source READER=new AuditProbe.Source(){
        public String run(long wait,String... command){return quiet(wait,command);}
        public String file(String path){
            try(InputStream in=new FileInputStream(path)){return new String(in.readNBytes(1024*1024),StandardCharsets.UTF_8);}catch(IOException|SecurityException e){return null;}
        }
        public JSONArray web(int pid){
            try{return WebProbe.pages(new WebProbe.Door(){
                public Closeable open()throws IOException{
                    android.net.LocalSocket s=new android.net.LocalSocket();
                    try{s.connect(new android.net.LocalSocketAddress("webview_devtools_remote_"+pid));s.setSoTimeout(2500);return s;}catch(IOException e){s.close();throw e;}
                }
                public InputStream in(Closeable c)throws IOException{return((android.net.LocalSocket)c).getInputStream();}
                public OutputStream out(Closeable c)throws IOException{return((android.net.LocalSocket)c).getOutputStream();}
            });}catch(IOException|RuntimeException e){return null;}
        }
    };
    private static String shell(String... args) throws Exception {
        Process p=new ProcessBuilder(args).redirectErrorStream(true).start();
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        Thread reader=new Thread(()->{try{p.getInputStream().transferTo(output);}catch(IOException ignored){} });
        reader.start();
        if(!p.waitFor(8,java.util.concurrent.TimeUnit.SECONDS)){p.destroyForcibly();throw new IOException(Txt.t("Android tardó demasiado en responder","Android took too long to answer"));}
        reader.join(2000);
        String s=output.toString("UTF-8");
        if(p.exitValue()!=0 || s.contains("Error:") || s.contains("Exception")) throw new IOException(Txt.t("Android rechazó una orden: ","Android refused a command: ")+firstLine(s));
        return s;
    }
    // System-only flags isolate focus and keyguard on this shell-owned display.
    @android.annotation.SuppressLint("WrongConstant")
    private static VirtualDisplay createTrustedDisplay(DisplayManager dm, RenderFrame f, android.view.Surface surface, int flags) {
        return dm.createVirtualDisplay("APK Explorer", f.width, f.height, f.dpi, surface, flags);
    }
    /** Density of the main display with the person's own setting applied, as apps see it; 0 when Android does not tell. */
    @SuppressWarnings("deprecation")
    private static int mainDensity(Context c){
        android.view.Display main=c.getSystemService(DisplayManager.class).getDisplay(0);
        if(main==null)return 0;
        android.util.DisplayMetrics m=new android.util.DisplayMetrics();main.getRealMetrics(m);
        return m.densityDpi;
    }
    /**
     * The virtual display has its own power group. With the phone screen off that group falls asleep a few seconds after
     * it is created and the app's windows vanish from it, so a screen wake lock bound to this display alone keeps it on
     * while the run lasts. The phone screen is left as it is. Null when Android does not offer it; the run still works
     * with the screen on.
     */
    @SuppressWarnings("deprecation")
    private static android.os.PowerManager.WakeLock keepAwake(Context c,int displayId){
        try{
            android.os.PowerManager pm=c.getSystemService(android.os.PowerManager.class);
            java.lang.reflect.Method m=android.os.PowerManager.class.getMethod("newWakeLock",int.class,String.class,int.class);
            int level=android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK|android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP;
            android.os.PowerManager.WakeLock w=(android.os.PowerManager.WakeLock)m.invoke(pm,level,"apkexplorer:virtual-display",displayId);
            w.setReferenceCounted(false);
            w.acquire(RunBudget.STALL_MS+60000L);
            return w;
        }catch(Throwable e){
            System.err.println(Txt.t("La pantalla virtual no se puede mantener encendida: ","The virtual display cannot be kept on: ")+e);
            return null;
        }
    }
    private void open() throws Exception {
        Context shellContext=context.createPackageContext("com.android.shell",Context.CONTEXT_IGNORE_SECURITY);
        thread=new HandlerThread("explorer-display");thread.start();
        Handler handler=new Handler(thread.getLooper());
        frame=RenderFrame.of(W,H,DPI,mainDensity(context));
        reader=ImageReader.newInstance(frame.width,frame.height,PixelFormat.RGBA_8888,2);
        reader.setOnImageAvailableListener(r->{try(Image image=r.acquireLatestImage()){}catch(Exception ignored){}},handler);
        // Only this trusted display is unlocked; never dismiss the physical keyguard.
        // Own content, destroy activities on release and own focus.
        int flags=1|2|8|(1<<6)|(1<<8)|(1<<10)|(1<<11)|(1<<12)|(1<<13)|(1<<14)|(1<<15);
        display=createTrustedDisplay(shellContext.getSystemService(DisplayManager.class),frame,reader.getSurface(),flags);
        if(display==null || (displayId=display.getDisplay().getDisplayId())<=0) throw new IOException(Txt.t("No se pudo crear una pantalla virtual","A virtual display could not be created"));
        awake=keepAwake(shellContext,displayId);
        IBinder binder=(IBinder)Class.forName("android.os.ServiceManager").getMethod("getService",String.class).invoke(null,"window");
        Object wm=Class.forName("android.view.IWindowManager$Stub").getMethod("asInterface",IBinder.class).invoke(null,binder);
        Class.forName("android.view.IWindowManager").getMethod("setDisplayImePolicy",int.class,int.class).invoke(wm,displayId,0);
        Class<?> connection=Class.forName("android.app.IUiAutomationConnection");
        Constructor<UiAutomation> ctor=UiAutomation.class.getDeclaredConstructor(int.class,Looper.class,connection);
        ctor.setAccessible(true);
        ui=ctor.newInstance(displayId,thread.getLooper(),Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance());
        UiAutomation.class.getMethod("connect",int.class).invoke(ui,1);
        AccessibilityServiceInfo info=ui.getServiceInfo();
        info.flags|=AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS|AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
        guard();
        String activity=shell("cmd","package","resolve-activity","--brief","--user","0",pkg);
        component=Arrays.stream(activity.split("\\R")).filter(s->s.matches("[\\w.]+/[\\w.$]+" )).findFirst().orElseThrow(()->new IOException(Txt.t("App sin actividad de inicio","This app has no launcher screen")));
        launch(true);
        report.put("display_id",displayId).put("ime_policy","local").put("force_stop",false).put("display_kept_awake",awake!=null);
    }
    /** Starts the launcher activity on the virtual display. Fresh = new task (no force stop, no data cleared). */
    private void launch(boolean fresh) throws Exception {
        guard();
        if(probe!=null){launchTimed(fresh);return;}
        if(fresh)shell("am","start","--user","0","--display",String.valueOf(displayId),"--activity-clear-task","-n",component);
        else shell("am","start","--user","0","--display",String.valueOf(displayId),"-n",component);
    }
    /** The same, waiting for Android to say how long the first image took. It slows down nothing but the audit itself. */
    private void launchTimed(boolean fresh)throws Exception{
        List<String> c=new ArrayList<>(Arrays.asList("am","start","-W","--user","0","--display",String.valueOf(displayId)));
        if(fresh)c.add("--activity-clear-task");
        c.add("-n");c.add(component);
        long at=clock();String out=quiet(12000,c.toArray(new String[0]));
        // No answer in time means a slow start, not a failed one: whoever looks at the screen next finds out.
        if(out!=null&&out.contains("Error:"))throw new IOException(Txt.t("Android rechazó una orden: ","Android refused a command: ")+firstLine(out));
        if(out!=null)probe.launched(at,out);
    }
    /** Observe mode: connects to the physical display only. No display is created and the app is left as the person has it. */
    private void openObserve() throws Exception {
        thread=new HandlerThread("explorer-observe");thread.start();
        android.view.Display physical=context.getSystemService(DisplayManager.class).getDisplay(0);
        if(physical==null)throw new IOException(Txt.t("Pantalla principal no disponible","The main display is not available"));
        android.graphics.Point size=new android.graphics.Point();physical.getRealSize(size);
        screenW=size.x;screenH=size.y;displayId=0;
        Class<?> connection=Class.forName("android.app.IUiAutomationConnection");
        Constructor<UiAutomation> ctor=UiAutomation.class.getDeclaredConstructor(int.class,Looper.class,connection);
        ctor.setAccessible(true);
        ui=ctor.newInstance(0,thread.getLooper(),Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance());
        UiAutomation.class.getMethod("connect",int.class).invoke(ui,1);
        AccessibilityServiceInfo info=ui.getServiceInfo();
        info.flags|=AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS|AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        info.eventTypes=EVENTS;
        ui.setServiceInfo(info);
        watchInteractions();
        report.put("display_id",0).put("display_created",false).put("force_stop",false).put("app_launched",false).put("inputs_sent",0);
    }
    private void guard() throws Exception {
        if(observe) throw new IllegalStateException(Txt.t("La observación no actúa sobre la app","Observing never acts on the app"));
        if(displayId<=0 || display==null || !display.getDisplay().isValid()) throw new IOException(Txt.t("Pantalla virtual no disponible","The virtual display is not available"));
        List<AccessibilityWindowInfo> physical=ui.getWindowsOnAllDisplays().get(0);
        if(physical==null){
            // With the screen off Android lists no windows on it: nobody can be using the app there.
            android.view.Display main=context.getSystemService(DisplayManager.class).getDisplay(0);
            if(main!=null && mainScreenDark(main.getState()))return;
            throw new IOException(Txt.t("No se pudo comprobar la pantalla principal","The main display could not be checked"));
        }
        for(AccessibilityWindowInfo w:physical){
            // A floating bubble or edge handle of the audited app is not the app being used.
            if(w.getType()!=AccessibilityWindowInfo.TYPE_APPLICATION)continue;
            AccessibilityNodeInfo root=w.getRoot();
            if(root!=null && pkg.contentEquals(root.getPackageName()==null?"":root.getPackageName())) throw new IOException(appName(pkg)+Txt.t(" está abierta en tu pantalla principal. Cambia a otra app y vuelve a probar."," is open on your main screen. Switch to another app and try again."));
        }
    }
    /** The main screen is off or dozing (always-on clock at most), so no app on it is in use. */
    static boolean mainScreenDark(int state){
        return state==android.view.Display.STATE_OFF||state==android.view.Display.STATE_DOZE||state==android.view.Display.STATE_DOZE_SUSPEND;
    }
    /** A hung shell command must not abort the audit: report it and let the caller recover. */
    private boolean tryBack(){try{back();return true;}catch(Exception e){return false;}}
    private boolean tryLaunchFresh(){
        try{launch(true);return true;}catch(Exception e){
            resultReason=Txt.t("no se pudo reiniciar la app","the app could not be restarted");model.error(resultReason+": "+human(e),model.current);return false;}
    }
    private void back() throws Exception {
        guard();
        String foreign=foreignTop();
        if(foreign!=null)throw new IOException(Txt.t("No se envía «Atrás»: delante está ","Back is not sent, this is in front: ")+appName(foreign));
        shell("input","-d",String.valueOf(displayId),"keyevent","KEYCODE_BACK");
    }
    /** Null when the top window of the virtual display belongs to the audited app; else what is on top. */
    private String foreignTop() throws Exception {
        ui.clearCache();
        List<AccessibilityWindowInfo> windows=ui.getWindowsOnAllDisplays().get(displayId);
        if(windows==null||windows.isEmpty())return NO_WINDOWS;
        AccessibilityWindowInfo top=null;
        for(AccessibilityWindowInfo w:windows){
            boolean counts=w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION||w.getType()==AccessibilityWindowInfo.TYPE_SYSTEM;
            if(counts&&(top==null||w.getLayer()>top.getLayer()))top=w;
        }
        if(top==null)return NO_WINDOWS;
        AccessibilityNodeInfo root=top.getRoot();
        String p=root==null||root.getPackageName()==null?"":root.getPackageName().toString();
        return pkg.equals(p)?null:(p.isEmpty()?Txt.t("ventana sin nombre","unnamed window"):p);
    }
    /** Right before a click: the live node must still be the chosen, allowed control of an active window of the app. */
    private String revalidate(Obs obs,int index) throws Exception {
        if(stop)return Txt.t("detenido","stopped");
        guard();
        String foreign=foreignTop();
        if(foreign!=null)return ON_TOP+foreign;
        AccessibilityNodeInfo live=obs.topLive.get(index);
        if(!live.refresh())return Txt.t("el control desapareció","the control is gone");
        AccessibilityWindowInfo w=live.getWindow();
        boolean active=w!=null&&w.getDisplayId()==displayId&&(w.isActive()||w.isFocused()||isTopmost(w));
        String p=live.getPackageName()==null?"":live.getPackageName().toString();
        return ActionPolicy.revalidate(obs.top.get(index),nodeOf(live),p,pkg,active);
    }
    private boolean isTopmost(AccessibilityWindowInfo w){
        List<AccessibilityWindowInfo> all=ui.getWindowsOnAllDisplays().get(displayId);
        if(all==null)return false;
        for(AccessibilityWindowInfo o:all)if(o.getLayer()>w.getLayer()&&(o.getType()==AccessibilityWindowInfo.TYPE_APPLICATION||o.getType()==AccessibilityWindowInfo.TYPE_SYSTEM))return false;
        return true;
    }
    private static UiNode nodeOf(AccessibilityNodeInfo n){
        UiNode u=new UiNode();
        u.cls=String.valueOf(n.getClassName());u.resId=n.getViewIdResourceName()==null?"":n.getViewIdResourceName();
        u.clickable=n.isClickable();u.enabled=n.isEnabled();u.visible=n.isVisibleToUser();u.editable=n.isEditable();u.password=n.isPassword();
        u.label=label(n,0);
        return u;
    }

    private static String label(AccessibilityNodeInfo n,int depth) {
        if(depth>12 || n.isPassword() || n.isEditable()) return "";
        StringBuilder s=new StringBuilder();
        if(n.getText()!=null) s.append(n.getText()).append(' ');
        if(n.getContentDescription()!=null) s.append(n.getContentDescription()).append(' ');
        for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null)s.append(label(c,depth+1)).append(' ');}
        return s.toString().trim();
    }
    private static void scanState(AccessibilityNodeInfo n,UiNode u,int depth,boolean self) {
        if(n==null||depth>10)return;
        String c=String.valueOf(n.getClassName());
        if(n.isSelected()||n.isChecked())u.stateOn=true;
        if(n.isCheckable())u.checkableSub=true;
        if(c.endsWith("Switch")||c.endsWith("ToggleButton")||c.endsWith("RadioButton")||c.endsWith("SeekBar")||c.endsWith("Slider")||c.endsWith("Spinner"))u.toggleControl=true;
        if(self&&c.endsWith("CheckBox"))u.toggleControl=true;
        for(int i=0;i<n.getChildCount();i++)scanState(n.getChild(i),u,depth+1,false);
    }
    private static boolean sideways(AccessibilityNodeInfo n,String cls){
        if(cls.contains("Horizontal")||cls.endsWith("ViewPager"))return true;
        List<AccessibilityNodeInfo.AccessibilityAction> can=n.getActionList();
        boolean across=can.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)||can.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT);
        return across&&!can.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)&&!can.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN);
    }
    private static void attr(XmlSerializer x,String key,Object value)throws Exception{x.attribute("",key,value==null?"":value.toString());}
    /** Bounds of a node or window in the frame of the captures. */
    private Rect framed(java.util.function.Consumer<Rect> source){
        Rect r=new Rect();source.accept(r);
        int[] b=frame.bounds(r.left,r.top,r.right,r.bottom);
        r.set(b[0],b[1],b[2],b[3]);
        return r;
    }
    private Bitmap framed(Bitmap shot){
        if(!frame.scales())return shot;
        Bitmap out=Bitmap.createScaledBitmap(shot,W,H,true);
        if(out!=shot)shot.recycle();
        return out;
    }
    private void walk(XmlSerializer x,AccessibilityNodeInfo n,Obs o,int depth,int windowRank,boolean inClickable) throws Exception {
        if(n==null || depth>60 || !pkg.contentEquals(n.getPackageName()==null?"":n.getPackageName()))return;
        UiNode u=new UiNode();
        Rect r=framed(n::getBoundsInScreen);
        u.cls=String.valueOf(n.getClassName());u.resId=n.getViewIdResourceName()==null?"":n.getViewIdResourceName();
        u.text=ActionPolicy.mask(n.getText()==null?"":n.getText().toString(),n.isPassword(),n.isEditable());
        u.desc=ActionPolicy.mask(n.getContentDescription()==null?"":n.getContentDescription().toString(),n.isPassword(),n.isEditable());
        u.left=r.left;u.top=r.top;u.right=r.right;u.bottom=r.bottom;u.depth=depth;u.window=windowRank;
        u.clickable=n.isClickable();u.scrollable=n.isScrollable();u.selected=n.isSelected();u.checked=n.isChecked();u.checkable=n.isCheckable();
        u.checkable=n.isCheckable();u.enabled=n.isEnabled();u.editable=n.isEditable();u.password=n.isPassword();u.visible=n.isVisibleToUser();
        u.progress=u.cls.contains("ProgressBar");u.inClickable=inClickable;
        if(u.clickable){u.label=label(n,0);scanState(n,u,0,true);}
        if(u.scrollable)u.sideways=sideways(n,u.cls);
        if((u.editable||u.password)&&n.getText()!=null&&!n.isShowingHintText())o.typed.add(n.getText().toString());
        if(x!=null)element(x,n,u,r,windowRank);
        o.nodes.add(u);
        if(windowRank==0){o.top.add(u);o.topLive.add(n);}
        for(int i=0;i<n.getChildCount();i++)walk(x,n.getChild(i),o,depth+1,windowRank,inClickable||u.clickable);
        if(x!=null)x.endTag("","node");
    }
    private static void element(XmlSerializer x,AccessibilityNodeInfo n,UiNode u,Rect r,int windowRank)throws Exception{
        x.startTag("","node");
        attr(x,"text",u.text);attr(x,"content-desc",u.desc);attr(x,"package",n.getPackageName());
        attr(x,"class",u.cls);attr(x,"resource-id",u.resId);
        attr(x,"clickable",u.clickable);attr(x,"scrollable",u.scrollable);attr(x,"selected",u.selected);attr(x,"checked",u.checked);
        attr(x,"enabled",u.enabled);attr(x,"checkable",u.checkable);attr(x,"window",windowRank);
        attr(x,"bounds",r.toShortString());
    }
    /** One look at the display: hierarchy of the audited app only, masked screenshot, signature and perceptual hash. */
    private Obs snapshot() throws Exception {
        long from=clock();
        ui.clearCache();
        if(!observe)guard();
        List<AccessibilityWindowInfo> windows=ui.getWindowsOnAllDisplays().get(displayId);
        Obs o=new Obs();o.w=screenW;o.h=screenH;o.from=from;o.at=clock();
        if(windows==null || windows.isEmpty()){o.owned=false;o.foreignPkg=NO_WINDOWS;o.block=Txt.t("no hay ventanas en pantalla","there are no windows on screen");return o;}
        List<AccessibilityWindowInfo> ordered=new ArrayList<>(windows);
        ordered.sort((a,b)->Integer.compare(b.getLayer(),a.getLayer()));
        StringWriter out=new StringWriter();XmlSerializer xml=Xml.newSerializer();xml.setOutput(out);
        xml.startTag("","hierarchy");attr(xml,"display-id",displayId);
        boolean topSeen=false;int rank=0;
        for(AccessibilityWindowInfo w:ordered){
            AccessibilityNodeInfo root=w.getRoot();
            String rp=root==null||root.getPackageName()==null?"":root.getPackageName().toString();
            o.wins.add(winOf(w,rp));
            if(root==null)continue;
            boolean counts=w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION||w.getType()==AccessibilityWindowInfo.TYPE_SYSTEM;
            if(pkg.equals(rp)){o.windows++;walk(xml,root,o,0,rank,false);rank++;topSeen=true;}
            else if(counts&&!topSeen&&!observe){o.foreignPkg=rp;}
        }
        xml.endTag("","hierarchy");xml.flush();
        o.xml=out.toString();
        if(observe){
            // The capture button is taken away before asking for a capture; as long as Android still lists it, this frame is no good.
            // The only exception is the control that stops a long capture: at the top, painted black and never part of the image.
            boolean covered=ActionPolicy.ownOverlay(o.wins,BuildConfig.APPLICATION_ID)&&!(stopControl&&ActionPolicy.ownOverlayBottom(o.wins,BuildConfig.APPLICATION_ID)<=screenH/3);
            String why=covered?Txt.t("el botón de captura sigue en pantalla","the capture button is still on screen"):ActionPolicy.observeBlock(o.wins,pkg);
            o.block=why==null?"":named(why,o.wins);
            o.owned=why==null;
            // Nothing of another app is ever photographed: no screenshot unless the audited app is the active top app.
            if(!o.owned)return o;
        }else o.owned=o.windows>0&&o.foreignPkg.isEmpty();
        Bitmap shot=ui.takeScreenshot();if(shot==null)throw new IOException(Txt.t("Captura de pantalla no disponible","The screenshot is not available"));
        o.at=clock();
        if(observe){
            // Something may have appeared between the window check and the screenshot: look again and drop the frame if anything moved.
            List<ActionPolicy.Win> after=currentWindows();
            if(!ActionPolicy.sameLayout(o.wins,after)||ActionPolicy.observeBlock(after,pkg)!=null){
                shot.recycle();o.owned=false;o.block=Txt.t("la pantalla cambió durante la captura","the screen changed during the capture");return o;
            }
        }
        o.bitmap=masked(framed(shot),o);
        o.thumb=thumb(o.bitmap);
        o.hash=PerceptualHash.dhash(o.thumb,64,128);
        o.sig=ScreenSignature.of(o.nodes,Math.max(1,o.windows));
        o.cands=Candidate.extract(o.top,o.w,o.h);
        o.heading=headingOf(o);
        o.title=titleWithVariant(o);
        o.section=sectionOf(o);
        return o;
    }
    private static int[] thumb(Bitmap shot){
        Bitmap small=Bitmap.createScaledBitmap(shot,64,128,true);
        int[] out=new int[64*128];small.getPixels(out,0,64,0,0,64,128);
        if(small!=shot)small.recycle();
        return out;
    }
    /** "otra app está delante (com.android.chrome)" reads better as "(Chrome)". */
    private String named(String why,List<ActionPolicy.Win> wins){
        for(ActionPolicy.Win w:wins)if(!w.pkg.isEmpty()&&(why.contains("("+w.pkg+")")||why.endsWith(" "+w.pkg)))return why.replace(w.pkg,appName(w.pkg));
        return why;
    }
    private ActionPolicy.Win winOf(AccessibilityWindowInfo w,String rootPackage){
        Rect wb=framed(w::getBoundsInScreen);
        ActionPolicy.Win win=new ActionPolicy.Win(rootPackage,w.getType(),w.getLayer(),w.isActive(),wb.left,wb.top,wb.right,wb.bottom);
        win.focused=w.isFocused();
        return win;
    }
    private List<ActionPolicy.Win> currentWindows(){
        ui.clearCache();
        List<ActionPolicy.Win> out=new ArrayList<>();
        List<AccessibilityWindowInfo> windows=ui.getWindowsOnAllDisplays().get(displayId);
        if(windows==null)return out;
        for(AccessibilityWindowInfo w:windows){
            AccessibilityNodeInfo root=w.getRoot();
            out.add(winOf(w,root==null||root.getPackageName()==null?"":root.getPackageName().toString()));
        }
        return out;
    }
    /** Text fields, passwords and foreign windows above the app are painted black before anything is stored. */
    private Bitmap masked(Bitmap shot,Obs o){
        List<int[]> rects=new ArrayList<>(ActionPolicy.privateRects(o.nodes));
        rects.addAll(ActionPolicy.foreignOverlays(o.wins,pkg));
        if(rects.isEmpty())return shot;
        Bitmap copy=shot.copy(Bitmap.Config.ARGB_8888,true);
        if(copy==null)throw new IllegalStateException(Txt.t("No se pudo enmascarar la captura","The capture could not be masked"));
        if(copy!=shot)shot.recycle();
        Canvas canvas=new Canvas(copy);Paint paint=new Paint();paint.setColor(Color.BLACK);
        for(int[] r:rects)canvas.drawRect(r[0],r[1],r[2],r[3],paint);
        return copy;
    }
    /** Heading of the top window: the biggest own text near the top that is not part of a control. */
    private static String headingOf(Obs o){
        UiNode best=null;
        for(UiNode n:o.top){
            if(n.clickable||n.inClickable||n.password||n.editable||!n.visible||n.text.isEmpty())continue;
            String t=n.text.trim();
            if(t.length()<2||t.length()>40||n.top>0.16*o.h)continue;
            if(best==null||n.height()>best.height())best=n;
        }
        if(best!=null)return best.text.trim();
        o.looseTitle=true;
        for(UiNode n:o.top)if(!n.clickable&&!n.inClickable&&n.visible&&!n.text.isEmpty()&&n.text.length()<=40)return n.text.trim();
        return ExplorationModel.untitled();
    }
    /** Heading plus the selected filter/tab, so captures of one screen in different states get distinct names. */
    private static String titleWithVariant(Obs o){
        for(Candidate c:o.cands)
            if(Candidate.TAB.equals(c.kind)&&c.stateOn&&c.top<0.84*o.h&&!c.label.isEmpty()){
                String v=c.label.replaceAll("[\\s·•]*[\\d][\\d.,]*\\s*$","").trim();
                if(!v.isEmpty()&&!v.equalsIgnoreCase(o.heading))return o.heading+" · "+(v.length()>24?v.substring(0,24):v);
            }
        return o.heading;
    }
    private static String sectionOf(Obs o){
        for(Candidate c:o.cands)if(Candidate.TAB.equals(c.kind)&&c.stateOn&&c.top>=0.84*o.h&&!c.label.isEmpty())return ExplorationModel.slug(c.label);
        return "";
    }

    /** Waits until the structure and the pixels stop changing (adaptive, replaces fixed sleeps). */
    private Obs settle(long minMs) throws Exception {
        long start=System.currentTimeMillis();
        StabilityTracker tracker=new StabilityTracker(start,minMs,SETTLE_MAX_MS,SETTLE_LOADING_MS);
        Obs o=null;int foreign=0;
        while(true){
            Obs n=snapshot();
            if(o!=null&&o.bitmap!=null&&o.bitmap!=n.bitmap)o.bitmap.recycle();
            o=n;
            if(o.owned&&log.waiting())log.peek(lookOf(o));
            if(!o.owned){if(++foreign>=3||stop){o.verdict=null;break;}Thread.sleep(200);continue;}
            foreign=0;
            StabilityTracker.Verdict v=tracker.add(System.currentTimeMillis(),o.sig.structureKey,o.thumb,o.sig.loading);
            if(v!=StabilityTracker.Verdict.WAIT||stop){o.verdict=v;break;}
            Thread.sleep(150);
        }
        double ms=System.currentTimeMillis()-start;settleTotal+=ms;settleCount++;settleMax=Math.max(settleMax,ms);
        if(o.verdict==StabilityTracker.Verdict.TIMEOUT_LOADING||o.verdict==StabilityTracker.Verdict.TIMEOUT_UNSTABLE)
            model.warn(unsettled(o,ms),model.current);
        return o;
    }
    private static String unsettled(Obs o,double ms){return Txt.t("La pantalla no se estabilizó (","The screen did not settle (")+o.verdict+Txt.t(") tras ",") after ")+(int)ms+Txt.t(" ms; se usa el último estado visto"," ms; the last state seen is used");}
    /** Like settle(), but tolerates a cold start: waits up to 9 s for a window of the audited app to appear. */
    private Obs settleApp(long minMs) throws Exception {
        Obs o=settle(minMs);
        long until=System.currentTimeMillis()+9000;
        while(!o.owned&&!stop&&System.currentTimeMillis()<until){
            if(o.bitmap!=null&&!o.bitmap.isRecycled())o.bitmap.recycle();
            Thread.sleep(500);
            o=settle(0);
        }
        return o;
    }
    /** Settle after an action; if nothing seems to have changed, wait once more for slow transitions. */
    private Obs settleAfter(Obs before,long minMs) throws Exception {
        Obs o=settle(minMs);
        if(o.owned&&before!=null&&o.sig.structureKey.equals(before.sig.structureKey)&&PerceptualHash.changedFraction(before.thumb,o.thumb)<0.004){
            Thread.sleep(700);
            Obs again=settle(0);
            if(o.bitmap!=null&&o.bitmap!=again.bitmap)o.bitmap.recycle();
            o=again;
        }
        return o;
    }

    // ---------- storage ----------
    private void write(String name,byte[] bytes)throws IOException{
        File f=new File(dir,name);File parent=f.getParentFile();if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException(Txt.t("No se pudo crear ","Could not create ")+parent);
        room(bytes.length);
        // Readers (an agent asking for a capture while the session runs) never see half a file.
        File tmp=new File(dir,name+".tmp");
        try(FileOutputStream out=new FileOutputStream(tmp)){out.write(bytes);}
        if(!tmp.renameTo(f)){tmp.delete();throw new IOException(Txt.t("No se pudo guardar ","Could not save ")+name);}
        diskBytes+=bytes.length;
    }
    private void room(long more)throws DiskFull{if(!fits(more))throw new DiskFull();}
    private boolean fits(long more){return fits(diskBytes,more,dir.getUsableSpace());}
    /** The app keeps its own copy and exporting makes one more, so room is left for both before saving anything else. */
    static boolean fits(long used,long more,long free){return used+more<=SESSION_BYTES&&free-more>=FREE_RESERVE+2*(used+more);}
    /** Name of the next capture, without extension: numbered, so it is never the name of another one. */
    private String nextStem(ExplorationModel.Screen s){
        return String.format(Locale.ROOT,"screens/%s/%03d-%s",ExplorationModel.slug(s.section),model.capturedCount()+1,ExplorationModel.slug(s.title));
    }
    private void capture(Obs o,ExplorationModel.Screen s)throws Exception{
        ByteArrayOutputStream png=new ByteArrayOutputStream();o.bitmap.compress(Bitmap.CompressFormat.PNG,100,png);
        String stem=nextStem(s);
        write(stem+".png",png.toByteArray());write(stem+".xml",o.xml.getBytes(StandardCharsets.UTF_8));
        model.markCaptured(s,stem+".png",stem+".xml");
        captureStep.put(s.id,route.length());
        log.captured(lookOf(o),stem+".png",stem+".xml");
        webIn(o);
    }
    private void webIn(Obs o){if(probe!=null&&o.xml.contains("WebView"))probe.webSeen();}
    private void save(boolean complete){
        try{
            JSONObject o=new JSONObject().put("package",pkg).put("model",model.toJson()).put("route",route).put("complete",complete).put("max",limit)
                .put("elapsed_ms",clock()).put("capture_step",new JSONObject(captureStep))
                .put("component",component).put("interactions",log.saved(pkg));
            if(audit)o.put("audit",true);
            // A manual session is never gone on with, so what it takes to export it as it was goes along.
            if(observe)o.put("report",report).put("capture_meta",new JSONObject(captureMeta)).put("capture_requests",captureRequests).put("capture_rejected",captureRejected)
                .put("scrolls",scrolls).put("settle_total",settleTotal).put("settle_max",settleMax).put("settle_count",settleCount);
            File tmp=new File(dir,"session.tmp");
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(o.toString().getBytes(StandardCharsets.UTF_8));if(observe)out.getFD().sync();}
            if(!tmp.renameTo(new File(dir,"session.json")))throw new IOException(Txt.t("no se pudo sustituir el archivo","the file could not be replaced"));
        }catch(Exception e){model.warn(Txt.t("No se pudo guardar la sesión: ","The session could not be saved: ")+human(e),model.current);}
    }
    private void prepareFresh()throws IOException{
        if(!dir.exists()){if(!dir.mkdirs())throw new IOException(Txt.t("No se pudo crear ","Could not create ")+dir);return;}
        String[] existing=dir.list();
        if(existing!=null&&existing.length>0){
            // The session being replaced is set aside, never deleted; copies older than that one are not kept, unless they hold a manual session nobody saved.
            File[] older=dir.getParentFile().listFiles((parent,name)->name.matches(java.util.regex.Pattern.quote(dir.getName())+"-\\d+"));
            File aside=new File(dir.getParentFile(),dir.getName()+"-"+System.currentTimeMillis());
            if(!dir.renameTo(aside))throw new IOException(Txt.t("No se pudo apartar la sesión anterior","The previous session could not be set aside"));
            if(older!=null)for(File f:older)if(unsaved(f)==null)deleteTree(f);
            if(!dir.mkdirs())throw new IOException(Txt.t("No se pudo crear ","Could not create ")+dir);
        }
    }
    private void loadSession()throws Exception{
        File f=new File(dir,"session.json");
        if(!f.exists())throw new IOException(Txt.t("No hay sesión que reanudar para ","There is no session to resume for ")+appName(pkg));
        JSONObject o=new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
        model=ExplorationModel.fromJson(o.getJSONObject("model"));
        route=o.optJSONArray("route")==null?new JSONArray():o.getJSONArray("route");
        elapsedBefore=o.optLong("elapsed_ms");
        JSONObject steps=o.optJSONObject("capture_step");
        if(steps!=null)for(Iterator<String> it=steps.keys();it.hasNext();){String k=it.next();captureStep.put(k,steps.getInt(k));}
        diskBytes=sizeOf(new File(dir,"screens"));
        log.restore(o.optJSONObject("interactions"));
        model.deepen(ExplorationModel.depthFor(limit));
        audit|=o.optBoolean("audit");
        report.put("resumed",true);
    }
    private static long sizeOf(File f){
        if(f.isFile())return f.length();
        File[] kids=f.listFiles();long n=0;if(kids!=null)for(File k:kids)n+=sizeOf(k);return n;
    }

    // ---------- exploration ----------
    public void run() {
        try{
            lock=EngineLock.tryAcquire(new File(EngineLock.PATH));
        }catch(Exception e){
            // Without the lock two sessions could drive the phone at once: refuse rather than guess.
            refuse(Txt.t("No se puede usar el cerrojo de sesiones ("+human(e)+"). Borra "+EngineLock.PATH+" por ADB y vuelve a intentarlo.",
                "The session lock cannot be used ("+human(e)+"). Delete "+EngineLock.PATH+" over ADB and try again."),false);
            return;
        }
        if(lock==null){refuse(Txt.t("Ya hay otra sesión de APK Explorer en marcha en este móvil, en la app o en un agente.","Another APK Explorer session is already running on this phone, in the app or in an agent."),true);return;}
        runLocked();
    }
    /** The session cannot own the engine: nothing on disk is touched and nothing is opened. */
    private void refuse(String why,boolean busy){
        try{report.put("package",pkg).put("mode",mode()).put("session_id",sessionId).put("schema",2).put("status","error").put("error",why).put("busy",busy).put("refused",true);}catch(JSONException ignored){}
        resultReason=why;status=why;
        failPendingCapture(refused(why));
        running=false;state="error";
    }
    boolean refusedAsBusy(){return report.optBoolean("busy");}
    /** Refused before it started (busy or no lock): it has no folder and must not clean up anyone else's. */
    boolean refusedAtStart(){return report.optBoolean("refused");}
    private void runLocked() {
        String result="finished_partial";
        startedAt=System.currentTimeMillis();
        log=new InteractionLog(observe);
        try {
            report.put("package",pkg).put("coverage_complete",false).put("mode",mode())
                .put("display_mode",observe?"physical_display_observation":"native_virtual_display")
                .put("session_id",sessionId).put("schema",2).put("replay",replay!=null).put("started_at",startedAt)
                .put("engine",BuildConfig.VERSION_NAME).put("text_language",Txt.t("es","en"))
                .put("environment",new JSONObject().put("density_dpi",observe?context.getResources().getConfiguration().densityDpi:DPI)
                    .put("sdk",android.os.Build.VERSION.SDK_INT).put("model",android.os.Build.MODEL)
                    .put("locale",Locale.getDefault().toLanguageTag())
                    .put("night_mode",context.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    .put("font_scale",shell("settings","get","system","font_scale").trim()))
                .put("state_reset",false);
            android.content.pm.PackageInfo packageInfo;
            try{packageInfo=context.getPackageManager().getPackageInfo(pkg,0);}catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IOException(Txt.t("App no instalada: ","App not installed: ")+pkg);}
            report.put("app_version",packageInfo.versionName).put("app_version_code",packageInfo.getLongVersionCode());
            if(replay==null&&resume)loadSession();else prepareFresh();
            ownsFolder=true;
            if(audit)measure(packageInfo);
            if(observe)openObserve();else open();
            log.size(screenW,screenH);
            report.getJSONObject("environment").put("width",screenW).put("height",screenH);
            if(!observe)report.getJSONObject("environment").put("render_density_dpi",frame.dpi);
            state="running";
            result=observe?runObserve():replay!=null?runReplay():runExplore();
        } catch(Throwable e){result="error";Throwable cause=e;while(cause instanceof java.lang.reflect.InvocationTargetException&&cause.getCause()!=null)cause=cause.getCause();try{report.put("error",human(cause)).put("error_detail",cause.toString());}catch(Exception ignored){} }
        finally {
          try{
            endInteractions();
            try{if(ui!=null)UiAutomation.class.getMethod("disconnect").invoke(ui);}catch(Exception ignored){}
            // Observe mode never owns a display, so it never releases one.
            try{if(awake!=null&&awake.isHeld())awake.release();}catch(Exception ignored){}
            try{if(display!=null){display.release();report.put("display_released",true);}}catch(Exception e){result="error";try{report.put("cleanup_error",Txt.t("no se pudo cerrar la pantalla virtual","the virtual display could not be closed")).put("error_detail",e.toString());}catch(Exception ignored){}}
            if(reader!=null)reader.close();if(thread!=null)thread.quitSafely();
            try{
                if(stop&&!observe&&!result.equals("error"))result="stopped";
                report.put("status",result);
                if(resultReason.isEmpty())resultReason=model.stopReason;
                report.put("terminal_reason",AuditReport.terminalReason(result,resultReason));
                if(replay==null&&ownsFolder)save(result.equals("finished_complete"));
            }catch(Exception ignored){}
            failPendingCapture(refused(Txt.t("la observación terminó","observing has ended")));
            shownCaptures=replay!=null?replayStates.size():model.capturedCount();shownActions=observe?scrolls:replay!=null?route.length():model.actionsDone;
            if(probe!=null)study(result);
            status=finalStatus(result);
          }finally{
            // Whatever failed above, the next session (in the app or an agent) must not find the engine taken.
            if(lock!=null){lock.close();lock=null;}
            running=false;
            state=result.equals("error")?"error":"finished";
          }
        }
    }
    private String finalStatus(String result){
        if(result.equals("error"))return report.optString("error",report.optString("cleanup_error"));
        if(replay!=null)return (result.equals("replay_complete")?Txt.t("Recorrido repetido","Run repeated"):Txt.t("Recorrido incompleto","Run incomplete"))+" · "+Txt.captures(replayStates.size())+(result.equals("replay_complete")?"":" · "+AuditReport.terminalReason(result,resultReason));
        String why=AuditReport.shownReason(result,resultReason);
        return Txt.t("Terminado","Finished")+" · "+Txt.captures(model.capturedCount())+(why.isEmpty()?"":" · "+why);
    }
    /**
     * A control of the audited app opened another one. Nothing is pressed there: the audited app is started again on top,
     * that control is not tried twice and it stays out of the route, so repeating the run does not leave the app either.
     */
    private boolean returnFrom(String who,Obs obs){
        boolean opener=model.externalExit(appName(who));
        int last=route.length()-1;
        if(opener&&last>=0&&"click".equals(route.optJSONObject(last).optString("kind")))route.remove(last);
        if(!relaunch(obs))return false;
        route.put(restartStep());
        return true;
    }
    /** Starts the app again, as one more action of the engine. */
    private boolean relaunch(Obs from){
        long at=clock();
        if(!tryLaunchFresh()){log.refused("reiniciar",null,lookOf(from),at);return false;}
        log.act("reiniciar",null,lookOf(from),at);
        return true;
    }
    /** What the last action of the engine led to. */
    private void judge(Obs o){
        String trouble=stop&&!settled(o)?"fin_sesion":!o.owned||o.verdict==null?"":o.verdict==StabilityTracker.Verdict.TIMEOUT_LOADING?"carga":o.verdict==StabilityTracker.Verdict.TIMEOUT_UNSTABLE?"sin_estabilizar":"";
        log.result(lookOf(o),trouble);
        if(probe!=null)probe.look();
    }
    private static JSONObject restartStep(){try{return new JSONObject().put("kind","restart");}catch(org.json.JSONException e){throw new IllegalStateException(e);}}
    private void stopAtForeign(String who){
        String name=appName(who);
        model.externalExit(name);
        resultReason=Txt.t("la app abrió otra (","the app opened another one (")+name+Txt.t("), que no se toca","), which is left alone");
    }

    private String runExplore()throws Exception{
        String result="finished_partial";
        // The maximum is for the whole session, so resuming one goes on up to the same figure.
        int actionsAtStart=model.actionsDone;
        RunBudget budget=new RunBudget(limit,System.currentTimeMillis(),actionsAtStart);
        model.maxDepth=Math.max(model.maxDepth,ExplorationModel.depthFor(limit));
        if(budget.full(model.capturedCount())){resultReason=budget.fullReason();model.stopReason=resultReason;return result;}
        Thread.sleep(1200);
        if(resume&&!model.screens.isEmpty()){
            long at=clock();
            launch(true);log.act("reiniciar",null,InteractionLook.away(at,at,false),at);Thread.sleep(800);
            ExplorationModel.Decision d=ExplorationModel.Decision.of(ExplorationModel.Decision.Type.RESTART,Txt.t("reanudar","resume"));
            model.performed(d);route.put(new JSONObject().put("kind","restart"));
        }
        Obs obs=settleApp(800);
        judge(obs);
        int recoveries=0,exits=0;
        loop:
        while(!stop){
            String stalled=budget.stalled(System.currentTimeMillis(),model.actionsDone);
            if(!stalled.isEmpty()){resultReason=stalled;break;}
            if(!obs.owned){
                if(!obs.foreignPkg.isEmpty()&&!obs.foreignPkg.equals(NO_WINDOWS)){
                    String who=obs.foreignPkg;
                    // Another app before the first tap, or one that comes back every time, is not something a control did.
                    if(model.actionsDone==actionsAtStart||++exits>MAX_EXITS){result="external_boundary";stopAtForeign(who);break;}
                    if(!returnFrom(who,obs))break;
                    if(obs.bitmap!=null&&!obs.bitmap.isRecycled())obs.bitmap.recycle();
                    obs=settleApp(1500);judge(obs);
                    if(!obs.owned){result="external_boundary";stopAtForeign(who);break;}
                    continue;
                }
                if(++recoveries>8){result="external_boundary";resultReason=Txt.t("la app se cierra una y otra vez","the app keeps closing");break;}
                model.externalExit(Txt.t("sin ventana","no window"));
                if(!relaunch(obs))break;
                route.put(new JSONObject().put("kind","restart"));obs=settleApp(1500);judge(obs);
                if(!obs.owned){result="external_boundary";resultReason=Txt.t("no se pudo volver a la app","the app could not be reopened");break;}
                continue;
            }
            ExplorationModel.Seen seen=model.observe(obs.sig,obs.hash,obs.cands,obs.title,obs.looseTitle,obs.heading,obs.section);
            if(seen.isNew){
                try{capture(obs,seen.screen);}catch(IOException e){model.error(Txt.t("Captura no guardada: ","Capture not saved: ")+human(e),seen.screen.id);resultReason=human(e);break;}
                budget.newScreen(System.currentTimeMillis(),model.actionsDone);recoveries=0;exits=0;
                if(awake!=null)awake.acquire(RunBudget.STALL_MS+60000L);
            }
            save(false);
            shownCaptures=model.capturedCount();shownActions=model.actionsDone;
            status=Txt.t("Explorando","Exploring")+" · "+model.capturedCount()+"/"+limit+" "+Txt.t("capturas","captures")+" · "+Txt.actions(model.actionsDone);
            if(budget.full(model.capturedCount())){resultReason=budget.fullReason();break;}
            ExplorationModel.Decision d=model.next(obs.cands);
            if(d.type==ExplorationModel.Decision.Type.STOP){
                resultReason=d.reason;
                result=d.reason.equals(ExplorationModel.COMPLETE)?"finished_complete":"finished_partial";
                break;
            }
            if(stop)break;
            Obs before=obs;long min=300;
            switch(d.type){
                case CLICK:{
                    String changed=revalidate(obs,d.cand.nodeIndex);
                    if(stop)break loop;
                    if(changed!=null&&changed.startsWith(ON_TOP)){obs.owned=false;obs.foreignPkg=changed.substring(ON_TOP.length());continue;}
                    UiNode u=obs.top.get(d.cand.nodeIndex);
                    JSONObject selected=selectorOf(u);
                    model.performed(d);
                    InteractionLook.Control c=InteractionLook.Control.of(u);long at=clock();
                    if(changed!=null){log.refused("pulsar",c,lookOf(obs),at);model.actionFailed(d,changed);Obs old=obs;obs=settle(100);if(old.bitmap!=null&&old.bitmap!=obs.bitmap&&!old.bitmap.isRecycled())old.bitmap.recycle();continue;}
                    boolean ok=obs.topLive.get(d.cand.nodeIndex).performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    if(!ok){log.refused("pulsar",c,lookOf(obs),at);model.actionFailed(d,Txt.t("el control rechazó la pulsación","the control refused the tap"));Obs old=obs;obs=settle(100);if(old.bitmap!=null&&old.bitmap!=obs.bitmap&&!old.bitmap.isRecycled())old.bitmap.recycle();continue;}
                    log.act("pulsar",c,lookOf(obs),at);
                    route.put(selected);
                    break;}
                case BACK:{
                    guard();
                    String foreign=foreignTop();
                    if(foreign!=null&&!foreign.equals(NO_WINDOWS)){obs.owned=false;obs.foreignPkg=foreign;continue;}
                    model.performed(d);route.put(new JSONObject().put("kind","back"));
                    long at=clock();
                    if(tryBack())log.act("atras",null,lookOf(obs),at);
                    else{log.refused("atras",null,lookOf(obs),at);model.error(Txt.t("«Atrás» no respondió; se reinicia la app","Back did not respond; the app is restarted"),"");if(!relaunch(obs))break loop;min=1500;}
                    break;}
                case RESTART:
                    model.performed(d);route.put(new JSONObject().put("kind","restart"));if(!relaunch(obs))break loop;min=1500;break;
                default:break;
            }
            obs=d.type==ExplorationModel.Decision.Type.RESTART?settleApp(min):settleAfter(before,min);
            judge(obs);
            if(before.bitmap!=null&&before.bitmap!=obs.bitmap&&!before.bitmap.isRecycled())before.bitmap.recycle();
        }
        if(stop)result="stopped";
        if(resultReason.isEmpty()&&stop)resultReason=Txt.t("detenido por la persona","stopped by the person");
        model.stopReason=resultReason;
        if(obs!=null&&obs.bitmap!=null&&!obs.bitmap.isRecycled())obs.bitmap.recycle();
        return result;
    }

    private String inFront(String who){return Txt.t("delante está ","this is in front: ")+appName(who);}

    // ---------- replay of a saved route (design comparison) ----------
    private static String brokenAt(int step){return Txt.t("El recorrido se detuvo en el paso ","The run stopped at step ")+(step+1)+": ";}
    private String runReplay()throws Exception{
        String result=replayOnce(true);
        // Back to the same place after each round, so what the app holds in memory can be compared.
        for(int n=1;rounds>1&&n<=rounds&&!stop&&result.equals("replay_complete");n++){
            if(n>1){
                String again;
                try{again=replayOnce(false);}catch(IOException e){again="";resultReason=human(e);}
                if(stop)break;
                if(!again.equals("replay_complete")){resultReason=Txt.t("la ronda ","round ")+n+Txt.t(" no se pudo repetir entera"," could not be repeated whole")+(resultReason.isEmpty()?"":": "+resultReason);break;}
            }
            long at=clock();
            launch(true);log.act("reiniciar",null,InteractionLook.away(at,at,false),at);
            Obs o=settleApp(1500);judge(o);recycle(o);
            if(probe!=null)probe.round(n);
            status=Txt.t("Repitiendo","Repeating")+" · "+Txt.t("ronda ","round ")+n+Txt.t(" de "," of ")+rounds;
        }
        return stop?"stopped":result;
    }
    /** @param first the round that keeps the captures and the route; the others only repeat it */
    private String replayOnce(boolean first)throws Exception{
        String result="finished_partial";
        JSONArray steps=replay.getJSONArray("steps");
        TreeSet<Integer> keep=ActionPolicy.captureSteps(replay);
        int last=keep.last();
        long deadline=System.currentTimeMillis()+Math.max(REPLAY_MS,last*REPLAY_STEP_MS);
        Obs obs=settleApp(1200);
        int count=0;
        // The control that led to the screen, as it reads there: the route only keeps it in lower case.
        String opener="";
        while(!stop&&count<=ActionPolicy.MAX_ROUTE_STEPS&&System.currentTimeMillis()<deadline){
            if(!obs.owned){result="external_boundary";resultReason=obs.foreignPkg.isEmpty()||obs.foreignPkg.equals(NO_WINDOWS)?Txt.t("la app no está en pantalla","the app is not on screen"):inFront(obs.foreignPkg);break;}
            if(first&&keep.contains(count))keepReplayed(obs,opener,count);
            shownActions=count;
            status=Txt.t("Repitiendo","Repeating")+" · "+Txt.captures(replayStates.size())+" · "+Txt.t("paso ","step ")+Math.min(count+1,last)+Txt.t(" de "," of ")+last;
            // Whatever the reference did after its last screen added nothing to compare.
            if(count>=last){result="replay_complete";break;}
            JSONObject step=steps.getJSONObject(count);
            guard();
            String kind=step.getString("kind"),pressed="",did=kind.equals("back")?"atras":kind.equals("restart")?"reiniciar":kind.equals("scroll")?"desplazar":"pulsar";
            InteractionLook was=lookOf(obs);InteractionLook.Control control=null;
            long at=clock();
            if(stop)break;
            if(kind.equals("back")){
                String foreign=foreignTop();
                if(foreign!=null){result="external_boundary";resultReason=inFront(foreign);break;}
                back();
            }
            else if(kind.equals("restart")){launch(true);}
            else if(kind.equals("scroll")){
                String foreign=foreignTop();
                if(foreign!=null){result="external_boundary";resultReason=inFront(foreign);break;}
                shell("input","-d",String.valueOf(displayId),"swipe",frame.x(360),frame.y(1250),frame.x(360),frame.y(450),"350");
            }
            else{
                int found=0,index=-1;
                for(int i=0;i<obs.top.size();i++)if(matches(obs.top.get(i),step)&&Candidate.allowedAt(obs.cands,i)!=null){found++;index=i;}
                // Same control with another count or date: only when nothing matches exactly, and only if it is the only one.
                String stable=ActionPolicy.stable(step.getString("label"));
                if(found==0&&!stable.isEmpty())for(int i=0;i<obs.top.size();i++)if(ActionPolicy.stable(obs.top.get(i).label).equals(stable)&&sameKind(obs.top.get(i),step)&&Candidate.allowedAt(obs.cands,i)!=null){found++;index=i;}
                if(found!=1){
                    // The screen where the run no longer fits is the first thing one wants to see.
                    if(first&&!keep.contains(count))keepReplayed(obs,opener,count);
                    throw new IOException(brokenAt(count)+(found==0?Txt.t("el control ya no está","the control is no longer there"):Txt.t("hay varios controles iguales","there are several identical controls")));
                }
                String changed=revalidate(obs,index);
                if(stop)break;
                control=InteractionLook.Control.of(obs.top.get(index));at=clock();
                if(changed!=null){
                    log.refused(did,control,was,at);
                    throw new IOException(brokenAt(count)+(changed.startsWith(ON_TOP)?inFront(changed.substring(ON_TOP.length())):changed));
                }
                pressed=obs.top.get(index).label;
                if(!obs.topLive.get(index).performAction(AccessibilityNodeInfo.ACTION_CLICK)){
                    log.refused(did,control,was,at);
                    throw new IOException(brokenAt(count)+Txt.t("el control rechazó la pulsación","the control refused the tap"));
                }
            }
            log.act(did,control,was,at);
            if(first)route.put(step);count++;opener=pressed;if(awake!=null)awake.acquire(RunBudget.STALL_MS+60000L);
            Obs before=obs;
            obs=settleAfter(before,kind.equals("restart")?1500:300);
            judge(obs);
            if(before.bitmap!=null&&before.bitmap!=obs.bitmap&&!before.bitmap.isRecycled())before.bitmap.recycle();
        }
        if(stop)result="stopped";
        else if(result.equals("finished_partial")&&resultReason.isEmpty())resultReason=Txt.t("tiempo máximo para repetir este recorrido","time limit to repeat this run");
        if(obs!=null&&obs.bitmap!=null&&!obs.bitmap.isRecycled())obs.bitmap.recycle();
        return result;
    }

    private void keepReplayed(Obs obs,String opener,int step)throws Exception{
        String stem=String.format(Locale.ROOT,"screen-%04d",replayStates.size()+1);
        ByteArrayOutputStream png=new ByteArrayOutputStream();obs.bitmap.compress(Bitmap.CompressFormat.PNG,100,png);
        write(stem+".png",png.toByteArray());write(stem+".xml",obs.xml.getBytes(StandardCharsets.UTF_8));
        replayStates.add(new JSONObject().put("image",stem+".png").put("xml",stem+".xml").put("id",obs.sig.structureKey+PerceptualHash.toHex(obs.hash).substring(0,16)).put("route_step",step)
            .put("title",ExplorationModel.titleOr(titleWithVariant(obs),obs.looseTitle,opener)));
        log.captured(lookOf(obs),stem+".png",stem+".xml");
        webIn(obs);
        shownCaptures=replayStates.size();
    }

    // ---------- full audit ----------
    private void measure(android.content.pm.PackageInfo info){
        int uid=info.applicationInfo==null?-1:info.applicationInfo.uid;
        String[] same=context.getPackageManager().getPackagesForUid(uid);
        long hz=android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK);
        probe=new AuditProbe(pkg,uid,same!=null&&same.length>1,READER,this::clock,startedAt-elapsedBefore,hz<=0?100:hz,Runtime.getRuntime().availableProcessors());
        probe.run();
    }
    /** The screen has been let go and nothing is measured any more: what was gathered becomes the files of the audit. */
    private void study(String result){
        analyzing=true;
        try{
            status=Txt.t("Analizando lo capturado…","Studying what was captured…");
            if(observe)probe.noRest("la_persona_usa_la_app");
            else if(stop)probe.noRest("detenida_por_la_persona");
            else if(result.equals("error"))probe.noRest("sesion_con_error");
            else{pause(2000);probe.rest(()->pause(AuditProbe.REST_MS));}
            probe.end(TimeZone.getDefault());
            JSONObject done=log.json(pkg,sessionData());
            Map<String,Integer> steps=new LinkedHashMap<>();Map<String,String> titles=new LinkedHashMap<>();
            List<String[]> shots=new ArrayList<>();
            if(replay!=null)for(JSONObject s:replayStates){steps.put(s.getString("image"),s.getInt("route_step"));titles.put(s.getString("image"),s.optString("title"));shots.add(new String[]{s.getString("image"),s.getString("xml")});}
            else for(ExplorationModel.Screen s:model.screens.values())if(s.captured){
                if(captureStep.containsKey(s.id)&&!observe)steps.put(s.image,captureStep.get(s.id));
                titles.put(s.image,s.title);
                JSONObject about=captureMeta.get(s.id);String kind=about==null?"":about.optString("kind");
                if(!kind.equals("video")&&!kind.equals("long"))shots.add(new String[]{s.image,s.xml});
            }
            JSONArray sources=probe.logSources();
            part(AuditFiles.ENVIRONMENT,this::environment);
            part(AuditFiles.ACCESSIBILITY,()->looksOf(shots,titles));
            part(AuditFiles.NAVIGATION,()->NavigationReport.of(done,pkg,screenW,screenH,observe?-1:model.pendingCount()));
            part(AuditFiles.ERRORS,()->probe.logs.json(pkg,done.getJSONArray("interactions"),sources,AuditAnalysis.imagesOf(done)));
            part(AuditFiles.PERFORMANCE,()->probe.performance(done,titles,observe));
            part(AuditFiles.ISSUES,()->AuditAnalysis.issues(pkg,done,auditFiles,steps,titles,!observe&&route.length()>0&&route.length()<=ActionPolicy.MAX_ROUTE_STEPS));
        }catch(Throwable e){auditTrouble("todo",e);}
        finally{analyzing=false;probe=null;}
        JSONObject issues=auditFiles.get(AuditFiles.ISSUES);
        if(!result.equals("error"))status=finalStatus(result)+(issues==null?"":" · "+AuditAnalysis.counted(issues));
    }
    private interface Part { JSONObject make()throws Exception; }
    /** Each file stands on its own: one that fails is said so and does not take the others with it. */
    private void part(String name,Part p){
        try{
            JSONObject o=p.make();String bad=AuditFiles.problem(name,o,pkg,null);
            if(!bad.isEmpty())throw new IOException(name+": "+bad);
            auditFiles.put(name,o);
        }catch(Throwable e){auditTrouble(name,e);}
    }
    private void auditTrouble(String what,Throwable e){
        try{JSONArray a=report.optJSONArray("audit_errors");if(a==null)report.put("audit_errors",a=new JSONArray());a.put(what+": "+human(e));}catch(JSONException ignored){}
    }
    private static void pause(long ms){try{Thread.sleep(ms);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
    /** Reads the saved captures one by one, never two images in memory at once. */
    private JSONObject looksOf(List<String[]> shots,Map<String,String> titles)throws Exception{
        List<JSONObject> out=new ArrayList<>();int dpi=report.getJSONObject("environment").optInt("density_dpi",DPI);
        for(String[] s:shots){
            status=Txt.t("Analizando la captura ","Studying capture ")+(out.size()+1)+Txt.t(" de "," of ")+shots.size();
            if(hurry){out.add(AuditFiles.of("image",s[0],"title",InteractionReport.safe(titles.getOrDefault(s[0],""),80),"state","sin_analizar","reason","detenido"));continue;}
            Bitmap b=null;
            try{
                String xml=new String(java.nio.file.Files.readAllBytes(new File(dir,s[1]).toPath()),StandardCharsets.UTF_8);
                try{b=android.graphics.BitmapFactory.decodeFile(new File(dir,s[0]).getPath());}catch(OutOfMemoryError e){b=null;}
                out.add(VisualAudit.screen(s[0],titles.getOrDefault(s[0],""),xml,b==null?null:new Shot(b),screenW,screenH,dpi));
            }catch(IOException e){out.add(AuditFiles.of("image",s[0],"state","sin_analizar","reason","archivo_ilegible"));}
            finally{if(b!=null)b.recycle();}
        }
        double scale;try{scale=Double.parseDouble(report.getJSONObject("environment").optString("font_scale"));}catch(NumberFormatException e){scale=1;}
        return VisualAudit.file(pkg,dpi,scale,out);
    }
    /** Pixels of an image a few rows at a time: asking Android for them one by one is slow. */
    private static final class Shot implements VisualAudit.Pixels {
        private static final int ROWS=32;
        private final Bitmap b; private final int w,h; private final int[] rows; private int from=-1;
        Shot(Bitmap b){this.b=b;w=b.getWidth();h=b.getHeight();rows=new int[w*ROWS];}
        public int width(){return w;}
        public int height(){return h;}
        public int argb(int x,int y){
            int f=y/ROWS*ROWS;
            if(f!=from){b.getPixels(rows,0,w,0,f,w,Math.min(ROWS,h-f));from=f;}
            return rows[(y-f)*w+x];
        }
    }
    // The network is asked as com.android.shell, which holds ACCESS_NETWORK_STATE; the app itself does not need it.
    @android.annotation.SuppressLint("MissingPermission")
    private JSONObject environment()throws Exception{
        JSONObject e=report.getJSONObject("environment");
        android.content.pm.PackageInfo p=context.getPackageManager().getPackageInfo(pkg,0);android.content.pm.ApplicationInfo a=p.applicationInfo;
        android.content.res.Configuration c=context.getResources().getConfiguration();
        android.view.Display main=context.getSystemService(DisplayManager.class).getDisplay(0);
        android.app.ActivityManager.MemoryInfo m=new android.app.ActivityManager.MemoryInfo();
        try{context.getSystemService(android.app.ActivityManager.class).getMemoryInfo(m);}catch(RuntimeException ignored){}
        JSONObject app=AuditFiles.of("version",name(p.versionName),"version_code",p.getLongVersionCode(),"target_sdk",a.targetSdkVersion,"min_sdk",a.minSdkVersion,"debuggable",(a.flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0,
            "profileable",a.isProfileableByShell());
        JSONObject device=AuditFiles.of("model",name(android.os.Build.MODEL),"manufacturer",name(android.os.Build.MANUFACTURER),"sdk",android.os.Build.VERSION.SDK_INT,"release",name(android.os.Build.VERSION.RELEASE),
            "abi",android.os.Build.SUPPORTED_ABIS.length==0?null:name(android.os.Build.SUPPORTED_ABIS[0]),"cores",Runtime.getRuntime().availableProcessors(),"ram_mb",m.totalMem>0?(Object)(m.totalMem/1048576):null,
            "refresh_hz",main==null?null:(Object)(double)main.getRefreshRate(),"emulator",android.os.Build.HARDWARE.matches("ranchu|goldfish|cutf.*"));
        JSONObject shown=AuditFiles.of("width",screenW,"height",screenH,"density_dpi",e.optInt("density_dpi"),"orientation",screenW>screenH?"horizontal":"vertical","virtual",!observe);
        if(!observe)shown.put("render_density_dpi",frame.dpi);
        JSONObject set=AuditFiles.of("font_scale",number(e.optString("font_scale")),"locale",Locale.getDefault().toLanguageTag(),"night",(c.uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES,
            "rtl",c.getLayoutDirection()==android.view.View.LAYOUT_DIRECTION_RTL,"animator_scale",global("animator_duration_scale"),"transition_scale",global("transition_animation_scale"),"window_scale",global("window_animation_scale"),"power_save","1".equals(String.valueOf(quiet(3000,"settings","get","global","low_power")).trim()));
        JSONObject out=AuditFiles.start(pkg).put("mode",mode()).put("app",app).put("engine",AuditFiles.of("version",BuildConfig.VERSION_NAME,"revision",BuildConfig.SOURCE_REVISION))
            .put("device",device).put("display",shown).put("settings",set).put("scenario",scenario).put("capabilities",AuditProbe.capabilities(pkg,READER,android.os.Build.VERSION.SDK_INT));
        try{
            Context sh=context.createPackageContext("com.android.shell",Context.CONTEXT_IGNORE_SECURITY);
            android.net.ConnectivityManager net=sh.getSystemService(android.net.ConnectivityManager.class);
            android.net.NetworkCapabilities n=net.getNetworkCapabilities(net.getActiveNetwork());
            out.put("network",n==null?AuditFiles.of("kind","sin_red"):AuditFiles.of("kind",n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)?"vpn":n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)?"wifi":n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)?"movil":"otra",
                "metered",!n.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)));
        }catch(Exception ex){out.put("network",AuditFiles.of("kind","desconocida"));}
        return out;
    }
    private static String name(String s){return s==null?null:s.replaceAll("[^\\w .,:()/$+<>-]","_");}
    private static Double number(String s){try{return Double.valueOf(s.trim());}catch(RuntimeException e){return null;}}
    /** A scale nobody has touched is not written down in the phone: it is 1. */
    private static Double global(String key){String v=quiet(3000,"settings","get","global",key);return v==null?null:v.trim().equals("null")?Double.valueOf(1):number(v);}

    // ---------- manual observation of the physical display ----------
    /**
     * Called from a binder thread. Blocks until the engine thread answered (at most CAPTURE_ANSWER_MS).
     * A refusal never ends the session.
     */
    public String requestCapture(){return ask(new CaptureRequest(),CAPTURE_ANSWER_MS);}
    /** One long capture from where the app is, scrolling only its content. Answers when it is saved. */
    public String requestLong(){CaptureRequest r=new CaptureRequest();r.scroll=true;return ask(r,LONG_ANSWER_MS);}
    /** Ends the long capture under way: what it has is saved. */
    public void endLong(){synchronized(captureLock){if(pendingCapture!=null&&pendingCapture.scroll)pendingCapture.end=true;}}
    private String ask(CaptureRequest r,long wait){
        if(!observe)return refused(Txt.t("esta sesión no es de observación manual","this session is not manual observation"));
        if(!running)return refused(Txt.t("no hay observación en curso","nothing is being observed"));
        if(stop)return refused(Txt.t("la observación se está cerrando","observing is ending"));
        synchronized(captureLock){
            if(captureClosed)return refused(Txt.t("la observación terminó","observing has ended"));
            if(pendingCapture!=null)return refused(Txt.t("ya hay una captura en curso","another capture is in progress"));
            pendingCapture=r;captureLock.notifyAll();
        }
        try{
            if(!r.done.await(wait,TimeUnit.MILLISECONDS)){r.abandoned=true;return refused(Txt.t("el motor no respondió a tiempo","the engine did not answer in time"));}
        }catch(InterruptedException e){r.abandoned=true;Thread.currentThread().interrupt();return refused(Txt.t("petición interrumpida","request interrupted"));}
        return r.result;
    }
    private void failPendingCapture(String why){
        CaptureRequest r;
        synchronized(captureLock){r=pendingCapture;pendingCapture=null;captureClosed=true;}
        if(r!=null){r.result=why;r.done.countDown();}
    }
    private void waitingStatus(){
        state="waiting";shownCaptures=model.capturedCount();
        status=Txt.t("Observando","Observing")+" · "+Txt.captures(model.capturedCount())+" · "+Txt.t("abre ","open ")+appName(pkg)+Txt.t(" y captura cuando quieras"," and capture when you like");
    }
    private String runObserve()throws Exception{
        waitingStatus();
        while(!stop){
            CaptureRequest r;
            synchronized(captureLock){
                while(!stop&&pendingCapture==null)captureLock.wait(500);
                r=pendingCapture;
            }
            if(stop||r==null)break;
            state="running";status=Txt.t("Capturando…","Capturing…");
            String answer;
            try{synchronized(lookLock){answer=r.clip!=null?keepVideo(r):r.scroll?captureLong(r):captureOnRequest(r);}}
            catch(IOException e){answer=refused(human(e));model.error(answer,model.current);}
            if(isRefusal(answer))captureRejected++;
            lastCapture=answer;shownCaptures=model.capturedCount();
            // Before answering: whatever the person is told is saved can be recovered even if the engine dies right after.
            if(!isRefusal(answer))save(false);
            synchronized(captureLock){if(pendingCapture==r)pendingCapture=null;}
            r.result=answer;r.done.countDown();
            waitingStatus();
        }
        if(resultReason.isEmpty()&&stop)resultReason=Txt.t("observación terminada por la persona","observing ended by the person");
        model.stopReason=resultReason;
        return "finished_partial";
    }
    /** Stores what the audited app shows, always: asking twice for the same screen gives two captures. Never acts. */
    private String captureOnRequest(CaptureRequest r)throws Exception{
        captureRequests++;
        String[] why=new String[1];
        Obs o=ready(r,why);
        if(o==null)return refused(why[0]);
        try{
            seen(lookOf(o),settled(o));
            ExplorationModel.Screen s=model.manual(o.sig,o.hash,o.cands,o.title,o.looseTitle,o.heading,o.section);
            capture(o,s);
            describe(s,r,o,"shot");
            return captured(s,"");
        }finally{recycle(o);}
    }
    private String captured(ExplorationModel.Screen s,String more){return Txt.t(CAPTURED_ES,CAPTURED_EN)+model.capturedCount()+" · "+s.title+(more.isEmpty()?"":" · "+more);}
    private JSONObject describe(ExplorationModel.Screen s,CaptureRequest r,Obs o,String kind)throws JSONException{
        JSONObject d=new JSONObject().put("capture_index",model.capturedCount()).put("capture_mode","manual").put("kind",kind)
            .put("requested_at_ms",r.at-startedAt).put("captured_at_ms",System.currentTimeMillis()-startedAt);
        if(o!=null)d.put("settle_verdict",String.valueOf(o.verdict));
        captureMeta.put(s.id,d);
        return d;
    }
    /** Waits for the audited app to be the active, uncovered top app and to settle; null, and why, if that did not happen. */
    private Obs ready(CaptureRequest r,String[] why)throws Exception{
        long until=System.currentTimeMillis()+CAPTURE_WAIT_MS;
        Obs o;
        do{
            o=snapshot();
            if(stop||r.abandoned||o.owned&&(System.currentTimeMillis()-r.at>=VANISH_MS||!ActionPolicy.vanishing(o.wins)))break;
            recycle(o);
            Thread.sleep(o.owned?80:250);
        }while(System.currentTimeMillis()<until);
        if(stop||r.abandoned){recycle(o);why[0]=Txt.t("petición cancelada","request cancelled");return null;}
        if(!o.owned){why[0]=o.block;return null;}
        StabilityTracker tracker=new StabilityTracker(System.currentTimeMillis(),300,SETTLE_MAX_MS,SETTLE_LOADING_MS);
        long start=System.currentTimeMillis();
        while(true){
            StabilityTracker.Verdict v=tracker.add(System.currentTimeMillis(),o.sig.structureKey,o.thumb,o.sig.loading);
            if(v!=StabilityTracker.Verdict.WAIT){o.verdict=v;break;}
            if(stop||r.abandoned){recycle(o);why[0]=Txt.t("petición cancelada","request cancelled");return null;}
            Thread.sleep(150);
            Obs n=snapshot();
            if(!n.owned){recycle(o);why[0]=n.block;return null;}
            recycle(o);o=n;
        }
        double ms=System.currentTimeMillis()-start;settleTotal+=ms;settleCount++;settleMax=Math.max(settleMax,ms);
        if(o.verdict==StabilityTracker.Verdict.TIMEOUT_LOADING||o.verdict==StabilityTracker.Verdict.TIMEOUT_UNSTABLE)
            model.warn(unsettled(o,ms),model.current);
        return o;
    }
    private static void recycle(Obs o){if(o!=null&&o.bitmap!=null&&!o.bitmap.isRecycled())o.bitmap.recycle();}

    // ---------- what the person does in the app ----------
    /** Only what tells that something was pressed, scrolled or changed. Never the events of text being written. */
    private static final int EVENTS=AccessibilityEvent.TYPE_VIEW_CLICKED|AccessibilityEvent.TYPE_VIEW_LONG_CLICKED|AccessibilityEvent.TYPE_VIEW_SELECTED|AccessibilityEvent.TYPE_VIEW_SCROLLED
        |AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED|AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED|AccessibilityEvent.TYPE_WINDOWS_CHANGED;
    /** Pace of the looks while a video is recorded, and rest after one that failed. */
    private static final long LOOK_RECORDING_MS=600, LOOK_AGAIN_MS=250, LOOK_FAILED_MS=1500;

    /** Milliseconds of the session, those of the runs before this one included. */
    private long clock(){return recovered?elapsedBefore:elapsedBefore+System.currentTimeMillis()-startedAt;}
    private static boolean settled(Obs o){return o.verdict==StabilityTracker.Verdict.STABLE||o.verdict==StabilityTracker.Verdict.STABLE_ANIMATING;}
    private boolean hasApp(List<ActionPolicy.Win> wins){for(ActionPolicy.Win w:wins)if(pkg.equals(w.pkg))return true;return false;}
    /** One look as the interaction log keeps it. Of whatever is not the audited app it only says that the app is not in front. */
    private InteractionLook lookOf(Obs o){
        if(!o.owned)return InteractionLook.away(o.from,o.at,observe&&(o.wins.isEmpty()||hasApp(o.wins)));
        if(o.look==null){
            log.typed(o.typed);if(probe!=null)probe.logs.typed(o.typed);
            List<int[]> masks=new ArrayList<>(ActionPolicy.privateRects(o.nodes));masks.addAll(ActionPolicy.foreignOverlays(o.wins,pkg));
            o.look=InteractionLook.of(o.nodes,Math.max(1,o.windows),o.w,o.h,o.thumb,masks,o.heading,o.from,o.at);
            for(ActionPolicy.Win w:o.wins)o.look.keyboard|=w.type==ActionPolicy.Win.INPUT_METHOD;
        }
        if(o.verdict!=null){o.look.settled=settled(o);o.look.animating=o.verdict==StabilityTracker.Verdict.STABLE_ANIMATING;}
        return o.look;
    }
    /** Passes a look to the log, after the events that were already here when it was taken. */
    private void seen(InteractionLook l,boolean sure){
        synchronized(looksWake){
            long until=System.currentTimeMillis()+1500;
            try{while(arriving>0&&System.currentTimeMillis()<until)looksWake.wait(100);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        }
        log.look(l,sure);
    }
    private void watchInteractions(){
        ui.setOnAccessibilityEventListener(this::heard);
        looks=new Thread(this::looks,"explorer-interactions");looks.setPriority(Thread.MIN_PRIORITY+1);looks.start();
    }
    private void endInteractions(){
        looksOver=true;
        try{if(observe&&ui!=null)ui.setOnAccessibilityEventListener(null);}catch(Exception ignored){}
        synchronized(looksWake){looksWake.notifyAll();}
        if(looks!=null)try{looks.join(3000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        log.end(clock());
    }
    /** An event of the connection. Those of any other app are dropped here, without reading anything of them. */
    private void heard(AccessibilityEvent e){
        if(looksOver)return;
        int type=e.getEventType();
        boolean own=e.getPackageName()!=null&&pkg.contentEquals(e.getPackageName());
        if(!own&&type!=AccessibilityEvent.TYPE_WINDOWS_CHANGED)return;
        long now=clock(),at=Math.max(0,Math.min(now,now-(android.os.SystemClock.uptimeMillis()-e.getEventTime())));
        boolean tap=type==AccessibilityEvent.TYPE_VIEW_CLICKED||type==AccessibilityEvent.TYPE_VIEW_LONG_CLICKED;
        boolean scroll=type==AccessibilityEvent.TYPE_VIEW_SCROLLED&&!(e.getScrollDeltaX()==0&&e.getScrollDeltaY()==0);
        if(tap||scroll){
            synchronized(looksWake){arriving++;}
            try{
                if(scroll&&log.scrolling())log.scrolled(at,null,false);
                else act(e,at,tap,type==AccessibilityEvent.TYPE_VIEW_LONG_CLICKED);
            }catch(RuntimeException gone){log.activity(at);}
            finally{synchronized(looksWake){arriving--;looksWake.notifyAll();}}
        }else if(log.activity(at))synchronized(looksWake){looksWake.notifyAll();}
    }
    private void act(AccessibilityEvent e,long at,boolean tap,boolean hold){
        AccessibilityNodeInfo n=e.getSource();
        AccessibilityWindowInfo w=n==null?null:n.getWindow();
        // Keys of a keyboard and the floating controls of this app are not controls of a screen, whatever app they belong to.
        if(w!=null&&(w.getType()==AccessibilityWindowInfo.TYPE_INPUT_METHOD||w.getType()!=AccessibilityWindowInfo.TYPE_APPLICATION&&BuildConfig.APPLICATION_ID.equals(pkg)))return;
        InteractionLook.Control c=null;boolean across=false;
        if(n!=null&&pkg.contentEquals(n.getPackageName()==null?"":n.getPackageName())){
            UiNode u=nodeOf(n);Rect r=framed(n::getBoundsInScreen);
            u.left=r.left;u.top=r.top;u.right=r.right;u.bottom=r.bottom;
            u.selected=n.isSelected();u.checked=n.isChecked();u.checkable=n.isCheckable();u.scrollable=n.isScrollable();
            scanState(n,u,0,true);
            if(!tap){u.label="";across=sideways(n,u.cls);}
            c=InteractionLook.Control.of(u);
        }else if(e.getClassName()!=null){
            // The text of the event is not read: without its control there is no telling whether it was written by someone.
            c=new InteractionLook.Control();c.cls=InteractionLook.cut(e.getClassName().toString(),120);
        }
        if(tap)log.tap(at,hold,c);else log.scrolled(at,c,across);
    }
    /** Looks at the app when it is worth it and gives the log what it sees. Whatever fails here never touches the session. */
    private void looks(){
        long rest=0,done=Long.MIN_VALUE/2;int failures=0;
        while(!looksOver){
            try{
                synchronized(looksWake){
                    while(!looksOver){
                        long now=clock(),wait=log.due(now);
                        if(wait>=0)wait=Math.max(wait,Math.max(rest,now-watchedAt<3000?LOOK_RECORDING_MS:0)-(now-done));
                        if(wait==0)break;
                        looksWake.wait(wait<0?1000:Math.min(wait,1000));
                    }
                }
                synchronized(lookLock){
                    if(looksOver)return;
                    InteractionLook l=look();
                    if(looksOver)return;
                    rest=l==null?LOOK_AGAIN_MS:0;
                    if(l!=null)seen(l,false);
                }
                failures=0;
            }catch(InterruptedException e){return;}
            catch(Throwable e){
                rest=LOOK_FAILED_MS;
                if(++failures==20){System.err.println("interactions: "+e);return;}
            }
            done=clock();
        }
    }
    /** The app as it is now, without keeping any picture. Null when it was moving between the check and the picture. */
    private InteractionLook look()throws Exception{
        Obs o=new Obs();o.from=clock();
        ui.clearCache();
        android.view.Display physical=context.getSystemService(DisplayManager.class).getDisplay(0);
        android.graphics.Point size=new android.graphics.Point(screenW,screenH);
        if(physical!=null)physical.getRealSize(size);
        o.w=size.x;o.h=size.y;log.size(o.w,o.h);
        List<AccessibilityWindowInfo> windows=ui.getWindowsOnAllDisplays().get(displayId);
        List<AccessibilityWindowInfo> ordered=windows==null?new ArrayList<>():new ArrayList<>(windows);
        ordered.sort((a,b)->Integer.compare(b.getLayer(),a.getLayer()));
        List<AccessibilityNodeInfo> roots=new ArrayList<>();
        for(AccessibilityWindowInfo w:ordered){
            AccessibilityNodeInfo root=w.getRoot();
            String owner=root==null||root.getPackageName()==null?"":root.getPackageName().toString();
            o.wins.add(winOf(w,owner));
            if(pkg.equals(owner))roots.add(root);
        }
        o.owned=ActionPolicy.observeBlock(o.wins,pkg)==null;
        if(o.owned){
            for(AccessibilityNodeInfo root:roots)walk(null,root,o,0,o.windows++,false);
            Bitmap shot=ui.takeScreenshot();
            if(shot!=null){o.thumb=thumb(shot);shot.recycle();}
            List<ActionPolicy.Win> after=currentWindows();
            if(!ActionPolicy.sameLayout(o.wins,after)||ActionPolicy.observeBlock(after,pkg)!=null)return null;
            o.heading=headingOf(o);
        }
        o.at=clock();
        return lookOf(o);
    }

    // ---------- long capture ----------
    /**
     * One image from here down. The only thing the engine ever does in a manual session is dragging the content of the audited
     * app upwards, with touches Android delivers to that app's windows or to none. Whatever happens after the first look, what
     * was joined so far is saved.
     */
    private String captureLong(CaptureRequest r)throws Exception{
        captureRequests++;
        String[] why=new String[1];
        Obs first=ready(r,why);
        if(first==null)return refused(why[0]);
        Obs last=first,now=null;
        File tmp=new File(dir,"long.tmp");
        ExplorationModel.Screen s;
        int uid=context.getPackageManager().getPackageUid(pkg,0),done=0;
        boolean halve=first.bitmap.getWidth()>1200;
        String ended="",code="";boolean writing=false;
        InteractionLook top=lookOf(first);
        seen(top,settled(first));
        // Drags that touched the app, even one cut short; the first one and the end of the last.
        int moves=0;long began=0,over=0;
        try{
            StringBuilder tree=new StringBuilder();
            tree(tree,first,1,0,halve);
            int pieces,width,height;
            try(PngStream png=new PngStream(tmp,first.bitmap.getWidth(),halve)){
                LongShot image=new LongShot(frameOf(first.bitmap),png::row,halve?LONG_ROWS*3/2:LONG_ROWS);
                long until=System.currentTimeMillis()+LONG_MS;
                try{
                    state="scrolling";status=Txt.t("Desplazando y uniendo la captura larga…","Scrolling and joining the long capture…");
                    stopControl=true;
                    // Not a single scroll before the person can see how to stop it (or it is clear that the control is not coming).
                    long shown=System.currentTimeMillis()+1500;
                    while(!stop&&!r.end&&System.currentTimeMillis()<shown&&!ActionPolicy.ownOverlay(currentWindows(),BuildConfig.APPLICATION_ID))Thread.sleep(100);
                    while(true){
                        if(stop||r.end||r.abandoned){code="person";ended=Txt.t("detenida por ti","stopped by you");break;}
                        if(done>=LONG_STEPS||System.currentTimeMillis()>until||png.bytes()>LONG_BYTES||tree.length()>LONG_TREE||!fits(png.bytes()+2L*LONG_BYTES)){code="limit";ended=Txt.t("hasta el límite de tamaño","up to the size limit");break;}
                        UiNode box=ActionPolicy.scroller(last.top,last.w,last.h);
                        int clear=ActionPolicy.ownOverlayBottom(currentWindows(),BuildConfig.APPLICATION_ID);
                        int[] drag=box==null?null:ActionPolicy.scrollDrag(last.top,box,last.w,last.h,clear);
                        if(drag==null){code=done==0?"no_scroll":"end";break;}
                        String block=ActionPolicy.observeBlock(currentWindows(),pkg);
                        if(block!=null){code="left_app";ended=block;break;}
                        if(moves==0){began=clock();log.interrupt(began);}
                        boolean whole=drag(drag,uid,r);
                        if(whole||stop||r.end){moves++;over=clock();}
                        if(!whole){if(stop||r.end)continue;code="left_app";ended=Txt.t("la app dejó de estar delante","the app is no longer in front");break;}
                        done++;scrolls++;
                        now=afterScroll();
                        if(!now.owned){code="left_app";ended=now.block;break;}
                        UiNode moved=ActionPolicy.scroller(now.top,now.w,now.h);
                        if(moved==null){code="unsure";ended=Txt.t("la pantalla cambió al desplazar","the screen changed while scrolling");break;}
                        LongShot.Frame frame=frameOf(now.bitmap);
                        writing=true;
                        LongShot.Step step=image.add(frame,moved.top,Math.min(box.bottom,moved.bottom),ActionPolicy.ownOverlayBottom(now.wins,BuildConfig.APPLICATION_ID));
                        writing=false;
                        if(step==LongShot.Step.STILL){code=image.pieces()==1?"no_scroll":"end";break;}
                        if(step==LongShot.Step.FULL){code="limit";ended=Txt.t("hasta el límite de tamaño","up to the size limit");break;}
                        if(step==LongShot.Step.UNSURE){code="unsure";ended=Txt.t("hasta donde se pudo unir sin dudas","as far as it could be joined for certain");break;}
                        recycle(last);
                        last=now;now=null;
                        tree(tree,last,image.pieces(),image.offset(),halve);
                    }
                }catch(Exception e){
                    // A file half written cannot be continued; anything else keeps what there is.
                    if(writing)throw e;
                    code="error";ended=Txt.t("hasta un fallo del motor","up to an engine failure");model.warn(Txt.t("La captura larga se detuvo: ","The long capture stopped: ")+human(e),model.current);
                }
                image.finish();png.finish();
                pieces=image.pieces();width=png.width();height=png.height();
            }
            room(tmp.length());
            s=model.manual(first.sig,first.hash,first.cands,first.title,first.looseTitle,first.heading,first.section);
            String stem=nextStem(s);
            write(stem+".xml",("<hierarchy display-id=\"0\">"+tree+"</hierarchy>").getBytes(StandardCharsets.UTF_8));
            keep(tmp,stem+".png");
            model.markCaptured(s,stem+".png",stem+".xml");
            captureStep.put(s.id,0);
            log.captured(top,stem+".png",stem+".xml");
            describe(s,r,first,pieces>1?"long":"shot").put("asked_kind","long").put("pieces",pieces).put("scrolls",done).put("ended",code)
                .put("width",width).put("height",height).put("scale",halve?0.5:1);
            if(pieces==1&&(code.equals("no_scroll")||code.equals("end")))return captured(s,Txt.t("no hay nada que desplazar: se guardó la vista actual","nothing to scroll: the current view was saved"));
            if(pieces==1)return captured(s,Txt.t("solo la vista actual, ","only the current view, ")+ended);
            return captured(s,Txt.t("larga, ","long, ")+pieces+Txt.t(" tramos"," pieces")+(ended.isEmpty()?"":", "+ended));
        }finally{
            stopControl=false;
            if(moves>0){
                Obs end=now!=null?now:last;
                // A drag cut short leaves the last look older than what is on screen.
                InteractionLook b=null;
                try{b=end.at>=over?lookOf(end):look();}catch(Exception e){model.warn(Txt.t("No se vio el final del desplazamiento: ","The end of the scroll was not seen: ")+human(e),model.current);}
                if(b!=null)b.settled=b.present;
                log.dragged(began,over,moves,top,b);
                if(b!=null)seen(b,b.present);
                log.activity(clock());
            }
            log.release(clock());
            recycle(now);if(last!=first)recycle(last);recycle(first);
            tmp.delete();
            report.put("inputs_sent",scrolls).put("scroll_gestures",scrolls);
        }
    }
    private static LongShot.Frame frameOf(Bitmap b)throws IOException{
        int w=b.getWidth(),h=b.getHeight();
        return new LongShot.Frame(w,h,(y,row)->b.getPixels(row,0,w,0,y,w,1));
    }
    /** The hierarchy of one piece, with where its first row falls in the image. */
    private void tree(StringBuilder out,Obs o,int piece,int offset,boolean halve){
        int a=o.xml.indexOf('>')+1,b=o.xml.lastIndexOf("</hierarchy>");
        out.append("<node class=\"apkexplorer.Piece\" text=\"\" content-desc=\"\" package=\"").append(pkg).append("\" resource-id=\"\" clickable=\"false\" enabled=\"true\" piece=\"").append(piece)
            .append("\" offset-y=\"").append(offset).append("\" image-scale=\"").append(halve?"0.5":"1").append("\" bounds=\"[0,0][").append(o.w).append(',').append(o.h).append("]\">");
        if(b>a)out.append(o.xml,a,b);
        out.append("</node>");
    }
    private void keep(File tmp,String name)throws IOException{
        File f=new File(dir,name);File parent=f.getParentFile();
        if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException(Txt.t("No se pudo crear ","Could not create ")+parent);
        long n=tmp.length();
        if(!tmp.renameTo(f))throw new IOException(Txt.t("No se pudo guardar ","Could not save ")+name);
        diskBytes+=n;
    }
    /** Two looks in a row that show the same; after a while, the last one. */
    private Obs afterScroll()throws Exception{
        long until=System.currentTimeMillis()+STEP_SETTLE_MS;
        Thread.sleep(200);
        Obs o=snapshot();
        while(o.owned&&System.currentTimeMillis()<until&&!stop){
            Thread.sleep(120);
            Obs n;
            try{n=snapshot();}catch(Exception e){recycle(o);throw e;}
            boolean quiet=n.owned&&PerceptualHash.changedFraction(o.thumb,n.thumb)<0.001;
            recycle(o);o=n;
            if(quiet)break;
        }
        return o;
    }
    /**
     * A finger dragging the content up and stopping before it lifts, so nothing keeps moving. The first movement comes at once:
     * it is never a tap nor a long press. False if the touch could not reach the audited app.
     */
    private boolean drag(int[] d,int uid,CaptureRequest r)throws Exception{
        long down=android.os.SystemClock.uptimeMillis();
        if(!touch(android.view.MotionEvent.ACTION_DOWN,down,d[0],d[1],uid))return false;
        boolean up=false;
        try{
            int steps=24;
            for(int i=1;i<=steps;i++){
                Thread.sleep(16);
                if(stop||r.end)return false;
                double at=i/(double)steps,ease=1-(1-at)*(1-at);
                touch(android.view.MotionEvent.ACTION_MOVE,down,d[0],(int)Math.round(d[1]+(d[2]-d[1])*ease),uid);
            }
            for(int i=0;i<3;i++){Thread.sleep(60);touch(android.view.MotionEvent.ACTION_MOVE,down,d[0],d[2],uid);}
            up=true;
            return touch(android.view.MotionEvent.ACTION_UP,down,d[0],d[2],uid);
        }finally{if(!up)touch(android.view.MotionEvent.ACTION_CANCEL,down,d[0],d[2],uid);}
    }
    /** Android itself refuses the touch when the window under it is not the audited app's. */
    private boolean touch(int action,long down,int x,int y,int uid)throws Exception{
        android.view.MotionEvent e=android.view.MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),action,x,y,0);
        e.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        boolean wait=action==android.view.MotionEvent.ACTION_DOWN||action==android.view.MotionEvent.ACTION_UP;
        try{
            Object input=context.getSystemService(Context.INPUT_SERVICE);
            java.lang.reflect.Method inject;
            try{inject=input.getClass().getMethod("injectInputEvent",android.view.InputEvent.class,int.class,int.class);}
            // Without that guarantee the app was checked to be in front right before the touch, and the rest goes where it started.
            catch(NoSuchMethodException old){return (action!=android.view.MotionEvent.ACTION_DOWN||ActionPolicy.observeBlock(currentWindows(),pkg)==null)&&ui.injectInputEvent(e,wait);}
            return Boolean.TRUE.equals(inject.invoke(input,e,wait?1:0,uid));
        }catch(java.lang.reflect.InvocationTargetException x1){
            // "was not directed at a window owned by uid": something else is there now.
            if(x1.getCause() instanceof IllegalArgumentException)return false;
            throw new IllegalStateException(Txt.t("Android no deja desplazar la app: ","Android does not allow scrolling the app: ")+x1.getCause());
        }finally{e.recycle();}
    }

    // ---------- video ----------
    /**
     * What the app has to know, again and again, while it records: whether the audited app is still the one in front and
     * uncovered, and which text fields have to be painted over. Reads bounds only, never texts.
     */
    public String watch(){
        JSONObject o=new JSONObject();
        watchedAt=clock();
        try{
            o.put("ok",false).put("why","").put("rects",new JSONArray()).put("password",false);
            if(!observe||!running||stop||ui==null)return o.put("why",Txt.t("no hay observación en curso","nothing is being observed")).toString();
            android.graphics.Point size=new android.graphics.Point();
            context.getSystemService(DisplayManager.class).getDisplay(0).getRealSize(size);
            o.put("w",size.x).put("h",size.y);
            List<ActionPolicy.Win> wins=currentWindows();
            String why=ActionPolicy.observeBlock(wins,pkg);
            List<UiNode> fields=new ArrayList<>();
            if(why==null)for(AccessibilityWindowInfo w:ui.getWindows()){
                AccessibilityNodeInfo root=w.getRoot();
                if(root!=null&&pkg.contentEquals(root.getPackageName()==null?"":root.getPackageName()))fields(root,fields,0);
            }
            if(why==null&&!ActionPolicy.sameLayout(wins,currentWindows()))why=Txt.t("la pantalla está cambiando","the screen is changing");
            for(UiNode n:fields)if(n.password)o.put("password",true);
            JSONArray rects=new JSONArray();
            for(int[] r:ActionPolicy.privateRects(fields))rects.put(new JSONArray(r));
            return o.put("ok",why==null).put("why",why==null?"":named(why,wins)).put("rects",rects).toString();
        }catch(Exception e){
            try{return new JSONObject().put("ok",false).put("why",human(e)).put("rects",new JSONArray()).toString();}catch(JSONException x){return "{}";}
        }
    }
    private void fields(AccessibilityNodeInfo n,List<UiNode> out,int depth){
        if(n==null||depth>60)return;
        if((n.isEditable()||n.isPassword())&&n.isVisibleToUser()){
            UiNode u=new UiNode();Rect r=framed(n::getBoundsInScreen);
            u.left=r.left;u.top=r.top;u.right=r.right;u.bottom=r.bottom;u.editable=n.isEditable();u.password=n.isPassword();
            out.add(u);
        }
        for(int i=0;i<n.getChildCount();i++)fields(n.getChild(i),out,depth+1);
    }
    private volatile String received="";
    private volatile CountDownLatch receiving;
    /** Where the app writes the clip it recorded: length and bytes of the cover (PNG), then length and bytes of the video (MP4). */
    public android.os.ParcelFileDescriptor receiveVideo(String about){
        if(!observe||!running)return null;
        try{
            JSONObject a=new JSONObject(about);
            Clip clip=new Clip();clip.ms=Math.max(0,a.optLong("duration_ms"));clip.w=a.optInt("width");clip.h=a.optInt("height");clip.ended=a.optString("ended");
            clip.end=clock()-Math.max(0,a.optLong("ended_ago_ms"));
            clip.poster=new File(dir,"cover.tmp");clip.video=new File(dir,"video.tmp");
            android.os.ParcelFileDescriptor[] pipe=android.os.ParcelFileDescriptor.createReliablePipe();
            CountDownLatch latch=new CountDownLatch(1);receiving=latch;received="";
            new Thread(()->{
                try{
                    try(DataInputStream in=new DataInputStream(new BufferedInputStream(new android.os.ParcelFileDescriptor.AutoCloseInputStream(pipe[0]),64*1024))){
                        copyPart(in,clip.poster,ArchiveValidator.MAX_ENTRY_BYTES);
                        copyPart(in,clip.video,ArchiveValidator.MAX_VIDEO_BYTES);
                    }
                    CaptureRequest r=new CaptureRequest();r.clip=clip;
                    received=ask(r,CAPTURE_ANSWER_MS);
                }catch(Exception e){received=refused(Txt.t("el vídeo no llegó entero: ","the video did not arrive whole: ")+human(e));}
                finally{clip.poster.delete();clip.video.delete();latch.countDown();}
            },"explorer-video").start();
            return pipe[1];
        }catch(Exception e){received=refused(human(e));return null;}
    }
    /** What became of the last clip; waits for it. */
    public String videoResult(){
        CountDownLatch latch=receiving;
        if(latch==null)return received.isEmpty()?refused(Txt.t("no se esperaba ningún vídeo","no video was expected")):received;
        try{if(!latch.await(60,TimeUnit.SECONDS))return refused(Txt.t("el motor no respondió a tiempo","the engine did not answer in time"));}
        catch(InterruptedException e){Thread.currentThread().interrupt();return refused(Txt.t("petición interrumpida","request interrupted"));}
        return received;
    }
    private static void copyPart(DataInputStream in,File to,long max)throws IOException{
        long left=in.readLong();
        if(left<=0||left>max)throw new IOException(Txt.t("tamaño no admitido","size not allowed"));
        byte[] b=new byte[64*1024];
        try(FileOutputStream out=new FileOutputStream(to)){
            while(left>0){int n=in.read(b,0,(int)Math.min(b.length,left));if(n<0)throw new EOFException();out.write(b,0,n);left-=n;}
        }
    }
    /** A clip is one capture more, with its cover as the image. */
    private String keepVideo(CaptureRequest r)throws Exception{
        captureRequests++;
        Clip c=r.clip;
        room(c.poster.length()+c.video.length());
        Bitmap cover=android.graphics.BitmapFactory.decodeFile(c.poster.getPath());
        if(cover==null)return refused(Txt.t("el vídeo no tiene ninguna imagen válida","the video has no valid image"));
        int[] thumb=thumb(cover);cover.recycle();
        long seconds=Math.max(1,Math.round(c.ms/1000.0));
        String title=Txt.t("Vídeo ","Video ")+String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
        ExplorationModel.Screen s=model.manual(ScreenSignature.of(new ArrayList<>(),1),PerceptualHash.dhash(thumb,64,128),new ArrayList<>(),title,false,title,"video");
        String stem=nextStem(s);
        write(stem+".xml","<hierarchy display-id=\"0\"></hierarchy>".getBytes(StandardCharsets.UTF_8));
        keep(c.video,stem+".mp4");keep(c.poster,stem+".png");
        model.markCaptured(s,stem+".png",stem+".xml");
        captureStep.put(s.id,0);
        describe(s,r,null,"video").put("video",stem+".mp4").put("duration_ms",c.ms).put("width",c.w).put("height",c.h).put("audio",false).put("ended",c.ended);
        log.video(stem+".mp4",c.end-c.ms,c.end);
        return captured(s,"");
    }

    // ---------- export ----------
    private AuditReport.Meta meta(){
        AuditReport.Meta m=new AuditReport.Meta();
        m.pkg=pkg;m.appVersion=report.optString("app_version");m.device=android.os.Build.MODEL+" · Android "+android.os.Build.VERSION.RELEASE+" (API "+android.os.Build.VERSION.SDK_INT+")";
        m.status=report.optString("status");m.stopReason=model.stopReason;m.durationMs=clock();
        m.captureLimit=limit;m.resumed=report.optBoolean("resumed");m.mode=mode();
        m.settleSamples=settleCount;m.avgSettleMs=settleCount==0?0:settleTotal/settleCount;m.maxSettleMs=settleMax;
        m.captureRequests=captureRequests;m.captureRejected=captureRejected;
        for(Map.Entry<String,JSONObject> e:captureMeta.entrySet())if(e.getValue().has("video"))m.videos.put(e.getKey(),e.getValue().optString("video"));
        m.interactions=log.json(pkg,null);
        return m;
    }
    /** What an agent needs to read the positions and times of the log. */
    private JSONObject sessionData()throws JSONException{
        JSONObject e=report.optJSONObject("environment"),o=new JSONObject().put("engine",BuildConfig.VERSION_NAME).put("revision",BuildConfig.SOURCE_REVISION).put("mode",mode())
            .put("app_version",report.optString("app_version")).put("app_version_code",report.optLong("app_version_code"))
            .put("width",screenW).put("height",screenH).put("orientation",screenW>screenH?"landscape":"portrait");
        if(e==null)return o;
        o.put("density_dpi",e.optInt("density_dpi"));
        String scale=e.optString("font_scale");
        if(scale.matches("[0-9.]{1,8}"))o.put("font_scale",scale);
        return o;
    }
    private static final String AUDIT_ES="# Evidencia para auditoría visual\n\nLee REPORT.md y agent.json junto a las capturas (screens/<sección>/NNN-título.png y su .xml).\nCada pantalla tiene id, sección, ruta de acceso y nivel. Al explorar, cada captura aporta información nueva: las repeticiones se descartaron por jerarquía y huella visual.\nComprueba jerarquía, espaciado, tipografía, contraste, consistencia y etiquetas accesibles.\nCita imagen y elemento en cada hallazgo, separa observaciones de propuestas y relaciona con código solo tras inspeccionarlo.\nLa cobertura es parcial: no se pulsan acciones sensibles ni campos de texto. No se restauran datos, desplazamiento, sesión ni contenido remoto. Repetir un recorrido repite acciones, no garantiza un estado idéntico.\nCampos de texto, contraseñas y ventanas ajenas aparecen tapados en negro.\nEn modo observe (agent.json mode=observe) las capturas las pidió una persona en la pantalla principal; puede haber varias iguales. kind=long es una captura larga: el motor solo desplazó el contenido (pieces, scrolls, ended) y su .xml agrupa los tramos, cada uno con offset-y e image-scale. kind=video es un MP4 sin sonido (video, duration_ms) con su primera imagen como portada. El motor no abrió ni pulsó nada y no hay recorrido que repetir.\ninteractions.json dice en orden qué se pulsó o desplazó y qué se vio después: control, origen (usuario, motor, disparador o desconocido), estado de antes y de después, resultado y tiempos en ms de sesión. sin_cambio_visible es que no se apreció ningún cambio en observed_ms; indeterminado, que no se puede saber, y reason dice por qué. La relación es solo de tiempo: no prueba la causa ni un fallo. En modo observe la cobertura es parcial (solo lo que la app comunica a Android), point es el centro estimado del control y no el dedo, y un cambio con origen desconocido pudo ser un toque no comunicado o la propia app.\nPara comparar usa visual_audit.py con los ZIP de antes y después. Un cambio de píxeles no demuestra una mejora de diseño.\n";
    private static final String AUDIT_EN="# Evidence for a visual audit\n\nRead REPORT.md and agent.json next to the captures (screens/<section>/NNN-title.png and its .xml).\nEvery screen has an id, a section, the way it was reached and a level. When exploring, every capture adds something new: repeats were discarded by hierarchy and visual fingerprint.\nCheck hierarchy, spacing, typography, contrast, consistency and accessible labels.\nQuote the image and the element in every finding, keep observations apart from proposals, and relate them to code only after inspecting it.\nCoverage is partial: sensitive actions and text fields are never pressed. Data, scroll position, session and remote content are not restored. Repeating a run repeats its actions; it does not guarantee an identical state.\nText fields, passwords and windows of other apps are painted black.\nIn observe mode (agent.json mode=observe) a person asked for each capture on the main screen; several may be the same. kind=long is a long capture: the engine only scrolled the content (pieces, scrolls, ended) and its .xml groups the pieces, each with offset-y and image-scale. kind=video is an MP4 without sound (video, duration_ms) with its first image as the cover. The engine opened and pressed nothing, so there is no run to repeat.\ninteractions.json says in order what was pressed or scrolled and what was seen next; its fixed values are in Spanish. origin: usuario (the person), motor (the engine), disparador (the trigger), desconocido (unknown). outcome sin_cambio_visible: no change was seen in observed_ms; indeterminado: there is no telling, and reason says why. Times are session ms. The relation is only one of time: it proves neither a cause nor a failure. In observe mode it is partial (only what the app reports to Android), point is the estimated centre of the control and not the finger, and a change of unknown origin may be an unreported tap or the app itself.\nTo compare, use visual_audit.py with the ZIPs from before and after. A change in pixels does not prove a better design.\n";
    /** Everything except the screenshots, which are streamed from disk. */
    private Map<String,byte[]> generated()throws Exception{
        Map<String,byte[]> out=new LinkedHashMap<>();
        JSONArray steps=new JSONArray();
        for(int i=0;i<Math.min(route.length(),ActionPolicy.MAX_ROUTE_STEPS);i++)steps.put(route.get(i));
        boolean truncated=route.length()>ActionPolicy.MAX_ROUTE_STEPS;
        JSONObject plan=new JSONObject().put("schema",1).put("package",pkg).put("mode",observe?"observe":"explore").put("steps",steps);
        // Captures keep their real route_step; the marker stops the kept prefix from being replayed as if it were the whole route.
        if(truncated)plan.put("truncated",true).put("total_steps",route.length());
        out.put("route.json",plan.toString(2).getBytes(StandardCharsets.UTF_8));
        out.put("AUDIT.md",Txt.t(AUDIT_ES,AUDIT_EN).getBytes(StandardCharsets.UTF_8));
        JSONObject agent=new JSONObject(report.toString());
        agent.put("route",plan).put("route_truncated",truncated).put("route_total_steps",route.length()).put("coverage_complete",false);
        if(replay!=null){
            agent.put("states",new JSONArray(replayStates)).put("edges",new JSONArray());
            StringBuilder html=new StringBuilder("<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width'><title>APK Explorer</title><style>body{background:#171a20;color:#e8e9f0;font:16px sans-serif;padding:20px}img{max-width:100%;max-height:75vh;border-radius:16px}article{display:inline-block;margin:12px}a{color:#d9b98a}</style><h1>APK Explorer · ").append(Txt.t("repetición","repeated run")).append("</h1><p>").append(ActionPolicy.html(pkg)).append("</p>");
            for(int i=0;i<replayStates.size();i++){String image=replayStates.get(i).getString("image");html.append("<article><h2>").append(i+1).append("</h2><a href='").append(image).append("'><img src='").append(image).append("'></a></article>");}
            out.put("index.html",html.toString().getBytes(StandardCharsets.UTF_8));
        }else{
            JSONArray states=new JSONArray();
            for(ExplorationModel.Screen s:model.screens.values()){
                if(!s.captured)continue;
                JSONObject st=new JSONObject().put("image",s.image).put("xml",s.xml).put("id",s.sig.structureKey+PerceptualHash.toHex(s.hash).substring(0,16)+(observe?"-"+s.id:""))
                    .put("route_step",captureStep.containsKey(s.id)?captureStep.get(s.id):0).put("screen_id",s.id).put("title",s.title).put("section",s.section)
                    .put("depth",s.depth).put("visits",s.visits).put("route",new JSONArray(model.routeTo(s)));
                JSONObject extra=captureMeta.get(s.id);
                if(extra!=null)for(Iterator<String> it=extra.keys();it.hasNext();){String k=it.next();st.put(k,extra.get(k));}
                states.put(st);
            }
            agent.put("states",states).put("edges",model.toJson().getJSONArray("edges"));
            agent.put("duplicate_frames_skipped",model.duplicateObservations).put("unique_screens",model.capturedCount())
                .put("screens_found",model.screens.size()).put("actions",observe?scrolls:model.actionsDone).put("stop_reason",model.stopReason)
                .put("duration_ms",meta().durationMs).put("avg_settle_ms",meta().avgSettleMs).put("max_settle_ms",meta().maxSettleMs);
            if(observe)agent.put("capture_requests",captureRequests).put("capture_rejected",captureRejected);
            else agent.put("navigation_actions",model.navigationActions).put("restarts",model.restarts).put("loops",model.loops)
                .put("pending_actions",model.pendingCount()).put("safe_actions_exhausted",model.stopReason.equals(ExplorationModel.COMPLETE)&&model.pendingCount()==0);
            JSONArray errors=new JSONArray();
            for(ExplorationModel.Event e:model.events)errors.put(new JSONObject().put("type",e.type).put("message",e.message).put("screen",e.screen).put("step",e.step));
            agent.put("events",errors);
            // The archive is refused if a JSON file is too large, and this one is only an extra: the session must not depend on it.
            byte[] exploration=ActionPolicy.fitting(model.toJson(),"events","edges","path");
            if(exploration!=null)out.put("exploration.json",exploration);
            out.put("REPORT.md",AuditReport.markdown(model,meta()).getBytes(StandardCharsets.UTF_8));
            out.put("index.html",AuditReport.html(model,meta()).getBytes(StandardCharsets.UTF_8));
        }
        JSONObject done=log.json(pkg,sessionData());
        byte[] interactions=InteractionReport.bytes(done);
        if(interactions!=null){
            out.put(InteractionReport.FILE,interactions);
            agent.put("interactions",InteractionReport.declared(done));
        }
        if(!auditFiles.isEmpty()){
            Set<String> kept=new HashSet<>();
            Set<String> names=new HashSet<>(out.keySet());names(dir,"",names);
            for(Map.Entry<String,JSONObject> f:auditFiles.entrySet()){
                String bad=AuditFiles.problem(f.getKey(),f.getValue(),pkg,names);
                if(!bad.isEmpty()){auditTrouble(f.getKey(),new IOException(bad));continue;}
                byte[] b=AuditFiles.bytes(f.getKey(),f.getValue());if(b!=null){out.put(f.getKey(),b);kept.add(f.getKey());}}
            agent.put("audit",AuditFiles.declared(kept));
            String text=AuditMarkdown.of(auditFiles);
            byte[] rest=out.get("REPORT.md");
            out.put("REPORT.md",((rest==null?"# APK Explorer · "+pkg+"\n":new String(rest,StandardCharsets.UTF_8))+"\n"+text).getBytes(StandardCharsets.UTF_8));
        }
        byte[] agentBytes=ActionPolicy.fitting(agent,"events","edges");
        if(agentBytes==null)throw new IOException(Txt.t("agent.json supera el tamaño máximo","agent.json is over the size limit"));
        out.put("agent.json",agentBytes);
        return out;
    }
    /** Streams the archive: screenshots are copied from disk one by one, never held together in memory. */
    public void writeZip(OutputStream target)throws IOException{
        Map<String,byte[]> extra;
        try{extra=generated();}catch(IOException e){throw e;}catch(Exception e){throw new IOException(human(e),e);}
        ZipOutputStream z=new ZipOutputStream(new BufferedOutputStream(target,64*1024));
        for(Map.Entry<String,byte[]> e:extra.entrySet()){z.putNextEntry(new ZipEntry(e.getKey()));z.write(e.getValue());z.closeEntry();}
        addDir(z,dir,"");
        z.finish();z.flush();
    }
    /**
     * Writes the generated reports (agent.json, route.json, REPORT.md…) next to the captures, so the session can be read and
     * exported later without this engine. Only once the session has ended: the model belongs to the engine thread until then.
     */
    void writeReports()throws Exception{
        if(running)throw new IllegalStateException(Txt.t("La sesión sigue en marcha","The session is still running"));
        if(!dir.isDirectory())return;
        for(Map.Entry<String,byte[]> e:generated().entrySet()){
            File f=new File(dir,e.getKey()),tmp=new File(dir,e.getKey()+".tmp");
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(e.getValue());}
            if(!tmp.renameTo(f))throw new IOException(Txt.t("No se pudo guardar ","Could not save ")+e.getKey());
        }
    }
    public byte[] zip()throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        writeZip(out);
        return out.toByteArray();
    }
    private static void names(File folder,String prefix,Set<String> into){
        File[] kids=folder.listFiles();
        if(kids!=null)for(File k:kids)if(k.isDirectory())names(k,prefix+k.getName()+"/",into);else into.add(prefix+k.getName());
    }
    private void addDir(ZipOutputStream z,File folder,String prefix)throws IOException{
        File[] kids=folder.listFiles();if(kids==null)return;
        Arrays.sort(kids);
        for(File k:kids){
            String name=prefix+k.getName();
            if(k.isDirectory()){if(prefix.isEmpty()&&!k.getName().equals("screens"))continue;addDir(z,k,name+"/");}
            else if(ActionPolicy.exportableEntry(name)){z.putNextEntry(new ZipEntry(name));java.nio.file.Files.copy(k.toPath(),z);z.closeEntry();}
        }
    }

    /** Removes this run's working folder and those left by older runs that never finished (a later one may be running). */
    private static void cleanPcRoot(File root,Engine e){
        try{
            for(JSONObject s:AgentSessions.list(root)){
                String id=s.getString("session_id");
                if(id.equals(e.id())||AgentSessions.started(new File(root,id))<AgentSessions.started(e.sessionFolder()))AgentSessions.delete(new File(root,id));
            }
            if(!root.delete()&&root.isDirectory())System.err.println(Txt.t("Queda otra sesión del PC en ","Another PC session is left in ")+root);
        }catch(Exception ex){ex.printStackTrace();}
    }
    /**
     * Explicit shell QA entrypoint; not an exported Android component. Same safety policy as the app. Agents should use
     * {@link Mcp} instead. A new session works in {@link #PC_ROOT}, never in the app's folder or the agents'.
     */
    public static void main(String[] args)throws Exception {
        Looper.prepareMainLooper();
        Object activityThread=Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        Context ctx=(Context)activityThread.getClass().getMethod("getSystemContext").invoke(activityThread);
        Engine e;
        if(args.length>4&&args[3].equals("audit")){
            AuditRequest r;
            try{r=AuditRequest.parse(new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(args[4])),StandardCharsets.UTF_8));}
            catch(IllegalArgumentException x){System.out.println(x.getMessage());System.exit(2);return;}
            // Nobody can ask for a capture from here: a manual audit is the app's or the MCP server's.
            if(r.mode.equals("observe")||!r.pkg.equals(args[0])){System.out.println("audit: explore or replay of the same package");System.exit(2);return;}
            e=audit(ctx,r);
        }else if(args.length>3&&args[3].equals("resume"))e=new Engine(ctx,args[0],Integer.parseInt(args[1]),true);
        else if(args.length>3)e=new Engine(ctx,args[0],new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(args[3])),StandardCharsets.UTF_8));
        else e=new Engine(ctx,args[0],Integer.parseInt(args[1]));
        // One-shot runs from a computer (explorer.py --inspect, replay_capture.py): the archive is what they keep, so the
        // working folder is apart from the app's and the agents' and goes away once the archive is written.
        File pcRoot=new File(PC_ROOT);
        if(!e.resume)e.inFolder(new File(pcRoot,e.id()));
        new Thread(()->{e.run();
            boolean saved=false;
            try(OutputStream out=new FileOutputStream(args[2])){e.writeZip(out);saved=true;System.out.println(e.status);}catch(Exception ex){ex.printStackTrace();}
            if(!e.resume&&!e.refusedAtStart()&&saved)cleanPcRoot(pcRoot,e);
            System.exit(e.report.optString("status").equals("error")?1:0);}).start();
        Looper.loop();
    }
}

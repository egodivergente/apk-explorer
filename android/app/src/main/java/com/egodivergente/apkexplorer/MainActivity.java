package com.egodivergente.apkexplorer;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import android.window.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import rikka.shizuku.Shizuku;

/** Owns the state and every privileged or storage operation; ExplorerUi only draws it. */
public final class MainActivity extends Activity {
    private static final String SHIZUKU="moe.shizuku.privileged.api";
    private static final int ASK_SHIZUKU=1, PICK_DESTINATION=20, ASK_OVERLAY=21, ASK_NOTIFICATIONS=42;

    private final ExplorerUi.State s=new ExplorerUi.State();
    private volatile IExplorer service;
    /** Shizuku keeps an engine of the same version alive across updates, so it moves whenever the engine or its interface does. */
    private static final int ENGINE_VERSION=BuildConfig.VERSION_CODE*100+3;
    private ExplorerUi screen;
    private SessionStore store;
    private String drawnPage="", engineMessage="", finishedId="", currentSession="", pendingArchiveId="", pendingMode="";
    /** An audit about to start, or under way: which session it goes through again or is compared with, and how many rounds. */
    private String auditOf="";
    private int statusFailures, rounds=1;
    private boolean auditing;
    private boolean connecting, destroyed, backTaken;
    private volatile boolean pollBusy, collecting;
    private File exportFile;
    private AlertDialog ready;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final OnBackInvokedCallback toExplore=()->go("explore");

    // ---------- link with Shizuku ----------
    private final Shizuku.UserServiceArgs serviceArgs=new Shizuku.UserServiceArgs(new ComponentName(BuildConfig.APPLICATION_ID,ExplorerService.class.getName())).daemon(false).processNameSuffix("engine").version(ENGINE_VERSION);
    private final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){
            if(destroyed)return;
            IExplorer engine=IExplorer.Stub.asInterface(binder);
            service=engine;CaptureControlsService.engine=engine;connecting=false;statusFailures=0;handler.removeCallbacks(giveUp);
            String language=getResources().getConfiguration().getLocales().get(0).getLanguage();
            io.execute(()->{try{engine.language(language);}catch(Exception ignored){}forgetDeleted(engine);});
            home();refreshResume();refreshRecover();
        }
        public void onServiceDisconnected(ComponentName name){lostEngine();}
    };
    private final Runnable giveUp=()->{if(!connecting)return;connecting=false;home();showMessage(getString(R.string.link_failed));};
    private final Shizuku.OnRequestPermissionResultListener permission=(code,grant)->{if(grant==PackageManager.PERMISSION_GRANTED)connect();else showMessage(getString(R.string.shizuku_denied));};
    private final Shizuku.OnBinderReceivedListener started=()->handler.post(()->{if(destroyed)return;refreshLink();if(s.link==ExplorerUi.Link.CONNECT)connect();else home();});

    private void refreshLink(){
        if(service!=null){s.link=ExplorerUi.Link.READY;return;}
        if(connecting){s.link=ExplorerUi.Link.CONNECTING;return;}
        try{s.link=!Shizuku.pingBinder()?installed(SHIZUKU)?ExplorerUi.Link.OPEN:ExplorerUi.Link.INSTALL
            :Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED?ExplorerUi.Link.CONNECT:ExplorerUi.Link.GRANT;}
        catch(Exception e){s.link=ExplorerUi.Link.OPEN;}
    }
    private boolean installed(String pkg){try{getPackageManager().getPackageInfo(pkg,0);return true;}catch(PackageManager.NameNotFoundException e){return false;}}
    private void connect(){
        refreshLink();
        try{switch(s.link){
            case INSTALL:
                try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("market://details?id="+SHIZUKU)));}
                catch(ActivityNotFoundException e){startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(getString(R.string.shizuku_url))));}
                return;
            case OPEN:Intent launch=getPackageManager().getLaunchIntentForPackage(SHIZUKU);if(launch!=null)startActivity(launch);else showMessage(getString(R.string.shizuku_blocked));return;
            case GRANT:Shizuku.requestPermission(ASK_SHIZUKU);return;
            case CONNECT:connecting=true;home();handler.postDelayed(giveUp,15000);Shizuku.bindUserService(serviceArgs,connection);return;
            default:
        }}catch(Exception e){connecting=false;handler.removeCallbacks(giveUp);home();showMessage(getString(R.string.link_failed));}
    }
    private void lostEngine(){
        if(destroyed)return;
        service=null;CaptureControlsService.engine=null;connecting=false;s.active=false;s.resumeInfo=s.recoverInfo="";
        home();showMessage(getString(R.string.link_lost));
    }

    // ---------- lifecycle ----------
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        Txt.use(getResources().getConfiguration().getLocales().get(0).getLanguage());
        Shizuku.addRequestPermissionResultListener(permission);
        store=SessionStore.forFiles(getFilesDir());
        s.pkg=getPreferences(0).getString("package","");if(!s.pkg.isEmpty()&&!installed(s.pkg))s.pkg="";
        s.limit=CaptureLimit.stored(getPreferences(0).getInt("limit",CaptureLimit.INITIAL));
        if(state!=null){s.page=state.getString("page","explore");pendingArchiveId=state.getString("archive","");finishedId=state.getString("finished","");pendingMode=state.getString("pending","");auditing=state.getBoolean("auditing");auditOf=state.getString("audit_of","");rounds=state.getInt("rounds",1);exportFile=exportTemp(state.getString("export",""));}
        home();
        final String restoreId=pendingArchiveId;
        io.execute(()->{
            if(!CaptureControlsService.alive&&!CaptureControlsService.saving){File[] left=getCacheDir().listFiles((dir,name)->temporaryVideo(name));if(left!=null)for(File f:left)f.delete();}
            String problem="";
            try{store.migrateLegacy();}catch(Exception e){problem=getString(R.string.legacy_failed);}
            File restored=store.byId(restoreId),latest=restored!=null?restored:store.latest(),ref=store.reference();String failed=problem;
            handler.post(()->{if(destroyed)return;pendingArchiveId="";if(s.archive==null)s.archive=latest;s.reference=ref;home();if(!failed.isEmpty())showMessage(failed);});
        });
        Shizuku.addBinderReceivedListenerSticky(started);
        handler.post(poll);
    }
    @Override protected void onResume(){super.onResume();if(s.archive==null&&CaptureControlsService.savedArchive!=null)s.archive=CaptureControlsService.savedArchive;home();}
    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("page",s.page);state.putString("archive",s.archive==null?pendingArchiveId:s.archive.getName().replace(".zip",""));
        state.putString("finished",finishedId);state.putString("pending",pendingMode);state.putBoolean("auditing",auditing);state.putString("audit_of",auditOf);state.putInt("rounds",rounds);state.putString("export",exportFile==null?"":exportFile.getName());super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy(){destroyed=true;handler.removeCallbacksAndMessages(null);Shizuku.removeRequestPermissionResultListener(permission);Shizuku.removeBinderReceivedListener(started);io.shutdown();super.onDestroy();}

    /** Turning the phone redraws the page; whatever is open on top, a gallery or a half-made selection, stays. */
    @Override public void onConfigurationChanged(android.content.res.Configuration now){super.onConfigurationChanged(now);home();}

    // ---------- drawing ----------
    private void home(){
        if(destroyed)return;
        refreshLink();s.floating=canFloat();s.declined=!s.floating&&getPreferences(0).getBoolean("notification_only",false);
        s.scroll=screen!=null&&s.page.equals(drawnPage)?screen.scrollY():0;drawnPage=s.page;
        screen=new ExplorerUi(this,s,events);screen.render();
        boolean away=!s.page.equals("explore");
        if(away!=backTaken){backTaken=away;if(away)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,toExplore);else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(toExplore);}
    }
    private void go(String page){if(!s.active)s.message="";s.page=page;home();}
    /** Shown under the heading; a toast repeats it only when the heading is out of sight. */
    private void showMessage(String value){handler.post(()->{
        if(destroyed)return;
        s.message=value==null||value.isEmpty()?getString(R.string.unknown_error):value;
        if(screen!=null)screen.setStatus(s.message);
        if(screen==null||screen.scrollY()>0)Toast.makeText(this,s.message,Toast.LENGTH_LONG).show();
    });}
    private String appName(String pkg){return GalleryView.appName(this,pkg);}

    private final ExplorerUi.Events events=new ExplorerUi.Events(){
        public void navigate(String page){go(page);}
        public void choose(String pkg){s.pkg=pkg;getPreferences(0).edit().putString("package",pkg).apply();home();}
        public void limit(int n){s.limit=n;getPreferences(0).edit().putInt("limit",n).apply();}
        public void connect(){MainActivity.this.connect();}
        public void start(boolean manual){plain();begin(manual?"observe":"explore");}
        public void repeat(){plain();begin("replay");}
        public void stop(){s.message=getString(R.string.stopping);screen.setStatus(s.message);
            // Through the service whenever it is there, so its button and its notification go at once.
            if(CaptureControlsService.alive)try{startService(new Intent(MainActivity.this,CaptureControlsService.class).setAction(CaptureControlsService.STOP));return;}catch(IllegalStateException ignored){}
            stopEngine(service);
        }
        public void floating(){pendingMode="";askOverlay();}
        public void gallery(){if(s.archive!=null)GalleryView.show(MainActivity.this,s.archive);}
        public void retrieve(){retrieveLatest();}
        public void export(boolean before){reviewExport(before?s.reference:s.archive);}
        public void save(){saveReference();}
        public void history(){showHistory();}
        public void compare(){if(s.reference!=null&&s.archive!=null&&!s.reference.equals(s.archive))ComparisonView.show(MainActivity.this,s.reference,s.archive);else showMessage(getString(R.string.compare_needs_after));}
        public void resume(){plain();confirmAutomatic("resume");}
        public void recover(){recoverManual();}
        public void wipe(){deleteEverything();}
        public SessionStore.Session session(File file){return store.session(file);}
        public void audit(String scope,int count){if(scope.equals("explore"))limit(count);MainActivity.this.audit(scope,scope.equals("replay")?count:1,scope.equals("replay")?s.reference:null);}
        public void seeAudit(boolean compare){openAudit(compare);}
        public void capabilities(String scope,java.util.function.Consumer<String[]> then){
            final IExplorer e=service;final String chosen=s.pkg;final File ref=s.reference;
            io.execute(()->{String[] found=null;try{
                SessionStore.Session x=scope.equals("replay")?store.session(ref):null;
                if(e!=null)found=AuditLook.able(new JSONArray(e.capabilities(x==null?chosen:x.pkg)));
            }catch(Exception ex){android.util.Log.w("APKExplorer","capabilities: "+ex);}
            final String[] said=found;handler.post(()->{if(!destroyed)then.accept(said);});});
        }
    };

    // ---------- auditing ----------
    private void plain(){if(s.active)return;auditing=false;auditOf="";rounds=1;}
    /** @param of session whose steps are done again, or that the new audit will be compared with; null for a first one */
    private void audit(String mode,int times,File of){
        if(s.active)return;
        auditing=true;rounds=times;auditOf=of==null?"":of.getName().replace(".zip","");begin(mode);
    }
    private SharedPreferences links(){return getSharedPreferences("audits",0);}
    /** Remembers what a repeated audit has to be compared with. */
    private void linked(File archive,JSONObject data){
        if(archive==null||!auditing||auditOf.isEmpty()||!data.optBoolean("audit"))return;
        String id=archive.getName().replace(".zip","");if(!id.equals(auditOf))links().edit().putString(id,auditOf).apply();
        auditing=false;auditOf="";
    }
    private void openAudit(boolean compare){
        final File now=s.archive,ref=s.reference;if(now==null)return;
        io.execute(()->{
            File earlier=compare?ref:store.byId(links().getString(now.getName().replace(".zip",""),""));if(earlier==null)earlier=ref;
            final File base=now.equals(earlier)?null:earlier;
            handler.post(()->{if(destroyed)return;AuditView.show(this,now,base,compare,new AuditView.Actions(){
                public void repeat(boolean manual){
                    if(!manual){audit("replay",1,now);return;}
                    io.execute(()->{SessionStore.Session x=store.session(now);handler.post(()->{if(destroyed||x==null||s.active)return;if(!installed(x.pkg)){showMessage(getString(R.string.audit_not_installed,appName(x.pkg)));return;}events.choose(x.pkg);audit("observe",1,now);});});
                }
                public void export(){reviewExport(now);}
            });});
        });
    }

    // ---------- running a session ----------
    private void begin(String mode){
        if(s.active)return;
        if(service==null){connect();return;}
        if(connecting||collecting||CaptureControlsService.saving||(CaptureControlsService.alive&&!CaptureControlsService.savedSession.equals(currentSession))){showMessage(getString(R.string.wait_saving));return;}
        if(!mode.equals("replay")&&s.pkg.isEmpty())return;
        if(!mode.equals("observe")){confirmAutomatic(mode);return;}
        if(canFloat()){if(canNotify())startMode(mode);else askNotifications(mode);return;}
        if(!s.declined){
            new AlertDialog.Builder(this).setTitle(R.string.overlay_title).setMessage(R.string.overlay_body)
                .setPositiveButton(R.string.allow,(d,w)->{pendingMode=mode;askOverlay();}).setNegativeButton(R.string.use_notification,(d,w)->{declineOverlay();begin(mode);}).show();
            return;
        }
        if(canNotify()){startMode(mode);return;}
        new AlertDialog.Builder(this).setTitle(R.string.notification_title).setMessage(R.string.notification_body)
            .setPositiveButton(R.string.allow,(d,w)->askNotifications(mode)).setNegativeButton(R.string.cancel,null).show();
    }
    private boolean canFloat(){return Settings.canDrawOverlays(this);}
    /** Asked once: from then on it captures from the notification, and the menu offers the button again. */
    private void declineOverlay(){getPreferences(0).edit().putBoolean("notification_only",true).apply();s.declined=true;}
    private void askOverlay(){
        try{startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())),ASK_OVERLAY);}
        catch(ActivityNotFoundException e){overlayAnswered();}
    }
    /** Back from Android's settings: the session that was about to start goes on, with the button or without it. */
    private void overlayAnswered(){
        String mode=pendingMode;pendingMode="";
        if(!canFloat())declineOverlay();
        home();
        if(!mode.isEmpty())begin(mode);
    }
    private void confirmAutomatic(String mode){new AlertDialog.Builder(this).setTitle(R.string.auto_title).setMessage(R.string.auto_body)
        .setPositiveButton(R.string.auto_start,(d,w)->{if(canNotify())startConfirmed(mode);else askNotifications(mode);}).setNegativeButton(R.string.cancel,null).show();}
    private void startConfirmed(String mode){if(mode.equals("resume"))startResume();else startMode(mode);}
    private boolean canNotify(){return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED;}
    /** The notification says what is going on and carries the button to stop it. Capturing by hand depends on it when there is no floating button. */
    private void askNotifications(String mode){pendingMode=mode;requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},ASK_NOTIFICATIONS);}
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] grants){
        super.onRequestPermissionsResult(request,names,grants);
        if(request!=ASK_NOTIFICATIONS)return;
        String mode=pendingMode;pendingMode="";
        if(mode.isEmpty()||grants.length==0)return;
        if(grants[0]==PackageManager.PERMISSION_GRANTED||!mode.equals("observe")||canFloat()){if(!s.active)startConfirmed(mode);return;}
        // Android stops asking after two refusals: from then on the only way is the app's settings.
        if(shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)){showMessage(getString(R.string.notification_needed));return;}
        new AlertDialog.Builder(this).setTitle(R.string.notification_title).setMessage(R.string.notification_needed)
            .setPositiveButton(R.string.open_settings,(d,w)->startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()))).setNegativeButton(R.string.cancel,null).show();
    }
    private interface Launch { String run(IExplorer engine)throws Exception; }
    private void startMode(String mode){
        final String pkg=s.pkg,of=auditOf;final int count=s.limit,times=rounds;final boolean audit=auditing;
        launch(mode,getString(R.string.preparing),e->{
            if(audit){
                String target=pkg,plan="";
                if(mode.equals("replay")){File from=store.byId(of);if(from==null)throw new IOException(getString(R.string.no_reference));plan=readReplayRoute(from);target=new JSONObject(plan).optString("package");}
                String request=AuditRequest.of(target,mode,count,plan,times);
                if(request.length()>450_000)throw new IOException(getString(R.string.reference_too_long));
                return e.startAudit(request);
            }
            if(mode.equals("observe"))return e.startObserve(pkg);
            if(mode.equals("explore"))return e.start(pkg,count);
            File ref=store.reference();if(ref==null)throw new IOException(getString(R.string.no_reference));
            return e.replay(readReplayRoute(ref));
        });
    }
    private void startResume(){
        if(s.active||collecting||CaptureControlsService.saving||CaptureControlsService.alive||service==null||s.resumeInfo.isEmpty())return;
        final String pkg=s.resumeInfo.split("\\|",2)[0];final int count=s.limit;
        s.pkg=pkg;launch("explore",getString(R.string.resuming),e->e.resume(pkg,count));
    }
    private void launch(String mode,String message,Launch action){
        final IExplorer engine=service;if(engine==null){connect();return;}
        s.mode=mode;s.active=true;s.message=message;s.page="explore";home();
        io.execute(()->{try{
            String result=action.run(engine);
            JSONObject data=new JSONObject(engine.statusData());
            if(!data.optBoolean("running"))throw new IOException(result.isEmpty()?data.optString("message"):result);
            handler.post(()->{
                if(destroyed){stopEngine(engine);return;}
                CaptureControlsService.engine=engine;CaptureControlsService.lastError="";
                // Android refuses it when the person has already left the app: without its controls there is no session.
                try{startForegroundService(new Intent(this,CaptureControlsService.class).putExtra("mode",mode));}
                catch(IllegalStateException e){stopEngine(engine);s.active=false;home();showMessage(getString(R.string.start_interrupted));return;}
                updateStatus(data);
                if(mode.equals("observe")&&canFloat())openTarget();
                else if(mode.equals("observe"))ready=new AlertDialog.Builder(this).setTitle(R.string.observe_ready_title).setMessage(getString(R.string.observe_ready_body,appName(s.pkg)))
                    .setPositiveButton(getString(R.string.open_app,appName(s.pkg)),(d,w)->openTarget()).setNegativeButton(R.string.close,null).show();
            });
        }catch(Exception e){
            try{engine.stop();}catch(Exception ignored){}
            handler.post(()->{s.active=false;home();showMessage(e.getMessage());});
        }});
    }
    private void stopEngine(IExplorer e){if(e!=null)new Thread(()->{try{e.stop();}catch(Exception ex){showMessage(ex.getMessage());}},"stop-inspection").start();}
    private void openTarget(){Intent open=getPackageManager().getLaunchIntentForPackage(s.pkg);if(open!=null)startActivity(open);}
    private String readReplayRoute(File ref)throws Exception {
        JSONObject check=ArchiveValidator.validate(ref);if(!check.optBoolean("ok"))throw new IOException(getString(R.string.reference_invalid));
        if("observe".equals(check.optString("mode")))throw new IOException(getString(R.string.reference_manual));
        if(!check.optBoolean("route_ok"))throw new IOException(getString(R.string.reference_no_route));
        try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(ref)){
            java.util.zip.ZipEntry entry=zip.getEntry("route.json");if(entry==null)throw new IOException(getString(R.string.reference_no_route));
            String plan;try(InputStream in=zip.getInputStream(entry)){byte[] bytes=in.readNBytes(ActionPolicy.MAX_JSON_BYTES+1);if(bytes.length>ActionPolicy.MAX_JSON_BYTES)throw new IOException(getString(R.string.reference_no_route));plan=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);}
            JSONObject route=ArchiveValidator.validateRoute(plan);if(!route.optBoolean("ok"))throw new IOException(route.getJSONArray("errors").optString(0,getString(R.string.reference_no_route)));
            entry=zip.getEntry("agent.json");if(entry==null)return sendable(new JSONObject(plan));
            try(InputStream in=zip.getInputStream(entry)){return sendable(ActionPolicy.withCaptureSteps(new JSONObject(plan),new JSONObject(new String(in.readNBytes(ActionPolicy.MAX_JSON_BYTES),java.nio.charset.StandardCharsets.UTF_8)).optJSONArray("states")));}
        }
    }

    /** Android moves at most 1 MB between processes in one go, and text takes two bytes a letter. */
    private String sendable(JSONObject plan)throws IOException{
        String text=plan.toString();if(text.length()>450_000)throw new IOException(getString(R.string.reference_too_long));return text;
    }

    // ---------- following the engine ----------
    private final Runnable poll=new Runnable(){public void run(){
        if(destroyed)return;
        final IExplorer e=service;
        if(e!=null&&!pollBusy){pollBusy=true;io.execute(()->{try{
            JSONObject data=new JSONObject(e.statusData());handler.post(()->{statusFailures=0;updateStatus(data);});
        }catch(Exception ex){handler.post(()->{if(e==service&&++statusFailures>=3)lostEngine();});}
        finally{pollBusy=false;}});}
        handler.postDelayed(this,1200);
    }};
    private void updateStatus(JSONObject data){
        if(destroyed)return;
        String id=data.optString("session_id"),state=data.optString("state");currentSession=id;
        boolean was=s.active;s.active=data.optBoolean("running");
        if(!s.active&&ready!=null){ready.dismiss();ready=null;}
        boolean review=s.active&&data.optBoolean("analyzing"),turned=review!=s.analyzing;s.analyzing=review;s.audit=s.active&&data.optBoolean("audit");s.target=data.optString("package");
        String next=state.equals("stopping")&&!review?getString(R.string.stopping):data.optString("message");
        boolean changed=!next.equals(engineMessage);engineMessage=next;
        if(s.active){s.mode=data.optString("mode",s.mode);if(was&&!changed&&!turned)return;s.message=next;if(was&&!turned)screen.setStatus(next);else home();return;}
        if(id.isEmpty()){if(was)home();return;}
        if(!id.equals(finishedId)){
            if(id.equals(CaptureControlsService.savedSession)){
                finishedId=id;s.message=CaptureControlsService.lastError.isEmpty()?next:CaptureControlsService.lastError;
                if(CaptureControlsService.savedArchive!=null){s.archive=CaptureControlsService.savedArchive;linked(s.archive,data);s.page=pageAfter(data);}
                refreshResume();refreshRecover();home();return;
            }
            if(!CaptureControlsService.alive&&!collecting)retrieveLatest();
        }
        if(was||changed){s.message=next;home();}
    }
    /** A repeated run is made to be compared; any other session is made to be looked at. */
    private String pageAfter(JSONObject data){return data.optString("mode").equals("replay")&&!data.optBoolean("audit")&&s.reference!=null?"compare":"results";}
    private void refreshResume(){final IExplorer e=service;if(e!=null)io.execute(()->{try{String value=e.resumable();handler.post(()->{if(value.equals(s.resumeInfo))return;s.resumeInfo=value;if(!s.active)home();});}catch(Exception ignored){}});}
    /** Manual sessions that were cut short. One that did reach the app, but could not be told to the engine, is told now. */
    private void refreshRecover(){if(destroyed)return;final IExplorer e=service;if(e!=null)io.execute(()->{try{
        String value=e.recoverable();
        for(int i=0;i<50&&!value.isEmpty();i++){
            String[] p=value.split("\\|");long started=Long.parseLong(p[1]);
            if(!store.hasManual(p[0],started))break;
            e.kept(p[0],started);value=e.recoverable();
        }
        final String found=value;
        handler.post(()->{if(e!=service||found.equals(s.recoverInfo))return;s.recoverInfo=found;if(!s.active)home();});
    }catch(Exception ex){android.util.Log.w("APKExplorer","recoverable: "+ex);}});}
    /** The engine turns the cut session into its latest one, and from there it is saved like any other. */
    private void recoverManual(){
        final IExplorer e=service;final String[] p=s.recoverInfo.split("\\|");
        if(e==null||p.length<3||s.active)return;
        if(collecting||CaptureControlsService.saving||CaptureControlsService.alive){showMessage(getString(R.string.wait_saving));return;}
        plain();s.recoverInfo="";s.message=getString(R.string.recovering);home();
        io.execute(()->{
            String problem;try{problem=e.recover(p[0],Long.parseLong(p[1]));}catch(Exception ex){problem=getString(R.string.link_lost);}
            final String why=problem;
            handler.post(()->{if(destroyed)return;if(why.isEmpty())retrieveLatest();else{showMessage(why);refreshRecover();}});
        });
    }
    private void retrieveLatest(){
        final IExplorer e=service;if(e==null){showMessage(getString(R.string.retrieve_needs_engine));return;}
        if(collecting)return;collecting=true;
        io.execute(()->{try{
            JSONObject data=new JSONObject(e.statusData());
            if(data.optBoolean("running"))throw new IOException(getString(R.string.session_running));
            String id=data.optString("session_id");File found;
            if(!id.isEmpty()&&id.equals(CaptureControlsService.savedSession)&&CaptureControlsService.savedArchive!=null)found=CaptureControlsService.savedArchive;
            else{
                if(!id.isEmpty()&&data.optInt("captures")==0){CaptureControlsService.savedSession=id;CaptureControlsService.savedArchive=null;handler.post(()->{finishedId=id;home();showMessage(data.optString("message"));});return;}
                ParcelFileDescriptor pipe=e.exportZip();if(pipe==null)throw new IOException(getString(R.string.nothing_to_retrieve));
                try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(pipe)){found=store.importArchive(in);}
                CaptureControlsService.settle(e,store,found);
            }
            CaptureControlsService.savedSession=id;CaptureControlsService.savedArchive=found;
            handler.post(()->{if(s.message.equals(getString(R.string.recovering)))s.message=data.optString("message");finishedId=id;s.archive=found;linked(found,data);s.page=pageAfter(data);home();});
        }catch(Exception ex){handler.post(()->finishedId=currentSession);showMessage(ex.getMessage());}finally{collecting=false;handler.post(this::refreshRecover);}});
    }

    // ---------- sessions ----------
    private void saveReference(){
        if(s.archive==null)return;
        final File selected=s.archive;
        Runnable save=()->io.execute(()->{try{
            JSONObject valid=ArchiveValidator.validate(selected);if(!valid.optBoolean("ok"))throw new IOException(getString(R.string.session_unreadable));
            store.setReference(selected);boolean visualOnly=!valid.optBoolean("route_ok");
            handler.post(()->{s.reference=selected;go("compare");if(visualOnly)showMessage(getString(R.string.reference_visual_only));});
        }catch(Exception e){showMessage(e.getMessage());}});
        if(s.reference==null){save.run();return;}
        new AlertDialog.Builder(this).setTitle(R.string.change_reference_title).setMessage(R.string.change_reference_body)
            .setPositiveButton(R.string.use_as_reference,(d,w)->save.run()).setNegativeButton(R.string.cancel,null).show();
    }
    private void showHistory(){io.execute(()->{
        List<SessionStore.Session> all=store.list();
        handler.post(()->{
            if(destroyed)return;
            if(all.isEmpty()){showMessage(getString(R.string.no_sessions));return;}
            boolean comparing=s.page.equals("compare");
            screen.sessions(all,x->{s.archive=x.file;go(comparing&&!x.reference?"compare":"results");},this::deleteSession);
        });
    });}
    private void deleteSession(SessionStore.Session x){io.execute(()->{try{
        boolean inUse=store.latestOfKind(x);
        store.delete(x.file);links().edit().remove(x.id).apply();if(x.file.equals(CaptureControlsService.savedArchive))CaptureControlsService.savedArchive=null;
        Set<String> copies=new HashSet<>(getPreferences(0).getStringSet("forget",Collections.emptySet()));
        copies.add(x.pkg+"|"+x.mode+"|"+inUse+"|"+x.createdAt);getPreferences(0).edit().putStringSet("forget",copies).commit();
        forgetDeleted(service);
        File latest=store.latest(),ref=store.reference();
        handler.post(()->{if(x.file.equals(s.archive))s.archive=latest;s.reference=ref;home();refreshResume();showMessage(getString(R.string.session_deleted));});
    }catch(Exception e){showMessage(e.getMessage());}});}
    /** The engine's copy of a deleted session goes too: now, or the next time Shizuku is connected, before anything else runs. */
    private void forgetDeleted(IExplorer engine){
        // Once, whatever comes of it: tried again later it could take a session made since then.
        if(engine!=null&&getPreferences(0).getBoolean("wipe",false))try{engine.clear();getPreferences(0).edit().remove("wipe").commit();}catch(Exception ignored){}
        Set<String> copies=getPreferences(0).getStringSet("forget",Collections.emptySet()),left=new HashSet<>();
        if(engine==null||copies.isEmpty())return;
        for(String copy:copies){
            String[] p=copy.split("\\|");
            try{if(p.length==4&&p[1].equals("observe"))engine.kept(p[0],Long.parseLong(p[3]));if(p.length>=3&&!engine.forget(p[0],p[1],Boolean.parseBoolean(p[2])))left.add(copy);}catch(Exception e){left.add(copy);}
        }
        getPreferences(0).edit().putStringSet("forget",left).commit();
    }
    /** Everything the app keeps: saved sessions, 0.4 leftovers, export temporaries and the engine's own copies. */
    private void deleteEverything(){
        if(s.active||collecting||CaptureControlsService.saving||CaptureControlsService.alive){showMessage(getString(R.string.wait_saving));return;}
        final IExplorer e=service;
        io.execute(()->{try{
            store.wipe();links().edit().clear().apply();
            File[] temporary=getCacheDir().listFiles((dir,name)->name.startsWith("export-review-")||temporaryVideo(name));if(temporary!=null)for(File f:temporary)f.delete();
            CaptureControlsService.savedArchive=null;
            boolean engineToo=false;try{engineToo=e!=null&&e.clear();}catch(Exception ignored){}
            getPreferences(0).edit().putBoolean("wipe",!engineToo).commit();final boolean all=engineToo;
            handler.post(()->{s.archive=null;s.reference=null;s.resumeInfo=s.recoverInfo="";exportFile=null;finishedId=currentSession;home();showMessage(getString(all?R.string.all_deleted:R.string.all_deleted_not_engine));});
        }catch(Exception ex){showMessage(ex.getMessage());}});
    }

    /** Videos being recorded or watched; they only live in the cache while that lasts. */
    private static boolean temporaryVideo(String name){return name.startsWith(VideoPane.PREFIX)||name.equals("recording.mp4")||name.equals("recording.png");}

    // ---------- export ----------
    private void reviewExport(File file){
        if(file==null){showMessage(getString(R.string.no_sessions));return;}
        ExportReview.show(this,file,reviewed->{exportFile=reviewed;startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_TITLE,"apk-explorer-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmm",Locale.ROOT).format(new Date())+".zip"),PICK_DESTINATION);});
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==ASK_OVERLAY){overlayAnswered();return;}
        if(request!=PICK_DESTINATION)return;
        final File source=exportFile;exportFile=null;if(source==null)return;
        if(result!=RESULT_OK||data==null||data.getData()==null){source.delete();return;}
        final Uri uri=data.getData();
        io.execute(()->{
            try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new IOException();in.transferTo(out);showMessage(getString(R.string.exported));}
            catch(Exception e){showMessage(getString(R.string.export_failed));}
            finally{source.delete();}
        });
    }
    /** Only ExportReview temporaries in our cache survive a rotation; nothing else may be deleted later. */
    private File exportTemp(String name){if(name==null||!name.matches("export-review-[0-9A-Za-z_-]+\\.zip"))return null;File f=new File(getCacheDir(),name);return f.isFile()?f:null;}
}

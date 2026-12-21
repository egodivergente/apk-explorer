package com.egodivergente.apkexplorer;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import rikka.shizuku.Shizuku;

public final class MainActivity extends Activity {
    private IExplorer service;
    private ExplorerUi screen;
    private SessionStore store;
    private String selectedPackage="", page="explore", resumeInfo="", connectionLabel="Abrir Shizuku", message="";
    private String runningMode="", finishedId="", currentSession="";
    private int statusFailures;
    private int captureLimit=12;
    private boolean active, connecting, destroyed;
    private volatile boolean pollBusy, collecting;
    private volatile File archive, reference;
    private String pendingArchiveId="";
    private File exportFile;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Shizuku.UserServiceArgs serviceArgs=new Shizuku.UserServiceArgs(new ComponentName("com.egodivergente.apkexplorer",ExplorerService.class.getName())).daemon(false).processNameSuffix("engine").version(BuildConfig.VERSION_CODE);
    private final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){service=IExplorer.Stub.asInterface(binder);CaptureControlsService.engine=service;connecting=false;connectionLabel="Conectado";home();refreshResume();}
        public void onServiceDisconnected(ComponentName name){service=null;CaptureControlsService.engine=null;connecting=false;active=false;message="Conexión perdida. Tus sesiones guardadas se conservan.";refreshConnection();home();}
    };
    private final Shizuku.OnRequestPermissionResultListener permission=(code,grant)->{if(grant==PackageManager.PERMISSION_GRANTED)connect();else showMessage("Permiso denegado. Puedes concederlo desde Shizuku.");};
    private final Runnable poll=new Runnable(){public void run(){
        if(destroyed)return;
        if(service!=null&&!pollBusy){pollBusy=true;final IExplorer e=service;io.execute(()->{try{
            JSONObject data=new JSONObject(e.statusData());handler.post(()->{statusFailures=0;updateStatus(data);});
        }catch(Exception ex){handler.post(()->{if(++statusFailures<3)return;service=null;CaptureControlsService.engine=null;connecting=false;active=false;refreshConnection();showMessage("Conexión perdida. Recupera la sesión cuando el motor vuelva a estar disponible.");});}
        finally{pollBusy=false;}});}
        handler.postDelayed(this,1200);
    }};
    @Override public void onCreate(Bundle state){super.onCreate(state);
        Shizuku.addRequestPermissionResultListener(permission);
        store=SessionStore.forFiles(getFilesDir());selectedPackage=getPreferences(0).getString("package","");captureLimit=getPreferences(0).getInt("limit",12);
        final String restoreId=state==null?"":state.getString("archive","");pendingArchiveId=restoreId;
        if(state!=null){page=state.getString("page","explore");exportFile=exportTemp(state.getString("export",""));}
        refreshConnection();home();
        io.execute(()->{
            try{store.migrateLegacy();}catch(Exception ex){showMessage("No se pudo recuperar una sesión anterior: "+ex.getMessage());}
            File restored=store.byId(restoreId),latest=store.latest(),ref=store.reference();
            handler.post(()->{pendingArchiveId="";if(archive==null)archive=restored!=null?restored:latest;reference=ref;home();});
        });
        if(Shizuku.pingBinder())try{if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED)connect();}catch(Exception ignored){}
        handler.post(poll);
    }
    @Override protected void onResume(){super.onResume();if(store!=null){refreshConnection();if(archive==null&&CaptureControlsService.savedArchive!=null)archive=CaptureControlsService.savedArchive;home();}}
    @Override protected void onSaveInstanceState(Bundle state){state.putString("page",page);state.putString("archive",archive==null?pendingArchiveId:archive.getName().replace(".zip",""));state.putString("export",exportFile==null?"":exportFile.getName());super.onSaveInstanceState(state);}
    private void refreshConnection(){
        if(service!=null){connectionLabel="Conectado";return;}
        if(connecting){connectionLabel="Conectando…";return;}
        try{connectionLabel=!Shizuku.pingBinder()?"Abrir Shizuku":Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED?"Conceder permiso":"Conectar motor";}catch(Exception ignored){connectionLabel="Abrir Shizuku";}
    }
    private void home(){if(destroyed)return;screen=new ExplorerUi(this,page,selectedPackage,captureLimit,active,service!=null,connectionLabel,archive,reference,resumeInfo,runningMode,message,new ExplorerUi.Events(){
        public void navigate(String target){page=target;home();}
        public void choose(String pkg){selectedPackage=pkg;getPreferences(0).edit().putString("package",pkg).apply();home();}
        public void limit(int n){captureLimit=n;getPreferences(0).edit().putInt("limit",n).apply();home();}
        public void connect(){MainActivity.this.connect();}
        public void start(boolean manual){begin(manual?"observe":"explore");}
        public void repeat(){begin("replay");}
        public void stop(){message="Deteniendo…";home();new Thread(()->{try{if(service!=null)service.stop();}catch(Exception ex){showMessage(ex.getMessage());}},"stop-inspection").start();}
        public void gallery(){if(archive!=null)GalleryView.show(MainActivity.this,archive);}
        public void retrieve(){retrieveLatest();}
        public void export(boolean before){reviewExport(before?reference:archive);}
        public void save(){saveReference();}
        public void history(){showHistory();}
        public void compare(){File before=reference;if(before!=null&&archive!=null&&!before.equals(archive))ComparisonView.show(MainActivity.this,before,archive);else showMessage("Elige otra sesión en Resultados para compararla con la referencia.");}
        public void resume(){confirmAutomatic(()->startResume());}
        public void github(){githubDialog();}
    });screen.render();}
    private void begin(String mode){
        if(active)return;
        if(connecting||collecting||CaptureControlsService.saving||(!CaptureControlsService.savedSession.equals(currentSession)&&CaptureControlsService.alive)){showMessage("Espera a que termine el guardado de la sesión.");return;}
        if(service==null){connect();return;}
        if(!mode.equals("replay")&&selectedPackage.isEmpty())return;
        if(mode.equals("observe")){
            if(checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
                new AlertDialog.Builder(this).setTitle("Capturar desde la notificación").setMessage("La notificación permite capturar mientras navegas por la app elegida y terminar la sesión.")
                    .setPositiveButton("Permitir",(d,w)->requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},42)).setNegativeButton("Cancelar",null).show();return;
            }
            startMode(mode);return;
        }
        confirmAutomatic(()->startMode(mode));
    }
    private void confirmAutomatic(Runnable run){new AlertDialog.Builder(this).setTitle("Recorrido automático de pruebas")
        .setMessage("Se pulsarán controles de la app instalada y se comparte su sesión y sus datos. Usa una cuenta o compilación de pruebas. La pantalla virtual no deshace cambios.")
        .setPositiveButton("Iniciar pruebas",(d,w)->run.run()).setNegativeButton("Cancelar",null).show();}
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] grants){super.onRequestPermissionsResult(request,names,grants);if(request==42){if(grants.length>0&&grants[0]==PackageManager.PERMISSION_GRANTED)begin("observe");else showMessage("La captura manual necesita la notificación de Capturar y Terminar.");}}
    private void startMode(String mode){
        final String pkg=selectedPackage;final int count=captureLimit;
        runningMode=mode;active=true;message="Preparando…";page="explore";home();
        io.execute(()->{try{
            String result;
            if(mode.equals("replay")){File ref=store.reference();if(ref==null)throw new IOException("No hay referencia guardada");String plan=readReplayRoute(ref);result=service.replay(plan);}
            else result=mode.equals("observe")?service.startObserve(pkg,count):service.start(pkg,count);
            JSONObject data=new JSONObject(service.statusData());
            if(!data.optBoolean("running"))throw new IOException(result);
            handler.post(()->{CaptureControlsService.engine=service;CaptureControlsService.lastError="";startForegroundService(new Intent(this,CaptureControlsService.class).putExtra("mode",runningMode));updateStatus(data);
                if(mode.equals("observe"))showMessage("Abre "+appName(pkg)+" y pulsa Capturar en la notificación. Explorer no pulsará controles de esa app.");});
        }catch(Exception ex){try{if(service!=null)service.stop();}catch(Exception ignored){}handler.post(()->{active=false;showMessage(ex.getMessage());home();});}});
    }
    private String readReplayRoute(File ref)throws Exception {
        JSONObject check=ArchiveValidator.validate(ref);if(!check.optBoolean("ok"))throw new IOException("La referencia no es válida");
        if("observe".equals(check.optString("mode")))throw new IOException("Esta referencia es manual. Captura otra sesión manual y usa Ver antes y después.");
        if(!check.optBoolean("route_ok"))throw new IOException("Esta referencia no tiene un recorrido válido para repetir");
        try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(ref)){
            java.util.zip.ZipEntry entry=zip.getEntry("route.json");if(entry==null)throw new IOException("La referencia no incluye un recorrido");
            String plan;try(InputStream in=zip.getInputStream(entry)){byte[] bytes=in.readNBytes(1000001);if(bytes.length>1000000)throw new IOException("Recorrido demasiado grande");plan=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);}
            JSONObject route=ArchiveValidator.validateRoute(plan);if(!route.optBoolean("ok"))throw new IOException(route.getJSONArray("errors").optString(0,"Recorrido incompatible"));return plan;
        }
    }
    private void updateStatus(JSONObject data){if(destroyed)return;
        currentSession=data.optString("session_id");
        boolean was=active;active=data.optBoolean("running");runningMode=data.optString("mode",runningMode);
        String next=data.optString("message");if("stopping".equals(data.optString("state")))next="Deteniendo…";boolean changed=!message.equals(next);message=next;
        if(active){if(was!=active)home();else if(screen!=null)screen.setStatus(message);return;}
        String id=data.optString("session_id");
        if(!id.isEmpty()&&!id.equals(finishedId)){
            if(id.equals(CaptureControlsService.savedSession)){finishedId=id;archive=CaptureControlsService.savedArchive;if(!CaptureControlsService.lastError.isEmpty())message=CaptureControlsService.lastError;page="results";refreshResume();home();}
            else if(!CaptureControlsService.alive&&!collecting)retrieveLatest();
        }else if(was||changed)home();
    }
    private void refreshResume(){if(service!=null)io.execute(()->{try{String value=service.resumable();handler.post(()->{resumeInfo=value;if(!active)home();});}catch(Exception ignored){}});}
    private void startResume(){if(active||collecting||CaptureControlsService.saving||CaptureControlsService.alive||service==null||resumeInfo.isEmpty())return;String pkg=resumeInfo.split("\\|")[0];selectedPackage=pkg;runningMode="explore";active=true;message="Reanudando…";home();io.execute(()->{try{String result=service.resume(pkg,captureLimit);JSONObject data=new JSONObject(service.statusData());if(!data.optBoolean("running"))throw new IOException(result);handler.post(()->{CaptureControlsService.engine=service;startForegroundService(new Intent(this,CaptureControlsService.class).putExtra("mode",runningMode));updateStatus(data);});}catch(Exception ex){try{if(service!=null)service.stop();}catch(Exception ignored){}handler.post(()->{active=false;showMessage(ex.getMessage());home();});}});}
    private void retrieveLatest(){if(service==null){showMessage("Conecta el motor para recuperar una sesión no guardada.");return;}if(collecting)return;collecting=true;
        io.execute(()->{try{JSONObject data=new JSONObject(service.statusData());if(data.optBoolean("running")){handler.post(()->showMessage("La sesión sigue activa"));return;}String id=data.optString("session_id");if(id.equals(CaptureControlsService.savedSession)&&CaptureControlsService.savedArchive!=null){archive=CaptureControlsService.savedArchive;}
            else{ParcelFileDescriptor pipe=service.exportZip();if(pipe==null)throw new IOException("No hay una sesión recuperable");try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(pipe)){archive=store.importArchive(in);}}
            finishedId=id;CaptureControlsService.savedSession=id;CaptureControlsService.savedArchive=archive;handler.post(()->{page="results";home();});
        }catch(Exception ex){showMessage(ex.getMessage());}finally{collecting=false;}});
    }
    private void saveReference(){if(archive==null)return;final File selected=archive;Runnable save=()->io.execute(()->{try{JSONObject valid=ArchiveValidator.validate(selected);if(!valid.optBoolean("ok"))throw new IOException("La sesión no es válida");store.setReference(selected);boolean visualOnly=!valid.optBoolean("route_ok");handler.post(()->{reference=selected;page="compare";home();if(visualOnly)showMessage("Referencia visual: su recorrido no se puede repetir. Compara con Ver antes y después.");});}catch(Exception ex){showMessage(ex.getMessage());}});
        if(reference!=null&&!reference.equals(archive))new AlertDialog.Builder(this).setTitle("Cambiar referencia").setMessage("La referencia anterior seguirá disponible en Sesiones.").setPositiveButton("Usar esta sesión",(d,w)->save.run()).setNegativeButton("Cancelar",null).show();else save.run();}
    private void showHistory(){io.execute(()->{List<SessionStore.Session> all=store.list();handler.post(()->{if(all.isEmpty()){showMessage("No hay sesiones guardadas");return;}String[] labels=new String[all.size()];for(int i=0;i<all.size();i++){SessionStore.Session s=all.get(i);labels[i]=appName(s.pkg)+" · "+s.captures+" capturas\n"+android.text.format.DateFormat.format("dd/MM HH:mm",s.createdAt)+(s.reference?" · Referencia":"");}
            new AlertDialog.Builder(this).setTitle("Sesiones guardadas").setItems(labels,(d,w)->{archive=all.get(w).file;page="results";home();}).setNegativeButton("Cerrar",null).show();});});}
    private void reviewExport(File file){if(file==null){showMessage("No hay capturas guardadas");return;}ExportReview.show(this,file,reviewed->{exportFile=reviewed;startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"apk-explorer-"+System.currentTimeMillis()+".zip"),20);});}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==20){File source=exportFile;exportFile=null;if(result==RESULT_OK&&data!=null&&source!=null){Uri uri=data.getData();io.execute(()->{try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new IOException("Destino no disponible");in.transferTo(out);showMessage("ZIP exportado");}catch(Exception ex){showMessage(ex.getMessage());}finally{source.delete();}});}else if(source!=null)source.delete();}}
    /** Only ExportReview temporaries in our cache survive a rotation; nothing else may be deleted later. */
    private File exportTemp(String name){if(name==null||!name.matches("export-review-[0-9A-Za-z_-]+\\.zip"))return null;File f=new File(getCacheDir(),name);return f.isFile()?f:null;}
    private String appName(String pkg){try{return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg,0)).toString();}catch(Exception e){return pkg;}}
    private void connect(){try{refreshConnection();if(!Shizuku.pingBinder()){Intent launch=getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");startActivity(launch!=null?launch:new Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/download/")));return;}
        if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED){Shizuku.requestPermission(1);return;}if(connecting)return;connecting=true;refreshConnection();home();Shizuku.bindUserService(serviceArgs,connection);
    }catch(Exception ex){connecting=false;refreshConnection();showMessage(ex.getMessage());}}
    private void githubDialog(){EditText repo=new EditText(this);repo.setHint("propietario/repositorio");repo.setText(getPreferences(0).getString("repo",""));new AlertDialog.Builder(this).setTitle("Repositorio de GitHub").setView(repo).setPositiveButton("Abrir",(d,w)->{String value=repo.getText().toString().trim();if(!value.matches("[\\w.-]+/[\\w.-]+")){showMessage("Indica propietario/repositorio");return;}getPreferences(0).edit().putString("repo",value).apply();startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/"+value+"/releases")));}).setNegativeButton("Cancelar",null).show();}
    private void showMessage(String value){handler.post(()->{if(destroyed)return;message=value==null?"Error sin detalle":value;if(screen!=null)screen.setStatus(message);Toast.makeText(this,message,Toast.LENGTH_LONG).show();});}
    @Override protected void onDestroy(){destroyed=true;handler.removeCallbacksAndMessages(null);Shizuku.removeRequestPermissionResultListener(permission);io.shutdown();super.onDestroy();}
}

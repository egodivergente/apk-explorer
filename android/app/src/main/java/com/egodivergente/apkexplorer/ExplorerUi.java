package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.*;
import android.content.pm.ResolveInfo;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Task-oriented UI; all privileged or storage operations are explicit callbacks. */
final class ExplorerUi {
    interface Events {
        void navigate(String page); void choose(String pkg); void limit(int count); void connect();
        void start(boolean manual); void repeat(); void stop(); void gallery(); void retrieve();
        void export(boolean before); void save(); void github(); void resume(); void history(); void compare();
    }
    private final Activity a;
    private final String page,pkg,resumeInfo,connectionLabel,mode,message;
    private final int limit;
    private final boolean active,connected;
    private final File archive,reference;
    private final Events events;
    private TextView status;
    private final int bg=0xff171a20,surface=0xff1f242c,muted=0xffa3a9b4,accent=0xffd9b98a;
    ExplorerUi(Activity a,String page,String pkg,int limit,boolean active,boolean connected,String connectionLabel,File archive,File reference,String resumeInfo,String mode,String message,Events events){
        this.a=a;this.page=page;this.pkg=pkg;this.limit=limit;this.active=active;this.connected=connected;this.connectionLabel=connectionLabel;this.archive=archive;this.reference=reference;this.resumeInfo=resumeInfo;this.mode=mode;this.message=message;this.events=events;
    }
    void setStatus(String value){if(status!=null){status.setText(value);status.setVisibility(value==null||value.isEmpty()?View.GONE:View.VISIBLE);}}
    private int dp(int n){return Math.round(a.getResources().getDisplayMetrics().density*n);}
    private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private void gap(LinearLayout p,int h){p.addView(new Space(a),new LinearLayout.LayoutParams(1,dp(h)));}
    private TextView text(LinearLayout p,String value,int size,int color){TextView t=new TextView(a);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(6),0,dp(6));p.addView(t);return t;}
    private Button button(LinearLayout p,String label,boolean primary,Runnable run){
        Button b=new Button(a);b.setText(label);b.setAllCaps(false);b.setTextSize(15);b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setTextColor(primary?bg:Color.WHITE);
        b.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x33888888),shape(primary?accent:surface,18),null));b.setPadding(dp(16),dp(10),dp(16),dp(10));b.setMinimumHeight(dp(56));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(10);p.addView(b,lp);b.setOnClickListener(v->run.run());return b;
    }
    private LinearLayout card(LinearLayout p){LinearLayout c=new LinearLayout(a);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(20),dp(16),dp(20),dp(16));c.setBackground(shape(surface,24));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(16);p.addView(c,lp);return c;}
    private String name(String p){try{return a.getPackageManager().getApplicationLabel(a.getPackageManager().getApplicationInfo(p,0)).toString();}catch(Exception e){return p;}}
    void render(){
        a.getWindow().setStatusBarColor(bg);a.getWindow().setNavigationBarColor(bg);a.getWindow().getDecorView().setSystemUiVisibility(0);
        LinearLayout frame=new LinearLayout(a);frame.setOrientation(LinearLayout.VERTICAL);frame.setBackgroundColor(bg);a.setContentView(frame);
        frame.setOnApplyWindowInsetsListener((v,insets)->{Insets bars=insets.getInsets(WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;});
        ScrollView scroll=new ScrollView(a);scroll.setFillViewport(true);frame.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout root=new LinearLayout(a);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(24),dp(16),dp(24),dp(24));scroll.addView(root);
        LinearLayout top=new LinearLayout(a);top.setGravity(Gravity.CENTER_VERTICAL);root.addView(top);
        TextView brand=new TextView(a);brand.setText("◈  EXPLORER");brand.setTextSize(13);brand.setLetterSpacing(.12f);brand.setTextColor(accent);top.addView(brand,new LinearLayout.LayoutParams(0,dp(48),1));
        Button more=new Button(a);more.setText("⋮");more.setTextSize(26);more.setTextColor(muted);more.setBackgroundColor(Color.TRANSPARENT);more.setContentDescription("Más opciones");top.addView(more,new LinearLayout.LayoutParams(dp(56),dp(56)));more.setOnClickListener(v->menu(more));
        gap(root,18);text(root,page.equals("explore")?"Explora tu app":page.equals("results")?"Tus sesiones":"Antes y después",30,Color.WHITE).setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        status=text(root,message,14,accent);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);setStatus(message);
        if(active){button(root,"Detener y guardar",false,events::stop);gap(root,10);}
        if(page.equals("explore"))explore(root);else if(page.equals("results"))results(root);else compare(root);
        LinearLayout nav=new LinearLayout(a);nav.setPadding(dp(12),dp(8),dp(12),dp(8));frame.addView(nav);
        String[] keys={"explore","results","compare"},labels={"Explorar","Resultados","Comparar"};
        for(int i=0;i<keys.length;i++){final String target=keys[i];boolean selected=page.equals(target);Button tab=new Button(a);tab.setText(labels[i]);tab.setAllCaps(false);tab.setTextSize(13);tab.setTextColor(selected?accent:muted);tab.setBackground(shape(selected?surface:bg,18));tab.setSelected(selected);tab.setStateDescription(selected?"Seleccionada":"");
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(3),0,dp(3),0);tab.setMinHeight(dp(56));nav.addView(tab,lp);tab.setOnClickListener(v->events.navigate(target));}
    }
    private void explore(LinearLayout root){
        LinearLayout app=card(root);text(app,"APLICACIÓN",11,muted).setLetterSpacing(.12f);
        Button choose=button(app,pkg.isEmpty()?"Elegir aplicación":name(pkg)+"  ⌄",false,this::chooseApp);choose.setEnabled(!active);choose.setContentDescription("Elegir aplicación, "+(pkg.isEmpty()?"ninguna elegida":name(pkg)));
        gap(root,16);text(root,"Límite de capturas",15,Color.WHITE);
        RadioGroup levels=new RadioGroup(a);levels.setOrientation(LinearLayout.HORIZONTAL);root.addView(levels);int[] counts={6,12,20};
        for(int count:counts){RadioButton option=new RadioButton(a);option.setText(String.valueOf(count));option.setTextSize(15);option.setTextColor(limit==count?accent:muted);option.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));option.setChecked(limit==count);option.setEnabled(!active);option.setContentDescription(count+" capturas");option.setMinimumHeight(dp(48));levels.addView(option,new RadioGroup.LayoutParams(0,-2,1));option.setOnClickListener(v->{if(!active)events.limit(count);});}
        gap(root,12);
        if(active){text(root,"observe".equals(mode)?"Navega por "+name(pkg)+" y usa Capturar en la notificación.":"Recorrido de pruebas en pantalla virtual.",16,muted);return;}
        if(!connected){Button connect=button(root,connectionLabel,true,events::connect);connect.setEnabled(!connectionLabel.equals("Conectando…"));}
        else{
            button(root,"Solo observar",true,()->{if(pkg.isEmpty())chooseApp();else events.start(true);});
            text(root,"Tú navegas y eliges cada captura desde la notificación. Explorer no pulsa controles.",14,muted);
            button(root,"Recorrido automático de pruebas",false,()->{if(pkg.isEmpty())chooseApp();else events.start(false);});
        }
        if(connected&&resumeInfo!=null&&resumeInfo.contains("|")){String[] r=resumeInfo.split("\\|",2);button(root,"Reanudar pruebas de "+name(r[0]),false,events::resume);}
    }
    private void chooseApp(){
        if(active)return;
        List<ResolveInfo> found=a.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0);found.sort(Comparator.comparing(r->r.loadLabel(a.getPackageManager()).toString(),String.CASE_INSENSITIVE_ORDER));
        Map<String,String> entries=new LinkedHashMap<>();for(ResolveInfo r:found)if(!r.activityInfo.packageName.equals(a.getPackageName()))entries.put(r.activityInfo.packageName,r.loadLabel(a.getPackageManager()).toString());
        LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(20),dp(8),dp(20),dp(8));EditText query=new EditText(a);query.setSingleLine(true);query.setHint("Buscar aplicación");query.setContentDescription("Buscar aplicación");query.setTextColor(Color.WHITE);query.setHintTextColor(muted);box.addView(query,new LinearLayout.LayoutParams(-1,-2));
        ListView list=new ListView(a);box.addView(list,new LinearLayout.LayoutParams(-1,dp(280)));List<String> ids=new ArrayList<>(entries.keySet());ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,new ArrayList<>(entries.values()));list.setAdapter(adapter);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("Elegir aplicación").setView(box).setNegativeButton("Cancelar",null).create();
        query.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int after){}public void afterTextChanged(android.text.Editable e){}public void onTextChanged(CharSequence s,int st,int before,int count){ids.clear();adapter.clear();for(Map.Entry<String,String> e:entries.entrySet())if((e.getValue()+" "+e.getKey()).toLowerCase(Locale.ROOT).contains(s.toString().toLowerCase(Locale.ROOT))){ids.add(e.getKey());adapter.add(e.getValue());}adapter.notifyDataSetChanged();}});
        list.setOnItemClickListener((parent,v,pos,id)->{dialog.dismiss();events.choose(ids.get(pos));});dialog.show();dialog.getWindow().setBackgroundDrawable(shape(surface,28));
    }
    private void results(LinearLayout root){
        button(root,"Sesiones guardadas",false,events::history);
        if(archive==null||!archive.exists()){LinearLayout empty=card(root);text(empty,"Todavía no hay capturas",22,Color.WHITE);text(empty,active?"La sesión está en marcha.":"Empieza una sesión desde Explorar.",15,muted);if(connected&&!active)button(root,"Recuperar última sesión del motor",false,events::retrieve);return;}
        LinearLayout result=card(root);TextView summary=text(result,"Sesión guardada",21,Color.WHITE);TextView detail=text(result,"",14,muted);LinearLayout previews=new LinearLayout(a);result.addView(previews);
        new Thread(()->{try(ZipFile zip=new ZipFile(archive)){
            JSONObject report;try(InputStream in=zip.getInputStream(zip.getEntry("agent.json"))){report=new JSONObject(new String(in.readNBytes(1000000),java.nio.charset.StandardCharsets.UTF_8));}
            JSONArray screens=report.getJSONArray("states");String title=screens.length()+" capturas · "+name(report.getString("package"));String details="v"+report.optString("app_version","?")+" · "+(ArchiveValidator.modeOf(report).equals("observe")?"Manual":ArchiveValidator.modeOf(report).equals("replay")?"Repetición":"Pruebas")+"\n"+report.optString("stop_reason",report.optString("status"));List<Bitmap> thumbs=new ArrayList<>();
            for(int i=0;i<Math.min(3,screens.length());i++)try(InputStream in=zip.getInputStream(zip.getEntry(screens.getJSONObject(i).getString("image")))){BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=4;Bitmap b=BitmapFactory.decodeStream(in,null,options);if(b!=null)thumbs.add(b);}
            a.runOnUiThread(()->{if(a.isDestroyed())return;summary.setText(title);detail.setText(details);for(int i=0;i<thumbs.size();i++){ImageView view=new ImageView(a);view.setImageBitmap(thumbs.get(i));view.setContentDescription("Vista previa de captura "+(i+1));view.setScaleType(ImageView.ScaleType.FIT_CENTER);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(170),1);lp.setMargins(dp(3),dp(12),dp(3),0);previews.addView(view,lp);}});
        }catch(Exception e){a.runOnUiThread(()->summary.setText("No se pudo leer la sesión"));}},"session-preview").start();
        button(root,"Ver capturas",true,events::gallery);button(root,"Revisar y exportar",false,()->events.export(false));button(root,"Usar como referencia",false,events::save);
    }
    private void compare(LinearLayout root){
        if(reference==null){LinearLayout empty=card(root);text(empty,"Elige una referencia",22,Color.WHITE);text(empty,"Selecciona una sesión de Resultados para conservar el antes.",15,muted);button(root,"Ir a Resultados",true,()->events.navigate("results"));return;}
        LinearLayout ref=card(root);text(ref,"REFERENCIA GUARDADA",11,accent);text(ref,reference.getName().replace(".zip",""),15,Color.WHITE);
        Button compare=button(root,"Ver antes y después",true,events::compare);compare.setEnabled(archive!=null&&!archive.equals(reference));
        button(root,"Elegir sesión para el después",false,events::history);
        if(!active){button(root,connected?"Repetir recorrido de pruebas":connectionLabel,false,()->{if(connected)events.repeat();else events.connect();});}
        button(root,"Revisar y exportar referencia",false,()->events.export(true));
    }
    private void menu(View anchor){PopupMenu popup=new PopupMenu(a,anchor);if(connected&&!active)popup.getMenu().add("Recuperar última sesión del motor").setOnMenuItemClickListener(i->{events.retrieve();return true;});popup.getMenu().add("Repositorio de GitHub").setOnMenuItemClickListener(i->{events.github();return true;});popup.getMenu().add("Acerca de APK Explorer").setOnMenuItemClickListener(i->{new AlertDialog.Builder(a).setTitle("APK Explorer "+BuildConfig.VERSION_NAME).setMessage("Solo observar: tú navegas por la app y capturas desde la notificación.\n\nLas pruebas automáticas comparten la sesión y los datos de la app instalada. No se restauran datos ni contenido remoto. La cobertura es parcial.\n\nFuente: "+BuildConfig.SOURCE_REVISION+"\n\nby egodivergente").setPositiveButton("Cerrar",null).setNeutralButton("¿Y ahora a anotarlas? Prueba NoteShot →",(d,w)->{try{a.startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://github.com/egodivergente/noteshot-app")));}catch(ActivityNotFoundException e){setStatus("No hay navegador para abrir el enlace.");}}).show();return true;});popup.show();}
}

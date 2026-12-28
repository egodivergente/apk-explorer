package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.*;

import static com.egodivergente.apkexplorer.GalleryView.*;

/** Reads an audit from its ZIP: summary, issues, map and timeline, with every capture one tap away. Nothing in the file changes. */
final class AuditView {
    /** What it asks of the activity: to go again through what was done, and to choose what to share. */
    interface Actions { void repeat(boolean manual); void export(); }

    private static final class Row {
        final int kind; final String title,detail,image; final int color; final Runnable open;
        Row(int kind,String title,String detail,String image,int color,Runnable open){this.kind=kind;this.title=title;this.detail=detail;this.image=image;this.color=color;this.open=open;}
        static Row heading(String t){return new Row(0,t,"","",0,null);}
        static Row item(String t,String d,String image,int color,Runnable open){return new Row(1,t,d,image==null?"":image,color,open);}
    }

    private final Activity a; private final File archive,base; private final Actions actions;
    private final Dialog dialog; private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final List<Dialog> above=new ArrayList<>();
    private final LruCache<String,Bitmap> thumbs=new LruCache<String,Bitmap>(16*1024*1024){protected int sizeOf(String k,Bitmap b){return b.getByteCount();}};
    private final Set<String> loading=new HashSet<>();
    private ZipFile zip; private String pkg="",version="",baseName=""; private Map<String,JSONObject> files=new HashMap<>(); private JSONObject compared;
    private final Map<String,JSONObject> states=new HashMap<>(),screens=new LinkedHashMap<>();
    private List<JSONObject> issues=new ArrayList<>();
    private int tab,vision; private boolean byScreen,compare;
    private ListView list; private LinearLayout tabs; private TextView info;

    /** @param base an earlier audit of the same app, or null
     *  @param compare whether to open what changed since then straight away */
    static void show(Activity a,File archive,File base,boolean compare,Actions actions){AuditView v=new AuditView(a,archive,base,actions);v.compare=compare;v.open();}
    private AuditView(Activity a,File archive,File base,Actions actions){this.a=a;this.archive=archive;this.base=base;this.actions=actions;dialog=fullScreen(a);}

    private String str(int id,Object... v){return a.getString(id,v);}

    private void open(){
        LinearLayout root=column(a);
        TextView title=label(a,str(R.string.audit_title),24,Color.WHITE);title.setTypeface(medium());title.setAccessibilityHeading(true);root.addView(title);
        info=label(a,str(R.string.checking),14,MUTED);root.addView(info);
        tabs=new LinearLayout(a);root.addView(tabs);
        list=list();root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(closeButton(a,dialog));dialog.setContentView(root);
        dialog.setOnDismissListener(d->{for(Dialog x:new ArrayList<>(above))x.dismiss();io.shutdownNow();closeQuietly(zip);});
        dialog.show();
        try{io.execute(()->{try{
            JSONObject report=ArchiveValidator.validate(archive);
            if(!report.optBoolean("ok"))throw new IOException(report.optJSONArray("errors").optString(0));
            ZipFile z=new ZipFile(archive);JSONObject agent=readAgent(z);
            Map<String,JSONObject> f=AuditFiles.read(z,agent.getString("package"));
            JSONObject c=null;String with="";
            if(base!=null)try(ZipFile old=new ZipFile(base)){
                JSONObject before=readAgent(old);Map<String,JSONObject> g=AuditFiles.read(old,before.getString("package"));
                if(before.getString("package").equals(agent.getString("package"))&&g.containsKey(AuditFiles.ISSUES)){c=AuditCompare.of(g,f);with=before.optString("app_version");}
            }catch(Exception e){android.util.Log.w("APKExplorer","audit before: "+e);}
            JSONObject made=c;String other=with;
            a.runOnUiThread(()->{
                if(!dialog.isShowing()){closeQuietly(z);return;}
                zip=z;files=f;compared=made;baseName=other;pkg=agent.optString("package");version=agent.optString("app_version");
                for(JSONObject s:AuditMarkdown.list(agent.optJSONArray("states")))states.put(s.optString("image"),s);
                if(f.get(AuditFiles.NAVIGATION)!=null)for(JSONObject s:AuditMarkdown.list(f.get(AuditFiles.NAVIGATION).optJSONArray("screens")))screens.put(s.optString("id"),s);
                if(f.get(AuditFiles.ISSUES)!=null)issues=AuditMarkdown.list(f.get(AuditFiles.ISSUES).optJSONArray("issues"));
                info.setText(appName(a,pkg)+(version.isEmpty()?"":" "+version)+" · "+(issues.isEmpty()?str(R.string.audit_no_issues):AuditAnalysis.counted(f.get(AuditFiles.ISSUES))));
                draw();
                if(compare&&compared!=null)changes();else if(compare)Toast.makeText(a,R.string.audit_no_compare,Toast.LENGTH_LONG).show();
            });
        }catch(Exception e){a.runOnUiThread(()->{info.setTextColor(ERROR);info.setText(R.string.session_unreadable);});}});}catch(RejectedExecutionException ignored){}
    }

    // ---------- tabs ----------
    private void draw(){
        tabs.removeAllViews();int[] names={R.string.audit_summary,R.string.audit_issues,R.string.audit_map,R.string.audit_timeline};
        for(int i=0;i<names.length;i++){
            final int mine=i;Button b=chip(str(names[i]),tab==i);b.setSelected(tab==i);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(i==0?0:dp(a,4),dp(a,4),0,dp(a,8));tabs.addView(b,lp);
            b.setOnClickListener(v->{tick(v);tab=mine;draw();});
        }
        list.setAdapter(new Rows(tab==0?summary():tab==1?found():tab==2?map():timeline()));
    }
    private Button chip(String text,boolean on){Button b=button(a,text);b.setTextSize(13);b.setPadding(dp(a,8),0,dp(a,8),0);b.setMinWidth(0);b.setMinimumWidth(0);paint(b,on);return b;}
    private void paint(Button b,boolean on){b.setTextColor(on?BG:Color.WHITE);b.setBackground(touchable(a,on?ACCENT:SURFACE,18));}

    private List<Row> summary(){
        List<Row> l=new ArrayList<>();JSONObject x=files.get(AuditFiles.ISSUES),p=files.get(AuditFiles.PERFORMANCE);
        if(compared!=null){
            JSONObject n=compared.optJSONObject("counts");
            l.add(Row.item(baseName.isEmpty()?str(R.string.audit_compared):str(R.string.audit_compared_with,baseName),str(R.string.audit_compared_counts,n.optInt("nueva"),n.optInt("sigue"),n.optInt("resuelta")),"",n.optInt("nueva")>0?AuditLook.MEDIUM:0,this::changes));
        }
        l.add(Row.item(str(R.string.audit_repeat),str(route()?R.string.audit_repeat_route:R.string.audit_repeat_hand),"",0,()->{boolean manual=!route();dialog.dismiss();actions.repeat(manual);}));
        l.add(Row.item(str(R.string.review_export),str(R.string.audit_export_body),"",0,()->{dialog.dismiss();actions.export();}));
        l.add(Row.heading(str(R.string.audit_covered)));
        for(JSONObject c:AuditMarkdown.list(x==null?null:x.optJSONArray("coverage")))l.add(Row.item(AuditMarkdown.area(c.optString("area")),capitalized(AuditMarkdown.covered(c.optString("state"))),"",0,null));
        if(p!=null){
            l.add(Row.heading(str(R.string.audit_measured)));
            for(String[] f:AuditMarkdown.figures(p))l.add(Row.item(f[0],f[1],"",0,null));
            JSONObject t=files.get(AuditFiles.NAVIGATION)==null?null:files.get(AuditFiles.NAVIGATION).optJSONObject("transitions");
            if(t!=null&&t.has("median_ms"))l.add(Row.item(str(R.string.audit_transitions),str(R.string.audit_transitions_body,AuditAnalysis.ms(t.optLong("median_ms")),AuditAnalysis.ms(t.optLong("p95_ms")),t.optInt("animated")+t.optInt("unsettled")),"",0,null));
            List<String> no=AuditMarkdown.missing(p);
            if(!no.isEmpty())l.add(Row.item(str(R.string.audit_not_measured),capitalized(String.join("\n",no)),"",0,null));
            l.add(Row.item(str(R.string.audit_scope),str(R.string.audit_scope_body),"",0,null));
        }
        JSONObject e=files.get(AuditFiles.ENVIRONMENT);
        if(e!=null&&e.optJSONObject("device")!=null){JSONObject d=e.optJSONObject("device");l.add(Row.heading(str(R.string.audit_environment)));l.add(Row.item(d.optString("manufacturer")+" "+d.optString("model"),"Android "+d.optString("release"),"",0,null));}
        return l;
    }
    /** Whether it can be repeated by the engine; what a person did has to be done again by a person. */
    private boolean route(){return zip.getEntry("route.json")!=null&&!states.isEmpty()&&files.get(AuditFiles.ENVIRONMENT)!=null&&!files.get(AuditFiles.ENVIRONMENT).optString("mode").equals("observe");}

    private List<Row> found(){
        List<Row> l=new ArrayList<>();
        if(issues.isEmpty()){l.add(Row.item(str(R.string.audit_no_issues),str(R.string.audit_no_issues_body),"",0,null));return l;}
        l.add(Row.item(str(byScreen?R.string.audit_by_screen:R.string.audit_by_severity),str(byScreen?R.string.audit_see_by_severity:R.string.audit_see_by_screen),"",0,()->{byScreen=!byScreen;draw();}));
        for(Map.Entry<String,List<JSONObject>> g:AuditLook.groups(files.get(AuditFiles.ISSUES),byScreen).entrySet()){l.add(Row.heading(g.getKey()+" · "+g.getValue().size()));for(JSONObject x:g.getValue())l.add(row(x));}
        return l;
    }
    private Row row(JSONObject x){String who=x.optJSONObject("where")==null?"":x.optJSONObject("where").optString("control");return Row.item(x.optString("title"),(who.isEmpty()?x.optString("observed"):who)+"\n"+AuditLook.about(x),x.optString("image"),AuditLook.color(x.optString("severity")),()->sheet(x));}

    private String named(String id){JSONObject s=screens.get(id);String t=s==null?"":s.optString("title");return t.isEmpty()?str(R.string.audit_unnamed):t;}
    private List<Row> map(){
        List<Row> l=new ArrayList<>();JSONObject n=files.get(AuditFiles.NAVIGATION);
        if(n==null||screens.isEmpty()){l.add(Row.item(str(R.string.audit_no_map),"","",0,null));return l;}
        l.add(Row.item(str(R.string.audit_partial),str(R.string.audit_partial_body),"",0,null));
        l.add(Row.heading(str(R.string.audit_screens)+" · "+screens.size()));
        for(JSONObject s:screens.values())l.add(Row.item(named(s.optString("id")),capitalized(AuditLook.place(s)),s.optString("image"),s.optString("exit_state").equals("sin_respuesta")?AuditLook.LOW:0,()->place(s)));
        List<JSONObject> loops=AuditMarkdown.list(n.optJSONArray("loops")),extra=AuditMarkdown.list(n.optJSONArray("redundant")),quiet=AuditMarkdown.list(n.optJSONArray("no_response"));
        if(!loops.isEmpty())l.add(Row.heading(str(R.string.audit_loops)));
        for(JSONObject o:loops){List<String> who=new ArrayList<>();for(int i=0;i<o.optJSONArray("screens").length();i++)who.add(named(o.optJSONArray("screens").optString(i)));l.add(Row.item(String.join(" → ",who),str(R.string.audit_times,o.optInt("times")),o.optString("image"),0,null));}
        if(!extra.isEmpty())l.add(Row.heading(str(R.string.audit_redundant)));
        for(JSONObject o:extra){List<String> who=new ArrayList<>();for(int i=0;i<o.optJSONArray("controls").length();i++)who.add(o.optJSONArray("controls").optString(i));l.add(Row.item(named(o.optString("from"))+" → "+named(o.optString("to")),String.join(", ",who),o.optString("image"),0,null));}
        if(!quiet.isEmpty())l.add(Row.heading(str(R.string.audit_quiet)));
        for(JSONObject o:quiet){String who=o.optString("control");JSONObject s=screens.get(o.optString("screen"));l.add(Row.item(who.isEmpty()?str(R.string.audit_control):who,named(o.optString("screen"))+" · "+str(R.string.audit_quiet_times,o.optInt("times"),o.optInt("times")+o.optInt("responded")),o.optString("image"),0,o.optString("image").isEmpty()?null:()->look(o.optString("image"),null,s,true)));}
        return l;
    }
    /** One screen of the map: what was done on it, where it leads and where it is reached from. */
    private void place(JSONObject s){
        String id=s.optString("id"),image=s.optString("image");List<Row> l=new ArrayList<>();
        if(!image.isEmpty())l.add(Row.item(str(R.string.audit_touches),str(R.string.audit_touches_body),image,0,()->look(image,null,s,true)));
        List<Row> out=new ArrayList<>(),in=new ArrayList<>();
        for(JSONObject e:AuditMarkdown.list(files.get(AuditFiles.NAVIGATION).optJSONArray("edges"))){
            boolean stays=e.optString("from").equals(e.optString("to"));JSONObject to=screens.get(e.optString("to")),from=screens.get(e.optString("from"));
            String did=AuditLook.capital(AuditMarkdown.step(e)),what=capitalized(AuditLook.outcome(e.optString("outcome"),""))+(e.optInt("count")>1?" · ×"+e.optInt("count"):"")+(e.has("response_ms_avg")?" · "+AuditAnalysis.ms(e.optLong("response_ms_avg")):"");
            if(e.optString("from").equals(id))out.add(Row.item(did+(stays?"":" → "+named(e.optString("to"))),what,stays?e.optString("to_image"):to==null?"":to.optString("image"),0,stays?null:()->place(to)));
            else if(e.optString("to").equals(id)&&from!=null)in.add(Row.item(named(e.optString("from")),did,from.optString("image"),0,()->place(from)));
        }
        if(!out.isEmpty()){l.add(Row.heading(str(R.string.audit_done_here)));l.addAll(out);}
        if(!in.isEmpty()){l.add(Row.heading(str(R.string.audit_reached_from)));l.addAll(in);}
        String same=ScreenSignature.normalize(s.optString("title"));List<Row> bad=new ArrayList<>();
        for(JSONObject x:issues)if(!same.isEmpty()?ScreenSignature.normalize(x.optString("screen")).equals(same):!image.isEmpty()&&x.optString("image").equals(image))bad.add(row(x));
        if(!bad.isEmpty()){l.add(Row.heading(str(R.string.audit_issues)));l.addAll(bad);}
        if(files.get(AuditFiles.PERFORMANCE)!=null)for(JSONObject p:AuditMarkdown.list(files.get(AuditFiles.PERFORMANCE).optJSONArray("screens")))if(!image.isEmpty()&&p.optString("image").equals(image)){
            l.add(Row.heading(str(R.string.audit_measured)));
            if(p.has("response_ms_avg"))l.add(Row.item(str(R.string.audit_response),str(R.string.audit_response_body,AuditAnalysis.ms(p.optLong("response_ms_avg")),AuditAnalysis.ms(p.optLong("response_ms_max"))),"",0,null));
            if(p.has("pss_kb_max"))l.add(Row.item(AuditCompare.metric("memoria_maxima"),AuditCompare.amount(p.optDouble("pss_kb_max"),"kb"),"",0,null));
            if(p.has("cpu_percent_max"))l.add(Row.item("CPU",str(R.string.audit_cpu_most,AuditCompare.amount(p.optDouble("cpu_percent_max"),"")),"",0,null));
            if(p.has("janky_percent"))l.add(Row.item(AuditCompare.metric("fotogramas_tarde"),AuditCompare.amount(p.optDouble("janky_percent"),""),"",0,null));
        }
        page(named(id),capitalized(AuditLook.place(s)),l);
    }

    private List<Row> timeline(){
        List<Row> l=new ArrayList<>();JSONObject n=files.get(AuditFiles.NAVIGATION);
        List<JSONObject> t=AuditMarkdown.list(n==null?null:n.optJSONArray("timeline")),e=AuditMarkdown.list(files.get(AuditFiles.ERRORS)==null?null:files.get(AuditFiles.ERRORS).optJSONArray("events"));
        if(t.isEmpty()&&e.isEmpty())l.add(Row.item(str(R.string.audit_no_actions),"","",0,null));
        int k=0;
        for(JSONObject x:t){
            for(;k<e.size()&&e.get(k).optLong("at_ms")<x.optLong("at_ms");k++)l.add(event(e.get(k)));
            String[] m=AuditLook.moment(x);JSONObject at=screens.get(x.optString("from"));String image=x.optString("image").isEmpty()?x.optString("to_image"):x.optString("image"),video=x.optString("video");
            l.add(Row.item(m[0],m[1]+(video.isEmpty()?"":" · "+str(R.string.audit_in_video)),image,x.optString("outcome").equals("error")?AuditLook.LOW:0,!video.isEmpty()?()->video(video,x.optLong("video_at_ms")):image.isEmpty()?null:()->look(image,null,at,!x.optString("image").isEmpty())));
        }
        for(;k<e.size();k++)l.add(event(e.get(k)));
        return l;
    }
    /** What the app logged, in its place in time; being next to an action does not make that action the cause. */
    private Row event(JSONObject x){
        String type=x.optString("type");
        return Row.item(VideoPane.clock(x.optLong("at_ms"))+"  "+AuditAnalysis.title(type),(x.optString("exception")+" "+x.optString("message")).trim(),x.optString("image"),type.matches("crash|anr|fallo_nativo|sin_memoria")?AuditLook.HIGH:AuditLook.INFO,null);
    }

    // ---------- one issue ----------
    private void sheet(JSONObject x){
        List<Row> l=new ArrayList<>();String image=x.optString("image");
        for(String[] p:AuditLook.sheet(x)){l.add(Row.heading(p[0]));l.add(Row.item("",p[1],"",0,null));}
        List<Row> proof=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(JSONObject e:AuditMarkdown.list(x.optJSONArray("evidence"))){
            String i=e.optString("image");
            if(e.optString("kind").equals("video"))proof.add(Row.item(str(R.string.audit_video),VideoPane.clock(e.optLong("clip_ms")),"",0,()->video(e.optString("file"),e.optLong("clip_ms"))));
            else if(!i.isEmpty()&&seen.add(i))proof.add(Row.item(i.equals(image)?str(R.string.audit_see_there):title(i),"",i,0,()->look(i,x,null,false)));
        }
        if(!proof.isEmpty()){l.add(Row.heading(str(R.string.audit_evidence)));l.addAll(proof);}
        if(compared!=null)for(JSONObject c:AuditMarkdown.list(compared.optJSONArray("issues")))if(c.optString("id").equals(x.optString("id"))){
            l.add(Row.heading(baseName.isEmpty()?str(R.string.audit_compared):str(R.string.audit_compared_with,baseName)));
            l.add(Row.item(str(c.optString("state").equals("nueva")?R.string.audit_was_not:c.optString("state").equals("sigue")?R.string.audit_was:R.string.audit_was_unknown),"","",0,this::changes));
        }
        JSONObject r=x.optJSONObject("repro");boolean hand=!route()||r==null||!r.optString("kind").equals("ruta");
        l.add(Row.heading(str(R.string.audit_next)));
        l.add(Row.item(str(R.string.audit_repeat),str(hand?R.string.audit_repeat_hand:R.string.audit_repeat_route),"",0,()->{dialog.dismiss();actions.repeat(hand);}));
        l.add(Row.item(str(R.string.audit_copy),str(R.string.audit_copy_body),"",0,()->{
            StringBuilder s=new StringBuilder();AuditMarkdown.issue(s,x);
            a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("APK Explorer",s.toString().trim()));Toast.makeText(a,R.string.audit_copied,Toast.LENGTH_SHORT).show();}));
        l.add(Row.item(str(R.string.review_export),str(R.string.audit_export_body),"",0,()->{dialog.dismiss();actions.export();}));
        page(x.optString("title"),capitalized(AuditMarkdown.severity(x.optString("severity")))+" · "+AuditLook.about(x),l);
    }
    private String title(String image){JSONObject s=states.get(image);String t=s==null?"":s.optString("title");return t.isEmpty()?str(R.string.audit_unnamed):t;}

    // ---------- before and after ----------
    private void changes(){
        List<Row> l=new ArrayList<>();List<JSONObject> around=AuditMarkdown.list(compared.optJSONArray("environment"));
        if(!around.isEmpty()){
            StringBuilder s=new StringBuilder(str(R.string.audit_other_conditions));
            for(JSONObject e:around)s.append("\n").append(AuditLook.capital(AuditCompare.field(e.optString("field")))).append(": ").append(e.optString("before")).append(" → ").append(e.optString("after"));
            l.add(Row.item(str(R.string.audit_conditions),s.toString(),"",AuditLook.MEDIUM,null));
        }
        List<JSONObject> f=AuditMarkdown.list(compared.optJSONArray("figures"));
        if(!f.isEmpty())l.add(Row.heading(str(R.string.audit_measured)));
        for(JSONObject x:f){String u=x.optString("unit");l.add(Row.item(AuditCompare.metric(x.optString("metric")),AuditCompare.amount(x.optDouble("before"),u)+" → "+AuditCompare.amount(x.optDouble("after"),u)+" · "+AuditCompare.verdict(x.optString("verdict")),"",x.optString("verdict").equals("peor")?AuditLook.MEDIUM:0,null));}
        List<JSONObject> all=AuditMarkdown.list(compared.optJSONArray("issues"));
        for(String state:AuditCompare.STATES){
            List<Row> of=new ArrayList<>();
            for(JSONObject x:all)if(x.optString("state").equals(state)){JSONObject mine=null;for(JSONObject i:issues)if(i.optString("id").equals(x.optString("id")))mine=i;final JSONObject open=mine;of.add(Row.item(x.optString("title"),(x.optString("screen").isEmpty()?"":x.optString("screen")+"\n")+x.optString("observed"),"",AuditLook.color(x.optString("severity")),open==null?null:()->sheet(open)));}
            if(!of.isEmpty()){l.add(Row.heading(AuditCompare.state(state)+" · "+of.size()));l.addAll(of);}
        }
        page(str(R.string.title_compare),(baseName.isEmpty()?str(R.string.unknown_version):baseName)+" → "+(version.isEmpty()?str(R.string.unknown_version):version),l);
    }

    // ---------- the capture, with what is known about it on top ----------
    private void video(String name,long at){
        for(JSONObject s:states.values())if(s.optString("video").equals(name)){Shot shot=new Shot(null,s.optString("image"),s.optString("title")).of(s);shot.at=at;viewer(a,zip,Collections.singletonList(shot),0);return;}
        Toast.makeText(a,R.string.video_failed,Toast.LENGTH_SHORT).show();
    }
    private static final class Layers { List<AuditLook.Mark> boxes,issues,touches; boolean box,issue,touch; }
    private void look(String image,JSONObject issue,JSONObject screen,boolean touch){
        JSONObject state=states.get(image);
        if(state!=null&&state.optString("kind").equals("video")){video(state.optString("video"),0);return;}
        Dialog d=fullScreen(a);LinearLayout root=column(a);
        TextView title=label(a,title(image),16,Color.WHITE);title.setMaxLines(2);root.addView(title);
        ZoomImageView view=new ZoomImageView(a);view.setContentDescription(title(image));root.addView(view,new LinearLayout.LayoutParams(-1,0,1));
        TextView note=label(a,issue==null?"":issue.optString("observed"),13,MUTED);note.setMaxLines(4);root.addView(note);
        HorizontalScrollView slide=new HorizontalScrollView(a);slide.setHorizontalScrollBarEnabled(false);LinearLayout bar=new LinearLayout(a);slide.addView(bar);root.addView(slide);
        Layers on=new Layers();on.issue=issue!=null;on.touch=touch;
        Button b1=chip(str(R.string.audit_layer_layout),false),b2=chip(str(R.string.audit_issues),on.issue),b3=chip(str(R.string.audit_layer_touches),on.touch),b4=chip("",false);
        for(Button b:new Button[]{b1,b2,b3,b4}){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.setMarginEnd(dp(a,6));bar.addView(b,lp);b.setMinHeight(dp(a,48));b.setPadding(dp(a,14),0,dp(a,14),0);}
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        view.above=(c,r)->{if(on.box)marks(c,r,on.boxes,p);if(on.touch)marks(c,r,on.touches,p);if(on.issue)marks(c,r,on.issues,p);};
        Runnable said=()->{if(issue==null)note.setText(on.touch&&on.touches!=null?str(on.touches.isEmpty()?R.string.audit_no_touches:R.string.audit_touch_legend):on.box?str(R.string.audit_layout_legend):"");note.setVisibility(note.getText().length()==0?View.GONE:View.VISIBLE);};
        b1.setOnClickListener(v->{tick(v);on.box=!on.box;paint(b1,on.box);said.run();view.invalidate();});
        b2.setOnClickListener(v->{tick(v);on.issue=!on.issue;paint(b2,on.issue);view.invalidate();});
        b3.setOnClickListener(v->{tick(v);on.touch=!on.touch;paint(b3,on.touch);said.run();view.invalidate();});
        String[] kinds={str(R.string.audit_vision_normal),str(R.string.audit_vision_protan),str(R.string.audit_vision_deutan),str(R.string.audit_vision_tritan),str(R.string.audit_vision_grey)};
        Runnable seen=()->{b4.setText(kinds[vision]);paint(b4,vision>0);view.setColorFilter(vision==0?null:new ColorMatrixColorFilter(VisualAudit.vision(vision)));};
        b4.setOnClickListener(v->{tick(v);PopupMenu m=new PopupMenu(a,b4);for(int i=0;i<kinds.length;i++){final int k=i;m.getMenu().add(kinds[i]).setOnMenuItemClickListener(x->{vision=k;seen.run();return true;});}m.show();});
        seen.run();said.run();
        for(Button b:new Button[]{b1,b2,b3})b.setEnabled(false);
        root.addView(closeButton(a,d));d.setContentView(root);d.setOnDismissListener(x->above.remove(d));above.add(d);d.show();
        JSONObject here=screen;if(here==null)for(JSONObject s:screens.values())if(s.optString("image").equals(image))here=s;
        final JSONObject at=here;
        try{io.execute(()->{
            int[] size=size(zip,image);android.graphics.drawable.Drawable picture=full(a,zip,image);
            // A long capture is several screens tall: the tree and the points belong to one of them only.
            boolean whole=size!=null&&(state==null||!state.optString("kind").equals("long"));List<AuditLook.Mark> boxes=null;
            if(whole&&state!=null&&!state.optString("xml").isEmpty())try{boxes=AuditLook.boxes(text(state.optString("xml")),size[0],size[1]);}catch(Exception e){android.util.Log.w("APKExplorer","layout: "+e);}
            List<AuditLook.Mark> found=whole?AuditLook.issues(issues,image,issue==null?"":issue.optString("id"),size[0],size[1]):null,pressed=whole?AuditLook.touches(at):null,layout=boxes;
            a.runOnUiThread(()->{
                if(!d.isShowing())return;
                if(picture==null){title.setText(R.string.image_failed);return;}
                view.setImageDrawable(picture);on.boxes=layout;on.issues=found;on.touches=pressed;
                b1.setEnabled(layout!=null);b2.setEnabled(found!=null&&!found.isEmpty());b3.setEnabled(pressed!=null&&!pressed.isEmpty());
                if(!b2.isEnabled()){on.issue=false;paintOff(b2);}if(!b3.isEnabled()){if(pressed==null)on.touch=false;paintOff(b3);}if(!b1.isEnabled())paintOff(b1);
                said.run();view.invalidate();
            });
        });}catch(RejectedExecutionException ignored){}
    }
    private void paintOff(Button b){b.setTextColor(0xff6b717c);b.setBackground(touchable(a,SURFACE,18));}
    private String text(String name)throws IOException{
        ZipEntry e=ArchiveValidator.safeName(name)?zip.getEntry(name):null;if(e==null)throw new FileNotFoundException(name);
        try(InputStream in=zip.getInputStream(e)){byte[] b=in.readNBytes((int)ArchiveValidator.MAX_JSON_BYTES+1);if(b.length>ArchiveValidator.MAX_JSON_BYTES)throw new IOException("too large");return new String(b,java.nio.charset.StandardCharsets.UTF_8);}
    }
    private void marks(Canvas c,RectF r,List<AuditLook.Mark> l,Paint p){
        if(l==null)return;
        float dp=a.getResources().getDisplayMetrics().density;
        for(AuditLook.Mark m:l){
            float x=r.left+m.x1*r.width(),y=r.top+m.y1*r.height(),u=r.left+m.x2*r.width(),v=r.top+m.y2*r.height();
            p.setPathEffect(null);p.setColor(m.color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(m.weight*dp);
            switch(m.shape){
                case BOX:c.drawRect(x,y,u,v,p);break;
                case LINE:c.drawLine(x,y,u,v,p);p.setStyle(Paint.Style.FILL);c.drawCircle(u,v,6*dp,p);break;
                default:
                    float big=(10+16*m.weight)*dp;p.setStyle(Paint.Style.FILL);p.setColor(m.color&0xffffff|(m.shape==AuditLook.Shape.DOT?0x99000000:0x33000000));c.drawCircle(x,y,big,p);
                    p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2*dp);p.setColor(m.color);
                    if(m.shape==AuditLook.Shape.RING)p.setPathEffect(new DashPathEffect(new float[]{4*dp,3*dp},0));
                    c.drawCircle(x,y,big,p);
            }
        }
        p.setPathEffect(null);
    }

    // ---------- lists ----------
    private static String capitalized(String s){return AuditLook.capital(s);}
    private ListView list(){ListView v=new ListView(a);v.setDivider(null);v.setDividerHeight(dp(a,8));v.setSelector(new ColorDrawable(Color.TRANSPARENT));v.setVerticalScrollBarEnabled(false);return v;}
    private void page(String title,String detail,List<Row> rows){
        Dialog d=fullScreen(a);LinearLayout root=column(a);
        TextView t=label(a,title,22,Color.WHITE);t.setTypeface(medium());t.setAccessibilityHeading(true);root.addView(t);root.addView(label(a,detail,14,MUTED));
        ListView v=list();v.setAdapter(new Rows(rows));root.addView(v,new LinearLayout.LayoutParams(-1,0,1));root.addView(closeButton(a,d));
        d.setContentView(root);d.setOnDismissListener(x->above.remove(d));above.add(d);d.show();
    }
    private final class Rows extends BaseAdapter {
        private final List<Row> rows;
        Rows(List<Row> rows){this.rows=rows;}
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int i){return rows.get(i).kind;}
        public boolean areAllItemsEnabled(){return false;}
        public boolean isEnabled(int i){return false;}
        public View getView(int i,View old,ViewGroup parent){
            Row r=rows.get(i);
            if(r.kind==0){TextView t=old instanceof TextView?(TextView)old:label(a,"",11,ACCENT);t.setText(r.title.toUpperCase(Locale.getDefault()));t.setLetterSpacing(.12f);t.setPadding(0,dp(a,16),0,dp(a,2));t.setAccessibilityHeading(true);return t;}
            LinearLayout row=old instanceof LinearLayout?(LinearLayout)old:line();
            View edge=row.getChildAt(0);ImageView thumb=(ImageView)row.getChildAt(1);LinearLayout words=(LinearLayout)row.getChildAt(2);TextView title=(TextView)words.getChildAt(0),detail=(TextView)words.getChildAt(1);
            edge.setVisibility(r.color==0?View.GONE:View.VISIBLE);if(r.color!=0)edge.setBackground(shape(a,r.color,2));
            title.setText(r.title);title.setVisibility(r.title.isEmpty()?View.GONE:View.VISIBLE);detail.setText(r.detail);detail.setVisibility(r.detail.isEmpty()?View.GONE:View.VISIBLE);detail.setTextColor(r.title.isEmpty()?Color.WHITE:MUTED);
            row.setBackground(r.open==null?shape(a,SURFACE,18):touchable(a,SURFACE,18));row.setClickable(r.open!=null);row.setFocusable(r.open!=null);row.setOnClickListener(r.open==null?null:v->{press(v);r.open.run();});if(r.open==null)row.setClickable(false);
            thumb.setVisibility(r.image.isEmpty()?View.GONE:View.VISIBLE);
            if(!r.image.isEmpty()){
                Bitmap b=thumbs.get(r.image);thumb.setImageBitmap(b);
                if(b==null&&loading.add(r.image))try{io.execute(()->{Bitmap made=thumb(zip,r.image,dp(a,72));a.runOnUiThread(()->{if(made!=null){thumbs.put(r.image,made);notifyDataSetChanged();}loading.remove(r.image);});});}catch(RejectedExecutionException ignored){}
            }
            return row;
        }
        private LinearLayout line(){
            LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(dp(a,56));row.setPadding(dp(a,14),dp(a,10),dp(a,14),dp(a,10));
            LinearLayout.LayoutParams side=new LinearLayout.LayoutParams(dp(a,4),dp(a,36));side.setMarginEnd(dp(a,12));row.addView(new View(a),side);
            ImageView thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);LinearLayout.LayoutParams small=new LinearLayout.LayoutParams(dp(a,40),dp(a,72));small.setMarginEnd(dp(a,12));row.addView(thumb,small);
            LinearLayout words=new LinearLayout(a);words.setOrientation(LinearLayout.VERTICAL);row.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            TextView title=label(a,"",15,Color.WHITE);title.setTypeface(medium());title.setPadding(0,0,0,0);words.addView(title);TextView detail=label(a,"",13,MUTED);detail.setPadding(0,dp(a,3),0,0);words.addView(detail);
            return row;
        }
    }
}

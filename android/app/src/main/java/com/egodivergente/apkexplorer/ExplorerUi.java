package com.egodivergente.apkexplorer;

import android.app.*;
import android.content.*;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.format.DateUtils;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

import static com.egodivergente.apkexplorer.GalleryView.ACCENT;
import static com.egodivergente.apkexplorer.GalleryView.BG;
import static com.egodivergente.apkexplorer.GalleryView.MUTED;
import static com.egodivergente.apkexplorer.GalleryView.SURFACE;

/** Task-oriented UI; all privileged or storage operations are explicit callbacks. */
final class ExplorerUi {
    /** What stands between the person and a capture. */
    enum Link { INSTALL, OPEN, GRANT, CONNECT, CONNECTING, READY }

    interface Events {
        void navigate(String page); void choose(String pkg); void limit(int count); void connect();
        void start(boolean manual); void repeat(); void stop(); void gallery(); void retrieve();
        void export(boolean before); void save(); void resume(); void recover(); void history(); void compare(); void wipe(); void floating();
        SessionStore.Session session(File file);
        /** A full audit: {@code scope} is observe, explore or replay; {@code count} the maximum of captures of an automatic one, or how many times a repeated one goes round. */
        void audit(String scope,int count); void seeAudit(boolean compare);
        /** What could be measured, and what not with the reason; answers on the main thread, null when the engine is not there. */
        void capabilities(String scope,java.util.function.Consumer<String[]> then);
    }

    /** Everything the screen shows; the activity owns it and draws again when it changes. */
    static final class State {
        String page="explore", pkg="", target="", resumeInfo="", recoverInfo="", mode="", message="";
        int limit=CaptureLimit.INITIAL, scroll;
        /** Whether Android lets the capture button float, and whether the person chose to go without it. */
        boolean active, floating, declined, audit, analyzing;
        Link link=Link.OPEN;
        File archive, reference;
    }

    private final Activity a;
    private final State s;
    private final Events events;
    private TextView status;
    private ScrollView scroll;
    /** Last preview shown, so drawing the page again does not flash an empty card. */
    private static File previewFile;
    private static Locale previewLanguage;
    private static Preview preview;
    private static final class Preview { String title="", detail="", reason=""; boolean audit; final List<Bitmap> thumbs=new ArrayList<>(); }

    ExplorerUi(Activity a,State s,Events events){this.a=a;this.s=s;this.events=events;}

    void setStatus(String value){if(status!=null){status.setText(value);status.setVisibility(value==null||value.isEmpty()?View.GONE:View.VISIBLE);}}
    int scrollY(){return scroll==null?0:scroll.getScrollY();}

    // ---------- building blocks ----------
    private String str(int id,Object... args){return args.length==0?a.getString(id):a.getString(id,args);}
    private String captures(int n){return a.getResources().getQuantityString(R.plurals.captures,n,n);}
    private int dp(int n){return GalleryView.dp(a,n);}
    private GradientDrawable shape(int color,int radius){return GalleryView.shape(a,color,radius);}
    private Drawable touchable(int color,int radius){return GalleryView.touchable(a,color,radius);}
    private void gap(LinearLayout p,int h){p.addView(new Space(a),new LinearLayout.LayoutParams(1,dp(h)));}
    private static void tick(View v){GalleryView.tick(v);}
    private static void press(View v){GalleryView.press(v);}
    private TextView text(LinearLayout p,String value,int size,int color){TextView t=new TextView(a);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setLineSpacing(0,1.12f);t.setPadding(0,dp(6),0,dp(6));p.addView(t);return t;}
    private TextView title(LinearLayout p,String value,int size){TextView t=text(p,value,size,Color.WHITE);t.setTypeface(medium());return t;}
    private static Typeface medium(){return GalleryView.medium();}
    private Button button(LinearLayout p,String label,boolean primary,Runnable run){
        Button b=new Button(a);b.setText(label);b.setAllCaps(false);b.setTextSize(15);b.setTypeface(medium());b.setStateListAnimator(null);
        paint(b,primary);b.setPadding(dp(16),dp(10),dp(16),dp(10));b.setMinimumHeight(dp(56));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(10);p.addView(b,lp);b.setOnClickListener(v->{press(v);run.run();});return b;
    }
    private void paint(Button b,boolean primary){b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{MUTED,primary?BG:Color.WHITE}));b.setBackground(touchable(primary?ACCENT:SURFACE,18));}
    private void disable(Button b,boolean primary){b.setEnabled(false);if(primary)b.setBackground(shape(SURFACE,18));}
    private LinearLayout card(LinearLayout p){LinearLayout c=new LinearLayout(a);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(20),dp(16),dp(20),dp(16));c.setBackground(shape(SURFACE,24));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(16);p.addView(c,lp);return c;}
    private String name(String p){return GalleryView.appName(a,p);}
    private String mode(String mode){return str(mode.equals("observe")?R.string.mode_observe:mode.equals("replay")?R.string.mode_replay:R.string.mode_explore);}
    private String when(long time){return DateUtils.formatDateTime(a,time,DateUtils.FORMAT_SHOW_DATE|DateUtils.FORMAT_SHOW_TIME|DateUtils.FORMAT_ABBREV_ALL);}
    private String describe(SessionStore.Session x){return captures(x.captures)+" · "+mode(x.mode)+"\n"+when(x.createdAt);}

    // ---------- frame ----------
    void render(){
        LinearLayout frame=new LinearLayout(a);frame.setOrientation(LinearLayout.VERTICAL);frame.setBackgroundColor(BG);
        frame.setOnApplyWindowInsetsListener((v,insets)->{Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;});
        scroll=new ScrollView(a);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);frame.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout root=new LinearLayout(a);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(24),dp(16),dp(24),dp(24));scroll.addView(root);
        LinearLayout top=new LinearLayout(a);top.setGravity(Gravity.CENTER_VERTICAL);root.addView(top);
        TextView brand=new TextView(a);brand.setText(R.string.brand);brand.setTextSize(13);brand.setLetterSpacing(.12f);brand.setTextColor(ACCENT);brand.setGravity(Gravity.CENTER_VERTICAL);top.addView(brand,new LinearLayout.LayoutParams(0,dp(48),1));
        ImageButton more=new ImageButton(a);more.setImageResource(R.drawable.ic_more);more.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33d9b98a),null,shape(Color.WHITE,24)));more.setContentDescription(str(R.string.more_options));
        LinearLayout.LayoutParams corner=new LinearLayout.LayoutParams(dp(48),dp(48));corner.setMarginEnd(-dp(12));top.addView(more,corner);more.setOnClickListener(v->{press(v);menu(more);});
        gap(root,18);
        TextView heading=title(root,str(s.page.equals("explore")?R.string.title_explore:s.page.equals("results")?R.string.title_results:R.string.title_compare),30);heading.setAccessibilityHeading(true);
        status=text(root,s.message,14,ACCENT);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);setStatus(s.message);
        if(s.active){button(root,str(s.analyzing?R.string.audit_hurry:R.string.stop_and_save),false,events::stop);gap(root,10);}
        if(s.page.equals("explore"))explore(root);else if(s.page.equals("results"))results(root);else compare(root);
        LinearLayout nav=new LinearLayout(a);nav.setPadding(dp(12),dp(8),dp(12),dp(8));frame.addView(nav);
        String[] keys={"explore","results","compare"};int[] labels={R.string.tab_explore,R.string.tab_results,R.string.tab_compare};
        for(int i=0;i<keys.length;i++){
            final String target=keys[i];boolean selected=s.page.equals(target);
            Button tab=new Button(a);tab.setText(labels[i]);tab.setAllCaps(false);tab.setTextSize(13);tab.setTypeface(medium());tab.setStateListAnimator(null);tab.setTextColor(selected?ACCENT:MUTED);tab.setBackground(touchable(selected?SURFACE:BG,18));tab.setSelected(selected);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(3),0,dp(3),0);tab.setMinHeight(dp(56));nav.addView(tab,lp);
            tab.setOnClickListener(v->{if(selected){scroll.smoothScrollTo(0,0);return;}tick(v);events.navigate(target);});
        }
        a.setContentView(frame);
        if(s.scroll>0)scroll.post(()->scroll.scrollTo(0,s.scroll));
    }

    // ---------- explore ----------
    private void explore(LinearLayout root){
        LinearLayout app=card(root);text(app,str(R.string.app_section),11,MUTED).setLetterSpacing(.12f);
        Button choose=button(app,s.pkg.isEmpty()?str(R.string.choose_app):name(s.pkg),false,this::chooseApp);
        choose.setBackground(touchable(GalleryView.RAISED,18));choose.setEnabled(!s.active);
        choose.setContentDescription(str(R.string.choose_app_state,s.pkg.isEmpty()?str(R.string.none_chosen):name(s.pkg)));
        gap(root,18);
        if(s.active&&s.analyzing){text(root,str(R.string.audit_analyzing),16,MUTED);return;}
        if(s.active){text(root,"observe".equals(s.mode)?str(s.floating?R.string.active_observe:R.string.active_observe_notification,name(s.pkg)):str(R.string.active_auto),16,MUTED);if(s.audit)text(root,str(R.string.audit_active,name(s.target.isEmpty()?s.pkg:s.target)),14,MUTED);return;}
        if(s.link!=Link.READY){connection(root);return;}
        String[] cut=s.recoverInfo.split("\\|");
        if(cut.length>2){
            LinearLayout card=card(root);title(card,str(R.string.recover_title,name(cut[0])),18);
            text(card,str(R.string.recover_body,captures(number(cut[2]))),14,MUTED);
            button(card,str(R.string.recover_action),false,events::recover).setBackground(touchable(GalleryView.RAISED,18));
            gap(root,10);
        }
        button(root,str(R.string.observe_only),true,()->{if(s.pkg.isEmpty())chooseApp();else events.start(true);});
        text(root,str(s.declined?R.string.observe_hint_notification:R.string.observe_hint),14,MUTED);
        button(root,str(R.string.auto_run),false,()->{if(s.pkg.isEmpty())chooseApp();else askLimit(str(R.string.auto_run),R.string.start_run,s.limit,0,n->{events.limit(n);events.start(false);});});
        button(root,str(R.string.audit_title),false,()->{if(s.pkg.isEmpty())chooseApp();else askAudit();});
        text(root,str(R.string.audit_hint),14,MUTED);
        String[] left=s.resumeInfo.split("\\|");
        if(left.length>1){
            String title=str(R.string.resume_run,name(left[0]));int kept=left.length>2?number(left[2]):0,most=left.length>3?number(left[3]):0;
            button(root,title,false,()->askLimit(title,R.string.resume_action,most>kept?most:kept+Math.max(1,s.limit),kept,n->{events.limit(n);events.resume();}));
        }
    }
    private static int number(String text){try{return Math.max(0,Integer.parseInt(text));}catch(NumberFormatException e){return 0;}}
    /** The maximum of an automatic run, written by hand: whatever is not valid is said, never corrected. {@code kept}: captures a resumed session already has. */
    private void askLimit(String title,int action,int initial,int kept,java.util.function.IntConsumer go){
        LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(24),dp(12),dp(24),0);
        text(box,kept>0?str(R.string.limit_label_resume,kept):str(R.string.limit_label),15,Color.WHITE);
        EditText field=field(initial);
        field.setContentDescription(str(R.string.limit_label));
        LinearLayout.LayoutParams wide=new LinearLayout.LayoutParams(-1,-2);wide.topMargin=dp(8);box.addView(field,wide);
        TextView wrong=text(box,"",14,GalleryView.ERROR);wrong.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        text(box,str(R.string.limit_hint),13,MUTED);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(title).setView(box).setPositiveButton(action,null).setNegativeButton(R.string.cancel,null).create();
        Runnable check=()->{String why=CaptureLimit.problem(field.getText().toString(),kept);wrong.setText(why);wrong.setVisibility(why.isEmpty()?View.GONE:View.VISIBLE);};
        Runnable accept=()->{check.run();if(wrong.getVisibility()==View.VISIBLE)return;int n=CaptureLimit.value(field.getText().toString());dialog.dismiss();go.accept(n);};
        field.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence c,int x,int y,int z){}public void onTextChanged(CharSequence c,int x,int y,int z){}public void afterTextChanged(android.text.Editable e){check.run();}});
        field.setOnEditorActionListener((v,id,e)->{accept.run();return true;});
        dialog.setOnShowListener(d->{check.run();dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->accept.run());field.requestFocus();});
        Window w=dialog.getWindow();if(w!=null)w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }
    /** What to audit and how: the scope, the only number that scope needs, and what this phone will be able to measure. */
    private void askAudit(){
        LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(24),dp(8),dp(24),dp(8));ScrollView all=new ScrollView(a);all.addView(box);
        text(box,str(R.string.audit_scope_question,name(s.pkg)),15,Color.WHITE);
        String[] scopes=s.reference==null?new String[]{"observe","explore"}:new String[]{"observe","explore","replay"};
        int[] names={R.string.audit_scope_hand,R.string.audit_scope_auto,R.string.audit_scope_repeat},bodies={R.string.audit_scope_hand_body,R.string.audit_scope_auto_body,R.string.audit_scope_repeat_body};
        RadioGroup group=new RadioGroup(a);box.addView(group);
        for(int i=0;i<scopes.length;i++){
            RadioButton b=new RadioButton(a);b.setId(View.generateViewId());b.setTextSize(16);b.setTextColor(Color.WHITE);b.setButtonTintList(ColorStateList.valueOf(ACCENT));b.setMinimumHeight(dp(56));b.setPadding(dp(8),dp(8),0,dp(8));
            android.text.SpannableString words=new android.text.SpannableString(str(names[i])+"\n"+str(bodies[i]));int from=str(names[i]).length();
            words.setSpan(new android.text.style.ForegroundColorSpan(MUTED),from,words.length(),0);words.setSpan(new android.text.style.RelativeSizeSpan(.82f),from,words.length(),0);b.setText(words);group.addView(b,new RadioGroup.LayoutParams(-1,-2));
        }
        TextView label=text(box,"",15,Color.WHITE);EditText field=field(1);LinearLayout.LayoutParams wide=new LinearLayout.LayoutParams(-1,-2);wide.topMargin=dp(4);box.addView(field,wide);
        TextView wrong=text(box,"",14,GalleryView.ERROR);wrong.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);TextView hint=text(box,"",13,MUTED);
        TextView able=text(box,str(R.string.audit_checking),13,MUTED);able.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(R.string.audit_title).setView(all).setPositiveButton(R.string.audit_start,null).setNegativeButton(R.string.cancel,null).create();
        String[] scope={"observe"};int[] kept={s.limit,1};
        Runnable check=()->{String t=field.getText().toString(),why=scope[0].equals("observe")?"":scope[0].equals("explore")?CaptureLimit.problem(t):AuditLook.rounds(t);wrong.setText(why);wrong.setVisibility(why.isEmpty()?View.GONE:View.VISIBLE);};
        Runnable accept=()->{check.run();if(wrong.getVisibility()==View.VISIBLE)return;int n=scope[0].equals("observe")?0:Integer.parseInt(field.getText().toString().trim());dialog.dismiss();events.audit(scope[0],n);};
        java.util.function.IntConsumer pick=i->{
            // What was typed for one scope is still there after looking at another.
            if(CaptureLimit.problem(field.getText().toString()).isEmpty()&&!scope[0].equals("observe"))kept[scope[0].equals("explore")?0:1]=CaptureLimit.value(field.getText().toString());
            scope[0]=scopes[i];boolean auto=scope[0].equals("explore"),number=!scope[0].equals("observe");
            for(View v:new View[]{label,field,hint})v.setVisibility(number?View.VISIBLE:View.GONE);
            if(number){label.setText(auto?R.string.limit_label:R.string.audit_rounds);field.setContentDescription(label.getText());hint.setText(auto?R.string.limit_hint:R.string.audit_rounds_hint);field.setText(String.valueOf(kept[auto?0:1]));}
            check.run();able.setText(R.string.audit_checking);
            final String asked=scope[0];
            events.capabilities(asked,found->{
                if(!dialog.isShowing()||!asked.equals(scope[0]))return;
                String said=found==null||found[0].isEmpty()?"":str(R.string.audit_can,found[0]);
                if(found!=null&&!found[1].isEmpty())said+=(said.isEmpty()?"":"\n\n")+str(R.string.audit_cannot,found[1]);
                able.setText(said);able.setVisibility(said.isEmpty()?View.GONE:View.VISIBLE);
            });
        };
        field.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence c,int x,int y,int z){}public void onTextChanged(CharSequence c,int x,int y,int z){}public void afterTextChanged(android.text.Editable e){check.run();}});
        field.setOnEditorActionListener((v,id,e)->{accept.run();return true;});
        group.check(group.getChildAt(0).getId());group.setOnCheckedChangeListener((g,id)->{tick(g);pick.accept(g.indexOfChild(g.findViewById(id)));});
        dialog.setOnShowListener(d->{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->accept.run());pick.accept(0);});
        Window w=dialog.getWindow();if(w!=null)w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }
    /** A field for a whole number, typed on the numeric keyboard. */
    private EditText field(int initial){
        EditText field=new EditText(a);field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);field.setSingleLine(true);field.setText(String.valueOf(initial));field.setSelectAllOnFocus(true);field.setTextSize(20);
        field.setTextColor(Color.WHITE);field.setBackground(shape(GalleryView.RAISED,16));field.setPadding(dp(16),dp(12),dp(16),dp(12));field.setMinHeight(dp(56));field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);return field;
    }
    /** First steps with Shizuku, one at a time: install, start, allow, connect. */
    private void connection(LinearLayout root){
        int title,body,action;
        switch(s.link){
            case INSTALL:title=R.string.link_install_title;body=R.string.link_install_body;action=R.string.link_install_action;break;
            case OPEN:title=R.string.link_open_title;body=R.string.link_open_body;action=R.string.link_open_action;break;
            case GRANT:title=R.string.link_grant_title;body=R.string.link_grant_body;action=R.string.link_grant_action;break;
            default:title=R.string.link_connect_title;body=R.string.link_connect_body;action=s.link==Link.CONNECTING?R.string.link_connecting:R.string.link_connect_action;
        }
        LinearLayout card=card(root);title(card,str(title),20);text(card,str(body),14,MUTED);
        Button b=button(root,str(action),true,events::connect);
        if(s.link==Link.CONNECTING)disable(b,true);
    }
    private void chooseApp(){
        if(s.active)return;
        List<ResolveInfo> found=a.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0);found.sort(Comparator.comparing(r->r.loadLabel(a.getPackageManager()).toString(),String.CASE_INSENSITIVE_ORDER));
        Map<String,String> entries=new LinkedHashMap<>();for(ResolveInfo r:found)if(!r.activityInfo.packageName.equals(a.getPackageName()))entries.putIfAbsent(r.activityInfo.packageName,r.loadLabel(a.getPackageManager()).toString());
        LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(20),dp(8),dp(20),0);
        EditText query=new EditText(a);query.setSingleLine(true);query.setHint(R.string.search_app);query.setTextColor(Color.WHITE);query.setHintTextColor(MUTED);query.setBackground(shape(GalleryView.RAISED,16));query.setPadding(dp(16),dp(12),dp(16),dp(12));box.addView(query,new LinearLayout.LayoutParams(-1,-2));
        ListView list=new ListView(a){protected void onMeasure(int w,int h){super.onMeasure(w,MeasureSpec.makeMeasureSpec(Math.min(dp(420),getResources().getDisplayMetrics().heightPixels*2/5),MeasureSpec.EXACTLY));}};
        list.setDivider(null);list.setVerticalScrollBarEnabled(false);LinearLayout.LayoutParams tall=new LinearLayout.LayoutParams(-1,-2);tall.topMargin=dp(8);box.addView(list,tall);
        List<String> ids=new ArrayList<>(entries.keySet());
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return ids.size();}
            public Object getItem(int i){return ids.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                LinearLayout row=(LinearLayout)old;
                if(row==null){
                    row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(4),dp(10),dp(4),dp(10));
                    row.addView(new ImageView(a),new LinearLayout.LayoutParams(dp(36),dp(36)));
                    TextView t=new TextView(a);t.setTextSize(16);t.setTextColor(Color.WHITE);t.setMaxLines(2);t.setPadding(dp(16),0,0,0);row.addView(t,new LinearLayout.LayoutParams(0,-2,1));
                }
                String id=ids.get(i);
                try{((ImageView)row.getChildAt(0)).setImageDrawable(a.getPackageManager().getApplicationIcon(id));}catch(Exception e){((ImageView)row.getChildAt(0)).setImageDrawable(null);}
                ((TextView)row.getChildAt(1)).setText(entries.get(id));
                return row;
            }
        };
        list.setAdapter(adapter);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(R.string.choose_app).setView(box).setNegativeButton(R.string.cancel,null).create();
        query.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence t,int st,int c,int after){}
            public void afterTextChanged(android.text.Editable e){}
            public void onTextChanged(CharSequence t,int st,int before,int count){
                String q=ActionPolicy.identity(t.toString());ids.clear();
                for(Map.Entry<String,String> e:entries.entrySet())if(ActionPolicy.identity(e.getValue()).contains(q)||e.getKey().contains(q))ids.add(e.getKey());
                adapter.notifyDataSetChanged();
            }
        });
        list.setOnItemClickListener((parent,v,pos,id)->{tick(v);dialog.dismiss();events.choose(ids.get(pos));});dialog.show();
    }

    // ---------- results ----------
    private void results(LinearLayout root){
        if(s.archive==null||!s.archive.exists()){
            LinearLayout empty=card(root);title(empty,str(R.string.empty_title),22);text(empty,str(s.active?R.string.empty_active:R.string.empty_body),15,MUTED);
            if(!s.active)button(root,str(R.string.go_explore),true,()->events.navigate("explore"));
            return;
        }
        LinearLayout result=card(root);TextView summary=title(result,str(R.string.session_saved),21);TextView detail=text(result,"",14,MUTED);LinearLayout previews=new LinearLayout(a);result.addView(previews);
        // The audit comes first when there is one; whether there is comes with the preview.
        LinearLayout actions=new LinearLayout(a);actions.setOrientation(LinearLayout.VERTICAL);
        Button audit=button(actions,str(R.string.audit_see),true,()->events.seeAudit(false)),see=button(actions,str(R.string.see_captures),true,events::gallery);
        java.util.function.Consumer<Preview> shown=p->{fill(p,summary,detail,previews);audit.setVisibility(p.audit?View.VISIBLE:View.GONE);paint(see,!p.audit);};
        audit.setVisibility(View.GONE);
        final File file=s.archive;
        if(file.equals(previewFile)&&preview!=null&&Locale.getDefault().equals(previewLanguage))shown.accept(preview);
        else new Thread(()->{
            Preview p=new Preview();
            try(ZipFile zip=new ZipFile(file)){
                JSONObject report=GalleryView.readAgent(zip);JSONArray screens=report.getJSONArray("states");
                p.audit=zip.getEntry(AuditFiles.ISSUES)!=null;p.title=name(report.getString("package"));
                String version=report.optString("app_version"),state=report.optString("status"),reason=AuditReport.shownReason("",report.optString("stop_reason",state.equals("error")?report.optString("error",state):""));
                p.detail=captures(screens.length())+" · "+mode(ArchiveValidator.modeOf(report))+(version.isEmpty()?"":" · v"+version);p.reason=capital(reason);
                for(int i=0;i<Math.min(3,screens.length());i++){Bitmap b=GalleryView.thumb(zip,screens.getJSONObject(i).getString("image"),dp(190));if(b!=null)p.thumbs.add(b);}
                a.runOnUiThread(()->{if(a.isDestroyed())return;previewFile=file;previewLanguage=Locale.getDefault();preview=p;shown.accept(p);});
            }catch(Exception e){a.runOnUiThread(()->summary.setText(R.string.session_unreadable));}
        },"session-preview").start();
        root.addView(actions);
        button(root,str(R.string.review_export),false,()->events.export(false));
        if(!s.archive.equals(s.reference))button(root,str(R.string.use_as_reference),false,events::save);
        button(root,str(R.string.saved_sessions),false,events::history);
    }
    private static String capital(String v){return v.isEmpty()?v:v.substring(0,1).toUpperCase(Locale.getDefault())+v.substring(1);}
    private void fill(Preview p,TextView summary,TextView detail,LinearLayout previews){
        summary.setText(p.title);
        boolean said=p.reason.isEmpty()||s.message!=null&&s.message.toLowerCase(Locale.ROOT).contains(p.reason.toLowerCase(Locale.ROOT));
        detail.setText(said?p.detail:p.detail+"\n"+p.reason);previews.removeAllViews();
        for(int i=0;i<p.thumbs.size();i++){
            ImageView view=new ImageView(a);view.setImageBitmap(p.thumbs.get(i));view.setContentDescription(str(R.string.preview_of,i+1));view.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(190),1);lp.setMargins(dp(3),dp(12),dp(3),0);previews.addView(view,lp);view.setOnClickListener(v->{press(v);events.gallery();});
        }
    }
    /** Saved sessions: open one, or delete it for good. */
    void sessions(List<SessionStore.Session> all,java.util.function.Consumer<SessionStore.Session> open,java.util.function.Consumer<SessionStore.Session> delete){
        LinearLayout list=new LinearLayout(a);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(dp(16),dp(8),dp(16),dp(8));ScrollView box=new ScrollView(a);box.addView(list);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(R.string.saved_sessions).setView(box).setNegativeButton(R.string.close,null).create();
        for(SessionStore.Session x:all){
            LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(16),dp(8),dp(4),dp(8));row.setBackground(touchable(GalleryView.RAISED,18));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);list.addView(row,lp);
            LinearLayout texts=new LinearLayout(a);texts.setOrientation(LinearLayout.VERTICAL);row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
            TextView title=title(texts,name(x.pkg),16);title.setPadding(0,dp(4),0,0);
            TextView detail=text(texts,describe(x)+(x.reference?" · "+str(R.string.reference):""),13,x.reference?ACCENT:MUTED);detail.setPadding(0,dp(2),0,dp(4));
            ImageButton bin=new ImageButton(a);bin.setImageResource(R.drawable.ic_delete);bin.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffb4ab),null,shape(Color.WHITE,24)));bin.setContentDescription(str(R.string.delete_session_of,name(x.pkg)));row.addView(bin,new LinearLayout.LayoutParams(dp(48),dp(48)));
            row.setOnClickListener(v->{tick(v);dialog.dismiss();open.accept(x);});
            bin.setOnClickListener(v->{press(v);new AlertDialog.Builder(a).setTitle(R.string.delete_session_title)
                .setMessage(str(x.reference?R.string.delete_reference_body:R.string.delete_session_body,captures(x.captures),name(x.pkg)))
                .setPositiveButton(R.string.delete,(d,w)->{dialog.dismiss();delete.accept(x);}).setNegativeButton(R.string.cancel,null).show();});
        }
        dialog.show();
    }

    // ---------- compare ----------
    private void compare(LinearLayout root){
        if(s.reference==null){
            LinearLayout empty=card(root);title(empty,str(R.string.compare_empty_title),22);text(empty,str(R.string.compare_empty_body),15,MUTED);
            button(root,str(R.string.go_results),true,()->events.navigate("results"));return;
        }
        boolean ready=s.archive!=null&&!s.archive.equals(s.reference);
        side(root,R.string.before_section,s.reference);
        if(ready)side(root,R.string.after_section,s.archive);
        gap(root,6);
        Button compare=button(root,str(R.string.see_before_after),true,events::compare);if(!ready)disable(compare,true);
        if(!ready)text(root,str(R.string.compare_needs_after),14,MUTED);
        else{
            Button audits=button(root,str(R.string.audit_compare),false,()->events.seeAudit(true));audits.setVisibility(View.GONE);final File one=s.reference,two=s.archive;
            new Thread(()->{if(audited(one)&&audited(two))a.runOnUiThread(()->{if(!a.isDestroyed())audits.setVisibility(View.VISIBLE);});},"audits").start();
        }
        button(root,str(R.string.choose_after),false,events::history);
        if(!s.active&&s.link==Link.READY)button(root,str(R.string.repeat_run),false,events::repeat);
        button(root,str(R.string.review_export_reference),false,()->events.export(true));
    }
    private static boolean audited(File f){try(ZipFile z=new ZipFile(f)){return z.getEntry(AuditFiles.ISSUES)!=null;}catch(IOException e){return false;}}
    private void side(LinearLayout root,int label,File file){
        LinearLayout c=card(root);text(c,str(label),11,ACCENT).setLetterSpacing(.12f);TextView title=title(c,"…",18);TextView detail=text(c," \n ",13,MUTED);
        new Thread(()->{SessionStore.Session x=events.session(file);a.runOnUiThread(()->{if(a.isDestroyed())return;if(x==null){title.setText(R.string.session_unreadable);detail.setVisibility(View.GONE);return;}title.setText(name(x.pkg));detail.setText(describe(x)+(x.version.isEmpty()?"":" · v"+x.version));});},"session-info").start();
    }

    // ---------- menu ----------
    private void menu(View anchor){
        PopupMenu popup=new PopupMenu(a,anchor);Menu m=popup.getMenu();
        if(s.link==Link.READY&&!s.active)m.add(R.string.retrieve_last).setOnMenuItemClickListener(i->{events.retrieve();return true;});
        if(!s.active&&!s.floating)m.add(R.string.enable_floating).setOnMenuItemClickListener(i->{events.floating();return true;});
        if(!s.active)m.add(R.string.delete_all).setOnMenuItemClickListener(i->{
            new AlertDialog.Builder(a).setTitle(R.string.delete_all_title).setMessage(R.string.delete_all_body).setPositiveButton(R.string.delete_all_action,(d,w)->events.wipe()).setNegativeButton(R.string.cancel,null).show();return true;});
        m.add(R.string.privacy).setOnMenuItemClickListener(i->{browse(R.string.privacy_url);return true;});
        m.add(R.string.about).setOnMenuItemClickListener(i->{about();return true;});
        popup.show();
    }
    private void about(){
        String revision=BuildConfig.SOURCE_REVISION.equals("local")?"":" ("+BuildConfig.SOURCE_REVISION+")";
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle(str(R.string.app_name)+" "+BuildConfig.VERSION_NAME+revision).setMessage(R.string.about_body).setPositiveButton(R.string.close,null);
        if(a.getResources().getBoolean(R.bool.show_promo))b.setNeutralButton(R.string.promo_noteshot,(d,w)->browse(R.string.promo_url));
        b.show();
    }
    private void browse(int url){try{a.startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(str(url))));}catch(ActivityNotFoundException e){setStatus(str(R.string.no_browser));}}
}

package com.egodivergente.apkexplorer;

import java.io.File;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** With the phone in any language but Spanish, nothing the engine says or writes is in Spanish. */
public class EnglishTextTest {
    private static final String PKG="com.example.target";
    private static final Pattern SPANISH=Pattern.compile("[áéíóúñ¿¡]|\\b(captura|capturas|pantalla|pantallas|acción|acciones|recorrido|sesión|sin|con|del|una|ya|app objetivo)\\b",Pattern.CASE_INSENSITIVE);
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    @Before public void english(){Txt.use("en");}
    @After public void spanish(){Txt.use("es");}

    private static void clean(String text){assertFalse(text,text==null||text.isEmpty());java.util.regex.Matcher m=SPANISH.matcher(text);assertFalse(m.find()?"«"+m.group()+"» in: "+text:"",SPANISH.matcher(text).find());}
    private static ActionPolicy.Win win(String pkg,int layer,boolean active){return new ActionPolicy.Win(pkg,ActionPolicy.Win.APPLICATION,layer,active,0,0,1440,3120);}

    @Test public void anyOtherLanguageFallsBackToEnglish(){
        Txt.use("fr");assertEquals("2 captures",Txt.captures(2));
        Txt.use("es");assertEquals("1 captura",Txt.captures(1));
    }

    @Test public void reasonsForNotPressingOrCapturing(){
        for(String label:new String[]{"","+","Delete","Show as grid","Scope: Global","Wi-Fi"})clean(ActionPolicy.blockReason(label));
        clean(ActionPolicy.observeBlock(Collections.emptyList(),PKG));
        clean(ActionPolicy.observeBlock(Collections.singletonList(win(PKG,2,false)),PKG));
        clean(ActionPolicy.observeBlock(Arrays.asList(win(PKG,1,false),win("com.chat",2,true)),PKG));
        clean(ActionPolicy.revalidate(UiNode.clickable("Library",0,0,9,9),null,PKG,PKG,true));
        try{ActionPolicy.parsePlan("{}",PKG);fail();}catch(IllegalArgumentException e){clean(e.getMessage());}
        List<Candidate> cands=Candidate.extract(Collections.singletonList(UiNode.clickable("",0,0,40,40)),720,1600);
        assertEquals("a control without text says so once","no label",cands.get(0).skipReason);
    }

    @Test public void reportAndGalleryInBothModes(){
        for(String mode:new String[]{"explore","observe","replay"}){
            ExplorationModel m=new ExplorationModel();
            m.warn("x","");
            AuditReport.Meta meta=new AuditReport.Meta();
            meta.pkg=PKG;meta.mode=mode;meta.status="finished_partial";meta.stopReason=ExplorationModel.COMPLETE;meta.settleSamples=1;meta.resumed=true;
            clean(AuditReport.markdown(m,meta));clean(AuditReport.html(m,meta));
        }
        for(String status:new String[]{"stopped","error","external_boundary","replay_complete","finished_partial"}){clean(AuditReport.terminalReason(status,""));clean(AuditReport.result(status));}
    }

    @Test public void actionsAndResults()throws Exception{
        for(boolean manual:new boolean[]{true,false})for(String action:InteractionReport.ACTIONS)for(String origin:InteractionReport.ORIGINS)for(String outcome:InteractionReport.OUTCOMES)
            for(String reason:outcome.equals("indeterminado")?InteractionReport.REASONS:Collections.singleton("")){
                JSONObject x=new JSONObject().put("order",1).put("at_ms",10).put("observed_ms",2500).put("action",action).put("origin",origin).put("outcome",outcome).put("performed",false)
                    .put("from","e1").put("to","e2").put("added",new JSONArray().put("Night shift")).put("control",new JSONObject().put("role","boton").put("name",""))
                    .put("control_hint",new JSONObject().put("name","Legend"));
                if(!reason.isEmpty())x.put("reason",reason);
                JSONObject log=new JSONObject().put("coverage",new JSONObject().put("source",manual?"eventos_de_la_app":"acciones_del_motor").put("taps_exposed",false).put("not_recorded",3))
                    .put("states",new JSONArray().put(new JSONObject().put("id","e1").put("title","December")).put(new JSONObject().put("id","e2").put("hidden",true))).put("interactions",new JSONArray().put(x));
                clean(InteractionReport.markdown(log));
            }
        clean(InteractionReport.problem(null,null));clean(InteractionReport.problem(new JSONObject().put("schema",1),null));
    }

    @Test public void archiveChecksAndComparison()throws Exception{
        File file=ArchiveFixtures.write(tmp.newFile(),Collections.singletonMap("other.txt",new byte[]{1}));
        clean(ArchiveValidator.validate(file).getJSONArray("errors").toString());
        JSONArray steps=new JSONArray().put(ArchiveFixtures.click("Settings"));
        JSONObject before=ArchiveFixtures.agent(PKG,"finished_partial",steps,0),after=ArchiveFixtures.agent(PKG,"finished_partial",steps,0);
        after.getJSONObject("environment").put("font_scale","1.3").put("density_dpi",480);after.put("app_version","2.0");
        ComparisonView.Plan plan=ComparisonView.plan(before,after);
        for(String w:plan.warnings)clean(w);
        clean(ComparisonView.plan(before,ArchiveFixtures.agent("com.example.b","finished_partial",steps,0)).errors.toString());
    }
}

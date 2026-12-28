package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Limits by mode: none in manual sessions, exactly the chosen one in automatic runs. */
public class CaptureLimitTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();

    @Test public void anyWholeNumberFromOneUpIsTakenAsWritten(){
        for(int n:new int[]{1,8,15,21,40,125,5000,Integer.MAX_VALUE}){assertEquals("",CaptureLimit.problem(" "+n+" "));assertEquals(n,CaptureLimit.value(String.valueOf(n)));}
        for(String bad:new String[]{null,""," ","0","-3","2.5","2,5","1e3","doce","2147483648","99999999999999999999"}){
            assertFalse(String.valueOf(bad),CaptureLimit.problem(bad).isEmpty());
            try{CaptureLimit.value(bad);fail("accepted "+bad);}catch(IllegalArgumentException expected){}
        }
        assertEquals("resuming goes on up to a total","",CaptureLimit.problem("13",12));
        assertFalse(CaptureLimit.problem("12",12).isEmpty());
    }

    /** A made-up app with as many different screens as asked, each one opening the next two. */
    private static SimApp wide(int screens){
        SimApp app=new SimApp();app.screens.clear();
        for(int i=1;i<=screens;i++){
            String word=words(i);
            SimApp.Scr s=app.add(new SimApp.Scr("p"+i,"Panel "+word,"Texto de "+word,"Detalle "+word+" uno","Notas "+word+" dos","Resumen "+word+" tres","Datos "+word+" cuatro"));
            for(int k=0;k<2;k++)if(2*i+k<=screens)s.items.add(new SimApp.Item("Abrir "+words(2*i+k),"p"+(2*i+k),false,false,40,500+k*300,680,620+k*300));
        }
        app.root="p1";app.restart();
        return app;
    }
    private static String words(int n){StringBuilder b=new StringBuilder();for(char c:String.valueOf(n).toCharArray())b.append("abcdefghij".charAt(c-'0')).append("aeiou".charAt((c-'0')%5));return b+"zu";}

    /** The loop of {@link Engine}: the same model and the same budget, with a made-up clock. */
    private static String run(ExplorationModel m,SimApp app,int limit,long perAction){
        m.maxDepth=Math.max(m.maxDepth,ExplorationModel.depthFor(limit));
        long now=0;RunBudget budget=new RunBudget(limit,now,m.actionsDone);
        for(int guard=0;guard<20000;guard++){
            String stalled=budget.stalled(now,m.actionsDone);
            if(!stalled.isEmpty())return stalled;
            SimApp.Obs o=app.observe();
            ExplorationModel.Seen seen=m.observe(o.sig,o.hash,o.cands,o.title,o.section);
            if(seen.isNew){m.markCaptured(seen.screen,"screens/x/"+m.capturedCount()+".png","x.xml");budget.newScreen(now,m.actionsDone);}
            if(budget.full(m.capturedCount()))return "full";
            ExplorationModel.Decision d=m.next(o.cands);
            if(d.type==ExplorationModel.Decision.Type.STOP)return d.reason;
            m.performed(d);now+=perAction;
            switch(d.type){case CLICK:app.click(d.act.label);break;case BACK:app.back();break;default:app.restart();}
        }
        return "endless";
    }

    @Test public void theAutomaticRunStopsExactlyAtTheChosenMaximum(){
        for(int limit:new int[]{8,15,40,125}){
            ExplorationModel m=new ExplorationModel();
            assertEquals("full",run(m,wide(160),limit,3000));
            assertEquals(limit,m.capturedCount());
        }
    }

    @Test public void itNeverMakesUpCapturesToGetThere(){
        ExplorationModel m=new ExplorationModel();
        assertEquals(ExplorationModel.COMPLETE,run(m,wide(9),40,3000));
        assertEquals(9,m.capturedCount());
    }

    @Test public void resumingGoesOnUpToTheTotal()throws Exception{
        ExplorationModel m=new ExplorationModel();SimApp app=wide(160);
        assertEquals("full",run(m,app,15,3000));
        ExplorationModel again=ExplorationModel.fromJson(new JSONObject(m.toJson().toString()));
        again.deepen(ExplorationModel.depthFor(40));
        app.restart();again.performed(ExplorationModel.Decision.of(ExplorationModel.Decision.Type.RESTART,"reanudar"));
        assertEquals("full",run(again,app,40,3000));
        assertEquals(40,again.capturedCount());
    }

    @Test public void aLongRunThatKeepsFindingScreensIsNotCutShort(){
        // 15 s per action: well over the old 8 minutes in all.
        ExplorationModel m=new ExplorationModel();
        assertEquals("full",run(m,wide(160),40,15000));
        assertEquals(40,m.capturedCount());
    }

    @Test public void lackOfProgressEndsIt(){
        RunBudget b=new RunBudget(500,0,0);
        assertEquals("",b.stalled(RunBudget.STALL_MS-1,RunBudget.STALL_ACTIONS-1));
        assertFalse(b.stalled(RunBudget.STALL_MS,3).isEmpty());
        assertFalse(b.stalled(1000,RunBudget.STALL_ACTIONS).isEmpty());
        b.newScreen(RunBudget.STALL_MS,RunBudget.STALL_ACTIONS);
        assertEquals("",b.stalled(RunBudget.STALL_MS+1000,RunBudget.STALL_ACTIONS+1));
        assertFalse(b.stalled(2*RunBudget.STALL_MS,RunBudget.STALL_ACTIONS+1).isEmpty());
    }

    @Test public void onlySpaceLimitsAManualSession(){
        Engine e=Engine.observe(null,"com.example.app");
        assertEquals("no maximum",0,e.limit());assertEquals("observe",e.mode());
        assertEquals(15,new Engine(null,"com.example.app",15).limit());
        long gb=1024L*1024*1024;
        assertTrue(Engine.fits(500L<<20,20L<<20,10*gb));
        assertFalse("too little free space",Engine.fits(500L<<20,20L<<20,1*gb));
        assertFalse("larger than what can be opened again",Engine.fits(Engine.SESSION_BYTES,1,900*gb));
        assertTrue("a smaller piece may still fit",Engine.fits(100L<<20,1L<<20,Engine.FREE_RESERVE+(210L<<20)));
        assertFalse(Engine.fits(100L<<20,40L<<20,Engine.FREE_RESERVE+(210L<<20)));
    }

    /** 45 pieces by hand on the same screen: photos, long captures and videos. Everything is exported and each one counts once. */
    @Test public void aMixedManualSessionOverTheOldLimitExportsEverything()throws Exception{
        ExplorationModel m=new ExplorationModel();
        List<UiNode> nodes=Collections.singletonList(UiNode.text("Diciembre",0,0,400,60));
        JSONArray states=new JSONArray();Map<String,byte[]> files=new LinkedHashMap<>();
        int videos=0,longs=0;
        for(int i=1;i<=45;i++){
            String kind=i%5==0?"video":i%3==0?"long":"shot",stem=String.format(Locale.ROOT,"screens/%s/%03d-diciembre",kind.equals("video")?"video":"inicio",i);
            ExplorationModel.Screen s=m.manual(ScreenSignature.of(nodes,1),new long[4],new ArrayList<>(),"Diciembre",false,"Diciembre","");
            m.markCaptured(s,stem+".png",stem+".xml");
            assertEquals("each piece counts once",i,m.capturedCount());
            JSONObject st=new JSONObject().put("image",stem+".png").put("xml",stem+".xml").put("route_step",0).put("title","Diciembre").put("section","inicio").put("screen_id",s.id).put("capture_mode","manual").put("kind",kind);
            files.put(stem+".png",ExportReviewTest.png(720,kind.equals("long")?6000:1600,i));files.put(stem+".xml",ExportReviewTest.xml("x"+i).getBytes(StandardCharsets.UTF_8));
            if(kind.equals("video")){videos++;st.put("video",stem+".mp4").put("duration_ms",3000);files.put(stem+".mp4",new byte[]{0,0,0,8,'f','t','y','p',1,2,3,4});}
            if(kind.equals("long")){longs++;st.put("pieces",4);}
            states.put(st);
        }
        assertEquals(9,videos);assertEquals(12,longs);
        JSONObject agent=ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray()).put("mode","observe").put("states",states);
        files.put("agent.json",agent.toString().getBytes(StandardCharsets.UTF_8));
        File src=ArchiveFixtures.write(tmp.newFile(),files),out=tmp.newFile();
        JSONObject in=ArchiveValidator.validate(src);
        assertTrue(in.toString(),in.getBoolean("ok"));assertEquals(45,in.getInt("captures"));
        try(ZipFile z=new ZipFile(src)){
            ExportReview.ExportPlan plan=ExportReview.inspect(z);
            assertEquals(45,plan.items.size());
            boolean[] all=new boolean[45];Arrays.fill(all,true);
            ExportReview.write(z,plan,all,true,out);
        }
        JSONObject r=ArchiveValidator.validate(out);
        assertTrue(r.toString(),r.getBoolean("ok"));assertEquals(45,r.getInt("captures"));
        int png=0,mp4=0;
        try(ZipFile z=new ZipFile(out)){for(Enumeration<? extends ZipEntry> e=z.entries();e.hasMoreElements();){String n=e.nextElement().getName();if(n.endsWith(".png"))png++;if(n.endsWith(".mp4"))mp4++;}}
        assertEquals(45,png);assertEquals(9,mp4);
    }
}

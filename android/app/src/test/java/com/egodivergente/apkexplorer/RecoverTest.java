package com.egodivergente.apkexplorer;

import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.ZipFile;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A manual session whose engine dies: the object is dropped, and all that is left is what it had written in its folder. */
public class RecoverTest {
    private static final String PKG="com.example.app";
    private static final byte[] MP4={0,0,0,8,'f','t','y','p',1,2,3,4};
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    private File root;
    @Before public void folder()throws Exception{root=tmp.newFolder();}

    // ---------- an engine as it is in the middle of a session ----------
    private static Field field(String name)throws Exception{Field f=Engine.class.getDeclaredField(name);f.setAccessible(true);return f;}
    @SuppressWarnings("unchecked") private static <T> T get(Engine e,String name)throws Exception{return (T)field(name).get(e);}
    private static void call(Engine e,String name)throws Exception{
        Method m=Engine.class.getDeclaredMethod(name);m.setAccessible(true);
        try{m.invoke(e);}catch(InvocationTargetException x){throw (Exception)x.getCause();}
    }
    private static void save(Engine e)throws Exception{Method m=Engine.class.getDeclaredMethod("save",boolean.class);m.setAccessible(true);m.invoke(e,false);}
    private File folder(String name){return new File(root,PKG+"/"+name);}
    private Engine begin(long started)throws Exception{
        Engine e=Engine.observe(null,PKG).inFolder(folder("observe"));
        call(e,"prepareFresh");
        field("startedAt").setLong(e,started);
        field("log").set(e,InteractionLogTest.resting("Diciembre",InteractionLogTest.calendar()));
        JSONObject r=get(e,"report");
        r.put("package",PKG).put("mode","observe").put("session_id",e.id()).put("schema",2).put("replay",false).put("started_at",started).put("app_version","3.1").put("app_version_code",31)
            .put("environment",new JSONObject().put("width",1080).put("height",2400).put("density_dpi",420).put("font_scale","1.0"));
        return e;
    }
    /** One capture kept, up to the moment the person is told so. */
    private static String piece(Engine e,String kind)throws Exception{
        ExplorationModel m=get(e,"model");Map<String,JSONObject> meta=get(e,"captureMeta");Map<String,Integer> steps=get(e,"captureStep");
        ExplorationModel.Screen s=m.manual(ScreenSignature.of(Collections.singletonList(UiNode.text("Diciembre",0,0,400,60)),1),new long[4],new ArrayList<>(),"Diciembre",false,"Diciembre","");
        String stem=String.format(Locale.ROOT,"screens/inicio/%03d-diciembre",m.screens.size());
        File dir=e.sessionFolder(),png=new File(dir,stem+".png");png.getParentFile().mkdirs();
        Files.write(png.toPath(),ExportReviewTest.png(72,kind.equals("long")?600:160,m.screens.size()));
        Files.write(new File(dir,stem+".xml").toPath(),ExportReviewTest.xml("x").getBytes(StandardCharsets.UTF_8));
        m.markCaptured(s,stem+".png",stem+".xml");steps.put(s.id,0);
        JSONObject d=new JSONObject().put("capture_mode","manual").put("kind",kind);
        if(kind.equals("video")){Files.write(new File(dir,stem+".mp4").toPath(),MP4);d.put("video",stem+".mp4").put("duration_ms",3000);}
        if(kind.equals("long"))d.put("pieces",4);
        meta.put(s.id,d);
        field("captureRequests").setInt(e,field("captureRequests").getInt(e)+1);
        save(e);
        return stem;
    }
    private static JSONObject read(File zip,String name)throws Exception{
        try(ZipFile z=new ZipFile(zip);InputStream in=z.getInputStream(z.getEntry(name))){return new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
    }
    private File exported(Engine e)throws Exception{
        File f=tmp.newFile();try(OutputStream out=new FileOutputStream(f)){e.writeZip(out);}
        JSONObject check=ArchiveValidator.validate(f);assertTrue(check.toString(),check.getBoolean("ok"));
        return f;
    }

    // ---------- getting it back ----------
    @Test public void aSessionCutShortComesBackWhole()throws Exception{
        long started=System.currentTimeMillis()-90_000;
        Engine dead=begin(started);String id=dead.id();
        InteractionLog log=get(dead,"log");
        log.tap(1000,false,InteractionLogTest.control(InteractionLogTest.calendar(),"Leyenda"));
        log.look(InteractionLogTest.at(1300,"Diciembre",InteractionLogTest.legend()),false);
        log.look(InteractionLogTest.at(1700,"Diciembre",InteractionLogTest.legend()),false);
        piece(dead,"shot");piece(dead,"long");piece(dead,"video");
        dead=null;

        assertEquals(PKG+"|"+started+"|3",Engine.recoverable(root));
        Engine back=Engine.recover(null,root,PKG,started);
        assertEquals("it is still the same session",id,back.id());
        JSONObject now=back.statusData();
        assertFalse(now.getBoolean("running"));assertEquals(3,now.getInt("captures"));assertEquals("observe",now.getString("mode"));
        Thread.sleep(30);

        File zip=exported(back);JSONObject agent=read(zip,"agent.json");
        assertEquals(started,agent.getLong("started_at"));assertEquals("3.1",agent.getString("app_version"));assertTrue(agent.getBoolean("recovered"));
        assertEquals("finished_partial",agent.getString("status"));
        long lasted=agent.getLong("duration_ms");assertTrue("the time it was dead does not count: "+lasted,lasted>=90_000&&lasted<100_000);
        assertEquals("and it does not go on",lasted,read(exported(back),"agent.json").getLong("duration_ms"));
        assertEquals(3,agent.getInt("capture_requests"));
        JSONArray states=agent.getJSONArray("states");List<String> kinds=new ArrayList<>();
        for(int i=0;i<states.length();i++)kinds.add(states.getJSONObject(i).getString("kind"));
        assertEquals(Arrays.asList("shot","long","video"),kinds);
        try(ZipFile z=new ZipFile(zip);InputStream in=z.getInputStream(z.getEntry(states.getJSONObject(2).getString("video")))){assertArrayEquals(MP4,in.readAllBytes());}
        JSONObject taps=read(zip,"interactions.json");
        assertEquals(1,taps.getJSONArray("interactions").length());assertEquals("dialogo_panel",taps.getJSONArray("interactions").getJSONObject(0).getString("outcome"));
        assertEquals(1,taps.getJSONObject("coverage").getInt("taps_observed"));assertFalse(taps.getJSONObject("coverage").getBoolean("resumed"));

        SessionStore store=new SessionStore(tmp.newFolder());
        assertFalse(store.hasManual(PKG,started));
        SessionStore.Session kept;try(InputStream in=new FileInputStream(zip)){kept=store.session(store.importArchive(in));}
        assertEquals("observe",kept.mode);assertEquals(3,kept.captures);assertEquals("what kept() is told",started,kept.createdAt);
        assertTrue(store.hasManual(PKG,started));assertFalse(store.hasManual(PKG,started+1));
        Engine.kept(root,PKG,kept.createdAt);
        assertEquals("it is not offered again","",Engine.recoverable(root));
    }

    @Test public void theCopyInTheAppIsNeededBeforeItStopsBeingOffered()throws Exception{
        piece(begin(5000),"shot");
        exported(Engine.recover(null,root,PKG,5000));
        assertEquals("recovering it is not saving it",PKG+"|5000|1",Engine.recoverable(root));
        Engine.kept(root,PKG,4999);
        assertEquals("another session was saved",PKG+"|5000|1",Engine.recoverable(root));
    }

    @Test public void aMissingFileCostsOnlyItsOwnCapture()throws Exception{
        Engine dead=begin(5000);piece(dead,"shot");String gone=piece(dead,"shot"),clip=piece(dead,"video");piece(dead,"long");String empty=piece(dead,"shot");
        Files.write(new File(folder("observe"),empty+".png").toPath(),new byte[0]);
        assertTrue(new File(folder("observe"),gone+".png").delete());assertTrue(new File(folder("observe"),clip+".mp4").delete());
        assertEquals(PKG+"|5000|2",Engine.recoverable(root));
        JSONObject agent=read(exported(Engine.recover(null,root,PKG,5000)),"agent.json");
        assertEquals(2,agent.getJSONArray("states").length());
        assertTrue("it says so",agent.getJSONArray("events").toString().contains("faltaba"));
    }

    @Test public void whatCannotBeReadIsNotOfferedNorInTheWay()throws Exception{
        piece(begin(5000),"shot");File saved=new File(folder("observe"),"session.json");
        String whole=new String(Files.readAllBytes(saved.toPath()),StandardCharsets.UTF_8);
        for(String bad:new String[]{"",whole.substring(0,whole.length()/2),"{}","[]","{\"report\":{\"mode\":\"observe\",\"started_at\":5000}}"}){
            Files.write(saved.toPath(),bad.getBytes(StandardCharsets.UTF_8));
            assertEquals(bad,"",Engine.recoverable(root));
            try{Engine.recover(null,root,PKG,5000);fail(bad);}catch(IOException expected){assertNotNull(expected.getMessage());}
        }
        assertEquals("",Engine.recoverable(new File(root,"nothing")));
        // The engine died while writing the next state: the one before it is still whole.
        Files.write(saved.toPath(),whole.getBytes(StandardCharsets.UTF_8));Files.write(new File(folder("observe"),"session.tmp").toPath(),"{\"pack".getBytes(StandardCharsets.UTF_8));
        assertEquals(PKG+"|5000|1",Engine.recoverable(root));
        exported(Engine.recover(null,root,PKG,5000));
    }

    @Test public void aBrokenLogDoesNotTakeTheCapturesWithIt()throws Exception{
        piece(begin(5000),"shot");File saved=new File(folder("observe"),"session.json");
        JSONObject o=new JSONObject(new String(Files.readAllBytes(saved.toPath()),StandardCharsets.UTF_8));o.put("interactions",new JSONObject().put("schema",99));
        Files.write(saved.toPath(),o.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject agent=read(exported(Engine.recover(null,root,PKG,5000)),"agent.json");
        assertEquals(1,agent.getJSONArray("states").length());assertTrue(agent.getJSONArray("events").toString().contains("No se pudo recuperar el registro"));
    }

    @Test public void oneThatEndedAndMissedBeingSavedKeepsItsEnding()throws Exception{
        Engine dead=begin(5000);piece(dead,"shot");
        JSONObject r=get(dead,"report");r.put("status","error").put("error","se cayó").put("terminal_reason","se cayó");save(dead);
        JSONObject agent=read(exported(Engine.recover(null,root,PKG,5000)),"agent.json");
        assertEquals("error",agent.getString("status"));assertEquals("se cayó",agent.getString("error"));
    }

    @Test public void anAuditCutShortGivesItsCapturesAndSaysTheRestIsMissing()throws Exception{
        Engine dead=begin(5000);field("audit").setBoolean(dead,true);piece(dead,"shot");
        JSONObject agent=read(exported(Engine.recover(null,root,PKG,5000)),"agent.json");
        assertEquals(1,agent.getJSONArray("states").length());assertFalse(agent.has("audit"));
        assertTrue(agent.getJSONArray("audit_errors").toString().contains("solo se recuperan las capturas"));
    }

    // ---------- nothing else removes it ----------
    @Test public void startingOthersDoesNotRemoveTheUnsavedOnes()throws Exception{
        piece(begin(1000),"shot");Thread.sleep(3);
        piece(begin(2000),"shot");Thread.sleep(3);
        begin(3000);Thread.sleep(3);
        save(begin(4000));
        assertEquals("the latest first",PKG+"|2000|1",Engine.recoverable(root));
        Engine.kept(root,PKG,2000);
        assertEquals("then the one before",PKG+"|1000|1",Engine.recoverable(root));
        assertEquals(1000,read(exported(Engine.recover(null,root,PKG,1000)),"agent.json").getLong("started_at"));
        Engine.kept(root,PKG,1000);Thread.sleep(3);
        begin(5000);
        String[] left=new File(root,PKG).list();
        assertEquals("saved ones are not kept for ever: "+Arrays.toString(left),2,left.length);
    }

    @Test public void deletingASessionLeavesTheUnsavedOneAlone()throws Exception{
        piece(begin(1000),"shot");Engine.kept(root,PKG,1000);Thread.sleep(3);
        piece(begin(2000),"shot");
        assertTrue(Engine.forget(root,PKG,"observe",true));
        assertEquals(PKG+"|2000|1",Engine.recoverable(root));
        assertArrayEquals(new String[]{"observe"},new File(root,PKG).list());
        Engine.kept(root,PKG,2000);
        assertTrue(Engine.forget(root,PKG,"observe",true));
        assertFalse(new File(root,PKG).exists());
    }

    @Test public void oneThatFailsBeforeStartingDoesNotWriteOverIt()throws Exception{
        piece(begin(1000),"shot");File saved=new File(folder("observe"),"session.json");byte[] before=Files.readAllBytes(saved.toPath());
        // Without Android around it fails right away, before it takes the folder.
        Engine next=Engine.observe(null,PKG).inFolder(folder("observe"));call(next,"runLocked");
        assertEquals("error",next.statusData().getString("state"));
        assertArrayEquals(before,Files.readAllBytes(saved.toPath()));
        assertEquals(PKG+"|1000|1",Engine.recoverable(root));
    }

    @Test public void automaticSessionsAreResumedAndNotOfferedHere()throws Exception{
        Engine auto=new Engine(null,PKG,15).inFolder(folder("session"));call(auto,"prepareFresh");field("startedAt").setLong(auto,1000);piece(auto,"shot");
        assertEquals("",Engine.recoverable(root));
        Engine again=new Engine(null,PKG,15,true).inFolder(folder("session"));call(again,"loadSession");
        ExplorationModel m=get(again,"model");assertEquals(1,m.capturedCount());
        assertFalse(new JSONObject(new String(Files.readAllBytes(new File(folder("session"),"session.json").toPath()),StandardCharsets.UTF_8)).has("report"));
    }
}

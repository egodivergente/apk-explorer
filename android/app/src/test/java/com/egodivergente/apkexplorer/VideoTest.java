package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class VideoTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    private static final long MS=1_000_000L;
    private static MaskTrack.Look look(long ms,boolean ok,int[]... rects){return new MaskTrack.Look(ms*MS,ok,1080,2400,rects);}

    // ---------- what may be stored ----------
    @Test public void aFrameWaitsUntilTheAppWasSeenBeforeAndAfterIt(){
        MaskTrack t=new MaskTrack();
        t.add(look(1000,true));t.add(look(1100,true));
        assertEquals(MaskTrack.Answer.WAIT,t.at(1300*MS).answer);
        t.add(look(1350,true));
        assertEquals(MaskTrack.Answer.YES,t.at(1300*MS).answer);
        assertEquals("nobody looked before it",MaskTrack.Answer.NO,t.at(1050*MS).answer);
    }

    @Test public void aFrameNextToAnotherAppOrANotificationIsDropped(){
        MaskTrack t=new MaskTrack();
        for(long ms=1000;ms<=2000;ms+=100)t.add(look(ms,ms!=1500));
        assertEquals(MaskTrack.Answer.YES,t.at(1350*MS).answer);
        assertEquals(MaskTrack.Answer.NO,t.at(1450*MS).answer);
        assertEquals("the tree may be ahead of the glass",MaskTrack.Answer.NO,t.at(1650*MS).answer);
        assertEquals(MaskTrack.Answer.YES,t.at(1850*MS).answer);
    }

    @Test public void aFieldThatMovesIsPaintedAlongItsWholeWay(){
        MaskTrack t=new MaskTrack();
        t.add(look(1000,true,new int[]{0,500,800,600}));t.add(look(1100,true,new int[]{0,500,800,600}));t.add(look(1350,true,new int[]{0,300,800,400}));
        boolean covered=false;
        for(int[] r:t.at(1300*MS).rects)covered|=r[0]==0&&r[1]==300&&r[2]==800&&r[3]==600;
        assertTrue(covered);
    }

    // ---------- frames ----------
    @Test public void theVideoKeepsTheShapeOfTheScreen(){
        for(int[] s:new int[][]{{1440,3120},{1080,2400},{720,1600},{2400,1080}}){
            int[] v=VideoFrame.size(s[0],s[1]);
            assertEquals(0,v[0]%16);assertEquals(0,v[1]%16);assertTrue(Math.min(v[0],v[1])<=768);
            assertEquals(s[0]/(double)s[1],v[0]/(double)v[1],.03);
        }
    }

    @Test public void aCoveredFieldIsBlackInTheVideoAndInItsCover()throws Exception{
        int w=64,h=64;ByteBuffer pixels=ByteBuffer.allocate(w*4*h);
        for(int i=0;i<w*h;i++){pixels.put(i*4,(byte)255);pixels.put(i*4+1,(byte)255);pixels.put(i*4+2,(byte)255);pixels.put(i*4+3,(byte)255);}
        int[] r=VideoFrame.place(new int[]{320,320,480,480},640,640,w,h);
        assertTrue("never narrower than the field",r[0]<=32&&r[1]<=32&&r[2]>=48&&r[3]>=48);
        VideoFrame f=new VideoFrame(w,h);List<int[]> cover=new ArrayList<>();
        f.take(pixels,w*4,new int[][]{r},row->cover.add(row.clone()));
        assertEquals(h,cover.size());
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            boolean hidden=x>=r[0]&&x<r[2]&&y>=r[1]&&y<r[3];
            assertEquals(hidden?16:235,f.y[y*w+x]&255);assertEquals(hidden?0xff000000:0xffffffff,cover.get(y)[x]);
        }
        assertEquals(128,f.u[0]&255);assertEquals(128,f.v[0]&255);
    }

    // ---------- in the archive and out of it ----------
    private static final String SHOT="screens/diciembre/001-diciembre.png",LONG="screens/diciembre/002-diciembre.png",COVER="screens/video/003-video-0-12.png",CLIP="screens/video/003-video-0-12.mp4";
    private File session(boolean withClip,String clip)throws Exception{
        JSONObject agent=ArchiveFixtures.agent("com.example.app","observed",new JSONArray().put(ArchiveFixtures.click("Ajustes")),0,0,0).put("mode","observe");
        String[] images={SHOT,LONG,COVER};
        for(int i=0;i<3;i++)agent.getJSONArray("states").getJSONObject(i).put("image",images[i]).put("xml",images[i].replace(".png",".xml"));
        agent.getJSONArray("states").getJSONObject(1).put("kind","long").put("pieces",4);
        agent.getJSONArray("states").getJSONObject(2).put("kind","video").put("video",clip).put("duration_ms",12300).put("title","SECRETO");
        Map<String,byte[]> e=ArchiveFixtures.entries(agent);
        e.put(SHOT,ExportReviewTest.png(1080,2400,1));e.put(LONG,ExportReviewTest.png(1080,20000,2));e.put(COVER,ExportReviewTest.png(768,1712,3));
        if(withClip)e.put(CLIP,"contenido del clip".getBytes(StandardCharsets.UTF_8));
        return ArchiveFixtures.write(tmp.newFile(),e);
    }

    @Test public void aSessionWithALongCaptureAndAVideoIsValid()throws Exception{
        JSONObject r=ArchiveValidator.validate(session(true,CLIP));
        assertTrue(r.toString(),r.getBoolean("ok"));assertEquals(3,r.getInt("captures"));
        assertFalse(ArchiveValidator.validate(session(false,CLIP)).getBoolean("ok"));
        assertTrue(ActionPolicy.exportableEntry(CLIP));assertFalse(ActionPolicy.exportableEntry("screens/video/../003-video.mp4"));assertFalse(ActionPolicy.exportableEntry("clip.mp4"));
    }

    @Test public void theExportTakesTheVideoOnlyWhenChosenAndUnderANeutralName()throws Exception{
        File out=tmp.newFile();
        try(ZipFile z=new ZipFile(session(true,CLIP))){
            ExportReview.ExportPlan plan=ExportReview.inspect(z);
            assertFalse(plan.hasVideo(new boolean[]{true,true,false}));assertTrue(plan.hasVideo(new boolean[]{true,true,true}));
            ExportReview.write(z,plan,new boolean[]{false,true,true},false,out);
            try(ZipFile o=new ZipFile(out)){
                Set<String> names=new TreeSet<>();for(Enumeration<? extends ZipEntry> e=o.entries();e.hasMoreElements();)names.add(e.nextElement().getName());
                assertEquals(new TreeSet<>(Arrays.asList("agent.json","screen-0001.png","screen-0002.mp4","screen-0002.png")),names);
                String agent=new String(ExportReview.read(o,"agent.json",1<<20),StandardCharsets.UTF_8);
                assertFalse(agent.contains("SECRETO"));
                JSONArray states=new JSONObject(agent).getJSONArray("states");
                assertEquals("long",states.getJSONObject(0).getString("kind"));
                assertEquals("screen-0002.mp4",states.getJSONObject(1).getString("video"));assertEquals(12300,states.getJSONObject(1).getInt("duration_ms"));
                assertEquals("contenido del clip",new String(ExportReview.read(o,"screen-0002.mp4",1000),StandardCharsets.UTF_8));
            }
            assertTrue("what is exported can be opened again",ArchiveValidator.validate(out).getBoolean("ok"));
            ExportReview.write(z,plan,new boolean[]{true,true,false},false,out);
            try(ZipFile o=new ZipFile(out)){assertNull(o.getEntry("screen-0003.mp4"));assertEquals(3,o.size());}
        }
    }

    @Test public void aVideoThatIsMissingOrElsewhereIsRejected()throws Exception{
        for(File f:new File[]{session(false,CLIP),session(true,""),session(true,"../003-video.mp4"),session(true,SHOT)})
            try(ZipFile z=new ZipFile(f)){ExportReview.inspect(z);fail();}catch(IOException expected){}
    }

    @Test public void theCopyToWatchIsTheClipAndNothingElse()throws Exception{
        try(ZipFile z=new ZipFile(session(true,CLIP))){
            File f=VideoPane.copy(z,CLIP,tmp.getRoot());
            assertEquals("contenido del clip",new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
            for(String bad:new String[]{"",SHOT,"../x.mp4","screens/video/009-x.mp4"})try{VideoPane.copy(z,bad,tmp.getRoot());fail(bad);}catch(IOException expected){}
        }
        assertEquals("0:07",VideoPane.clock(7200));assertEquals("2:41",VideoPane.clock(161000));
    }

    @Test public void longCapturesAreReadSmallerByAgents(){
        assertEquals(1,AgentTools.sample(1440,3120,0));assertEquals(2,AgentTools.sample(1080,20000,0));
        assertEquals(1,AgentTools.sample(1080,2400,2000));assertTrue(20000/AgentTools.sample(1080,20000,1000)>=1000);
    }
}

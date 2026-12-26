package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class SessionStoreTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();

    private File importValid(SessionStore store,String pkg)throws Exception{
        File source=ArchiveFixtures.valid(tmp.newFile(),pkg);
        try(InputStream in=new FileInputStream(source)){return store.importArchive(in);}
    }

    @Test public void importsValidArchivesUnderDistinctIds()throws Exception{
        File files=tmp.newFolder();SessionStore store=new SessionStore(files);
        File a=importValid(store,"com.example.a"),b=importValid(store,"com.example.b");
        assertNotEquals(a,b);
        assertEquals(2,store.list().size());
        SessionStore.Session s=store.session(a);
        assertEquals("com.example.a",s.pkg);assertEquals("1.0",s.version);assertEquals("finished_partial",s.status);
        assertEquals("explore",s.mode);assertEquals(2,s.captures);assertTrue(s.hasRoute);assertFalse(s.reference);
        assertEquals(a,store.byId(s.id));
    }

    @Test public void failedImportKeepsLatestValidAndLeavesNoTemp()throws Exception{
        File files=tmp.newFolder();SessionStore store=new SessionStore(files);
        File good=importValid(store,"com.example.a");
        byte[] good1=Files.readAllBytes(good.toPath());
        try{store.importArchive(new ByteArrayInputStream("no es zip".getBytes()));fail();}catch(IOException expected){assertNotNull(expected.getMessage());}
        assertEquals(good.getCanonicalFile(),store.latest().getCanonicalFile());
        assertArrayEquals(good1,Files.readAllBytes(good.toPath()));
        for(String n:new File(files,"sessions").list())assertFalse(n,n.endsWith(".tmp"));
    }

    @Test public void referenceIsPersistedAndClearedOnDelete()throws Exception{
        File files=tmp.newFolder();SessionStore store=new SessionStore(files);
        File a=importValid(store,"com.example.a");
        store.setReference(a);
        assertEquals(a.getCanonicalFile(),new SessionStore(files).reference().getCanonicalFile());
        assertTrue(new SessionStore(files).session(a).reference);
        store.delete(a);
        assertNull(store.reference());assertTrue(store.list().isEmpty());
    }

    @Test public void deletingASessionOnlyClaimsTheWorkingCopyItLeft()throws Exception{
        SessionStore store=new SessionStore(tmp.newFolder());
        JSONObject older=ArchiveFixtures.agent("com.example.a","finished_partial",new JSONArray().put(ArchiveFixtures.click("Ajustes")),0,1),newer=new JSONObject(older.toString()).put("started_at",2000L);
        File a,b;
        try(InputStream in=new FileInputStream(ArchiveFixtures.write(tmp.newFile(),ArchiveFixtures.entries(older)))){a=store.importArchive(in);}
        try(InputStream in=new FileInputStream(ArchiveFixtures.write(tmp.newFile(),ArchiveFixtures.entries(newer)))){b=store.importArchive(in);}
        File other=importValid(store,"com.example.b");
        assertFalse(store.latestOfKind(store.session(a)));
        assertTrue(store.latestOfKind(store.session(b)));
        assertTrue(store.latestOfKind(store.session(other)));
    }

    @Test public void theWorkingCopyOfADeletedSessionIsRemoved()throws Exception{
        File root=tmp.newFolder();
        for(String name:new String[]{"session/screens/inicio","session-1000/screens","observe","replay","replay-2000"})assertTrue(new File(root,"com.example.a/"+name).mkdirs());
        assertTrue(new File(root,"com.example.b/session").mkdirs());
        Files.write(new File(root,"com.example.a/session/screens/inicio/001-inicio.png").toPath(),ArchiveFixtures.PNG);

        assertTrue(Engine.forget(root,"com.example.a","explore",false));
        assertTrue(new File(root,"com.example.a/session").exists());assertFalse(new File(root,"com.example.a/session-1000").exists());
        assertTrue(Engine.forget(root,"com.example.a","explore",true));
        assertFalse(new File(root,"com.example.a/session").exists());assertTrue(new File(root,"com.example.a/replay-2000").exists());
        assertTrue(Engine.forget(root,"com.example.a","replay",true));assertTrue(Engine.forget(root,"com.example.a","observe",true));
        assertFalse(new File(root,"com.example.a").exists());assertTrue(new File(root,"com.example.b/session").exists());

        assertFalse(Engine.forget(root,"../com.example.b","explore",true));
        assertTrue(Engine.forget(root,"com.example.c","explore",true));
    }

    @Test public void refusesFilesOutsideTheStore()throws Exception{
        File files=tmp.newFolder();SessionStore store=new SessionStore(files);
        File outside=ArchiveFixtures.valid(tmp.newFile("outside.zip"),"com.example.a");
        try{store.setReference(outside);fail();}catch(IOException expected){}
        try{store.delete(outside);fail();}catch(IOException expected){}
        assertTrue(outside.exists());
        assertNull(store.byId("../outside"));
        assertNull(store.byId(null));
    }

    @Test public void migratesLegacyOnceWithoutTouchingOriginals()throws Exception{
        File files=tmp.newFolder();
        File inspection=ArchiveFixtures.valid(new File(files,"inspection.zip"),"com.example.a");
        File baseline=ArchiveFixtures.valid(new File(files,"baseline.zip"),"com.example.a");
        byte[] before=Files.readAllBytes(inspection.toPath());
        SessionStore store=new SessionStore(files);
        store.migrateLegacy();store.migrateLegacy();
        new SessionStore(files).migrateLegacy();
        assertEquals(2,store.list().size());
        assertNotNull(store.reference());
        assertTrue(inspection.exists());assertTrue(baseline.exists());
        assertArrayEquals(before,Files.readAllBytes(inspection.toPath()));
    }

    @Test public void invalidLegacyIsNotImportedNorDeleted()throws Exception{
        File files=tmp.newFolder();
        File broken=new File(files,"inspection.zip");Files.write(broken.toPath(),"roto".getBytes());
        SessionStore store=new SessionStore(files);
        store.migrateLegacy();
        assertTrue(store.list().isEmpty());assertNull(store.latest());
        assertTrue(broken.exists());
    }

    @Test public void sharedInstancePerFolder()throws Exception{
        File files=tmp.newFolder();
        assertSame(SessionStore.forFiles(files),SessionStore.forFiles(new File(files,".")));
        assertNotSame(SessionStore.forFiles(files),SessionStore.forFiles(tmp.newFolder()));
    }

    @Test public void concurrentImportsThroughSharedStoreAllSurvive()throws Exception{
        File files=tmp.newFolder();
        File source=ArchiveFixtures.valid(tmp.newFile(),"com.example.a");
        byte[] bytes=java.nio.file.Files.readAllBytes(source.toPath());
        List<Thread> threads=new ArrayList<>();List<Throwable> failures=Collections.synchronizedList(new ArrayList<>());
        for(int i=0;i<4;i++){Thread t=new Thread(()->{try{SessionStore.forFiles(files).importArchive(new ByteArrayInputStream(bytes));}catch(Throwable e){failures.add(e);}});threads.add(t);t.start();}
        for(Thread t:threads)t.join();
        assertTrue(failures.toString(),failures.isEmpty());
        assertEquals(4,new SessionStore(files).list().size());
    }

    @Test public void wipeRemovesSessionsReferenceAndLegacyFiles()throws Exception{
        File files=tmp.newFolder();
        ArchiveFixtures.valid(new File(files,"inspection.zip"),"com.example.a");
        ArchiveFixtures.valid(new File(files,"baseline.zip"),"com.example.a");
        File other=new File(files,"other.txt");Files.write(other.toPath(),"x".getBytes());
        SessionStore store=new SessionStore(files);
        store.migrateLegacy();store.setReference(importValid(store,"com.example.b"));
        store.wipe();
        assertTrue(store.list().isEmpty());assertNull(store.latest());assertNull(store.reference());
        assertFalse(new File(files,"inspection.zip").exists());assertFalse(new File(files,"baseline.zip").exists());
        assertTrue("only what the app saved is removed",other.exists());
        SessionStore again=new SessionStore(files);again.migrateLegacy();
        assertTrue(again.list().isEmpty());
        importValid(again,"com.example.a");assertEquals(1,again.list().size());
    }

    @Test public void tamperedStoredArchiveIsDropped()throws Exception{
        File files=tmp.newFolder();SessionStore store=new SessionStore(files);
        File a=importValid(store,"com.example.a");
        Files.write(a.toPath(),"roto".getBytes());
        assertTrue(new SessionStore(files).list().isEmpty());
    }
}

package com.egodivergente.apkexplorer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AgentSessionsTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private File root;

    @After public void spanish() { Txt.use("es"); }

    @Before public void setUp() throws Exception { Txt.use("en"); root = tmp.newFolder("agent"); }

    private static void write(File f, String text) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private File session(String id) { File f = new File(root, id); f.mkdirs(); return f; }

    @Test public void idsAreOnlySessionNames() throws Exception {
        assertTrue(AgentSessions.validId("explore-1798300000000"));
        assertTrue(AgentSessions.validId("observe-1"));
        assertTrue(AgentSessions.validId("replay-42"));
        for (String bad : new String[]{null, "", "explore", "explore-", "explore-1/..", "../explore-1", "explore-1\\x", "inspect-1", "explore-12345678901234567890"})
            assertFalse(String.valueOf(bad), AgentSessions.validId(bad));
    }

    @Test public void folderRefusesAnythingElse() throws Exception {
        assertEquals(new File(root, "explore-5"), AgentSessions.folder(root, "explore-5"));
        try { AgentSessions.folder(root, "../../data"); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void screensComeFromTheReportInItsOrder() throws Exception {
        File s = session("explore-100");
        JSONArray states = new JSONArray()
                .put(new JSONObject().put("title", "Home").put("image", "screens/main/001-home.png").put("xml", "screens/main/001-home.xml").put("section", "main").put("depth", 0).put("secret", "x"))
                .put(new JSONObject().put("title", "Evil").put("image", "../../etc/passwd").put("xml", "a.xml"))
                .put(new JSONObject().put("title", "Settings").put("image", "screens/settings/002-settings.png").put("xml", "screens/settings/002-settings.xml").put("route", new JSONArray().put("Settings")));
        write(new File(s, "agent.json"), new JSONObject().put("package", "com.me.app").put("status", "ok").put("states", states).toString());
        write(new File(s, "screens/zzz/009-on-disk-only.png"), "x");
        List<JSONObject> screens = AgentSessions.screens(s);
        assertEquals(2, screens.size());
        assertEquals(1, screens.get(0).getInt("number"));
        assertEquals("Home", screens.get(0).getString("title"));
        assertEquals("main", screens.get(0).getString("section"));
        assertFalse(screens.get(0).has("secret"));
        assertEquals(2, screens.get(1).getInt("number"));
        assertEquals("screens/settings/002-settings.png", screens.get(1).getString("image"));
        assertEquals("Settings", screens.get(1).getJSONArray("route").getString(0));
    }

    @Test public void screensFromDiskWhileRunning() throws Exception {
        File s = session("explore-200");
        write(new File(s, "screens/settings/002-dark-mode.png"), "x");
        write(new File(s, "screens/main/001-home.png"), "x");
        write(new File(s, "screens/main/001-home.xml"), "<hierarchy/>");
        write(new File(s, "screens/main/notes.txt"), "x");
        write(new File(s, "screens/bad_section/003-upper.png"), "x");
        write(new File(s, "screen-0010.png"), "x");
        List<JSONObject> screens = AgentSessions.screens(s);
        assertEquals(3, screens.size());
        assertEquals("screens/main/001-home.png", screens.get(0).getString("image"));
        assertEquals("screens/main/001-home.xml", screens.get(0).getString("xml"));
        assertEquals("dark mode", screens.get(1).getString("title"));
        assertEquals("settings", screens.get(1).getString("section"));
        assertEquals("screen-0010.png", screens.get(2).getString("image"));
        assertEquals(3, screens.get(2).getInt("number"));
    }

    @Test public void screensOfMissingFolderAreEmpty() throws Exception {
        assertTrue(AgentSessions.screens(new File(root, "explore-9")).isEmpty());
    }

    @Test public void entryOnlyResolvesEngineFiles() throws Exception {
        File s = session("explore-300");
        write(new File(s, "screens/main/001-home.png"), "x");
        write(new File(s, "agent.json"), "{}");
        assertNotNull(AgentSessions.entry(s, "screens/main/001-home.png"));
        assertNull(AgentSessions.entry(s, "screens/main/002-missing.png"));
        assertNull(AgentSessions.entry(s, "agent.json"));
        assertNull(AgentSessions.entry(s, "screens/../agent.json"));
        assertNull(AgentSessions.entry(s, null));
    }

    @Test public void unreadableReportIsNull() throws Exception {
        File s = session("explore-400");
        assertNull(AgentSessions.report(s));
        write(new File(s, "agent.json"), "{broken");
        assertNull(AgentSessions.report(s));
    }

    @Test public void listIsNewestFirstAndSkipsOtherFolders() throws Exception {
        write(new File(session("explore-100"), "agent.json"), new JSONObject().put("package", "com.a.b").put("status", "ok").put("app_version", "2.0").toString());
        session("observe-300");
        session("replay-200");
        new File(root, "notes").mkdirs();
        write(new File(root, "explore-999"), "a file, not a folder");
        List<JSONObject> list = AgentSessions.list(root);
        assertEquals(3, list.size());
        assertEquals("observe-300", list.get(0).getString("session_id"));
        assertEquals("observe", list.get(0).getString("mode"));
        assertFalse(list.get(0).getBoolean("finished"));
        assertEquals("replay-200", list.get(1).getString("session_id"));
        JSONObject done = list.get(2);
        assertTrue(done.getBoolean("finished"));
        assertEquals("com.a.b", done.getString("package"));
        assertEquals("2.0", done.getString("app_version"));
        assertEquals(100L, done.getLong("started_at"));
        assertTrue(AgentSessions.list(new File(root, "missing")).isEmpty());
    }

    @Test public void pruneKeepsNewestAndTheSpare() throws Exception {
        for (int i = 1; i <= 6; i++) write(new File(session("explore-" + i), "screens/main/001-home.png"), "x");
        assertEquals(3, AgentSessions.prune(root, 2, "explore-1"));
        assertTrue(new File(root, "explore-6").isDirectory());
        assertTrue(new File(root, "explore-5").isDirectory());
        assertTrue(new File(root, "explore-1").isDirectory());
        assertFalse(new File(root, "explore-4").exists());
        assertFalse(new File(root, "explore-2").exists());
        assertEquals(0, AgentSessions.prune(root, 5, null));
    }

    @Test public void zipHoldsReportsThenCapturesAndNothingElse() throws Exception {
        File s = session("explore-500");
        write(new File(s, "agent.json"), "{\"package\":\"com.a.b\"}");
        write(new File(s, "REPORT.md"), "# r");
        write(new File(s, "route.json"), "{}");
        write(new File(s, "screens/main/002-two.png"), "2");
        write(new File(s, "screens/main/001-one.png"), "1");
        write(new File(s, "screens/main/001-one.xml"), "<hierarchy/>");
        write(new File(s, "screens/main/secret.txt"), "no");
        write(new File(s, "other/003-x.png"), "no");
        write(new File(s, "explore-500.zip"), "old export");
        write(new File(s, "notes.md"), "no");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        AgentSessions.zip(s, bytes);
        List<String> names = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) names.add(e.getName());
        }
        assertEquals(java.util.Arrays.asList("agent.json", "route.json", "REPORT.md",
                "screens/main/001-one.png", "screens/main/001-one.xml", "screens/main/002-two.png"), names);
    }

    @Test public void symbolicLinksAreNeverFollowed() throws Exception {
        File outside = tmp.newFolder("outside");
        write(new File(outside, "001-private.png"), "private");
        File s = session("explore-600");
        new File(s, "screens").mkdirs();
        try { Files.createSymbolicLink(new File(s, "screens/main").toPath(), outside.toPath()); }
        catch (Exception e) { Assume.assumeNoException("no symlinks here", e); }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        AgentSessions.zip(s, bytes);
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) { assertNull(z.getNextEntry()); }
        assertTrue(AgentSessions.delete(s));
        assertTrue(new File(outside, "001-private.png").isFile());
    }

    @Test public void deleteRemovesTheWholeSession() throws Exception {
        File s = session("explore-700");
        write(new File(s, "screens/main/001-a.png"), "x");
        write(new File(s, "explore-700.zip"), "x");
        assertTrue(AgentSessions.delete(s));
        assertFalse(s.exists());
    }

    @Test public void humanSizes() throws Exception {
        assertEquals("2 KB", AgentSessions.human(2048));
        assertEquals("1.5 MB", AgentSessions.human(1536L * 1024));
        assertEquals("explore-1.zip", AgentSessions.archiveName("explore-1"));
    }
}

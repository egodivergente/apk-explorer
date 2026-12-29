package com.egodivergente.apkexplorer;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** An audit from the request to the exported ZIP, with a phone made of texts. */
public class AuditFlowTest {
    static final String PKG = AuditTest.PKG;
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    @After public void spanish() { Txt.use("es"); }

    /** A phone where time only passes when the test says so. */
    static final class Phone implements AuditProbe.Source {
        long now = 0; int ticks = 100, frames = 100, janky = 5, kb = 80000; boolean alive = true, denied, plugged = true; String unix = "", log = ""; final List<String> asked = new ArrayList<>();
        public String run(long wait, String... c) {
            String s = String.join(" ", c); asked.add(s);
            if (s.startsWith("ps ")) return "  UID   PID NAME\n10200    42 " + (alive ? PKG : "nada") + "\n10300    77 com.otra.app\n".replace("nada", "");
            if (denied) return "Permission Denial: can't dump";
            if (s.startsWith("dumpsys meminfo")) return "        TOTAL    " + kb + "    1 2\n";
            if (s.startsWith("dumpsys gfxinfo")) return String.format(Locale.ROOT, AuditTest.GFX, frames, janky, 0, frames, 0, 0, frames);
            if (s.equals("dumpsys battery")) return "  AC powered: " + plugged + "\n  level: 80\n  temperature: 300\n";
            if (s.startsWith("dumpsys batterystats")) return "9,10200,l,pwi,uid,1.5,0\n";
            if (s.equals("dumpsys webviewupdate")) return "  Current WebView package (name, version): (com.google.android.webview, 120.0.1)\n";
            if (s.startsWith("dumpsys activity services")) return "ACTIVITY MANAGER SERVICES\n  * ServiceRecord{1 u0 " + PKG + "/.Musica}\n    isForeground=true\n";
            if (s.equals("dumpsys power")) return "Wake Locks: size=1\n  PARTIAL_WAKE_LOCK 'x' (uid=10200 pid=42)\n\n";
            if (s.startsWith("logcat")) return log;
            return "";
        }
        public String file(String p) { return p.equals("/proc/42/stat") && alive ? "42 (app) S 1 1 0 0 -1 0 0 0 0 0 " + ticks + " 0 0 0 20 0 12 0 777 0" : p.equals("/proc/net/unix") ? unix : null; }
        public JSONArray web(int pid) { return new JSONArray().put(AuditFiles.of("host", "local", "resources", 3)); }
    }
    static AuditProbe probe(Phone p) { return new AuditProbe(PKG, 10200, false, p, () -> p.now, 1700000000000L, 100, 8); }

    @Test public void theProbeMeasuresOnlyTheAppAndOnlyReads() throws Exception {
        Phone p = new Phone(); p.log = AuditTest.line(4.5, 42, "E", "AndroidRuntime", "FATAL EXCEPTION: main") + AuditTest.line(4.5, 42, "E", "AndroidRuntime", "java.lang.IllegalStateException: x");
        AuditProbe a = probe(p);
        a.start(); a.before();
        a.launched(0, "Status: ok\nLaunchState: COLD\nTotalTime: 900\nWaitTime: 950\n");
        a.sample();
        p.now = 2000; p.ticks += 100; p.frames += 50; p.janky += 25; p.kb = 90000; a.sample();
        for (int i = 1; i <= 5; i++) { p.now += 1000; p.kb += 4000; a.round(i); }
        a.rest(() -> { p.now += 3000; p.ticks += 60; });
        a.end(TimeZone.getTimeZone("UTC"));
        JSONObject log = AuditTest.log(), o = a.performance(log, Map.of("a.png", "Inicio", "b.png", "Ajustes"), false);
        assertEquals("", AuditFiles.problem(AuditFiles.PERFORMANCE, o, PKG, Set.of("a.png", "b.png")));
        assertEquals(900, o.getJSONArray("startup").getJSONObject(0).getInt("total_ms"));
        assertEquals("One second of processor in two", 50, o.getJSONObject("cpu").getDouble("max_percent"), .01);
        assertEquals("Only what came after the first reading", 50, o.getJSONObject("frames").getInt("total")); assertEquals(50, o.getJSONObject("frames").getDouble("janky_percent"), 0);
        assertEquals("crece", o.getJSONObject("growth").getString("verdict"));
        assertEquals(20, o.getJSONObject("background").getDouble("cpu_percent"), .01); assertEquals(1, o.getJSONObject("background").getInt("foreground_services")); assertEquals(1, o.getJSONObject("background").getInt("wakelocks"));
        assertEquals("movil", o.getJSONObject("battery").getString("scope")); assertFalse("Charging, the share of the app is unknown", o.getJSONObject("battery").has("app_mah"));
        assertFalse(o.getJSONObject("overdraw").getBoolean("measured"));
        assertEquals("crash", a.logs.json(PKG, log.getJSONArray("interactions"), a.logSources(), AuditAnalysis.imagesOf(log)).getJSONArray("events").getJSONObject(0).getString("type"));
        for (String s : p.asked) assertFalse(s, s.matches("(?s).*(reset| put |setprop|logcat -c|clear|force-stop|am start).*"));
    }
    @Test public void whatThePhoneRefusesIsSaidAndNotInvented() throws Exception {
        Phone p = new Phone(); p.denied = true;
        AuditProbe a = probe(p); a.start(); a.before(); a.sample(); p.now = 2000; a.sample(); a.noRest("la_persona_usa_la_app"); a.end(TimeZone.getTimeZone("UTC"));
        JSONObject o = a.performance(AuditTest.log(), new HashMap<>(), true);
        assertEquals("", AuditFiles.problem(AuditFiles.PERFORMANCE, o, PKG, null));
        assertFalse(o.has("memory") || o.has("frames") || o.has("growth"));
        Map<String, String> why = new HashMap<>();
        for (JSONObject s : AuditMarkdown.list(o.getJSONArray("sources"))) if (!s.getBoolean("available")) why.put(s.getString("metric"), s.getString("reason"));
        assertEquals("sin_respuesta", why.get("memoria")); assertEquals("sin_contadores", why.get("fotogramas")); assertEquals("la_persona_usa_la_app", why.get("segundo_plano")); assertEquals("sin_permiso", why.get("registro"));
        assertFalse(o.getJSONObject("background").getBoolean("measured"));
        JSONArray c = AuditProbe.capabilities(PKG, p, 29);
        for (JSONObject x : AuditMarkdown.list(c)) assertEquals(x.toString(), !x.getBoolean("available"), x.has("reason"));
    }
    @Test public void webContentIsOnlyAskedWhenTheAppOpenedIt() throws Exception {
        Phone p = new Phone(); AuditProbe a = probe(p); a.start(); a.before(); a.webSeen(); a.sample();
        p.unix = "0000: 00000002 0 0 1 1 1 @webview_devtools_remote_77\n"; a.sample(); a.end(TimeZone.getDefault());
        JSONObject w = a.performance(AuditTest.log(), new HashMap<>(), false).getJSONObject("webview");
        assertFalse(w.getBoolean("debuggable") || w.has("pages")); assertEquals("la_app_no_lo_permite", w.getString("reason")); assertEquals("120.0.1", w.getString("version"));
        p = new Phone(); p.unix = "0000: 00000002 0 0 1 1 1 @webview_devtools_remote_42\n"; a = probe(p); a.start(); a.before(); a.webSeen(); a.sample(); a.end(TimeZone.getDefault());
        w = a.performance(AuditTest.log(), new HashMap<>(), false).getJSONObject("webview");
        assertTrue(w.getBoolean("debuggable")); assertEquals(1, w.getJSONArray("pages").length());
    }
    @Test public void theRunningThreadStopsWithTheAudit() throws Exception {
        Phone p = new Phone(); AuditProbe a = probe(p); a.run(); a.look(); Thread.sleep(100); a.end(TimeZone.getDefault());
        for (Thread t : Thread.getAllStackTraces().keySet()) assertFalse(t.getName().equals("audit-probe") && t.isAlive());
        int asked = p.asked.size(); Thread.sleep(200); assertEquals(asked, p.asked.size());
    }

    @Test public void theRequestIsCheckedAndNeverCorrected() throws Exception {
        AuditRequest r = AuditRequest.parse(AuditRequest.of(PKG, "explore", 125, "", 1));
        assertEquals(125, r.max); assertEquals("explore", r.mode);
        assertEquals(0, AuditRequest.parse(AuditRequest.of(PKG, "observe", 0, "", 1)).max);
        String plan = ArchiveFixtures.route(PKG, new JSONArray().put(ArchiveFixtures.click("Ajustes"))).toString();
        assertEquals(6, AuditRequest.parse(AuditRequest.of("", "replay", 0, plan, 6)).rounds);
        for (String bad : new String[]{"", "{}", "{\"package\":\"" + PKG + "\",\"mode\":\"explore\"}", "{\"package\":\"" + PKG + "\",\"mode\":\"explore\",\"max\":0}", "{\"package\":\"" + PKG + "\",\"mode\":\"explore\",\"max\":2.5}", "{\"package\":\"" + PKG + "\",\"mode\":\"observe\",\"max\":5}",
                "{\"package\":\"" + PKG + "\",\"mode\":\"observe\",\"rounds\":5}", "{\"package\":\"x; rm\",\"mode\":\"observe\"}", AuditRequest.of("com.otra.app", "replay", 0, plan, 1), AuditRequest.of("", "replay", 0, plan, 51)}) {
            try { AuditRequest.parse(bad); fail(bad); } catch (IllegalArgumentException e) { assertFalse(bad, String.valueOf(e.getMessage()).isEmpty()); }
        }
    }

    /** A web page that answers like the inspection door of a WebView. */
    @Test public void aPageSaysOnlyFigures() throws Exception {
        List<String> sent = new ArrayList<>();
        WebProbe.Door door = new WebProbe.Door() {
            int n = 0;
            public Closeable open() { n++; return () -> { }; }
            public InputStream in(Closeable c) {
                try {
                    if (n == 1) { String b = "[{\"type\":\"page\",\"url\":\"https://tienda.com/u/ana\",\"webSocketDebuggerUrl\":\"ws://localhost/devtools/page/AB1\"},{\"type\":\"service_worker\",\"webSocketDebuggerUrl\":\"ws://localhost/devtools/page/AB2\"}]"; return new ByteArrayInputStream(("HTTP/1.1 200 OK\r\nContent-Length:" + b.length() + "\r\n\r\n" + b).getBytes(StandardCharsets.UTF_8)); }
                    byte[] d = new JSONObject().put("id", 1).put("result", new JSONObject().put("result", new JSONObject().put("value", "{\"host\":\"tienda.com\",\"ready\":\"complete\",\"load_ms\":812.4,\"resources\":9,\"failed_images\":1,\"images_without_alt\":2,\"title\":\"Hola Ana\",\"lang\":true}"))).toString().getBytes(StandardCharsets.UTF_8);
                    ByteArrayOutputStream o = new ByteArrayOutputStream(); o.write("HTTP/1.1 101 Switching\r\nUpgrade: websocket\r\n\r\n".getBytes(StandardCharsets.UTF_8)); o.write(0x81); o.write(126); o.write(d.length >> 8); o.write(d.length); o.write(d);
                    return new ByteArrayInputStream(o.toByteArray());
                } catch (Exception e) { throw new IllegalStateException(e); }
            }
            public OutputStream out(Closeable c) { return new ByteArrayOutputStream() { @Override public void flush() { sent.add(toString()); } }; }
        };
        JSONArray l = WebProbe.pages(door);
        assertEquals(1, l.length()); assertEquals(812, l.getJSONObject(0).getInt("load_ms")); assertEquals(1, l.getJSONObject(0).getInt("failed_images")); assertFalse(l.toString().contains("Ana") || l.toString().contains("/u/"));
        assertTrue(sent.get(0).startsWith("GET /json/list"));
    }

    // ---------- from the archive to the export ----------
    static final String A = "screens/inicio/001-pantalla-1.png", B = "screens/inicio/002-pantalla-2.png";
    static String moved(Object o) { return o.toString().replace("\"a.png\"", JSONObject.quote(A)).replace("\"b.png\"", JSONObject.quote(B)).replace("\"a.xml\"", JSONObject.quote(A.replace(".png", ".xml"))).replace("\"b.xml\"", JSONObject.quote(B.replace(".png", ".xml"))); }
    static Map<String, byte[]> archive() throws Exception {
        JSONObject agent = ArchiveFixtures.agent(PKG, "finished_partial", new JSONArray().put(ArchiveFixtures.click("Ajustes")), 0, 1), log = new JSONObject(moved(AuditTest.log()));
        Map<String, JSONObject> files = new HashMap<>(AuditTest.files());
        files.put(AuditFiles.ENVIRONMENT, AuditFiles.start(PKG).put("mode", "explore").put("app", AuditFiles.of("version", "1.0", "version_code", 1)).put("device", AuditFiles.of("model", "SIM", "manufacturer", "SIM", "sdk", 35, "release", "15")));
        files.put(AuditFiles.ISSUES, AuditTest.issues());
        agent.put("interactions", InteractionReport.declared(log)).put("audit", AuditFiles.declared(files.keySet()));
        Map<String, byte[]> z = ArchiveFixtures.entries(agent);
        z.put(A, ExportReviewTest.png(720, 1600, 0)); z.put(B, ExportReviewTest.png(720, 1600, 0));
        z.put(InteractionReport.FILE, log.toString().getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, JSONObject> f : files.entrySet()) z.put(f.getKey(), moved(f.getValue()).getBytes(StandardCharsets.UTF_8));
        return z;
    }
    private File export(File in, boolean technical, boolean... choice) throws Exception {
        File out = tmp.newFile();
        try (ZipFile z = new ZipFile(in)) { ExportReview.write(z, ExportReview.inspect(z), choice, technical, out); }
        return out;
    }
    static Map<String, String> texts(File f) throws IOException {
        Map<String, String> m = new TreeMap<>();
        try (ZipFile z = new ZipFile(f)) { for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) { ZipEntry x = e.nextElement(); m.put(x.getName(), new String(z.getInputStream(x).readAllBytes(), StandardCharsets.UTF_8)); } }
        return m;
    }
    @Test public void aWholeExportCarriesTheAuditAndIsValidAgain() throws Exception {
        File in = ArchiveFixtures.write(tmp.newFile(), archive());
        JSONObject v = ArchiveValidator.validate(in);
        assertTrue(v.toString(), v.getBoolean("ok")); assertEquals(6, v.getInt("audit"));
        File out = export(in, true, true, true);
        Map<String, String> t = texts(out);
        assertTrue(t.keySet().toString(), t.keySet().containsAll(AuditFiles.ALL));
        JSONObject issue = new JSONObject(t.get("issues.json")).getJSONArray("issues").getJSONObject(0);
        assertEquals("crash", issue.getString("rule")); assertEquals("route.json", issue.getJSONObject("repro").getString("file")); assertTrue(t.get("issues.json").contains("screen-0002.png")); assertFalse(t.get("issues.json").contains("screens/"));
        for (String s : new String[]{"## Auditoría completa", issue.getString("id"), "- Esperado:", "- Pasos: repetir route.json hasta el paso ", "- Evidencia:", "### Rendimiento", "### Estabilidad"}) assertTrue(s, t.get("REPORT.md").contains(s));
        v = ArchiveValidator.validate(out); assertTrue(v.toString(), v.getBoolean("ok"));
        assertEquals("Exporting it again changes nothing", new JSONObject(t.get("issues.json")).toString(), new JSONObject(texts(export(out, true, true, true)).get("issues.json")).toString());
        Txt.use("en");
        String en = AuditMarkdown.of(AuditFiles.read(new ZipFile(in), PKG));
        assertTrue(en.contains("## Full audit") && en.contains("- Expected:"));
    }
    @Test public void aPartialExportForgetsTheOtherScreen() throws Exception {
        File out = export(ArchiveFixtures.write(tmp.newFile(), archive()), true, true, false);
        Map<String, String> t = texts(out);
        JSONObject v = ArchiveValidator.validate(out); assertTrue(v.toString(), v.getBoolean("ok"));
        for (Map.Entry<String, String> e : t.entrySet()) if (e.getKey().endsWith(".json") || e.getKey().endsWith(".md")) for (String no : new String[]{"screen-0002", "pantalla-2", "«Guardar»", "\"Guardar\""}) assertFalse(e.getKey() + " · " + no, e.getValue().contains(no));
        assertFalse(t.containsKey("route.json") || t.get("issues.json").contains("route.json"));
        assertEquals("Only pictures", Set.of("agent.json", "screen-0001.png"), texts(export(ArchiveFixtures.write(tmp.newFile(), archive()), false, true, false)).keySet());
    }
    @Test public void anAuditThatDoesNotHoldUpIsRefusedOrLeftOut() throws Exception {
        Map<String, byte[]> z = archive(); z.remove("errors.json");
        assertFalse(ArchiveValidator.validate(ArchiveFixtures.write(tmp.newFile(), z)).getBoolean("ok"));
        z = archive(); z.put("performance.json", "{\"schema\":1,\"package\":\"com.otra.app\"}".getBytes(StandardCharsets.UTF_8));
        File f = ArchiveFixtures.write(tmp.newFile(), z);
        assertFalse(ArchiveValidator.validate(f).getBoolean("ok")); assertFalse("It is not copied either", texts(export(f, true, true, true)).containsKey("performance.json"));
        z = archive(); z.put("issues.json", new String(z.get("issues.json"), StandardCharsets.UTF_8).replace("001-pantalla-1.png", "009-otra.png").getBytes(StandardCharsets.UTF_8));
        assertFalse(ArchiveValidator.validate(ArchiveFixtures.write(tmp.newFile(), z)).getBoolean("ok"));
        assertTrue("Sessions without an audit stay as they were", ArchiveValidator.validate(ArchiveFixtures.valid(tmp.newFile(), PKG)).getBoolean("ok"));
    }
}

package com.egodivergente.apkexplorer;

import static org.junit.Assert.*;
import java.util.*;
import org.json.*;
import org.junit.Test;

/** The parts of the full audit that do not need a phone, with made-up outputs, pictures and sessions. */
public class AuditTest {
    static final String PKG = "com.ejemplo.app";

    // ---------- pictures ----------
    static final class Canvas implements VisualAudit.Pixels {
        final int w, h; final int[] p;
        Canvas(int w, int h, int c) { this.w = w; this.h = h; p = new int[w * h]; Arrays.fill(p, c); }
        Canvas rect(int l, int t, int r, int b, int c) { for (int y = Math.max(0, t); y < Math.min(h, b); y++) for (int x = Math.max(0, l); x < Math.min(w, r); x++) p[y * w + x] = c; return this; }
        /** Strokes that look like letters: thin columns away from the edges. */
        Canvas letters(int l, int t, int r, int b, int c) { for (int x = l + 6; x < r - 6; x += 10) rect(x, t + 8, x + 3, b - 8, c); return this; }
        public int width() { return w; } public int height() { return h; } public int argb(int x, int y) { return p[y * w + x]; }
    }
    static String node(String cls, String text, String extra, int l, int t, int r, int b, String... kids) {
        return "<node text=\"" + text + "\" content-desc=\"\" class=\"" + cls + "\" resource-id=\"\" enabled=\"true\" window=\"0\" " + extra + " bounds=\"[" + l + "," + t + "][" + r + "," + b + "]\">" + String.join("", kids) + "</node>";
    }
    static String tree(String... kids) { return "<hierarchy>" + node("android.widget.FrameLayout", "", "", 0, 0, 720, 1600, kids) + "</hierarchy>"; }
    static List<String> rules(JSONObject s) throws JSONException { List<String> l = new ArrayList<>(); for (int i = 0; i < s.getJSONArray("findings").length(); i++) l.add(s.getJSONArray("findings").getJSONObject(i).getString("rule")); return l; }
    static final int WHITE = 0xffffffff, BLACK = 0xff000000;

    @Test public void smallUnnamedAndFaintAreFound() throws Exception {
        Canvas c = new Canvas(720, 1600, WHITE).letters(40, 200, 440, 260, 0xffb8b8b8).letters(40, 300, 440, 360, BLACK);
        JSONObject s = VisualAudit.screen("a.png", "Inicio", tree(
                node("android.widget.ImageButton", "", "clickable=\"true\"", 600, 100, 640, 140),
                node("android.widget.TextView", "Texto claro", "", 40, 200, 440, 260), node("android.widget.TextView", "Texto oscuro", "", 40, 300, 440, 360)), c, 720, 1600, 320);
        assertEquals("analizada", s.getString("state"));
        List<String> r = rules(s);
        assertTrue(r.toString(), r.contains("objetivo_pequeno") && r.contains("sin_etiqueta") && r.contains("contraste_bajo"));
        assertEquals("Only the faint one", 1, Collections.frequency(r, "contraste_bajo"));
        assertEquals(2, s.getInt("contrast_measured"));
    }
    @Test public void normalScreenHasNoFindings() throws Exception {
        Canvas c = new Canvas(720, 1600, WHITE);
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) { int y = 200 + i * 120; c.letters(40, y + 30, 500, y + 80, 0xff222222); rows.add(node("android.widget.LinearLayout", "", "clickable=\"true\"", 0, y, 720, y + 120, node("android.widget.TextView", "Fila " + (char) ('A' + i), "", 40, y + 30, 500, y + 80))); }
        JSONObject s = VisualAudit.screen("a.png", "Lista", tree(node("androidx.recyclerview.widget.RecyclerView", "", "scrollable=\"true\"", 0, 200, 720, 1500, rows.toArray(new String[0]))), c, 720, 1600, 320);
        assertEquals(s.toString(), 0, s.getJSONArray("findings").length());
    }
    @Test public void aRowCutByAListIsNotSmall() throws Exception {
        JSONObject s = VisualAudit.screen("a.png", "Lista", tree(node("android.widget.ListView", "", "scrollable=\"true\"", 0, 200, 720, 1500, node("android.widget.Button", "Fila", "clickable=\"true\"", 0, 1470, 720, 1500))), null, 720, 1600, 320);
        assertEquals("solo_geometria", s.getString("state"));
        assertFalse(rules(s).contains("objetivo_pequeno"));
    }
    @Test public void aPhotographHasNoMeasurableContrast() throws Exception {
        Canvas c = new Canvas(720, 1600, WHITE); Random r = new Random(3);
        for (int i = 0; i < c.p.length; i++) c.p[i] = BLACK | r.nextInt(0xffffff);
        JSONObject s = VisualAudit.screen("a.png", "Foto", tree(node("android.widget.TextView", "Sobre foto", "", 40, 200, 440, 260)), c, 720, 1600, 320);
        assertEquals(0, s.getInt("contrast_measured")); assertEquals(1, s.getInt("contrast_unknown"));
    }
    @Test public void overlapNeedsInkWhereBoxesMeet() throws Exception {
        String t = tree(node("android.widget.TextView", "Precio total", "", 40, 200, 440, 260), node("android.widget.TextView", "Oferta", "", 200, 210, 400, 250));
        assertTrue(rules(VisualAudit.screen("a.png", "T", t, new Canvas(720, 1600, WHITE).letters(40, 200, 440, 260, BLACK), 720, 1600, 320)).contains("solapamiento"));
        assertFalse(rules(VisualAudit.screen("a.png", "T", t, new Canvas(720, 1600, WHITE), 720, 1600, 320)).contains("solapamiento"));
    }
    @Test public void outOfLineGapOverflowAndColour() throws Exception {
        List<String> k = new ArrayList<>(); int y = 100;
        for (int i = 0; i < 6; i++) { int gap = i == 3 ? 24 : 16; y += gap; k.add(node("android.widget.TextView", "Dato " + (char) ('A' + i), "", i == 4 ? 46 : 40, y, 400, y + 60)); y += 60; }
        k.add(node("android.widget.Button", "Fuera", "clickable=\"true\"", 600, 1200, 760, 1300));
        List<String> r = rules(VisualAudit.screen("a.png", "T", tree(k.toArray(new String[0])), null, 720, 1600, 320));
        assertTrue(r.toString(), r.contains("alineacion") && r.contains("margen_incoherente") && r.contains("desborde"));
        Canvas c = new Canvas(720, 1600, WHITE).letters(40, 200, 340, 300, 0xffc83232).letters(360, 200, 660, 300, 0xff328232);
        double far = VisualAudit.contrast(0xffc83232, 0xff328232);
        assertTrue("The example has to look alike in grey: " + far, far < 1.35);
        String tabs = tree(node("android.widget.TextView", "Uno", "clickable=\"true\" selected=\"true\"", 40, 200, 340, 300), node("android.widget.TextView", "Dos", "clickable=\"true\"", 360, 200, 660, 300));
        assertTrue(rules(VisualAudit.screen("a.png", "T", tabs, c, 720, 1600, 320)).contains("depende_del_color"));
    }
    @Test public void coloursAreComparedAsWcagSays() {
        assertEquals(21, VisualAudit.contrast(BLACK, WHITE), .01);
        assertEquals(4.54, VisualAudit.contrast(0xff767676, WHITE), .02);
        for (int kind = 0; kind <= 4; kind++) { float[] m = VisualAudit.vision(kind); for (int r = 0; r < 3; r++) assertEquals("White stays white", 1, m[r * 5] + m[r * 5 + 1] + m[r * 5 + 2], .001); assertEquals(1, m[18], 0); }
    }

    // ---------- measures ----------
    static final String GFX = "** Graphics info for pid 42 [" + PKG + "] **\nTotal frames rendered: %d\nJanky frames: %d (10.00%%)\n50th percentile: 9ms\nNumber Missed Vsync: %d\nHISTOGRAM: 5ms=%d 16ms=%d 150ms=%d\nGPU HISTOGRAM: 3ms=%d\n";
    @Test public void framesAreWhatHappenedBetweenTwoReadings() throws Exception {
        PerfParser.Frames a = PerfParser.frames(String.format(Locale.ROOT, GFX, 100, 10, 2, 90, 0, 10, 100)), b = PerfParser.frames(String.format(Locale.ROOT, GFX, 200, 30, 3, 170, 10, 20, 200));
        JSONObject d = b.since(a).json();
        assertEquals(100, d.getInt("total")); assertEquals(20, d.getDouble("janky_percent"), 0); assertEquals(5, d.getDouble("p50_ms"), 0); assertEquals(150, d.getDouble("p95_ms"), 0); assertEquals(1, d.getInt("missed_vsync"));
        assertNull("The process started again", a.since(b));
        assertNull(PerfParser.frames("No process found for: " + PKG));
    }
    @Test public void figuresAndroidDoesNotGiveStayAbsent() throws Exception {
        JSONObject m = PerfParser.memory("                   Pss\n        TOTAL    84321    1 2\n App Summary\n           Java Heap:     9000\n         Native Heap:    12000\n Objects\n               Views:       52         ViewRootImpl:        1\n         Activities:        1\n");
        assertEquals(84321, m.getInt("pss_kb")); assertEquals(9000, m.getInt("java_heap_kb")); assertEquals(52, m.getInt("views")); assertFalse(m.has("graphics_kb"));
        assertNull(PerfParser.memory("No process found"));
        assertTrue(Double.isNaN(PerfParser.battery("")[0])); assertTrue(Double.isNaN(PerfParser.energy("9,0,l,pwi,uid,1.5", 10200)));
        assertEquals(1.25, PerfParser.energy("9,10200,l,pwi,uid,1.25,0", 10200), 0);
        assertEquals(31.4, PerfParser.battery("Current Battery Service state:\n  AC powered: false\n  USB powered: true\n  level: 80\n  temperature: 314\n")[1], 0);
        assertNull(PerfParser.services("Permission Denial", PKG));
    }
    @Test public void processorTimeAndStarts() {
        String s = "42 (com.ejemplo app) S 1 1 0 0 -1 0 0 0 0 0 %d %d 0 0 20 0 30 0 777 0";
        long a = PerfParser.ticks(String.format(Locale.ROOT, s, 100, 50)), b = PerfParser.ticks(String.format(Locale.ROOT, s, 180, 70));
        assertEquals(150, a); assertEquals(50, PerfParser.cpu(a, b, 2000, 100), 0); assertEquals(777, PerfParser.born(String.format(Locale.ROOT, s, 1, 1)));
        assertTrue(Double.isNaN(PerfParser.cpu(-1, b, 2000, 100)));
        assertArrayEquals(new long[]{1234, 1300}, PerfParser.launch("Status: ok\nLaunchState: COLD\nTotalTime: 1234\nWaitTime: 1300\n")); assertEquals("frio", PerfParser.launchKind("LaunchState: COLD"));
        assertEquals(1234, PerfParser.duration("+1s234ms")); assertEquals(-1, PerfParser.duration("+"));
    }
    @Test public void onlySteadyGrowthIsASign() throws Exception {
        assertEquals("sin_datos", PerfParser.growth(Arrays.asList(1L, 2L, 3L)).getString("verdict"));
        assertEquals("crece", PerfParser.growth(Arrays.asList(60000L, 90000L, 94000L, 98500L, 103000L)).getString("verdict"));
        assertEquals("The first rounds fill caches", "estable", PerfParser.growth(Arrays.asList(60000L, 90000L, 90500L, 89900L, 90200L)).getString("verdict"));
    }

    // ---------- log ----------
    static String line(double at, int pid, String level, String tag, String msg) { return String.format(Locale.ROOT, "%14.3f %5d %5d %s %-8s: %s\n", 1700000000 + at, pid, pid, level, tag, msg); }
    @Test public void aCrashKeepsItsCauseAndNothingPersonal() throws Exception {
        LogFilter f = new LogFilter(PKG); f.typed(Collections.singleton("mi secreto"));
        f.read(line(-5, 42, "E", "Viejo", "antes de empezar") + line(2, 42, "E", "AndroidRuntime", "FATAL EXCEPTION: main") + line(2, 42, "E", "AndroidRuntime", "Process: " + PKG + ", PID: 42") + line(2, 42, "E", "AndroidRuntime", "java.lang.RuntimeException: Unable to start activity")
                + line(2, 42, "E", "AndroidRuntime", "\tat android.app.ActivityThread.performLaunchActivity(ActivityThread.java:3449)") + line(2, 42, "E", "AndroidRuntime", "Caused by: java.lang.IllegalStateException: user=ana@correo.com token=abcdef0123456789abcdef in https://api.ejemplo.com/v1?key=1")
                + line(2, 42, "E", "AndroidRuntime", "\tat com.ejemplo.app.Pago.abrir(Pago.kt:31)") + line(3, 42, "E", "Red", "falla «Ana» al enviar mi secreto") + line(3, 42, "D", "Red", "cuerpo {\"dni\":\"12345678Z\"}") + line(4, 42, "E", "Red", "HTTP 500 cuenta 12345678"), true, 1700000000000L);
        JSONArray x = new JSONArray().put(new JSONObject().put("order", 1).put("at_ms", 1500).put("action", "pulsar").put("from", "e1").put("to", "e2"));
        JSONObject o = f.json(PKG, x, new JSONArray(), Map.of("e2", "b.png")), crash = o.getJSONArray("events").getJSONObject(0);
        assertEquals("crash", crash.getString("type")); assertEquals("java.lang.IllegalStateException", crash.getString("exception")); assertEquals("com.ejemplo.app.Pago.abrir(Pago.kt:31)", crash.getJSONArray("frames").getString(0));
        assertEquals(1, crash.getJSONObject("after").getInt("order")); assertFalse(crash.getJSONObject("after").getBoolean("causal")); assertEquals("b.png", crash.getString("image"));
        String all = o.toString();
        for (String no : new String[]{"ana@", "abcdef0123", "api.ejemplo", "secreto", "12345678", "Viejo", "dni"}) assertFalse(no + " in " + all, all.contains(no));
        assertEquals("", AuditFiles.problem(AuditFiles.ERRORS, o, PKG, Set.of("b.png")));
    }
    @Test public void androidOnlyCountsWhenItNamesTheApp() throws Exception {
        LogFilter f = new LogFilter(PKG);
        f.read(line(1, 900, "E", "ActivityManager", "ANR in com.otra.app (com.otra.app/.Main)") + line(1, 900, "I", "ActivityTaskManager", "Displayed com.otra.app/.Main: +500ms") + line(2, 900, "E", "ActivityManager", "ANR in " + PKG + " (" + PKG + "/.Main)") + line(2, 900, "E", "ActivityManager", "Reason: Input dispatching timed out (waited 5001ms)") + line(3, 900, "I", "ActivityTaskManager", "Displayed " + PKG + "/.Main: +1s20ms"), false, 1700000000000L);
        JSONObject o = f.json(PKG, new JSONArray(), new JSONArray(), new HashMap<>());
        assertEquals(1, o.getJSONArray("events").length()); assertEquals("anr", o.getJSONArray("events").getJSONObject(0).getString("type")); assertTrue(o.toString().contains("Input dispatching timed out"));
        assertEquals(1, f.displayed.size()); assertEquals(1020, f.displayed.get(0)[1]); assertFalse(o.toString().contains("otra"));
        f.exits("ApplicationExitInfo #0:\n timestamp=2023-11-14 22:13:22.500 pid=42 reason=6 (ANR)\nApplicationExitInfo #1:\n timestamp=2023-11-14 22:14:00.000 pid=42 reason=5 (CRASH_NATIVE)\n", 1700000000000L, TimeZone.getTimeZone("UTC"));
        o = f.json(PKG, new JSONArray(), new JSONArray(), new HashMap<>());
        assertEquals("The same ANR is not counted twice", 2, o.getJSONArray("events").length());
    }
    @Test public void webContentOnlyLeavesItsShape() throws Exception {
        LogFilter f = new LogFilter(PKG);
        f.read(line(1, 42, "I", "chromium", "[INFO:CONSOLE(12)] \"Uncaught TypeError: x is not a function\", source: https://tienda.ejemplo.com/a.js?u=ana (12)") + line(2, 42, "E", "chromium", "[ERROR:ssl_client_socket_impl.cc(981)] handshake failed; returned -1") + line(2, 42, "I", "chromium", "[INFO:CONSOLE(3)] \"hola ana\", source: https://x (3)"), true, 1700000000000L);
        JSONObject o = f.json(PKG, new JSONArray(), new JSONArray(), new HashMap<>());
        assertEquals(1, f.consoleErrors); assertEquals(1, f.webNetworkErrors); assertEquals(2, o.getJSONArray("events").length()); assertFalse(o.toString().contains("tienda") || o.toString().contains("ana"));
    }

    // ---------- the whole ----------
    static JSONObject state(int n, String title, String image) throws JSONException { JSONObject s = new JSONObject().put("id", "e" + n).put("title", title).put("windows", 1); return image.isEmpty() ? s : s.put("image", image).put("xml", image.replace(".png", ".xml")); }
    static JSONObject tap(int order, String name, String from, String to, String outcome, long response) throws JSONException {
        JSONObject x = new JSONObject().put("order", order).put("at_ms", order * 1000).put("until_ms", order * 1000 + 500).put("action", "pulsar").put("origin", "motor").put("from", from).put("to", to).put("outcome", outcome).put("changes", new JSONArray())
                .put("control", new JSONObject().put("role", "boton").put("name", name).put("resource_id", "").put("class", "android.widget.Button").put("enabled", true).put("bounds", new JSONArray("[40,200,340,300]")).put("relative_bounds", new JSONArray("[0.05,0.12,0.47,0.19]"))
                        .put("point", new JSONObject().put("x", 190).put("y", 250).put("relative_x", .26).put("relative_y", .15).put("estimated", true)));
        return response < 0 ? x : x.put("response_ms", response);
    }
    static JSONObject log() throws JSONException {
        JSONArray l = new JSONArray(); int n = 0;
        for (int i = 0; i < 3; i++) l.put(tap(++n, "Ajustes", "e1", "e2", "navegacion", 200)).put(tap(++n, "Inicio", "e2", "e1", "navegacion", 200));
        l.put(tap(++n, "Preferencias", "e1", "e2", "navegacion", 3500)).put(tap(++n, "Guardar", "e2", "e2", "sin_cambio_visible", -1)).put(tap(++n, "Guardar", "e2", "e2", "sin_cambio_visible", -1));
        return new JSONObject().put("schema", 1).put("package", PKG).put("coverage", new JSONObject().put("source", "acciones_del_motor")).put("states", new JSONArray().put(state(1, "Inicio", "a.png")).put(state(2, "Ajustes", "b.png"))).put("interactions", l);
    }
    @Test public void theMapFindsLoopsSilenceAndTwoWays() throws Exception {
        JSONObject n = NavigationReport.of(log(), PKG, 720, 1600, 2);
        assertEquals("", AuditFiles.problem(AuditFiles.NAVIGATION, n, PKG, Set.of("a.png", "b.png")));
        assertEquals(2, n.getJSONArray("screens").length()); assertEquals(1, n.getJSONArray("loops").length()); assertEquals(3, n.getJSONArray("loops").getJSONObject(0).getInt("times"));
        assertEquals("repetido", n.getJSONArray("no_response").getJSONObject(0).getString("state")); assertEquals(1, n.getJSONArray("redundant").length());
        JSONObject point = n.getJSONArray("screens").getJSONObject(1).getJSONArray("points").getJSONObject(0);
        assertFalse("A centre is never called exact", point.getBoolean("exact"));
    }
    static Map<String, JSONObject> files() throws Exception {
        Map<String, JSONObject> f = new HashMap<>();
        f.put(AuditFiles.NAVIGATION, NavigationReport.of(log(), PKG, 720, 1600, 0));
        Canvas c = new Canvas(720, 1600, WHITE);
        String t = tree(node("android.widget.ImageButton", "", "clickable=\"true\"", 600, 100, 640, 140));
        f.put(AuditFiles.ACCESSIBILITY, VisualAudit.file(PKG, 320, 1, Arrays.asList(VisualAudit.screen("a.png", "Inicio", t, c, 720, 1600, 320), VisualAudit.screen("b.png", "Ajustes", t, c, 720, 1600, 320))));
        LogFilter l = new LogFilter(PKG);
        l.read(line(8.2, 42, "E", "AndroidRuntime", "FATAL EXCEPTION: main") + line(8.2, 42, "E", "AndroidRuntime", "java.lang.NullPointerException: Pago"), true, 1700000000000L);
        f.put(AuditFiles.ERRORS, l.json(PKG, log().getJSONArray("interactions"), new JSONArray().put(AuditFiles.of("source", "logcat", "available", true)), AuditAnalysis.imagesOf(log())));
        f.put(AuditFiles.PERFORMANCE, AuditFiles.start(PKG).put("samples", new JSONArray().put(AuditFiles.of("at_ms", 1, "image", "b.png", "cpu_percent", 3.0))).put("startup", new JSONArray().put(AuditFiles.of("at_ms", 0, "kind", "frio", "total_ms", 6200)))
                .put("growth", PerfParser.growth(Arrays.asList(60000L, 90000L, 94000L, 98500L, 103000L))));
        return f;
    }
    static JSONObject issues() throws Exception { return AuditAnalysis.issues(PKG, log(), files(), Map.of("a.png", 0, "b.png", 1), Map.of("a.png", "Inicio", "b.png", "Ajustes"), true); }
    static JSONObject rule(JSONObject o, String rule) throws JSONException { for (int i = 0; i < o.getJSONArray("issues").length(); i++) if (o.getJSONArray("issues").getJSONObject(i).getString("rule").equals(rule)) return o.getJSONArray("issues").getJSONObject(i); return null; }
    @Test public void issuesSayWhatHowSureAndHowToGetThere() throws Exception {
        JSONObject o = issues();
        assertEquals("", AuditFiles.problem(AuditFiles.ISSUES, o, PKG, Set.of("a.png", "b.png", "route.json", "interactions.json", "accessibility.json", "navigation.json", "errors.json", "performance.json")));
        for (String r : new String[]{"crash", "sin_respuesta", "respuesta_lenta", "arranque_lento", "memoria_creciente", "bucle", "camino_redundante", "objetivo_pequeno", "sin_etiqueta"}) assertNotNull(r + " in " + o, rule(o, r));
        JSONObject crash = o.getJSONArray("issues").getJSONObject(0);
        assertEquals("crash", crash.getString("rule")); assertEquals("comprobado", crash.getString("status")); assertEquals(8, crash.getInt("interaction")); assertEquals("ruta", crash.getJSONObject("repro").getString("kind"));
        assertEquals("candidato", rule(o, "memoria_creciente").getString("status")); assertTrue(rule(o, "sin_respuesta").getJSONObject("repro").getJSONArray("steps").length() > 1);
        assertEquals("Identities do not depend on the run", o.getJSONArray("issues").getJSONObject(0).getString("id"), issues().getJSONArray("issues").getJSONObject(0).getString("id"));
    }
    @Test public void whatIsLeftOutTakesItsFindingsWithIt() throws Exception {
        Map<String, String> only = Map.of("a.png", "screens/x/001-a.png");
        JSONObject o = AuditFiles.exported(AuditFiles.ISSUES, issues().put("intruso", "ana@correo.com"), only, false), n = AuditFiles.exported(AuditFiles.NAVIGATION, files().get(AuditFiles.NAVIGATION), only, false), p = AuditFiles.exported(AuditFiles.PERFORMANCE, files().get(AuditFiles.PERFORMANCE), only, false);
        assertNull(rule(o, "sin_respuesta")); assertNull(rule(o, "bucle")); assertNotNull(rule(o, "arranque_lento")); assertFalse(o.toString().contains("b.png") || o.toString().contains("intruso"));
        assertFalse("Its controls are not named either: " + n, n.toString().contains("Guardar") || n.toString().contains("b.png") || n.toString().contains("\"Ajustes\",\"visits"));
        assertTrue(p.getJSONArray("samples").getJSONObject(0).getBoolean("hidden")); assertEquals(3, p.getJSONArray("samples").getJSONObject(0).getDouble("cpu_percent"), 0);
        JSONObject again = AuditFiles.exported(AuditFiles.ISSUES, o, Map.of("screens/x/001-a.png", "screens/x/001-a.png"), false);
        assertEquals("Exporting what is exported changes nothing", o.toString(), again.toString());
    }
}

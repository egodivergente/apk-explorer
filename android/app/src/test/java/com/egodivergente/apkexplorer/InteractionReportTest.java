package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** interactions.json in the archive, in the report and in what leaves the phone. */
public class InteractionReportTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final String PKG = InteractionLogTest.PKG;
    private static final String[] SHOTS = {"screens/inicio/001-pantalla-1.png", "screens/inicio/002-pantalla-2.png", "screens/inicio/003-pantalla-3.png"};

    private static List<UiNode> screen(String... names) {
        List<UiNode> out = new ArrayList<>();
        for (int i = 0; i < names.length; i++) out.add(InteractionLogTest.button(names[i], 60, 100 + 200 * i, 900, 200 + 200 * i));
        return out;
    }
    private static InteractionLook look(long at, String title, List<UiNode> nodes) { InteractionLook l = InteractionLogTest.at(at, title, nodes); l.settled = true; return l; }

    /** Calendar, legend, a screen that will be left out and another one that nobody captured. */
    private static JSONObject log() throws JSONException {
        List<UiNode> hidden = screen("TEXTO-APARTADO", "OTRO-APARTADO", "BORRAR-APARTADO"), unseen = screen("TEXTO-SIN-CAPTURA", "MAS-SIN-CAPTURA", "BOTON-SIN-CAPTURA");
        InteractionLook a = look(100, "Diciembre", InteractionLogTest.calendar()), b = look(1500, "Diciembre", InteractionLogTest.legend()), c = look(3500, "TITULO-APARTADO", hidden), d = look(5500, "Paso intermedio", unseen);
        InteractionLog log = new InteractionLog(false);
        log.size(1080, 2400);
        log.captured(a, SHOTS[0], SHOTS[0].replace(".png", ".xml"));
        log.act("pulsar", InteractionLogTest.control(InteractionLogTest.calendar(), "Leyenda"), a, 1000); log.result(b, "");
        log.captured(b, SHOTS[1], SHOTS[1].replace(".png", ".xml"));
        log.act("pulsar", InteractionLogTest.control(InteractionLogTest.calendar(), "7"), b, 3000); log.result(c, "");
        log.captured(c, SHOTS[2], SHOTS[2].replace(".png", ".xml"));
        log.act("pulsar", InteractionLogTest.control(hidden, "BORRAR-APARTADO"), c, 5000); log.result(d, "");
        log.act("pulsar", InteractionLogTest.control(unseen, "BOTON-SIN-CAPTURA"), d, 7000); log.result(look(9600, "Paso intermedio", unseen), "");
        return new JSONObject(log.json(PKG, new JSONObject().put("engine", "1.1.0").put("revision", "abc1234").put("width", 1080).put("height", 2400).put("density_dpi", 420).put("font_scale", "1.0")
                .put("orientation", "portrait").put("mode", "explore").put("extra", "SESION-SECRETA")).toString());
    }
    private static JSONObject agent() throws JSONException { return ArchiveFixtures.agent(PKG, "finished_partial", new JSONArray().put(ArchiveFixtures.click("Leyenda")), 0, 1, 1); }
    private File archive(JSONObject agent, JSONObject log) throws Exception {
        Map<String, byte[]> e = ArchiveFixtures.entries(agent);
        for (int i = 0; i < SHOTS.length; i++) e.put(SHOTS[i], ExportReviewTest.png(720, 1600, i + 1));
        if (log != null) e.put(InteractionReport.FILE, log.toString().getBytes(StandardCharsets.UTF_8));
        return ArchiveFixtures.write(tmp.newFile(), e);
    }
    private File archive() throws Exception { JSONObject l = log(); return archive(agent().put("interactions", InteractionReport.declared(l)), l); }
    private File export(File source, boolean technical, boolean... chosen) throws Exception {
        File out = tmp.newFile();
        try (ZipFile z = new ZipFile(source)) { ExportReview.write(z, ExportReview.inspect(z), chosen, technical, out); }
        JSONObject check = ArchiveValidator.validate(out);
        assertTrue("what is exported can be opened again: " + check, check.getBoolean("ok"));
        return out;
    }
    private static String read(File f, String name) throws Exception { try (ZipFile z = new ZipFile(f)) { return new String(ExportReview.read(z, name, 1 << 22), StandardCharsets.UTF_8); } }
    private static boolean has(File f, String name) throws Exception { try (ZipFile z = new ZipFile(f)) { return z.getEntry(name) != null; } }
    private static JSONObject state(JSONObject log, int i) throws JSONException { return log.getJSONArray("states").getJSONObject(i); }

    // ---------- export ----------
    @Test public void theWholeExportTellsWhatWasTappedAndWhatHappened() throws Exception {
        File out = export(archive(), true, true, true, true);
        JSONObject log = new JSONObject(read(out, InteractionReport.FILE)), agent = new JSONObject(read(out, "agent.json"));
        assertEquals("interactions.json", agent.getJSONObject("interactions").getString("file"));
        assertEquals(4, agent.getJSONObject("interactions").getInt("count"));
        JSONObject x = log.getJSONArray("interactions").getJSONObject(0);
        assertEquals("dialogo_panel", x.getString("outcome")); assertEquals("Leyenda", x.getJSONObject("control").getString("name"));
        assertEquals("screen-0001.png", state(log, 0).getString("image")); assertEquals("screen-0002.xml", state(log, 1).getString("xml"));
        assertEquals("Diciembre", state(log, 1).getString("title"));
        assertEquals("abc1234", log.getJSONObject("session").getString("revision")); assertEquals(420, log.getJSONObject("session").getInt("density_dpi"));
        assertEquals("what nobody captured keeps its title", "Paso intermedio", state(log, 3).getString("title")); assertFalse("but not its texts", state(log, 3).has("texts"));
        assertFalse(read(out, InteractionReport.FILE).contains("SESION-SECRETA")); assertFalse(read(out, InteractionReport.FILE).contains("MAS-SIN-CAPTURA"));
        String report = read(out, "REPORT.md");
        assertTrue(report, report.contains("pulsa «Leyenda» en «Diciembre» (`screen-0001.png`) → aparece un diálogo o panel"));
        assertTrue(report, report.contains("### Candidatos a revisar")); assertTrue(report, report.contains("no se vio ningún cambio en 2.6 s"));
        assertTrue("the run can still be repeated", ArchiveValidator.validate(out).getBoolean("route_ok"));
        assertEquals(4, ArchiveValidator.validate(out).getInt("interactions"));
    }

    @Test public void whatIsLeftOutIsNotToldByTheLog() throws Exception {
        File out = export(archive(), true, true, true, false);
        String log = read(out, InteractionReport.FILE), report = read(out, "REPORT.md"), all = log + report + read(out, "agent.json");
        for (String s : new String[]{"APARTADO", "SIN-CAPTURA", "Paso intermedio", "SESION-SECRETA", "screens/"}) assertFalse(s, all.contains(s));
        JSONObject o = new JSONObject(log);
        assertTrue(state(o, 2).getBoolean("hidden")); assertTrue(state(o, 3).getBoolean("hidden"));
        assertEquals("the order is kept", 4, o.getJSONArray("interactions").length());
        assertTrue(o.getJSONArray("interactions").getJSONObject(2).getJSONObject("control").getBoolean("hidden"));
        assertTrue(report, report.contains("un control de una pantalla no incluida"));
        assertFalse(has(out, "route.json"));
    }

    @Test public void withoutTechnicalDataThereIsNoLog() throws Exception {
        File out = export(archive(), false, true, true, true);
        assertFalse(has(out, InteractionReport.FILE)); assertFalse(has(out, "REPORT.md")); assertFalse(new JSONObject(read(out, "agent.json")).has("interactions"));
    }

    @Test public void aLogThatIsMissingOrNotTrustedDoesNotStopTheExport() throws Exception {
        assertFalse(has(export(archive(agent(), null), true, true, true, true), InteractionReport.FILE));
        for (JSONObject bad : new JSONObject[]{log().put("package", "com.other"), log().put("schema", 2), log().put("states", new JSONArray())}) {
            File out = export(archive(agent(), bad), true, true, true, true);
            assertFalse(has(out, InteractionReport.FILE)); assertFalse(read(out, "REPORT.md").contains("Acciones y resultados"));
        }
    }

    @Test public void theMomentOfAVideoTravelsOnlyWithTheVideo() throws Exception {
        InteractionLook a = look(100, "Diciembre", InteractionLogTest.calendar());
        InteractionLog log = new InteractionLog(false);
        log.act("atras", null, a, 2000); log.result(look(4600, "Diciembre", InteractionLogTest.calendar()), "");
        log.video("screens/video/004-video.mp4", 1500, 9000);
        JSONObject o = new JSONObject(log.json(PKG, null).toString());
        JSONObject v = InteractionReport.exported(o, Collections.singletonMap("screens/video/004-video.mp4", "screen-0001.mp4"), false, PKG).getJSONArray("interactions").getJSONObject(0).getJSONObject("video");
        assertEquals("screen-0001.mp4", v.getString("file")); assertEquals(500, v.getInt("at_ms")); assertTrue(v.getBoolean("approximate"));
        assertFalse(InteractionReport.exported(o, Collections.emptyMap(), false, PKG).getJSONArray("interactions").getJSONObject(0).has("video"));
    }

    // ---------- checks ----------
    @Test public void theArchiveIsCheckedAgainstItsLog() throws Exception {
        JSONObject ok = ArchiveValidator.validate(archive());
        assertTrue(ok.toString(), ok.getBoolean("ok")); assertEquals(4, ok.getInt("interactions"));
        JSONObject l = log();
        assertEquals("Falta interactions.json.", error(archive(agent().put("interactions", InteractionReport.declared(l)), null)));
        assertTrue(error(archive(agent(), l)).startsWith("Registro de acciones: no coincide"));
        assertTrue(error(archive(agent().put("interactions", InteractionReport.declared(l).put("count", 9)), l)).startsWith("Registro de acciones: no coincide"));
        state(l, 0).put("image", "screens/inicio/009-no-esta.png");
        assertTrue(error(archive(agent().put("interactions", InteractionReport.declared(l)), l)).startsWith("Registro de acciones: cita un archivo que falta"));
    }
    private static String error(File f) { JSONObject r = ArchiveValidator.validate(f); assertFalse(r.toString(), r.optBoolean("ok")); return r.optJSONArray("errors").optString(0); }

    @Test public void aLogWithUnknownValuesIsNotTrusted() throws Exception {
        assertEquals("", InteractionReport.problem(log(), null));
        String[][] wrong = {{"action", "borrar"}, {"origin", "otro"}, {"outcome", "fallo"}, {"outcome", "indeterminado"}, {"reason", "carga"}, {"from", "e99"}, {"order", "1"}, {"at_ms", "x"}};
        for (String[] w : wrong) { JSONObject l = log(); l.getJSONArray("interactions").getJSONObject(0).put(w[0], w[1]); assertNotEquals(w[0], "", InteractionReport.problem(l, null)); }
        JSONObject twice = log(); state(twice, 1).put("id", "e1");
        assertNotEquals("", InteractionReport.problem(twice, null)); assertNotEquals("", InteractionReport.problem(null, null));
    }

    // ---------- text ----------
    @Test public void textsAreShortAndWithoutPersonalData() {
        assertEquals("Leyenda", InteractionReport.safe("  Leyenda\n", 80));
        assertEquals(InteractionReport.HIDDEN, InteractionReport.safe("Escribe a ana@example.com", 80));
        assertEquals("Saldo #", InteractionReport.safe("Saldo 1.234,56 €", 80));
        assertEquals("Pedido #", InteractionReport.safe("Pedido 12345678", 80));
        assertEquals(InteractionReport.HIDDEN, InteractionReport.safe("Contraseña: hola", 80));
        assertEquals(10, InteractionReport.safe("abcdefghijklmnopq", 10).length());
        assertTrue(InteractionReport.looksLikeError("No se pudo guardar")); assertTrue(InteractionReport.looksLikeError("Couldn’t load the page"));
        assertFalse(InteractionReport.looksLikeError("Errores frecuentes")); assertFalse(InteractionReport.looksLikeError("Leyenda"));
    }

    @Test public void theReportSaysWhenTheAppReportsNoTaps() throws Exception {
        InteractionLog log = InteractionLogTest.resting("Diciembre", InteractionLogTest.calendar());
        log.activity(1000);
        log.look(InteractionLogTest.at(1300, "Diciembre", InteractionLogTest.legend()), false); log.look(InteractionLogTest.at(1700, "Diciembre", InteractionLogTest.legend()), false);
        String s = InteractionReport.markdown(log.json(PKG, null));
        assertTrue(s, s.contains("Esta app no comunicó ninguno")); assertTrue(s, s.contains("Origen desconocido: cambio sin acción conocida (podría ser «Leyenda»)"));
        assertEquals("", InteractionReport.markdown(null));
    }
}

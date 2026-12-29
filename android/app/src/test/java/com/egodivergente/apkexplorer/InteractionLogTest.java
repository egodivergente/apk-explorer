package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;
import org.junit.*;
import static org.junit.Assert.*;

/** What the log says of an action, from looks with made-up screens and times. */
public class InteractionLogTest {
    static final String PKG = "com.example.app";
    private static final int W = 1080, H = 2400;

    // ---------- made-up screens ----------
    static UiNode button(String name, int l, int t, int r, int b) {
        UiNode n = UiNode.clickable(name, l, t, r, b);
        n.cls = "android.widget.Button"; n.text = name;
        return n;
    }
    /** A month: its title, some days that can be tapped and the button that shows what each colour means. */
    static List<UiNode> calendar(UiNode... more) {
        List<UiNode> all = new ArrayList<>(Arrays.asList(UiNode.text("Diciembre", 60, 100, 600, 200), UiNode.text("Lunes", 60, 320, 300, 380), UiNode.text("Martes", 320, 320, 560, 380),
                UiNode.text("Turno de noche", 60, 700, 700, 1000), UiNode.text("Turno de tarde", 60, 1000, 700, 1300), UiNode.text("Resumen del mes", 60, 1900, 700, 1980), button("Leyenda", 760, 100, 1020, 220)));
        for (int d = 1; d < 10; d++) all.add(button("" + d, 60 + 100 * d, 500, 150 + 100 * d, 600));
        all.addAll(Arrays.asList(more));
        return all;
    }
    static List<UiNode> legend() {
        return calendar(UiNode.text("Leyenda", 200, 760, 800, 840), UiNode.text("Guardia", 200, 860, 800, 940), UiNode.text("Libre", 200, 960, 800, 1040), UiNode.text("Vacaciones", 200, 1060, 800, 1140));
    }
    static List<UiNode> settings() {
        return Arrays.asList(UiNode.text("Ajustes", 60, 100, 600, 200), UiNode.text("Tema", 60, 320, 600, 380), UiNode.text("Idioma", 60, 420, 600, 480), UiNode.text("Copia de seguridad", 60, 520, 600, 580));
    }
    private static int[] thumb(int value) {
        int[] t = new int[InteractionLook.THUMB_W * InteractionLook.THUMB_H];
        Arrays.fill(t, 0, t.length / 4, value);
        return t;
    }
    static InteractionLook at(long from, String title, List<UiNode> nodes) { return at(from, title, nodes, 1, 0); }
    static InteractionLook at(long from, String title, List<UiNode> nodes, int windows, int picture) {
        return InteractionLook.of(nodes, windows, W, H, thumb(picture), null, title, from, from + 40);
    }
    static InteractionLook.Control control(List<UiNode> nodes, String name) {
        for (UiNode n : nodes) if (n.clickable && n.label.equals(name)) return InteractionLook.Control.of(n);
        throw new AssertionError(name);
    }
    /** A manual session with the screen already at rest. */
    static InteractionLog resting(String title, List<UiNode> nodes) {
        InteractionLog log = new InteractionLog(true);
        log.size(W, H);
        log.look(at(0, title, nodes), false);
        log.look(at(300, title, nodes), false);
        return log;
    }
    private static JSONObject json(InteractionLog log) throws JSONException {
        JSONObject o = new JSONObject(log.json(PKG, null).toString());
        assertEquals("", InteractionReport.problem(o, null));
        return o;
    }
    private static JSONObject only(InteractionLog log) throws JSONException {
        JSONArray a = json(log).getJSONArray("interactions");
        assertEquals(a.toString(), 1, a.length());
        return a.getJSONObject(0);
    }
    private static JSONObject state(JSONObject log, String id) throws JSONException {
        JSONArray s = log.getJSONArray("states");
        for (int i = 0; i < s.length(); i++) if (s.getJSONObject(i).getString("id").equals(id)) return s.getJSONObject(i);
        throw new AssertionError(id);
    }
    private static void outcome(JSONObject x, String outcome, String reason) {
        assertEquals(x.toString(), outcome, x.optString("outcome"));
        assertEquals(x.toString(), reason, x.optString("reason"));
    }

    // ---------- what the person taps ----------
    @Test public void aPanelInTheSameScreenIsSeenThoughTheTitleStays() throws Exception {
        InteractionLog log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "Leyenda"));
        log.look(at(1300, "Diciembre", legend()), false);
        log.look(at(1700, "Diciembre", legend()), false);
        JSONObject x = only(log), all = json(log), c = x.getJSONObject("control");
        outcome(x, "dialogo_panel", "");
        assertTrue(x.toString(), x.getJSONArray("changes").toString().contains("panel_en_la_misma_ventana"));
        assertEquals("pulsar", x.getString("action")); assertEquals("usuario", x.getString("origin")); assertEquals("inferido", x.getString("origin_basis"));
        assertEquals(1000, x.getLong("at_ms")); assertEquals(340, x.getLong("response_ms"));
        assertTrue(x.getJSONArray("added").toString().contains("Guardia"));
        assertEquals("Diciembre", state(all, x.getString("from")).getString("title")); assertEquals("Diciembre", state(all, x.getString("to")).getString("title"));
        assertNotEquals(x.getString("from"), x.getString("to"));
        assertEquals("Leyenda", c.getString("name")); assertEquals("boton", c.getString("role")); assertTrue(c.getBoolean("enabled")); assertFalse(c.getBoolean("selected"));
        assertEquals("[760,100,1020,220]", c.getJSONArray("bounds").toString());
        assertEquals(890, c.getJSONObject("point").getInt("x")); assertEquals(160, c.getJSONObject("point").getInt("y"));
        assertEquals(0.8241, c.getJSONObject("point").getDouble("relative_x"), 1e-6);
        assertTrue("the centre is never given as where the finger was", c.getJSONObject("point").getBoolean("estimated"));
        assertFalse(all.getJSONObject("coverage").getBoolean("complete")); assertTrue(all.getJSONObject("coverage").getBoolean("taps_exposed"));
    }

    @Test public void closingThePanelIsSeenToo() throws Exception {
        InteractionLog log = resting("Diciembre", legend());
        log.tap(1000, false, control(legend(), "Leyenda"));
        log.look(at(1300, "Diciembre", calendar()), false);
        log.look(at(1700, "Diciembre", calendar()), false);
        JSONObject x = only(log);
        outcome(x, "dialogo_panel", "");
        assertTrue(x.getJSONArray("changes").toString().contains("panel_cerrado"));
    }

    @Test public void noVisibleChangeIsSaidOnlyAfterWaiting() throws Exception {
        InteractionLog log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "7"));
        log.look(at(1300, "Diciembre", calendar()), false);
        outcome(only(log), "indeterminado", "fin_sesion");
        assertTrue(log.due(1400) > 0);
        log.look(at(3500, "Diciembre", calendar()), false);
        JSONObject x = only(log);
        outcome(x, "sin_cambio_visible", "");
        assertEquals(2540, x.getLong("observed_ms")); assertFalse(x.has("response_ms"));
        assertEquals(x.getString("from"), x.getString("to"));
        assertEquals("a day of a month is not a key", "7", x.getJSONObject("control").getString("name"));
        assertEquals("nothing else calls for a look", -1, log.due(4000));
    }

    @Test public void loadingThatDoesNotEndIsUndetermined() throws Exception {
        UiNode wheel = new UiNode(); wheel.cls = "android.widget.ProgressBar"; wheel.progress = true; wheel.right = wheel.bottom = 90;
        InteractionLog log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "Leyenda"));
        log.look(at(1300, "Diciembre", calendar(wheel)), false);
        log.look(at(4000, "Diciembre", calendar(wheel)), false);
        outcome(only(log), "indeterminado", "fin_sesion");
        log.look(at(9100, "Diciembre", calendar(wheel)), false);
        outcome(only(log), "indeterminado", "carga");
    }

    @Test public void withoutTheScreenBeforeThereIsNoOutcome() throws Exception {
        InteractionLog log = new InteractionLog(true);
        log.size(W, H);
        log.tap(30, false, control(calendar(), "Leyenda"));
        log.look(at(100, "Diciembre", legend()), false);
        log.look(at(500, "Diciembre", legend()), false);
        JSONObject x = only(log);
        outcome(x, "indeterminado", "sin_estado_previo");
        assertTrue(x.isNull("from")); assertFalse(x.isNull("to"));
    }

    @Test public void aSecondTapInAHurryLeavesTheFirstUndetermined() throws Exception {
        InteractionLog log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "7"));
        log.tap(1010, false, control(calendar(), "7"));
        log.tap(1200, false, control(calendar(), "Leyenda"));
        log.look(at(1500, "Diciembre", legend()), false);
        log.look(at(1900, "Diciembre", legend()), false);
        JSONArray a = json(log).getJSONArray("interactions");
        assertEquals("the same event twice is one tap", 2, a.length());
        outcome(a.getJSONObject(0), "indeterminado", "otra_accion");
        outcome(a.getJSONObject(1), "indeterminado", "sin_estado_previo");
    }

    @Test public void navigationSelectionDialogErrorAndLeaving() throws Exception {
        InteractionLog log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "Leyenda"));
        log.look(at(1300, "Ajustes", settings()), false); log.look(at(1700, "Ajustes", settings()), false);
        outcome(only(log), "navegacion", "");

        List<UiNode> on = calendar(); for (UiNode n : on) if (n.label.equals("Leyenda")) n.selected = true;
        log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "Leyenda"));
        log.look(at(1300, "Diciembre", on), false); log.look(at(1700, "Diciembre", on), false);
        JSONObject x = only(log);
        outcome(x, "seleccion", ""); assertEquals("[\"Leyenda\"]", x.getJSONArray("selected").toString());

        log = resting("Diciembre", calendar());
        log.tap(1000, true, control(calendar(), "7"));
        log.look(at(1300, "Diciembre", calendar(UiNode.text("Nota del día", 200, 900, 800, 1000)), 2, 0), false);
        log.look(at(1700, "Diciembre", calendar(UiNode.text("Nota del día", 200, 900, 800, 1000)), 2, 0), false);
        x = only(log);
        outcome(x, "dialogo_panel", ""); assertEquals("pulsacion_larga", x.getString("action")); assertTrue(x.getJSONArray("changes").toString().contains("ventana_nueva"));

        log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "7"));
        log.look(at(1300, "Diciembre", calendar(UiNode.text("No se pudo guardar", 60, 2100, 800, 2200))), false);
        log.look(at(1700, "Diciembre", calendar(UiNode.text("No se pudo guardar", 60, 2100, 800, 2200))), false);
        outcome(only(log), "error", "");

        log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "Leyenda"));
        log.look(InteractionLook.away(1300, 1340, false), false); log.look(InteractionLook.away(1700, 1740, false), false);
        x = only(log);
        outcome(x, "salida_app", ""); assertTrue("nothing is said of the other app", x.isNull("to"));
    }

    @Test public void aChangeOfOnlyThePictureNeedsAnotherLook() throws Exception {
        InteractionLog log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "7"));
        log.look(at(1300, "Diciembre", calendar(), 1, 0xffffff), false);
        log.look(at(1700, "Diciembre", calendar(), 1, 0xffffff), false);
        outcome(only(log), "indeterminado", "fin_sesion");
        log.look(at(2900, "Diciembre", calendar(), 1, 0xffffff), false);
        JSONObject x = only(log);
        outcome(x, "contenido", ""); assertEquals("[\"solo_imagen\"]", x.getJSONArray("changes").toString());

        log = resting("Diciembre", calendar());
        log.tap(1000, false, control(calendar(), "7"));
        log.look(at(1300, "Diciembre", calendar(), 1, 0xffffff), false);
        log.look(at(2300, "Diciembre", calendar(), 1, 0x808080), false);
        log.look(at(3600, "Diciembre", calendar(), 1, 0x303030), false);
        outcome(only(log), "indeterminado", "animacion");
    }

    // ---------- without a tap ----------
    @Test public void aChangeTheAppDoesNotExplainIsNotATap() throws Exception {
        InteractionLog log = resting("Diciembre", calendar());
        log.activity(1000);
        log.look(at(1300, "Diciembre", legend()), false);
        log.look(at(1700, "Diciembre", legend()), false);
        JSONObject x = only(log), cover = json(log).getJSONObject("coverage");
        outcome(x, "dialogo_panel", "");
        assertEquals("cambio", x.getString("action")); assertEquals("desconocido", x.getString("origin"));
        assertFalse(x.has("control")); assertEquals("Leyenda", x.getJSONObject("control_hint").getString("name"));
        assertFalse(cover.getBoolean("taps_exposed")); assertEquals(1, cover.getInt("changes_without_action"));
    }

    // ---------- scrolling ----------
    private static UiNode list() { UiNode n = new UiNode(); n.cls = "android.widget.ListView"; n.resId = "app:id/lista"; n.scrollable = true; n.top = 300; n.right = W; n.bottom = H; return n; }
    private static List<UiNode> rows(int first) {
        String[] names = {"Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio", "Julio", "Agosto"};
        List<UiNode> out = new ArrayList<>(Arrays.asList(UiNode.text("Meses", 60, 100, 600, 200), list()));
        for (int i = first; i < first + 6; i++) out.add(UiNode.text(names[i], 60, 400 + 300 * (i - first), 600, 480 + 300 * (i - first)));
        return out;
    }

    @Test public void scrollingByFingerByTheTriggerAndByTheApp() throws Exception {
        InteractionLog log = resting("Meses", rows(0));
        log.scrolled(1000, InteractionLook.Control.of(list()), false);
        assertTrue(log.scrolling());
        log.scrolled(1100, null, false);
        log.look(at(1400, "Meses", rows(1)), false); log.look(at(1800, "Meses", rows(1)), false);
        JSONObject x = only(log);
        outcome(x, "scroll", ""); assertEquals("desplazar", x.getString("action")); assertEquals("usuario", x.getString("origin")); assertEquals(1100, x.getLong("until_ms"));

        log = resting("Meses", rows(0));
        log.interrupt(1000);
        log.scrolled(1200, InteractionLook.Control.of(list()), false);
        log.release(1900);
        log.scrolled(2000, InteractionLook.Control.of(list()), false);
        InteractionLook a = at(300, "Meses", rows(0)), b = at(1900, "Meses", rows(2));
        a.settled = b.settled = true;
        log.dragged(1000, 1800, 4, a, b);
        x = only(log);
        outcome(x, "scroll", ""); assertEquals("disparador", x.getString("origin")); assertEquals("observado", x.getString("origin_basis")); assertEquals(4, x.getInt("repeat"));

        log = resting("Meses", rows(0));
        log.tap(1000, false, null);
        log.scrolled(1200, InteractionLook.Control.of(list()), false);
        assertEquals("a list that moves right after a tap is moved by the app", "pulsar", only(log).getString("action"));
    }

    // ---------- what is never kept ----------
    @Test public void whatIsTypedAndPersonalDataStayOut() throws Exception {
        UiNode field = UiNode.clickable("texto secreto", 60, 1400, 900, 1500);
        field.cls = "android.widget.EditText"; field.text = "texto secreto"; field.editable = true;
        List<UiNode> before = calendar(field), after = calendar(field, UiNode.text("Buscando Texto Secreto", 60, 1600, 900, 1700), UiNode.text("ana@example.com", 60, 1700, 900, 1800), UiNode.text("Saldo 1.234,56 €", 60, 1800, 900, 1900));
        InteractionLog log = resting("Diciembre", before);
        log.typed(Collections.singletonList("texto secreto"));
        log.tap(1000, false, InteractionLook.Control.of(field));
        log.look(at(1300, "Texto secreto", after), false); log.look(at(1700, "Texto secreto", after), false);
        JSONObject x = only(log);
        assertEquals("campo", x.getJSONObject("control").getString("role")); assertEquals("", x.getJSONObject("control").getString("name"));
        String all = json(log).toString().toLowerCase(Locale.ROOT);
        for (String s : new String[]{"texto secreto", "ana@", "1.234"}) assertFalse(s + " in " + all, all.contains(s));
        assertTrue(all.contains(InteractionReport.HIDDEN));
        assertFalse(log.saved(PKG).toString().toLowerCase(Locale.ROOT).contains("texto secreto"));
    }

    @Test public void theKeysOfANumberPadAreNotNamedNorPlaced() throws Exception {
        List<UiNode> pad = new ArrayList<>(Collections.singletonList(UiNode.text("Introduce el PIN", 60, 100, 900, 200)));
        for (int d = 0; d < 10; d++) pad.add(button("" + d, 100 * d, 1000, 100 * d + 90, 1100));
        InteractionLog log = resting("Entrar", pad);
        log.tap(1000, false, control(pad, "7"));
        JSONObject c = only(log).getJSONObject("control");
        assertEquals(InteractionReport.HIDDEN, c.getString("name")); assertFalse(c.has("bounds")); assertTrue(c.isNull("point"));
    }

    // ---------- what the engine does ----------
    @Test public void theEngineLogsEachActionOnceAlsoTheOnesWithoutEffect() throws Exception {
        InteractionLog log = new InteractionLog(false);
        log.size(W, H);
        InteractionLook a = at(300, "Diciembre", calendar()), same = at(3500, "Diciembre", calendar()), b = at(6000, "Diciembre", legend());
        a.settled = same.settled = b.settled = true;
        log.act("pulsar", control(calendar(), "7"), a, 1000);
        log.result(same, "");
        log.act("pulsar", control(calendar(), "Leyenda"), same, 5000);
        assertTrue(log.waiting());
        log.peek(at(5300, "Diciembre", legend()));
        assertFalse(log.waiting());
        log.result(b, "");
        log.refused("pulsar", control(legend(), "Leyenda"), b, 7000);
        log.act("atras", null, b, 8000);
        log.result(at(8500, "Diciembre", legend()), "carga");
        log.end(9000);
        JSONArray x = json(log).getJSONArray("interactions");
        assertEquals(4, x.length());
        outcome(x.getJSONObject(0), "sin_cambio_visible", ""); assertEquals(2540, x.getJSONObject(0).getLong("observed_ms"));
        outcome(x.getJSONObject(1), "dialogo_panel", ""); assertEquals(340, x.getJSONObject(1).getLong("response_ms"));
        outcome(x.getJSONObject(2), "indeterminado", "no_realizada"); assertFalse(x.getJSONObject(2).getBoolean("performed"));
        outcome(x.getJSONObject(3), "indeterminado", "carga");
        for (int i = 0; i < 4; i++) { assertEquals("motor", x.getJSONObject(i).getString("origin")); assertEquals(i + 1, x.getJSONObject(i).getInt("order")); }
    }

    @Test public void aResumedRunGoesOnWithTheSameNumbersAndStates() throws Exception {
        InteractionLook a = at(300, "Diciembre", calendar()), b = at(1500, "Diciembre", legend());
        a.settled = b.settled = true;
        InteractionLog log = new InteractionLog(false);
        log.act("pulsar", control(calendar(), "Leyenda"), a, 1000); log.result(b, "");
        InteractionLog next = new InteractionLog(false);
        next.restore(new JSONObject(log.saved(PKG).toString()));
        next.act("atras", null, b, 3000); next.result(a, "");
        JSONObject o = json(next);
        assertEquals(2, o.getJSONArray("interactions").length()); assertEquals(2, o.getJSONArray("interactions").getJSONObject(1).getInt("order"));
        assertEquals(2, o.getJSONArray("states").length()); assertTrue(o.getJSONObject("coverage").getBoolean("resumed"));

        InteractionLog fresh = new InteractionLog(false);
        fresh.restore(new JSONObject().put("schema", 99));
        assertEquals("a log that cannot be trusted is left behind", 0, json(fresh).getJSONArray("interactions").length());
    }

    @Test public void theLogIsBounded() throws Exception {
        InteractionLog log = new InteractionLog(false);
        InteractionLook a = at(0, "Diciembre", calendar());
        a.settled = true;
        for (int i = 0; i < InteractionReport.MAX_INTERACTIONS + 5; i++) { log.act("atras", null, a, i * 10L); log.result(a, ""); }
        JSONObject o = json(log);
        assertEquals(InteractionReport.MAX_INTERACTIONS, o.getJSONArray("interactions").length()); assertEquals(5, o.getJSONObject("coverage").getInt("not_recorded"));
        assertNotNull(InteractionReport.bytes(o));
    }
}

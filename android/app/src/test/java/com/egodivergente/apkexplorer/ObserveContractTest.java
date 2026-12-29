package com.egodivergente.apkexplorer;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ObserveContractTest {
    private static final String PKG = "com.example.target";
    private static ActionPolicy.Win app(String pkg, int layer, boolean active) { return new ActionPolicy.Win(pkg, ActionPolicy.Win.APPLICATION, layer, active, 0, 0, 1440, 3120); }
    private static ActionPolicy.Win system(String pkg, int layer, int t, int b) { return new ActionPolicy.Win(pkg, ActionPolicy.Win.SYSTEM, layer, false, 0, t, 1440, b); }

    @Test public void capturesOnlyWhenTargetIsActiveTopApp() {
        assertNull(ActionPolicy.observeBlock(Arrays.asList(app("com.launcher", 1, false), app(PKG, 2, true), system("com.android.systemui", 9, 0, 120)), PKG));
    }

    @Test public void refusesWhenTargetMissingForeignOnTopCoveredOrInactive() {
        assertEquals("la app objetivo no está en pantalla", ActionPolicy.observeBlock(Collections.singletonList(app("com.egodivergente.apkexplorer", 2, true)), PKG));
        assertTrue(ActionPolicy.observeBlock(Arrays.asList(app(PKG, 1, false), app("com.egodivergente.apkexplorer", 2, true)), PKG).startsWith("otra app está delante"));
        assertTrue(ActionPolicy.observeBlock(Arrays.asList(app(PKG, 2, true), system("com.android.systemui", 9, 0, 3000)), PKG).startsWith("la app está tapada"));
        assertEquals("la app objetivo no está activa", ActionPolicy.observeBlock(Collections.singletonList(app(PKG, 2, false)), PKG));
    }

    @Test public void theCaptureButtonMustBeGoneBeforeLooking() {
        String self = "com.egodivergente.apkexplorer";
        List<ActionPolicy.Win> clear = Arrays.asList(app(PKG, 2, true), system("com.android.systemui", 9, 0, 120));
        assertFalse(ActionPolicy.ownOverlay(clear, self)); assertFalse(ActionPolicy.vanishing(clear));
        assertTrue(ActionPolicy.ownOverlay(Arrays.asList(app(PKG, 2, true), system(self, 9, 900, 1060)), self));
        assertFalse("the app's own screen is not the button", ActionPolicy.ownOverlay(Arrays.asList(app(self, 3, true), app(PKG, 2, false)), self));
        assertTrue(ActionPolicy.vanishing(Arrays.asList(app(PKG, 2, true), system("", 9, 900, 1060))));
    }

    @Test public void onlyANewScreenCountsAsCaptured() {
        assertTrue(Engine.isCaptured("Capturada 1/12 · Inicio")); assertTrue(Engine.isCaptured("Captured 1/12 · Home"));
        for (String no : new String[]{null, "", "Ya estaba capturada · Inicio", "Already captured · Home", Engine.refused("x"), "No capturada: x", "Not captured: x"})
            assertFalse(String.valueOf(no), Engine.isCaptured(no));
    }

    @Test public void aDarkMainScreenIsNotInUse() {
        // With the phone screen off Android lists no windows there; exploring the virtual display must go on.
        assertTrue(Engine.mainScreenDark(android.view.Display.STATE_OFF));
        assertTrue(Engine.mainScreenDark(android.view.Display.STATE_DOZE));
        assertTrue(Engine.mainScreenDark(android.view.Display.STATE_DOZE_SUSPEND));
        assertFalse(Engine.mainScreenDark(android.view.Display.STATE_ON));
        assertFalse(Engine.mainScreenDark(android.view.Display.STATE_ON_SUSPEND));
        assertFalse(Engine.mainScreenDark(android.view.Display.STATE_VR));
        assertFalse(Engine.mainScreenDark(android.view.Display.STATE_UNKNOWN));
    }

    @Test public void foreignWindowsAboveTheAppAreMasked() {
        List<int[]> masks = ActionPolicy.foreignOverlays(Arrays.asList(app("com.launcher", 1, false), app(PKG, 2, true), system("com.android.systemui", 9, 0, 120)), PKG);
        assertEquals(1, masks.size());
        assertArrayEquals(new int[]{0, 0, 1440, 120}, masks.get(0));
    }

    @Test public void screenshotIsDroppedWhenWindowsChangedMeanwhile() {
        List<ActionPolicy.Win> before = Arrays.asList(app(PKG, 2, true), system("com.android.systemui", 9, 0, 120));
        assertTrue(ActionPolicy.sameLayout(before, Arrays.asList(system("com.android.systemui", 9, 0, 120), app(PKG, 2, true))));
        assertFalse(ActionPolicy.sameLayout(before, Arrays.asList(app(PKG, 2, true), system("com.android.systemui", 9, 0, 400))));
        assertFalse(ActionPolicy.sameLayout(before, Arrays.asList(app(PKG, 2, true), system("com.android.systemui", 9, 0, 120), system("com.chat", 10, 0, 300))));
        assertFalse(ActionPolicy.sameLayout(before, Arrays.asList(app("com.chat", 2, true), system("com.android.systemui", 9, 0, 120))));
        assertFalse(ActionPolicy.sameLayout(before, Arrays.asList(app(PKG, 3, true), system("com.android.systemui", 9, 0, 120))));
    }

    @Test public void privateFieldsAreMaskedInTextAndPixels() {
        assertEquals("[oculto]", ActionPolicy.mask("secreto", true, false));
        assertEquals("[oculto]", ActionPolicy.mask("borrador", false, true));
        assertEquals("Hola", ActionPolicy.mask("Hola", false, false));
        assertEquals("", ActionPolicy.mask(null, true, true));
        UiNode field = UiNode.text("", 10, 20, 300, 80); field.editable = true;
        UiNode pass = UiNode.text("", 10, 100, 300, 160); pass.password = true;
        List<int[]> r = ActionPolicy.privateRects(Arrays.asList(UiNode.text("Título", 0, 0, 100, 40), field, pass));
        assertEquals(2, r.size());
        assertArrayEquals(new int[]{10, 20, 300, 80}, r.get(0));
    }

    @Test public void liveNodeMustStillBeTheChosenAllowedControl() {
        UiNode chosen = UiNode.clickable("Biblioteca", 0, 0, 100, 100);
        UiNode same = UiNode.clickable("Biblioteca", 0, 0, 100, 100);
        assertNull(ActionPolicy.revalidate(chosen, same, PKG, PKG, true));
        assertNotNull(ActionPolicy.revalidate(chosen, null, PKG, PKG, true));
        assertNotNull(ActionPolicy.revalidate(chosen, same, "com.other", PKG, true));
        assertNotNull(ActionPolicy.revalidate(chosen, same, PKG, PKG, false));
        assertNotNull(ActionPolicy.revalidate(chosen, UiNode.clickable("Eliminar", 0, 0, 100, 100), PKG, PKG, true));
        UiNode disabled = UiNode.clickable("Biblioteca", 0, 0, 100, 100); disabled.enabled = false;
        assertNotNull(ActionPolicy.revalidate(chosen, disabled, PKG, PKG, true));
        UiNode becameField = UiNode.clickable("Biblioteca", 0, 0, 100, 100); becameField.editable = true;
        assertNotNull(ActionPolicy.revalidate(chosen, becameField, PKG, PKG, true));
    }

    @Test public void replayUsesTheSameCandidatePolicyAsExploration() {
        List<UiNode> nodes = Arrays.asList(UiNode.clickable("Biblioteca", 0, 300, 300, 400), UiNode.clickable("Eliminar todo", 0, 500, 300, 600));
        List<Candidate> cands = Candidate.extract(nodes, 720, 1600);
        assertNotNull(Candidate.allowedAt(cands, 0));
        assertNull(Candidate.allowedAt(cands, 1));
        assertNull(Candidate.allowedAt(cands, 7));
    }

    private static String plan(int steps, String mode) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < steps; i++) a.put(new JSONObject().put("kind", "back"));
        JSONObject o = new JSONObject().put("schema", 1).put("package", PKG).put("steps", a);
        if (mode != null) o.put("mode", mode);
        return o.toString();
    }

    @Test public void routeContractSharedWithArchiveValidator() throws Exception {
        assertEquals(ActionPolicy.MAX_ROUTE_STEPS, ArchiveValidator.MAX_ROUTE_STEPS);
        assertEquals(ActionPolicy.MAX_JSON_BYTES, ArchiveValidator.MAX_JSON_BYTES);
        assertEquals(ActionPolicy.MAX_ROUTE_STEPS, ActionPolicy.parsePlan(plan(ActionPolicy.MAX_ROUTE_STEPS, null), PKG).getJSONArray("steps").length());
        assertEquals(1, ActionPolicy.parsePlan(plan(1, "explore"), null).getJSONArray("steps").length());
        for (String bad : new String[]{plan(ActionPolicy.MAX_ROUTE_STEPS + 1, null), plan(0, null), plan(3, "observe"), "{", plan(1, null).replace(PKG, "x"),
                plan(1, null).replace("back", "type"), plan(1, null).replace("\"schema\":1", "\"schema\":2")})
            try { ActionPolicy.parsePlan(bad, null); fail("accepted " + bad); } catch (IllegalArgumentException expected) {}
        try { ActionPolicy.parsePlan(plan(1, null), "com.example.other"); fail(); } catch (IllegalArgumentException expected) {}
        StringBuilder big = new StringBuilder(); while (big.length() <= ActionPolicy.MAX_JSON_BYTES) big.append("          ");
        try { ActionPolicy.parsePlan(big.toString(), null); fail(); } catch (IllegalArgumentException expected) {}
        String clickMissingSelector = new JSONObject().put("schema", 1).put("package", PKG).put("steps", new JSONArray().put(new JSONObject().put("kind", "click").put("label", "x"))).toString();
        try { ActionPolicy.parsePlan(clickMissingSelector, null); fail(); } catch (IllegalArgumentException expected) {}
    }

    @Test public void parsePlanRefusesAnyTruncatedMarkerOtherThanFalse() throws Exception {
        assertEquals(1, ActionPolicy.parsePlan(plan(1, null), PKG).getJSONArray("steps").length());
        assertEquals(1, ActionPolicy.parsePlan(new JSONObject(plan(1, null)).put("truncated", false).toString(), PKG).getJSONArray("steps").length());
        for (Object marker : new Object[]{true, JSONObject.NULL, "false", 0, "true"}) {
            String truncated = new JSONObject(plan(1, null)).put("truncated", marker).put("total_steps", 230).toString();
            try { ActionPolicy.parsePlan(truncated, PKG); fail("accepted truncated=" + marker); } catch (IllegalArgumentException expected) {}
        }
    }

    @Test public void repeatingKeepsTheSameScreensAsTheReference() throws Exception {
        assertEquals("[0, 1, 2, 3]", ActionPolicy.captureSteps(new JSONObject(plan(3, null))).toString());
        JSONArray states = new JSONArray();
        for (Object step : new Object[]{0, 5, 2, 2, 99, "1"}) states.put(new JSONObject().put("route_step", step));
        states.put(new JSONObject()).put("x");
        String marked = ActionPolicy.withCaptureSteps(new JSONObject(plan(6, null)), states).toString();
        assertEquals("[0, 2, 5]", ActionPolicy.captureSteps(ActionPolicy.parsePlan(marked, PKG)).toString());
        assertTrue(ArchiveValidator.validateRoute(marked).getBoolean("ok"));
        assertFalse(ActionPolicy.withCaptureSteps(new JSONObject(plan(3, null)), null).has("capture_steps"));
        for (Object bad : new Object[]{new JSONArray(), new JSONArray().put(4), new JSONArray().put(-1), new JSONArray().put("1"), "0", JSONObject.NULL}) {
            String broken = new JSONObject(plan(3, null)).put("capture_steps", bad).toString();
            try { ActionPolicy.parsePlan(broken, PKG); fail("accepted capture_steps=" + bad); } catch (IllegalArgumentException expected) {}
        }
    }

    @Test public void exportOnlyContainsExpectedEntryNames() {
        for (String ok : new String[]{"screens/pantalla/001-inicio.png", "screens/biblioteca/012-biblioteca-videos.xml", "screens/a/1000-b.png", "screen-0001.png"})
            assertTrue(ok, ActionPolicy.exportableEntry(ok));
        for (String bad : new String[]{"session.json", "screens/../x.png", "screens/a/001-b.txt", "screens/A/001-b.png", "/screens/a/001-b.png", "screen-1.png", null})
            assertFalse(String.valueOf(bad), ActionPolicy.exportableEntry(bad));
        assertTrue(ActionPolicy.validPackage(PKG));
        assertFalse(ActionPolicy.validPackage("sinpunto"));
        assertFalse(ActionPolicy.validPackage("com.x;rm"));
    }

    @Test public void statusJsonHasEveryKeyAndCoverageIsNeverComplete() throws Exception {
        JSONObject idle = AuditReport.statusJson("", "idle", "", "", "Sin sesión", 0, 0, 0, "", "");
        for (String k : new String[]{"session_id", "state", "running", "mode", "package", "message", "captures", "actions", "max", "reason", "coverage_complete", "last_capture"})
            assertTrue(k, idle.has(k));
        assertFalse(idle.getBoolean("running"));
        assertEquals("", idle.getString("mode"));
        assertTrue(AuditReport.statusJson("s", "waiting", "observe", PKG, "m", 1, 0, 5, "", "").getBoolean("running"));
        assertTrue(AuditReport.statusJson("s", "stopping", "observe", PKG, "m", 1, 0, 5, "", "").getBoolean("running"));
        assertFalse(AuditReport.statusJson("s", "finished", "observe", PKG, "m", 1, 0, 5, "x", "").getBoolean("running"));
        assertFalse(AuditReport.statusJson("s", "error", "explore", PKG, "m", 1, 0, 5, "x", "").getBoolean("running"));
        assertFalse(AuditReport.statusJson("s", "running", "explore", PKG, "m", 1, 0, 5, "", "").getBoolean("coverage_complete"));
    }

    @Test public void terminalReasonIsAlwaysExplicit() {
        assertEquals("no quedan acciones seguras pendientes", AuditReport.terminalReason("finished_complete", "completo"));
        assertEquals("límite de capturas (5)", AuditReport.terminalReason("finished_partial", "límite de capturas (5)"));
        for (String st : new String[]{"stopped", "error", "external_boundary", "replay_complete", "finished_partial"})
            assertFalse(st, AuditReport.terminalReason(st, "").isEmpty());
    }

    @Test public void screensDoNotRepeatThatThePersonStopped() {
        assertEquals("", AuditReport.shownReason("stopped", ""));
        assertEquals("", AuditReport.shownReason("finished_partial", "observación terminada por la persona"));
        assertEquals("", AuditReport.shownReason("", ""));
        assertEquals("límite de capturas (5)", AuditReport.shownReason("finished_partial", "límite de capturas (5)"));
    }

    @Test public void observeReportSaysPartialAndNothingWasPressed() {
        ExplorationModel m = new ExplorationModel();
        AuditReport.Meta meta = new AuditReport.Meta();
        meta.pkg = PKG; meta.mode = "observe"; meta.status = "finished_partial"; meta.stopReason = "observación terminada por la persona";
        meta.captureRequests = 3; meta.captureRejected = 1;
        String md = AuditReport.markdown(m, meta);
        assertTrue(md.contains("observación manual"));
        assertTrue(md.contains("no abrió, reinició ni pulsó nada"));
        assertTrue(md.contains("Motivo de fin: observación terminada por la persona"));
        assertTrue(md.contains("3 / 1"));
        assertFalse(md.contains("Acciones pendientes sin explorar"));
        meta.mode = "explore";
        assertTrue(AuditReport.markdown(m, meta).contains("Acciones pendientes sin explorar"));
    }
}

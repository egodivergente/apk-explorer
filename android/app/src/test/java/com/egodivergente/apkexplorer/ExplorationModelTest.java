package com.egodivergente.apkexplorer;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ExplorationModelTest {
    /** Drives the model against the simulated app exactly like Engine does. Returns the stop reason. */
    private static String run(ExplorationModel m, SimApp app, List<String> captures, int maxSteps, int captureCeiling) {
        for (int step = 0; step < maxSteps; step++) {
            SimApp.Obs o = app.observe();
            ExplorationModel.Seen seen = m.observe(o.sig, o.hash, o.cands, o.title, o.section);
            if (seen.isNew) { captures.add(seen.screen.title); m.markCaptured(seen.screen, "screens/x/" + captures.size() + ".png", "x.xml"); }
            if (m.capturedCount() >= captureCeiling) return "limite";
            ExplorationModel.Decision d = m.next(o.cands);
            switch (d.type) {
                case STOP: return d.reason;
                case CLICK: m.performed(d); app.click(d.act.label); break;
                case BACK: m.performed(d); app.back(); break;
                case RESTART: m.performed(d); app.restart(); break;
            }
        }
        return "pasos";
    }

    @Test public void exploresEveryReachableScreenOnceAndTerminates() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        String reason = run(m, app, captures, 300, 99);
        assertEquals("completo", reason);
        // 9 distinct screens, each captured exactly once: no repeated captures.
        assertEquals(new TreeSet<>(captures).size(), captures.size());
        assertEquals(9, captures.size());
        assertEquals(0, m.loops);
        assertEquals(m.pendingCount(), 0);
    }

    @Test public void neverClicksSensitiveOrToggleControls() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); run(m, app, new ArrayList<>(), 300, 99);
        assertFalse(app.clicked.contains("Borrar cuenta"));
        assertFalse(app.clicked.contains("Vaciar historial"));
        assertFalse(app.clicked.contains("Notificaciones"));
        boolean reported = false;
        for (ExplorationModel.Screen s : m.screens.values()) for (ExplorationModel.Act a : s.acts) if (a.label.equals("Borrar cuenta")) { assertEquals("skipped", a.status); reported = true; }
        assertTrue("skipped actions must be reported", reported);
    }

    @Test public void tabsAreExploredBeforeDrillingIntoContent() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        run(m, app, captures, 300, 3);
        assertEquals(Arrays.asList("Inicio", "Buscar", "Perfil"), captures);
    }

    @Test public void repeatedListItemsAreCappedAndMarkedNoEffectOnce() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); run(m, app, new ArrayList<>(), 300, 99);
        ExplorationModel.Screen home = m.screens.values().iterator().next();
        int skippedRepeated = 0;
        for (ExplorationModel.Act a : home.acts) if (a.reason.startsWith("elemento repetido")) skippedRepeated++;
        assertEquals(3, skippedRepeated);
        int noEffect = 0;
        for (ExplorationModel.Screen s : m.screens.values()) for (ExplorationModel.Act a : s.acts) if (a.label.equals("Pulsar sin efecto") && a.reason.startsWith("sin efecto")) noEffect++;
        assertEquals(1, noEffect);
    }

    @Test public void revisitingScreensNeverCapturesAgainEvenAfterBackAndRestart() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        run(m, app, captures, 300, 99);
        assertTrue(m.duplicateObservations > 0);
        assertEquals(m.capturedCount(), m.screens.size());
    }

    @Test public void resumeContinuesWithoutRecapturing() throws Exception {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> first = new ArrayList<>();
        assertEquals("limite", run(m, app, first, 300, 4));
        ExplorationModel restored = ExplorationModel.fromJson(new org.json.JSONObject(m.toJson().toString()));
        assertEquals(m.screens.size(), restored.screens.size());
        // New process: the app is relaunched; the model sees a restart landing on the root.
        app.restart();
        restored.performed(ExplorationModel.Decision.of(ExplorationModel.Decision.Type.RESTART, "reanudar"));
        List<String> second = new ArrayList<>();
        String reason = run(restored, app, second, 300, 99);
        assertEquals("completo", reason);
        for (String s : second) assertFalse("recaptured " + s, first.contains(s));
        assertEquals(9, first.size() + second.size());
    }

    @Test public void depthLimitSkipsAndReportsInsteadOfDrillingForever() {
        ExplorationModel m = new ExplorationModel(); m.maxDepth = 1; SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        assertEquals("completo", run(m, app, captures, 300, 99));
        assertFalse(captures.contains("Idioma"));
        boolean reported = false;
        for (ExplorationModel.Screen s : m.screens.values()) for (ExplorationModel.Act a : s.acts) if (a.reason.startsWith("profundidad")) reported = true;
        assertTrue(reported);
    }

    @Test public void routesDescribeHowEachScreenWasReached() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); run(m, app, new ArrayList<>(), 300, 99);
        for (ExplorationModel.Screen s : m.screens.values()) if (s.title.equals("Idioma")) assertEquals(Arrays.asList("Inicio", "Ajustes", "Idioma"), m.routeTo(s));
    }

    @Test public void stalledAppStopsInsteadOfLooping() {
        // Every click is a no-op: the model must give up quickly.
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        SimApp.Obs o = app.observe();
        m.observe(o.sig, o.hash, o.cands, o.title, o.section);
        String reason = "";
        for (int i = 0; i < 200; i++) {
            ExplorationModel.Decision d = m.next(o.cands);
            if (d.type == ExplorationModel.Decision.Type.STOP) { reason = d.reason; break; }
            m.performed(d);
            m.observe(o.sig, o.hash, o.cands, o.title, o.section);
        }
        assertTrue(reason, reason.startsWith("estancado") || reason.equals("completo"));
    }

    /** Same loop as Engine when a control opens another app: at once, or late, once the tap already looked like it did nothing. */
    private static void leaveAndReturn(boolean late) {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        app.screens.get("search").items.add(new SimApp.Item("Código fuente", "external", false, false, 40, 700, 680, 820));
        List<Boolean> openers = new ArrayList<>(); String reason = "pasos";
        for (int step = 0; step < 300; step++) {
            if (app.outside && !late) { openers.add(m.externalExit("Chrome")); app.restart(); }
            SimApp.Obs o = app.observe();
            ExplorationModel.Seen seen = m.observe(o.sig, o.hash, o.cands, o.title, o.section);
            if (seen.isNew) { captures.add(seen.screen.title); m.markCaptured(seen.screen, "x.png", "x.xml"); }
            ExplorationModel.Decision d = m.next(o.cands);
            if (d.type == ExplorationModel.Decision.Type.STOP) { reason = d.reason; break; }
            if (app.outside) { openers.add(m.externalExit("Chrome")); app.restart(); continue; }
            m.performed(d);
            if (d.type == ExplorationModel.Decision.Type.CLICK) app.click(d.act.label);
            else if (d.type == ExplorationModel.Decision.Type.BACK) app.back();
            else app.restart();
        }
        assertEquals("completo", reason);
        assertEquals("every screen is still captured", 9, captures.size());
        assertEquals("the control is known, and tapped once", Collections.singletonList(true), openers);
        assertEquals(1, Collections.frequency(app.clicked, "Código fuente"));
        assertEquals(1, m.externalExits);
        for (ExplorationModel.Screen s : m.screens.values()) for (ExplorationModel.Act a : s.acts) if (a.label.equals("Código fuente")) assertEquals("sale de la app (Chrome)", a.reason);
        int out = 0;
        for (ExplorationModel.Edge e : m.edges) if (e.label.equals("Código fuente")) { assertEquals("externo", e.outcome); out++; }
        assertEquals(1, out);
    }
    @Test public void aControlThatOpensAnotherAppDoesNotEndTheRun() { leaveAndReturn(false); }
    @Test public void anotherAppThatOpensLateIsBlamedOnTheControlThatOpenedIt() { leaveAndReturn(true); }

    /** NoteShot, 26-12-2026: the menu of a card looks like the page behind it, and the run ended there with everything else pending. */
    @Test public void aMenuThatLooksLikeThePageBehindItDoesNotEndTheRun() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        SimApp.Scr menu = app.add(new SimApp.Scr("menu", ""));
        menu.items.add(new SimApp.Item("Renombrar", "menu", false, false, 400, 400, 700, 480));
        menu.items.add(new SimApp.Item("Eliminar", "menu", false, false, 400, 480, 700, 560));
        app.over.put("menu", "home"); app.screens.get("home").tab = "";
        app.screens.get("home").items.add(0, new SimApp.Item("Más acciones", "menu", false, false, 640, 200, 710, 270));
        assertEquals("completo", run(m, app, captures, 300, 99));
        assertEquals(10, captures.size());
        assertTrue("the menu is named after what opened it: " + captures, captures.contains("Más acciones"));
        assertFalse(app.clicked.contains("Eliminar"));
        assertEquals(0, m.pendingCount());
        for (ExplorationModel.Act a : m.screens.get("s001").acts) assertFalse("controls of the menu belong to the menu", a.label.equals("Renombrar"));
    }

    /** An editor whose first text is a tool name far from the top is called like the control that opened it. */
    @Test public void aLooseTitleGivesWayToAShortOpener() {
        assertEquals("Recortar", ExplorationModel.titleOr("A", true, " Recortar "));
        assertEquals("Ajustes", ExplorationModel.titleOr("Ajustes", false, "Más opciones"));
        assertEquals("Lápiz", ExplorationModel.titleOr("Lápiz", true, ""));
        assertEquals("Lápiz", ExplorationModel.titleOr("Lápiz", true, "Activo App de plantas 6 capturas Más acciones Actualizado: 14:34"));
        assertEquals("Más acciones", ExplorationModel.titleOr("", false, "Más acciones"));
    }

    /** A route that is missing once is tried again after a restart instead of giving up the screens behind it. */
    @Test public void aRouteMissingForAMomentIsRecovered() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        assertEquals("limite", run(m, app, captures, 300, 5));
        m.current = "s001";
        ExplorationModel.Decision d = m.next(new ArrayList<>());
        assertEquals(ExplorationModel.Decision.Type.RESTART, d.type);
        for (ExplorationModel.Screen s : m.screens.values()) for (ExplorationModel.Act a : s.acts) assertTrue(a.label + " was retired in one go", a.broken < 2);
        m.performed(d); app.restart();
        assertEquals("completo", run(m, app, captures, 300, 99));
        assertEquals(9, captures.size());
    }

    @Test public void screensLeftBehindAreNotCalledComplete() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp(); List<String> captures = new ArrayList<>();
        assertEquals("limite", run(m, app, captures, 300, 3));
        SimApp.Scr start = app.add(new SimApp.Scr("start", "Bienvenida", "Ya no se puede volver", "La sesión se cerró", "Inténtalo más tarde"));
        app.root = start.id; app.restart();
        String reason = run(m, app, captures, 300, 99);
        assertEquals("sin ruta fiable hacia las pantallas pendientes", reason);
        assertTrue("restarts: " + m.restarts, m.restarts <= 2);
    }

    @Test public void aTabWhoseDestinationIsKnownIsNotClickedFromEveryScreen() {
        ExplorationModel m = new ExplorationModel(); SimApp app = new SimApp();
        assertEquals("completo", run(m, app, new ArrayList<>(), 300, 99));
        int tabClicks = 0;
        for (String c : app.clicked) if (c.equals("Buscar") || c.equals("Perfil") || c.equals("Inicio")) tabClicks++;
        // 2 first-time tab clicks + the hops needed to come back to the tab bar from deep screens; never one per screen per tab.
        assertTrue("tab clicks: " + tabClicks, tabClicks <= 8);
    }

    @Test public void nearlyIdenticalFramesUnderOneHeadingAreOneScreen() {
        SimApp app = new SimApp(); SimApp.Obs o = app.observe();
        ExplorationModel m = new ExplorationModel();
        m.observe(o.sig, o.hash, o.cands, "Saldo", "Saldo", "");
        long[] near = o.hash.clone(); near[0] ^= 0x7fffL; near[1] ^= 0x1fL;   // 20 bits apart: a content variation
        List<UiNode> other = new ArrayList<>();
        other.add(UiNode.text("Variante distinta de contenido", 40, 200, 600, 240));
        ScreenSignature different = ScreenSignature.of(other, 1);
        assertFalse(m.observe(different, near, o.cands, "Saldo · Imagen", "Saldo", "").isNew);
        assertTrue(m.observe(different, near, o.cands, "Otra pantalla", "Otra pantalla", "").isNew);
        assertEquals(2, m.screens.size());
    }

    @Test public void failedBackRetiresLearnedRoute() {
        ExplorationModel m = new ExplorationModel();
        SimApp.Obs o = new SimApp().observe();
        String id = m.observe(o.sig, o.hash, o.cands, o.title, o.section).screen.id;
        m.backDest.put(id, "old");
        m.performed(ExplorationModel.Decision.of(ExplorationModel.Decision.Type.BACK, "test"));
        m.observe(o.sig, o.hash, o.cands, o.title, o.section);
        assertFalse(m.backDest.containsKey(id));
        assertTrue(m.backBroken.contains(id));
        assertEquals(1, m.loops);
    }

    @Test public void stationaryRecoveryIsOneLoop() throws Exception {
        org.json.JSONArray actions = new org.json.JSONArray();
        for (int i = 0; i < 16; i++) actions.put(AuditFiles.of("order", 279+i, "from", "e108", "to", "e108",
                "origin", "motor", "action", i%8 == 0 ? "reiniciar" : "atras", "outcome", "sin_cambio_visible"));
        org.json.JSONObject log = AuditFiles.of("states", new org.json.JSONArray().put(AuditFiles.of("id","e108")), "interactions", actions);
        org.json.JSONArray loops = NavigationReport.of(log, "test.app", 720, 1600, 0).getJSONArray("loops");
        assertEquals(1, loops.length());
        assertEquals(16, loops.getJSONObject(0).getInt("times"));
    }
}

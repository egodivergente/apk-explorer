package com.egodivergente.apkexplorer;

import static org.junit.Assert.*;
import java.util.*;
import org.json.*;
import org.junit.Test;

/** Before and after, and how an audit reads on the phone. Synthetic data only. */
public final class AuditCompareTest {
    private static Map<String, JSONObject> audit() throws Exception { Map<String, JSONObject> m = new HashMap<>(AuditTest.files()); m.put(AuditFiles.ISSUES, AuditTest.issues()); return copy(m); }
    private static Map<String, JSONObject> copy(Map<String, JSONObject> m) throws JSONException { Map<String, JSONObject> c = new HashMap<>(); for (Map.Entry<String, JSONObject> e : m.entrySet()) if (e.getValue() != null) c.put(e.getKey(), new JSONObject(e.getValue().toString())); return c; }
    private static String state(JSONObject c, String id) { for (JSONObject x : AuditMarkdown.list(c.optJSONArray("issues"))) if (x.optString("id").equals(id)) return x.optString("state"); return ""; }
    private static void remove(Map<String, JSONObject> f, String id) throws JSONException {
        JSONArray left = new JSONArray();
        for (JSONObject x : AuditMarkdown.list(f.get(AuditFiles.ISSUES).optJSONArray("issues"))) if (!x.optString("id").equals(id)) left.put(x);
        f.get(AuditFiles.ISSUES).put("issues", left);
    }
    private static JSONObject visual(Map<String, JSONObject> f) { for (JSONObject x : AuditMarkdown.list(f.get(AuditFiles.ISSUES).optJSONArray("issues"))) if (x.optString("area").matches("visual|accesibilidad") && AuditCompare.checked(x, f)) return x; throw new AssertionError("no visual issue"); }

    @Test public void sameAuditTwiceChangesNothing() throws Exception {
        JSONObject c = AuditCompare.of(audit(), audit()), n = c.getJSONObject("counts");
        assertEquals(0, n.getInt("nueva")); assertEquals(0, n.getInt("resuelta")); assertEquals(c.getJSONArray("issues").length(), n.getInt("sigue"));
        assertTrue(c.getBoolean("same_conditions")); assertEquals(0, c.getJSONObject("regressions").getInt("performance"));
        for (JSONObject f : AuditMarkdown.list(c.getJSONArray("figures"))) assertEquals("igual", f.getString("verdict"));
    }
    @Test public void whatIsGoneIsOnlySolvedIfItsPlaceWasSeenAgain() throws Exception {
        Map<String, JSONObject> before = audit(), seen = audit(), unseen = audit();
        String id = visual(before).getString("id"), screen = visual(before).getString("screen");
        remove(seen, id); assertEquals("resuelta", state(AuditCompare.of(before, seen), id));
        remove(unseen, id);
        for (JSONObject s : AuditMarkdown.list(unseen.get(AuditFiles.ACCESSIBILITY).getJSONArray("screens"))) if (s.optString("title").equals(screen)) s.put("state", "no_analizada");
        assertEquals("sin_comprobar", state(AuditCompare.of(before, unseen), id));
        // The other way round: it is only new if the first one could have seen it.
        assertEquals("nueva", state(AuditCompare.of(seen, before), id)); assertEquals("sin_comparar", state(AuditCompare.of(unseen, before), id));
    }
    @Test public void otherConditionsAreToldApart() throws Exception {
        Map<String, JSONObject> before = audit(), after = audit();
        before.put(AuditFiles.ENVIRONMENT, new JSONObject().put("scenario", "normal")); after.put(AuditFiles.ENVIRONMENT, new JSONObject().put("scenario", "letra_grande"));
        JSONObject c = AuditCompare.of(before, after);
        assertFalse(c.getBoolean("same_conditions")); assertEquals("scenario", c.getJSONArray("environment").getJSONObject(0).getString("field"));
    }
    @Test public void figuresOnlyChangeWhenTheyChangeEnough() throws Exception {
        Map<String, JSONObject> before = audit(), after = audit();
        before.get(AuditFiles.PERFORMANCE).put("memory", new JSONObject().put("max_kb", 100000)); after.get(AuditFiles.PERFORMANCE).put("memory", new JSONObject().put("max_kb", 109000));
        assertEquals("igual", figure(AuditCompare.of(before, after)));
        after.get(AuditFiles.PERFORMANCE).getJSONObject("memory").put("max_kb", 150000);
        assertEquals("peor", figure(AuditCompare.of(before, after))); assertEquals("mejor", figure(AuditCompare.of(after, before)));
        after.get(AuditFiles.PERFORMANCE).remove("memory"); assertEquals("sin_datos", figure(AuditCompare.of(before, after)));
    }
    private static String figure(JSONObject c) { for (JSONObject f : AuditMarkdown.list(c.optJSONArray("figures"))) if (f.optString("metric").equals("memoria_maxima")) return f.optString("verdict"); return ""; }

    @Test public void marksFallWhereTheControlIs() throws Exception {
        List<AuditLook.Mark> boxes = AuditLook.boxes(AuditTest.tree(AuditTest.node("android.widget.Button", "OK", "", 72, 160, 360, 320)), 720, 1600);
        AuditLook.Mark last = boxes.get(boxes.size() - 1);
        assertEquals(.1f, last.x1, .001f); assertEquals(.1f, last.y1, .001f); assertEquals(.5f, last.x2, .001f); assertEquals(.2f, last.y2, .001f);
        List<JSONObject> l = Collections.singletonList(new JSONObject().put("id", "x").put("severity", "alta").put("evidence", new JSONArray().put(new JSONObject().put("image", "a.png").put("bounds", new JSONArray("[0,0,360,800]")))));
        assertEquals(1, AuditLook.issues(l, "a.png", "x", 720, 1600).size()); assertEquals(4f, AuditLook.issues(l, "a.png", "x", 720, 1600).get(0).weight, 0); assertEquals(0, AuditLook.issues(l, "b.png", "x", 720, 1600).size());
    }
    @Test public void onlyKnownPointsLookExact() throws Exception {
        JSONObject s = new JSONObject().put("points", new JSONArray().put(new JSONObject().put("x", .2).put("y", .3).put("count", 4).put("exact", true)).put(new JSONObject().put("x", .5).put("y", .5).put("count", 1).put("exact", false)));
        List<AuditLook.Mark> l = AuditLook.touches(s);
        assertEquals(AuditLook.Shape.DOT, l.get(0).shape); assertEquals(AuditLook.Shape.RING, l.get(1).shape); assertEquals(1f, l.get(0).weight, 0);
        assertTrue((AuditLook.heat(1) >> 16 & 255) > (AuditLook.heat(1) & 255)); assertTrue((AuditLook.heat(0) >> 16 & 255) < (AuditLook.heat(0) & 255));
        assertTrue(AuditLook.touches(null).isEmpty());
    }
    @Test public void readsInBothLanguages() throws Exception {
        JSONObject x = AuditTest.issues();
        for (String lang : new String[]{"es", "en"}) try {
            Txt.use(lang);
            assertFalse(AuditLook.groups(x, false).isEmpty()); int n = 0;
            for (List<JSONObject> g : AuditLook.groups(x, true).values()) n += g.size();
            assertEquals(x.getJSONArray("issues").length(), n);
            assertEquals(lang.equals("es") ? "Observado" : "Observed", AuditLook.sheet(x.getJSONArray("issues").getJSONObject(0)).get(0)[0]);
            for (JSONObject t : AuditMarkdown.list(AuditTest.files().get(AuditFiles.NAVIGATION).getJSONArray("timeline"))) assertFalse(AuditLook.moment(t)[1].isEmpty());
            assertTrue(AuditLook.rounds("3").isEmpty()); for (String bad : new String[]{"", "0", "-1", "51", "2.5", "99999999999"}) assertFalse(bad, AuditLook.rounds(bad).isEmpty());
        } finally { Txt.use("es"); }
        String[] can = AuditLook.able(new JSONArray().put(new JSONObject().put("id", "cpu").put("available", true)).put(new JSONObject().put("id", "web").put("available", false).put("reason", "no_depurable")));
        assertFalse(can[0].isEmpty()); assertFalse(can[1].isEmpty());
    }
}

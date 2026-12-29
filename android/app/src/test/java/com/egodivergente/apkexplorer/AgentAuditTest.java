package com.egodivergente.apkexplorer;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;
import java.util.*;
import com.egodivergente.apkexplorer.McpServer.ToolError;
import org.json.*;
import org.junit.Test;

/** An agent asks for an audit, reads it and checks a fix. Synthetic data only. */
public final class AgentAuditTest {
    private static final String PKG = AuditTest.PKG;
    private static JSONObject args(String json) throws JSONException { return new JSONObject(json); }
    private static void refused(String json) throws Exception { try { AgentAudit.request(args(json), ""); } catch (ToolError e) { assertFalse(e.getMessage().isEmpty()); return; } fail(json); }
    private static Map<String, JSONObject> audit() throws Exception { Map<String, JSONObject> m = new HashMap<>(AuditTest.files()); m.put(AuditFiles.ISSUES, AuditTest.issues()); return m; }

    @Test public void anyWholeMaximumAndNothingCorrectedInSilence() throws Exception {
        for (int n : new int[]{1, 8, 15, 40, 125, 100000}) assertEquals(n, AgentAudit.request(args("{\"package\":\"" + PKG + "\",\"max_captures\":" + n + "}"), "").max);
        assertEquals(AgentPolicy.DEFAULT_SCREENS, AgentAudit.request(args("{\"package\":\"" + PKG + "\"}"), "").max);
        assertEquals(0, AgentAudit.request(args("{\"package\":\"" + PKG + "\",\"mode\":\"observe\"}"), "").max);
        for (String bad : new String[]{"\"max_captures\":0", "\"max_captures\":-3", "\"max_captures\":2.5", "\"max_captures\":\"\"", "\"max_captures\":99999999999", "\"mode\":\"observe\",\"max_captures\":20",
                "\"rounds\":3", "\"mode\":\"other\"", "\"route\":{}", "\"max_screens\":4"}) refused("{\"package\":\"" + PKG + "\"," + bad + "}");
        refused("{}");
    }
    @Test public void answersAreShortAndSayWhatTheyLeaveOut() throws Exception {
        Map<String, JSONObject> f = audit();
        JSONObject s = AgentAudit.part(f, args("{}"));
        assertEquals(5, s.getJSONArray("first_issues").length()); assertTrue(s.getJSONArray("figures").length() > 0); assertEquals(PKG, s.getString("package"));
        int all = f.get(AuditFiles.ISSUES).getJSONArray("issues").length();
        JSONObject two = AgentAudit.part(f, args("{\"part\":\"issues\",\"limit\":2}"));
        assertEquals(2, two.getJSONArray("issues").length()); assertEquals(all, two.getJSONObject("cut").getInt("issues")); assertEquals("The original is not touched", all, f.get(AuditFiles.ISSUES).getJSONArray("issues").length());
        for (JSONObject x : AuditMarkdown.list(AgentAudit.part(f, args("{\"part\":\"issues\",\"severity\":\"media\"}")).getJSONArray("issues"))) assertTrue(x.getString("severity").matches("alta|media"));
        String id = f.get(AuditFiles.ISSUES).getJSONArray("issues").getJSONObject(1).getString("id");
        assertEquals(1, AgentAudit.part(f, args("{\"part\":\"issues\",\"issue_id\":\"" + id + "\"}")).getInt("matching"));
        for (String bad : new String[]{"{\"part\":\"environment\"}", "{\"part\":\"../route\"}", "{\"part\":\"issues\",\"issue_id\":\"nope\"}", "{\"part\":\"issues\",\"severity\":\"high\"}"})
            try { AgentAudit.part(f, args(bad)); fail(bad); } catch (ToolError expected) { assertFalse(expected.getMessage().isEmpty()); }
    }
    @Test public void aFixIsOnlyCalledFixedIfItsPlaceWasSeenAgain() throws Exception {
        Map<String, JSONObject> before = audit(), after = audit();
        JSONArray left = new JSONArray(); JSONObject gone = null;
        for (JSONObject x : AuditMarkdown.list(after.get(AuditFiles.ISSUES).getJSONArray("issues"))) if (gone == null && x.getString("area").equals("accesibilidad")) gone = x; else left.put(x);
        after.get(AuditFiles.ISSUES).put("issues", left);
        JSONObject r = AgentAudit.compare(before, after, gone.getString("id"));
        assertTrue(r.getBoolean("fixed")); assertTrue(r.getBoolean("checked"));
        after.remove(AuditFiles.ACCESSIBILITY);
        r = AgentAudit.compare(before, after, gone.getString("id")); assertFalse(r.getBoolean("fixed")); assertFalse(r.getBoolean("checked"));
        try { AgentAudit.compare(before, after, "nope"); fail(); } catch (ToolError expected) { }
        after.get(AuditFiles.ISSUES).put("package", "com.other.app");
        try { AgentAudit.compare(before, after, ""); fail(); } catch (ToolError expected) { }
    }
    @Test public void onlyFilesThatHoldUpAreRead() throws Exception {
        File dir = Files.createTempDirectory("audit").toFile();
        try {
            Files.write(new File(dir, "issues.json").toPath(), AuditTest.issues().toString().getBytes("UTF-8"));
            Files.write(new File(dir, "errors.json").toPath(), "{\"schema\":9}".getBytes("UTF-8"));
            Files.write(new File(dir, "performance.json").toPath(), "not json".getBytes("UTF-8"));
            assertEquals(Collections.singleton("issues.json"), AgentAudit.read(dir, PKG).keySet()); assertTrue(AgentAudit.read(dir, "com.other.app").isEmpty());
        } finally { for (File f : dir.listFiles()) f.delete(); dir.delete(); }
    }
    @Test public void theServerOffersTheWholeCycle() throws Exception {
        Set<String> names = new HashSet<>();
        for (JSONObject t : AuditMarkdown.list(AgentToolSpec.tools())) names.add(t.getString("name"));
        assertTrue(names.containsAll(Arrays.asList("start_audit", "get_audit", "compare_audits"))); assertTrue(AgentToolSpec.INSTRUCTIONS.contains("sin_comprobar"));
    }
}

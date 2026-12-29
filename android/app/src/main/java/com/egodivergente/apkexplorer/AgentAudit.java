package com.egodivergente.apkexplorer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import com.egodivergente.apkexplorer.McpServer.ToolError;
import org.json.*;

/** Audits as an agent asks for them and reads them: small answers first, and always how much was left out. */
final class AgentAudit {
    static final int DEFAULT_LIMIT = 40;
    private static final List<String> SEVERITIES = Arrays.asList("alta", "media", "baja", "info");
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("package", "mode", "max_captures", "reference_session_id", "route", "rounds"));
    private AgentAudit() { }

    static String mode(JSONObject a) { return a.optString("mode", "explore").trim(); }

    /** Same rules as the button. What does not apply to the mode is refused, not ignored. */
    static AuditRequest request(JSONObject a, String plan) throws ToolError {
        for (Iterator<String> k = a.keys(); k.hasNext(); ) { String n = k.next(); if (!KEYS.contains(n)) throw new ToolError(Txt.t("Parámetro desconocido: ", "Unknown parameter: ") + n); }
        String mode = mode(a);
        if (!mode.equals("replay") && (a.has("route") || a.has("reference_session_id"))) throw new ToolError(Txt.t("«route» y «reference_session_id» solo valen con mode=replay.", "\"route\" and \"reference_session_id\" only apply to mode=replay."));
        JSONObject o = AuditFiles.of("package", a.optString("package").trim(), "mode", mode);
        if (mode.equals("replay")) AuditFiles.put(o, "plan", plan);
        if (a.has("max_captures")) AuditFiles.put(o, "max", a.opt("max_captures")); else if (mode.equals("explore")) AuditFiles.put(o, "max", AgentPolicy.DEFAULT_SCREENS);
        if (a.has("rounds")) AuditFiles.put(o, "rounds", a.opt("rounds"));
        try { return AuditRequest.parse(o.toString()); } catch (IllegalArgumentException e) { throw new ToolError(e.getMessage()); }
    }

    static Map<String, JSONObject> read(File folder, String pkg) throws IOException {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        for (String n : AuditFiles.ALL) {
            File f = new File(folder, n);
            if (!f.isFile() || f.length() > ActionPolicy.MAX_JSON_BYTES) continue;
            JSONObject o = AuditFiles.parse(Files.readAllBytes(f.toPath()));
            if (AuditFiles.problem(n, o, pkg, null).isEmpty()) out.put(n, o);
        }
        return out;
    }

    static JSONObject part(Map<String, JSONObject> f, JSONObject a) throws Exception {
        String part = a.optString("part", "summary");
        int limit = AgentPolicy.positive(a, "limit", DEFAULT_LIMIT, 500);
        if (part.equals("summary")) return summary(f);
        if (!AuditFiles.is(part + ".json")) throw new ToolError("part: summary, issues, performance, navigation, errors, accessibility, environment");
        JSONObject o = f.get(part + ".json");
        if (o == null) throw new ToolError(Txt.t("Esta auditoría no tiene ", "This audit has no ") + part + ".json");
        JSONObject out = new JSONObject(o.toString());
        if (part.equals("issues")) filter(out, a);
        JSONObject cut = new JSONObject();
        shorten(out, limit, "", cut);
        if (cut.length() > 0) out.put("cut", cut).put("cut_note", Txt.t("Listas recortadas a «limit»; aquí va cuántas entradas había. La exportación las lleva enteras.", "Lists cut to \"limit\"; this is how many entries there were. The export has them whole."));
        return out.put("part", part);
    }
    private static void filter(JSONObject o, JSONObject a) throws Exception {
        String id = a.optString("issue_id").trim(), area = a.optString("area").trim(), severity = a.optString("severity").trim();
        if (!severity.isEmpty() && !SEVERITIES.contains(severity)) throw new ToolError("severity: alta, media, baja, info");
        JSONArray left = new JSONArray();
        List<JSONObject> all = AuditMarkdown.list(o.optJSONArray("issues"));
        for (JSONObject x : all)
            if ((id.isEmpty() || x.optString("id").equals(id)) && (area.isEmpty() || x.optString("area").equals(area))
                    && (severity.isEmpty() || SEVERITIES.indexOf(x.optString("severity")) <= SEVERITIES.indexOf(severity))) left.put(x);
        if (!id.isEmpty() && left.length() == 0) throw new ToolError(Txt.t("No hay ninguna incidencia ", "There is no issue ") + id);
        o.put("issues", left).put("matching", left.length()).put("total", all.size());
    }
    /** Only lists of entries are cut: a list of numbers means nothing by halves. */
    private static void shorten(Object v, int limit, String path, JSONObject cut) throws JSONException {
        if (v instanceof JSONArray) { for (int i = 0; i < ((JSONArray) v).length(); i++) shorten(((JSONArray) v).opt(i), limit, path, cut); return; }
        if (!(v instanceof JSONObject)) return;
        JSONObject o = (JSONObject) v;
        JSONArray names = o.names();
        for (int n = 0; names != null && n < names.length(); n++) {
            String k = names.optString(n);
            Object x = o.opt(k);
            String at = path.isEmpty() ? k : path + "." + k;
            if (x instanceof JSONArray && ((JSONArray) x).optJSONObject(0) != null && ((JSONArray) x).length() > limit) {
                JSONArray less = new JSONArray();
                for (int i = 0; i < limit; i++) less.put(((JSONArray) x).opt(i));
                cut.put(at, Math.max(cut.optInt(at), ((JSONArray) x).length()));
                o.put(k, x = less);
            }
            shorten(x, limit, at, cut);
        }
    }

    private static JSONObject summary(Map<String, JSONObject> f) throws JSONException {
        JSONObject issues = f.get(AuditFiles.ISSUES), env = f.get(AuditFiles.ENVIRONMENT), perf = f.get(AuditFiles.PERFORMANCE), err = f.get(AuditFiles.ERRORS);
        JSONObject out = new JSONObject().put("part", "summary").put("package", issues.optString("package")).put("by_severity", issues.opt("by_severity")).put("coverage", issues.opt("coverage"));
        JSONArray top = new JSONArray(), missing = new JSONArray();
        for (JSONObject x : AuditMarkdown.list(issues.optJSONArray("issues"))) {
            if (top.length() == 5) break;
            top.put(AuditFiles.of("id", x.optString("id"), "severity", x.optString("severity"), "confidence", x.optString("confidence"), "status", x.optString("status"), "title", x.optString("title"), "screen", x.optString("screen")));
        }
        out.put("first_issues", top).put("figures", AuditCompare.figures(f));
        if (perf != null) {
            for (JSONObject s : AuditMarkdown.list(perf.optJSONArray("sources"))) if (!s.optBoolean("available")) missing.put(AuditFiles.of("metric", s.optString("metric"), "reason", s.optString("reason")));
            out.put("not_measured", missing).put("limits", perf.opt("limits"));
            if (perf.has("growth")) out.put("growth", perf.opt("growth"));
        }
        if (err != null) out.put("errors", err.opt("counts"));
        if (env != null) for (String k : new String[]{"mode", "scenario", "app", "device", "display", "settings", "network"}) if (env.has(k)) out.put(k, env.opt(k));
        out.put("files", AuditFiles.declared(f.keySet()).getJSONArray("files"));
        return out.put("note", Txt.t("La cobertura es siempre parcial. Un candidato hay que mirarlo en su captura antes de darlo por bueno.", "Coverage is always partial. A candidate has to be looked at on its capture before trusting it."));
    }

    static JSONObject compare(Map<String, JSONObject> before, Map<String, JSONObject> after, String issue) throws Exception {
        if (!before.get(AuditFiles.ISSUES).optString("package").equals(after.get(AuditFiles.ISSUES).optString("package"))) throw new ToolError(Txt.t("Son de apps distintas.", "They are of different apps."));
        JSONObject c = AuditCompare.of(before, after);
        if (issue.isEmpty()) return c;
        for (JSONObject x : AuditMarkdown.list(c.optJSONArray("issues"))) if (x.optString("id").equals(issue))
            return AuditFiles.of("issue", x, "fixed", x.optString("state").equals("resuelta"), "checked", !x.optString("state").matches("sin_.*"), "same_conditions", c.optBoolean("same_conditions"), "environment", c.opt("environment"));
        throw new ToolError(Txt.t("Ninguna de las dos tiene la incidencia ", "Neither of them has the issue ") + issue);
    }
}

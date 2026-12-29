package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;

/**
 * Two audits of the same app, before and after. What no longer shows up is only called solved when the second one went through
 * the same place and could have seen it; and what changed around the app is told apart from what changed in it.
 */
final class AuditCompare {
    static final List<String> STATES = Collections.unmodifiableList(Arrays.asList("nueva", "sigue", "resuelta", "sin_comprobar", "sin_comparar"));
    private static final Set<String> LOOKS = new HashSet<>(Arrays.asList("visual", "accesibilidad"));
    private AuditCompare() { }

    static JSONObject of(Map<String, JSONObject> before, Map<String, JSONObject> after) throws JSONException {
        JSONArray issues = new JSONArray(), figures = new JSONArray(), around = around(before.get(AuditFiles.ENVIRONMENT), after.get(AuditFiles.ENVIRONMENT));
        Map<String, JSONObject> a = byId(before), b = byId(after);
        Map<String, Integer> n = new LinkedHashMap<>();
        for (String s : STATES) n.put(s, 0);
        for (JSONObject x : b.values()) { JSONObject old = a.get(x.optString("id")); add(issues, n, x, old, old != null ? "sigue" : checked(x, before) ? "nueva" : "sin_comparar"); }
        for (JSONObject x : a.values()) if (!b.containsKey(x.optString("id"))) add(issues, n, x, null, checked(x, after) ? "resuelta" : "sin_comprobar");
        int worse = 0;
        for (Object[] m : measures(before, after)) {
            double x = (Double) m[1], y = (Double) m[2];
            if (Double.isNaN(x) && Double.isNaN(y)) continue;
            JSONObject f = AuditFiles.of("metric", m[0], "unit", m[3], "before", x, "after", y);
            double d = y - x;
            String verdict = Double.isNaN(d) ? "sin_datos" : Math.abs(d) < (Double) m[4] || Math.abs(d) < Math.abs(x) * .2 ? "igual" : d > 0 ? "peor" : "mejor";
            if (verdict.equals("peor")) worse++;
            figures.put(f.put("verdict", verdict));
        }
        JSONObject counts = new JSONObject();
        for (Map.Entry<String, Integer> e : n.entrySet()) counts.put(e.getKey(), e.getValue());
        int serious = 0;
        for (JSONObject x : AuditMarkdown.list(issues)) if (x.optString("state").equals("nueva") && x.optString("severity").matches("alta|media")) serious++;
        return new JSONObject().put("schema", 1).put("issues", issues).put("counts", counts).put("figures", figures).put("environment", around)
                .put("same_conditions", around.length() == 0).put("regressions", AuditFiles.of("issues", serious, "performance", worse));
    }
    private static void add(JSONArray out, Map<String, Integer> n, JSONObject x, JSONObject old, String state) throws JSONException {
        n.merge(state, 1, Integer::sum);
        JSONObject o = AuditFiles.of("id", x.optString("id"), "rule", x.optString("rule"), "area", x.optString("area"), "state", state, "severity", x.optString("severity"), "title", x.optString("title"), "screen", x.optString("screen"), "observed", x.optString("observed"));
        if (old != null && !old.optString("severity").equals(x.optString("severity"))) o.put("severity_before", old.optString("severity"));
        out.put(o);
    }
    private static Map<String, JSONObject> byId(Map<String, JSONObject> f) {
        Map<String, JSONObject> m = new LinkedHashMap<>();
        if (f.get(AuditFiles.ISSUES) != null) for (JSONObject x : AuditMarkdown.list(f.get(AuditFiles.ISSUES).optJSONArray("issues"))) m.put(x.optString("id"), x);
        return m;
    }

    /** Whether an audit went through the place of an issue and had the means to see it. When in doubt, no. */
    static boolean checked(JSONObject x, Map<String, JSONObject> f) {
        JSONObject all = f.get(AuditFiles.ISSUES), nav = f.get(AuditFiles.NAVIGATION), perf = f.get(AuditFiles.PERFORMANCE), err = f.get(AuditFiles.ERRORS);
        if (all == null || all.optInt("not_listed") > 0) return false;
        String area = x.optString("area"), rule = x.optString("rule"), screen = ScreenSignature.normalize(x.optString("screen"));
        if (LOOKS.contains(area)) {
            if (screen.isEmpty() || f.get(AuditFiles.ACCESSIBILITY) == null) return false;
            for (JSONObject s : AuditMarkdown.list(f.get(AuditFiles.ACCESSIBILITY).optJSONArray("screens"))) if (s.optString("state").equals("analizada") && ScreenSignature.normalize(s.optString("title")).equals(screen)) return true;
            return false;
        }
        if (area.equals("rendimiento")) {
            if (rule.equals("respuesta_lenta")) return again(x, nav);
            if (perf == null) return false;
            switch (rule) {
                case "arranque_lento": return perf.optJSONArray("startup") != null && perf.optJSONArray("startup").length() > 0;
                case "tirones": return perf.optJSONObject("frames") != null && perf.optJSONObject("frames").optInt("total") >= 120;
                case "memoria_creciente": return perf.optJSONObject("growth") != null && perf.optJSONObject("growth").optString("verdict").matches("crece|estable");
                case "trabajo_en_segundo_plano": case "bloqueo_de_reposo": return perf.optJSONObject("background") != null && perf.optJSONObject("background").optBoolean("measured");
                default: return false;
            }
        }
        if (area.equals("estabilidad")) {
            boolean read = false;
            if (err != null) for (JSONObject s : AuditMarkdown.list(err.optJSONArray("sources"))) read |= s.optBoolean("available");
            return read && again(x, nav);
        }
        return again(x, nav);
    }
    /** The last action that led to it was done again, on a screen with the same name. */
    private static boolean again(JSONObject x, JSONObject nav) {
        if (nav == null) return false;
        List<JSONObject> steps = x.optJSONObject("repro") == null ? new ArrayList<>() : AuditMarkdown.list(x.optJSONObject("repro").optJSONArray("steps"));
        String screen = ScreenSignature.normalize(x.optString("screen"));
        Set<String> ids = new HashSet<>();
        for (JSONObject s : AuditMarkdown.list(nav.optJSONArray("screens"))) if (!screen.isEmpty() && ScreenSignature.normalize(s.optString("title")).equals(screen)) ids.add(s.optString("id"));
        if (!screen.isEmpty() && ids.isEmpty()) return false;
        JSONObject last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last == null || last.optString("control").isEmpty()) return !ids.isEmpty() && last == null;
        for (JSONObject t : AuditMarkdown.list(nav.optJSONArray("timeline")))
            if (t.optString("action").equals(last.optString("action")) && ScreenSignature.normalize(t.optString("control")).equals(ScreenSignature.normalize(last.optString("control")))
                    && !t.optString("outcome").equals("indeterminado") && (ids.isEmpty() || ids.contains(t.optString("from")) || ids.contains(t.optString("to")))) return true;
        return false;
    }

    /** The figures two audits are compared by, of one alone. */
    static JSONArray figures(Map<String, JSONObject> f) {
        JSONArray l = new JSONArray();
        for (Object[] m : measures(f, f)) if (!Double.isNaN((Double) m[1])) l.put(AuditFiles.of("metric", m[0], "value", m[1], "unit", m[3]));
        return l;
    }
    /** Name, before, after, unit and the least change worth telling. */
    private static List<Object[]> measures(Map<String, JSONObject> a, Map<String, JSONObject> b) {
        List<Object[]> l = new ArrayList<>();
        l.add(new Object[]{"arranque_frio", start(a), start(b), "ms", 200.0});
        l.add(new Object[]{"respuesta_mediana", at(a, AuditFiles.NAVIGATION, "transitions", "median_ms"), at(b, AuditFiles.NAVIGATION, "transitions", "median_ms"), "ms", 100.0});
        l.add(new Object[]{"respuesta_p95", at(a, AuditFiles.NAVIGATION, "transitions", "p95_ms"), at(b, AuditFiles.NAVIGATION, "transitions", "p95_ms"), "ms", 200.0});
        l.add(new Object[]{"cpu_media", at(a, AuditFiles.PERFORMANCE, "cpu", "average_percent"), at(b, AuditFiles.PERFORMANCE, "cpu", "average_percent"), "porcentaje", 5.0});
        l.add(new Object[]{"memoria_maxima", at(a, AuditFiles.PERFORMANCE, "memory", "max_kb"), at(b, AuditFiles.PERFORMANCE, "memory", "max_kb"), "kb", 10240.0});
        l.add(new Object[]{"fotogramas_tarde", at(a, AuditFiles.PERFORMANCE, "frames", "janky_percent"), at(b, AuditFiles.PERFORMANCE, "frames", "janky_percent"), "porcentaje", 5.0});
        l.add(new Object[]{"fotograma_p95", at(a, AuditFiles.PERFORMANCE, "frames", "p95_ms"), at(b, AuditFiles.PERFORMANCE, "frames", "p95_ms"), "ms", 4.0});
        return l;
    }
    private static double at(Map<String, JSONObject> f, String file, String part, String key) { JSONObject o = f.get(file), p = o == null ? null : o.optJSONObject(part); return p == null ? Double.NaN : p.optDouble(key, Double.NaN); }
    private static double start(Map<String, JSONObject> f) {
        JSONObject p = f.get(AuditFiles.PERFORMANCE);
        List<Double> t = new ArrayList<>();
        if (p != null) for (JSONObject s : AuditMarkdown.list(p.optJSONArray("startup"))) if (s.optString("kind").equals("frio") && s.has("total_ms")) t.add(s.optDouble("total_ms"));
        Collections.sort(t);
        return t.isEmpty() ? Double.NaN : t.get(t.size() / 2);
    }
    /** What differs around the app. Its own version is not here: that is what is being compared. */
    private static JSONArray around(JSONObject a, JSONObject b) throws JSONException {
        JSONArray l = new JSONArray();
        String[][] keys = {{"device", "model"}, {"device", "release"}, {"display", "width"}, {"display", "height"}, {"display", "density_dpi"}, {"display", "virtual"}, {"settings", "font_scale"}, {"settings", "locale"}, {"settings", "night"}, {"settings", "rtl"},
                {"settings", "animator_scale"}, {"settings", "power_save"}, {"network", "kind"}, {"", "scenario"}, {"", "mode"}};
        for (String[] k : keys) {
            Object x = value(a, k), y = value(b, k);
            if (!String.valueOf(x).equals(String.valueOf(y))) l.put(AuditFiles.of("field", k[1], "before", String.valueOf(x), "after", String.valueOf(y)));
        }
        return l;
    }
    private static Object value(JSONObject o, String[] k) { JSONObject p = o == null || k[0].isEmpty() ? o : o.optJSONObject(k[0]); Object v = p == null ? null : p.opt(k[1]); return v == null || v == JSONObject.NULL ? "?" : v; }

    // ---------- words ----------
    static String state(String s) {
        switch (s) {
            case "nueva": return Txt.t("Nuevas", "New");
            case "sigue": return Txt.t("Siguen", "Still there");
            case "resuelta": return Txt.t("Ya no aparecen", "No longer seen");
            case "sin_comprobar": return Txt.t("Sin comprobar: no se volvió a pasar por ahí", "Not checked: that place was not visited again");
            default: return Txt.t("Sin comparar: antes no se pasó por ahí", "Not compared: that place was not visited before");
        }
    }
    static String verdict(String v) { return v.equals("peor") ? Txt.t("peor", "worse") : v.equals("mejor") ? Txt.t("mejor", "better") : v.equals("igual") ? Txt.t("sin cambio claro", "no clear change") : Txt.t("sin datos en una de las dos", "no data in one of them"); }
    static String metric(String m) {
        switch (m) {
            case "arranque_frio": return Txt.t("Arranque en frío", "Cold start");
            case "respuesta_mediana": return Txt.t("Respuesta habitual", "Usual response");
            case "respuesta_p95": return Txt.t("Respuesta más lenta (95 %)", "Slowest response (95%)");
            case "cpu_media": return Txt.t("CPU media", "Average CPU");
            case "memoria_maxima": return Txt.t("Memoria máxima", "Most memory");
            case "fotogramas_tarde": return Txt.t("Fotogramas tarde", "Late frames");
            default: return Txt.t("Fotograma lento (95 %)", "Slow frame (95%)");
        }
    }
    static String amount(double v, String unit) { return Double.isNaN(v) ? "–" : unit.equals("ms") ? AuditAnalysis.ms(Math.round(v)) : unit.equals("kb") ? String.format(Locale.ROOT, "%.1f MB", v / 1024) : String.format(Locale.ROOT, "%.1f %%", v); }
    static String field(String f) {
        switch (f) {
            case "model": return Txt.t("móvil", "phone"); case "release": return "Android"; case "width": return Txt.t("ancho", "width"); case "height": return Txt.t("alto", "height"); case "density_dpi": return Txt.t("densidad", "density");
            case "virtual": return Txt.t("pantalla virtual", "virtual display"); case "font_scale": return Txt.t("tamaño de letra", "font size"); case "locale": return Txt.t("idioma", "language"); case "night": return Txt.t("tema oscuro", "dark theme");
            case "rtl": return Txt.t("derecha a izquierda", "right to left"); case "animator_scale": return Txt.t("animaciones", "animations"); case "power_save": return Txt.t("ahorro de batería", "battery saver"); case "kind": return Txt.t("red", "network");
            case "scenario": return Txt.t("escenario", "scenario"); default: return Txt.t("modo", "mode");
        }
    }
}

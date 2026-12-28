package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;

/** The part of REPORT.md a full audit adds: what to look at, how to get there and how far the measurements reach. */
final class AuditMarkdown {
    private static final int LISTED = 60;
    private AuditMarkdown() { }

    static String of(Map<String, JSONObject> files) {
        StringBuilder s = new StringBuilder(Txt.t("\n## Auditoría completa\n\n", "\n## Full audit\n\n"));
        JSONObject issues = files.get(AuditFiles.ISSUES);
        if (issues == null) s.append(Txt.t("No se pudo hacer la lista de incidencias.\n", "The list of issues could not be made.\n")); else issues(s, issues);
        performance(s, files.get(AuditFiles.PERFORMANCE));
        stability(s, files.get(AuditFiles.ERRORS));
        environment(s, files.get(AuditFiles.ENVIRONMENT));
        s.append(Txt.t("\nPara verificar un arreglo: repite la misma ruta con la versión nueva y compara las dos auditorías. Una incidencia que ya no aparece solo cuenta como resuelta si se volvió a pasar por su pantalla.\n",
                "\nTo check a fix: repeat the same route with the new version and compare both audits. An issue that no longer shows up only counts as solved if its screen was visited again.\n"));
        return s.toString();
    }

    private static void issues(StringBuilder s, JSONObject o) {
        JSONArray l = o.optJSONArray("issues");
        String many = AuditAnalysis.counted(o);
        s.append(Txt.t("Incidencias: ", "Issues: ")).append(many.isEmpty() ? Txt.t("ninguna", "none") : many).append(Txt.t(". «Comprobado» es lo que Android registra como fallo; «candidato» hay que mirarlo.\n\n", ". “Proven” is what Android records as a failure; “candidate” has to be looked at.\n\n"));
        JSONArray cover = o.optJSONArray("coverage");
        for (int i = 0; cover != null && i < cover.length(); i++) {
            JSONObject c = cover.optJSONObject(i);
            s.append("- ").append(area(c.optString("area"))).append(": ").append(covered(c.optString("state"))).append(" (").append(c.optInt("count")).append(")\n");
        }
        int n = l == null ? 0 : l.length();
        for (int i = 0; i < Math.min(n, LISTED); i++) issue(s, l.optJSONObject(i));
        int more = Math.max(0, n - LISTED) + o.optInt("not_listed");
        if (more > 0) s.append(Txt.t("\n… y ", "\n… and ")).append(more).append(Txt.t(" más en issues.json\n", " more in issues.json\n"));
    }
    private static void issue(StringBuilder s, JSONObject x) {
        s.append("\n### ").append(inline(x.optString("title"))).append(" · ").append(severity(x.optString("severity"))).append("\n\n");
        s.append("`").append(x.optString("id")).append("` · ").append(x.optString("status").equals("comprobado") ? Txt.t("comprobado", "proven") : Txt.t("candidato", "candidate")).append(Txt.t(" · confianza ", " · confidence ")).append(level(x.optString("confidence")));
        if (x.optInt("count") > 1) s.append(" · ×").append(x.optInt("count"));
        s.append('\n');
        if (!x.optString("screen").isEmpty()) s.append(Txt.t("- Pantalla: ", "- Screen: ")).append(inline(x.optString("screen"))).append(x.optString("image").isEmpty() ? "" : " (`" + x.optString("image") + "`)").append('\n');
        s.append(Txt.t("- Observado: ", "- Observed: ")).append(inline(x.optString("observed"))).append('\n');
        if (!x.optString("expected").isEmpty()) s.append(Txt.t("- Esperado: ", "- Expected: ")).append(inline(x.optString("expected"))).append('\n');
        String how = steps(x.optJSONObject("repro"));
        if (!how.isEmpty()) s.append(Txt.t("- Pasos: ", "- Steps: ")).append(how).append('\n');
        String proof = evidence(x);
        if (!proof.isEmpty()) s.append(Txt.t("- Evidencia: ", "- Evidence: ")).append(proof).append('\n');
        if (!x.optString("limits").isEmpty()) s.append(Txt.t("- Límites: ", "- Limits: ")).append(inline(x.optString("limits"))).append('\n');
    }
    /** How to get to an issue again, in one line. */
    static String steps(JSONObject r) {
        if (r == null) return "";
        List<String> l = new ArrayList<>();
        if (r.optString("kind").equals("ruta")) l.add(Txt.t("repetir route.json hasta el paso ", "repeat route.json up to step ") + r.optInt("until_step"));
        List<String> did = new ArrayList<>();
        for (JSONObject x : list(r.optJSONArray("steps"))) did.add(step(x));
        if (!did.isEmpty()) l.add(String.join(" → ", did));
        return String.join("; ", l);
    }
    static String step(JSONObject x) {
        String who = x.optBoolean("hidden") ? Txt.t("un control de una pantalla no incluida", "a control on a screen left out") : !x.optString("control").isEmpty() ? "«" + inline(x.optString("control")) + "»" : x.optString("resource_id");
        switch (x.optString("action")) {
            case "pulsar": return Txt.t("pulsar ", "tap ") + (who.isEmpty() ? Txt.t("un control sin nombre", "an unnamed control") : who);
            case "pulsacion_larga": return Txt.t("mantener pulsado ", "long-press ") + (who.isEmpty() ? Txt.t("un control sin nombre", "an unnamed control") : who);
            case "desplazar": return Txt.t("desplazar", "scroll");
            case "atras": return Txt.t("volver atrás", "go back");
            case "reiniciar": return Txt.t("abrir la app desde el inicio", "open the app from the start");
            default: return Txt.t("cambio sin acción conocida", "change without a known action");
        }
    }
    private static String evidence(JSONObject x) {
        LinkedHashSet<String> l = new LinkedHashSet<>();
        for (JSONObject e : list(x.optJSONArray("evidence"))) {
            String f = e.optString("image").isEmpty() ? e.optString("file") : e.optString("image");
            if (f.isEmpty()) continue;
            l.add("`" + f + "`" + (e.has("clip_ms") ? " (" + InteractionReport.seconds(e.optLong("clip_ms")) + ")" : ""));
        }
        return String.join(", ", l);
    }

    private static void performance(StringBuilder s, JSONObject p) {
        s.append(Txt.t("\n### Rendimiento\n\n", "\n### Performance\n\n"));
        if (p == null) { s.append(Txt.t("Sin datos.\n", "No data.\n")); return; }
        for (String[] f : figures(p)) s.append("- ").append(f[0]).append(": ").append(f[1]).append('\n');
        List<String> no = missing(p);
        if (!no.isEmpty()) s.append(Txt.t("- Sin medir: ", "- Not measured: ")).append(String.join(", ", no)).append('\n');
        s.append(Txt.t("\nFuente, unidad y alcance de cada medida en performance.json. La batería es del móvil entero, no de la app.\n", "\nThe source, unit and scope of each figure are in performance.json. The battery is that of the whole phone, not of the app.\n"));
    }
    /** The figures one looks at first, as name and value. Only those that were measured. */
    static List<String[]> figures(JSONObject p) {
        List<String[]> l = new ArrayList<>();
        for (JSONObject o : list(p.optJSONArray("startup"))) if (o.has("total_ms")) { l.add(new String[]{Txt.t("Arranque ", "Start ") + kind(o.optString("kind")), AuditAnalysis.ms(o.optLong("total_ms"))}); if (l.size() == 2) break; }
        JSONObject c = p.optJSONObject("cpu"), m = p.optJSONObject("memory"), f = p.optJSONObject("frames"), g = p.optJSONObject("growth"), b = p.optJSONObject("battery"), a = p.optJSONObject("background"), w = p.optJSONObject("webview");
        if (c != null && c.has("average_percent")) l.add(new String[]{"CPU", num(c.optDouble("average_percent")) + Txt.t(" % de un núcleo de media", "% of one core on average") + (c.has("max_percent") ? Txt.t(", máximo ", ", at most ") + num(c.optDouble("max_percent")) + " %" : "")});
        if (m != null && m.has("max_kb")) l.add(new String[]{Txt.t("Memoria (PSS)", "Memory (PSS)"), mb(m.optLong("first_kb")) + " → " + mb(m.optLong("last_kb")) + Txt.t(", máximo ", ", at most ") + mb(m.optLong("max_kb"))});
        if (f != null && f.optInt("total") > 0) l.add(new String[]{Txt.t("Fotogramas", "Frames"), f.optInt("total") + (f.has("janky_percent") ? Txt.t(", tarde el ", ", late ") + num(f.optDouble("janky_percent")) + " %" : "") + (f.has("p95_ms") ? Txt.t(", el 95 % en ", ", 95% within ") + num(f.optDouble("p95_ms")) + " ms" : "")});
        if (g != null && !g.optString("verdict").isEmpty()) l.add(new String[]{Txt.t("Memoria al repetir", "Memory when repeating"), growth(g)});
        if (a != null && a.optBoolean("measured")) l.add(new String[]{Txt.t("Fuera de pantalla", "Off screen"), (a.optBoolean("alive") ? Txt.t("sigue viva", "still alive") : Txt.t("proceso cerrado", "process closed")) + (a.has("cpu_percent") ? ", CPU " + num(a.optDouble("cpu_percent")) + " %" : "") + (a.has("services") ? ", " + a.optInt("services") + Txt.t(" servicios", " services") : "") + (a.has("wakelocks") ? ", " + a.optInt("wakelocks") + Txt.t(" bloqueos de reposo", " wake locks") : "")});
        if (b != null && b.has("level_start") && b.has("level_end")) l.add(new String[]{Txt.t("Batería del móvil", "Battery of the phone"), b.optInt("level_start") + " → " + b.optInt("level_end") + " %" + (b.optBoolean("plugged") ? Txt.t(" (enchufado)", " (plugged in)") : "")});
        if (w != null && w.optBoolean("seen")) l.add(new String[]{"WebView", (w.optString("provider") + " " + w.optString("version")).trim() + (w.has("console_errors") ? Txt.t(", errores de consola ", ", console errors ") + w.optInt("console_errors") : "") + (w.has("network_errors") ? Txt.t(", de red ", ", network ") + w.optInt("network_errors") : "")});
        return l;
    }
    static List<String> missing(JSONObject p) {
        List<String> l = new ArrayList<>();
        for (JSONObject x : list(p.optJSONArray("sources"))) if (!x.optBoolean("available")) l.add(metric(x.optString("metric")) + " (" + reason(x.optString("reason")) + ")");
        JSONObject o = p.optJSONObject("overdraw");
        if (o != null && !o.optBoolean("measured")) l.add(Txt.t("sobredibujado", "overdraw") + " (" + reason(o.optString("reason")) + ")");
        return l;
    }
    static String growth(JSONObject g) {
        switch (g.optString("verdict")) {
            case "crece": return Txt.t("crece ", "grows ") + mb(Math.round(g.optDouble("total_kb"))) + Txt.t(" en ", " in ") + g.optInt("rounds") + Txt.t(" vueltas: indicio de fuga, no prueba", " rounds: a sign of a leak, not a proof");
            case "estable": return Txt.t("estable en ", "level over ") + g.optInt("rounds") + Txt.t(" vueltas", " rounds");
            default: return Txt.t("sin vueltas suficientes para saberlo", "not enough rounds to tell");
        }
    }

    private static void stability(StringBuilder s, JSONObject e) {
        s.append(Txt.t("\n### Estabilidad\n\n", "\n### Stability\n\n"));
        if (e == null) { s.append(Txt.t("Sin datos.\n", "No data.\n")); return; }
        List<JSONObject> l = list(e.optJSONArray("events"));
        for (JSONObject x : list(e.optJSONArray("sources"))) if (!x.optBoolean("available")) s.append("- ").append(Txt.t("No se pudo leer ", "Could not be read: ")).append(x.optString("source")).append(" (").append(reason(x.optString("reason"))).append(")\n");
        if (l.isEmpty()) s.append(Txt.t("No se registró ningún error de la app en lo que se pudo leer.\n", "No error of the app was recorded in what could be read.\n"));
        for (int i = 0; i < Math.min(20, l.size()); i++) {
            JSONObject x = l.get(i), after = x.optJSONObject("after");
            s.append("- [").append(InteractionReport.seconds(x.optLong("at_ms"))).append("] ").append(AuditAnalysis.title(x.optString("type"))).append(x.optString("exception").isEmpty() ? "" : ": `" + x.optString("exception") + "`")
                    .append(x.optInt("count") > 1 ? " ×" + x.optInt("count") : "").append(after == null ? "" : Txt.t(" · tras la acción ", " · after action ") + after.optInt("order")).append('\n');
        }
        if (l.size() > 20) s.append(Txt.t("- … y ", "- … and ")).append(l.size() - 20).append(Txt.t(" más en errors.json\n", " more in errors.json\n"));
    }

    private static void environment(StringBuilder s, JSONObject e) {
        if (e == null) return;
        JSONObject a = e.optJSONObject("app"), d = e.optJSONObject("device"), v = e.optJSONObject("display"), t = e.optJSONObject("settings");
        s.append(Txt.t("\n### Entorno\n\n", "\n### Environment\n\n"));
        if (a != null) s.append(Txt.t("- App: versión ", "- App: version ")).append(a.optString("version")).append(" (").append(a.optLong("version_code")).append(")\n");
        if (d != null) s.append(Txt.t("- Móvil: ", "- Phone: ")).append(d.optString("manufacturer")).append(' ').append(d.optString("model")).append(", Android ").append(d.optString("release")).append('\n');
        if (v != null) s.append(Txt.t("- Pantalla: ", "- Display: ")).append(v.optInt("width")).append("×").append(v.optInt("height")).append(", ").append(v.optInt("density_dpi")).append(" dpi").append(v.optBoolean("virtual") ? Txt.t(", virtual", ", virtual") : "").append('\n');
        if (t != null) s.append(Txt.t("- Ajustes: letra ×", "- Settings: font ×")).append(num(t.optDouble("font_scale", 1))).append(t.optBoolean("night") ? Txt.t(", tema oscuro", ", dark theme") : Txt.t(", tema claro", ", light theme")).append(t.optBoolean("rtl") ? Txt.t(", de derecha a izquierda", ", right to left") : "").append(", ").append(t.optString("locale")).append('\n');
    }

    // ---------- words ----------
    private static String inline(String s) { return InteractionReport.inline(s); }
    static List<JSONObject> list(JSONArray a) { List<JSONObject> l = new ArrayList<>(); for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) l.add(a.optJSONObject(i)); return l; }
    private static String num(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, v < 2 ? "%.2f" : "%.1f", v); }
    private static String mb(long kb) { return String.format(Locale.ROOT, "%.1f MB", kb / 1024.0); }
    private static String kind(String k) { return k.equals("caliente") ? Txt.t("en caliente", "hot") : k.equals("templado") ? Txt.t("templado", "warm") : Txt.t("en frío", "cold"); }
    static String severity(String s) { switch (s) { case "alta": return Txt.t("grave", "high"); case "media": return Txt.t("media", "medium"); case "baja": return Txt.t("leve", "low"); default: return Txt.t("a saber", "for information"); } }
    static String level(String s) { switch (s) { case "alta": return Txt.t("alta", "high"); case "media": return Txt.t("media", "medium"); default: return Txt.t("baja", "low"); } }
    static String area(String a) {
        switch (a) {
            case "visual": return Txt.t("Aspecto", "Looks");
            case "accesibilidad": return Txt.t("Accesibilidad", "Accessibility");
            case "interaccion": return Txt.t("Interacción", "Interaction");
            case "rendimiento": return Txt.t("Rendimiento", "Performance");
            case "estabilidad": return Txt.t("Estabilidad", "Stability");
            default: return a;
        }
    }
    static String covered(String s) { return s.equals("medido") ? Txt.t("medido", "measured") : s.equals("parcial") ? Txt.t("cobertura parcial", "partial coverage") : Txt.t("sin datos", "no data"); }
    static String metric(String m) {
        switch (m) {
            case "cpu": return "CPU";
            case "memoria": return Txt.t("memoria", "memory");
            case "fotogramas": return Txt.t("fotogramas", "frames");
            case "arranque": return Txt.t("arranque", "start");
            case "registro": return Txt.t("registro de la app", "log of the app");
            case "cierres": return Txt.t("cierres guardados por Android", "closures kept by Android");
            case "bateria": return Txt.t("batería", "battery");
            case "energia": return Txt.t("energía de la app", "energy of the app");
            case "segundo_plano": return Txt.t("segundo plano", "background");
            case "web": return "WebView";
            case "pantalla": return Txt.t("pantallas y accesibilidad", "screens and accessibility");
            case "interaccion": return Txt.t("acciones y resultados", "actions and results");
            case "contenido_web": return Txt.t("contenido web por dentro", "inside of web content");
            case "sobredibujado": return Txt.t("sobredibujado", "overdraw");
            case "condiciones": return Txt.t("red lenta, giro, letra y otras condiciones", "slow network, rotation, font and other conditions");
            default: return m;
        }
    }
    /** Why something is missing. */
    static String reason(String r) {
        switch (r) {
            case "app_parada": return Txt.t("la app no estaba en marcha", "the app was not running");
            case "sin_permiso": return Txt.t("Android no lo permite", "Android does not allow it");
            case "sin_respuesta": return Txt.t("Android no respondió", "Android did not answer");
            case "sin_contadores": return Txt.t("la app no da esos datos", "the app gives no such data");
            case "sin_registro": return Txt.t("no hay nada guardado", "nothing is kept");
            case "sin_estimacion": return Txt.t("Android no la estimó", "Android made no estimate");
            case "enchufado": return Txt.t("el móvil estaba cargando", "the phone was charging");
            case "exige_ajuste_global": return Txt.t("habría que cambiar un ajuste del móvil", "a setting of the phone would have to change");
            case "la_persona_usa_la_app": return Txt.t("la app seguía en uso", "the app was still in use");
            case "detenida_por_la_persona": return Txt.t("se detuvo antes", "it was stopped before");
            case "sesion_con_error": return Txt.t("la sesión falló", "the session failed");
            case "la_app_no_lo_permite": return Txt.t("la app no permite inspeccionar su contenido web", "the app does not let its web content be inspected");
            case "sin_acceso": return Txt.t("el contenido web no respondió", "the web content did not answer");
            case "depende_de_la_app": return Txt.t("solo si la app abre su contenido web a la inspección", "only if the app opens its web content to inspection");
            case "android_antiguo": return Txt.t("hace falta Android 11 o posterior", "Android 11 or later is needed");
            case "": case "sin_datos": return Txt.t("sin datos", "no data");
            default: return r.replace('_', ' ');
        }
    }
}

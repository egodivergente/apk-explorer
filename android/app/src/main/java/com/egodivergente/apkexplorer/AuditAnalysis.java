package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;

/**
 * Turns what was measured into a list of things to look at: what was seen, what was expected when a rule says so, how bad it
 * would be, how sure it is and how to get there again. Only what Android itself reports as a failure is called proven.
 */
final class AuditAnalysis {
    static final List<String> SEVERITIES = Collections.unmodifiableList(Arrays.asList("alta", "media", "baja", "info"));
    private static final int MAX = 400, STEPS = 20;
    private final Map<String, JSONObject> issues = new LinkedHashMap<>();
    private final JSONArray interactions; private final boolean route; private final Map<String, Integer> stepOf; private final Map<String, String> titles, imageOfState;

    private AuditAnalysis(JSONArray interactions, boolean route, Map<String, Integer> stepOf, Map<String, String> titles, Map<String, String> imageOfState) {
        this.interactions = interactions; this.route = route; this.stepOf = stepOf; this.titles = titles; this.imageOfState = imageOfState;
    }

    /** @param stepOf capture to the step of the run it was taken at  @param files the other files of the audit, by name */
    static JSONObject issues(String pkg, JSONObject log, Map<String, JSONObject> files, Map<String, Integer> stepOf, Map<String, String> titles, boolean route) throws JSONException {
        AuditAnalysis a = new AuditAnalysis(log.getJSONArray("interactions"), route, stepOf, titles, imagesOf(log));
        JSONObject e = files.get(AuditFiles.ERRORS), v = files.get(AuditFiles.ACCESSIBILITY), n = files.get(AuditFiles.NAVIGATION), p = files.get(AuditFiles.PERFORMANCE);
        if (e != null) a.errors(e); if (v != null) a.visual(v); if (n != null) a.navigation(n); if (p != null) a.performance(p);
        List<JSONObject> all = new ArrayList<>(a.issues.values());
        all.sort((x, y) -> { int d = SEVERITIES.indexOf(x.optString("severity")) - SEVERITIES.indexOf(y.optString("severity")); return d != 0 ? d : rank(x) - rank(y); });
        JSONObject by = AuditFiles.of("alta", 0, "media", 0, "baja", 0, "info", 0);
        for (JSONObject x : all) by.put(x.getString("severity"), by.getInt(x.getString("severity")) + 1);
        JSONArray cover = new JSONArray();
        cover.put(state("visual", v == null ? "sin_datos" : count(v, "screens") == 0 ? "sin_datos" : "medido", v == null ? 0 : count(v, "screens")));
        cover.put(state("interaccion", a.interactions.length() == 0 ? "sin_datos" : "parcial", a.interactions.length()));
        cover.put(state("rendimiento", p == null || count(p, "samples") == 0 ? "sin_datos" : "medido", p == null ? 0 : count(p, "samples")));
        boolean logs = false;
        for (int i = 0; e != null && e.optJSONArray("sources") != null && i < e.optJSONArray("sources").length(); i++) logs |= e.optJSONArray("sources").optJSONObject(i).optBoolean("available");
        cover.put(state("estabilidad", logs ? "medido" : "sin_datos", e == null ? 0 : count(e, "events")));
        return AuditFiles.start(pkg).put("issues", new JSONArray(all.size() > MAX ? all.subList(0, MAX) : all)).put("by_severity", by).put("not_listed", Math.max(0, all.size() - MAX)).put("coverage", cover);
    }
    /** "3 graves · 5 medias", only with those there are. */
    static String counted(JSONObject issues) {
        JSONObject by = issues.optJSONObject("by_severity"); List<String> l = new ArrayList<>();
        String[] one = {Txt.t("grave", "high"), Txt.t("media", "medium"), Txt.t("leve", "low"), Txt.t("a saber", "for information")}, many = {Txt.t("graves", "high"), Txt.t("medias", "medium"), Txt.t("leves", "low"), Txt.t("a saber", "for information")};
        for (int i = 0; by != null && i < SEVERITIES.size(); i++) { int n = by.optInt(SEVERITIES.get(i)); if (n > 0) l.add(n + " " + (n == 1 ? one[i] : many[i])); }
        return String.join(" · ", l);
    }
    private static int rank(JSONObject x) { return x.optString("confidence").equals("alta") ? 0 : x.optString("confidence").equals("media") ? 1 : 2; }
    private static int count(JSONObject o, String k) { return o.optJSONArray(k) == null ? 0 : o.optJSONArray(k).length(); }
    private static JSONObject state(String area, String state, int count) { return AuditFiles.of("area", area, "state", state, "count", count); }
    static Map<String, String> imagesOf(JSONObject log) {
        Map<String, String> m = new HashMap<>();
        JSONArray s = log.optJSONArray("states");
        for (int i = 0; s != null && i < s.length(); i++) if (!s.optJSONObject(i).optString("image").isEmpty()) m.put(s.optJSONObject(i).optString("id"), s.optJSONObject(i).optString("image"));
        return m;
    }

    // ---------- one issue ----------
    private JSONObject add(String key, String rule, String area, String severity, String confidence, boolean proven, String image, String observed, String expected, String limits) throws JSONException {
        String id = AuditFiles.id("I-", rule, key);
        JSONObject x = issues.get(id);
        if (x != null) {
            x.put("count", x.getInt("count") + 1);
            // The same thing seen again: the worst of both stays, and the new capture is one more proof.
            if (SEVERITIES.indexOf(severity) < SEVERITIES.indexOf(x.getString("severity"))) x.put("severity", severity);
            if (!image.isEmpty() && !image.equals(x.optString("image")) && x.getJSONArray("evidence").length() < 8) evidence(x, "captura", image);
            return null;
        }
        x = AuditFiles.of("id", id, "rule", rule, "area", area, "severity", severity, "confidence", confidence, "status", proven ? "comprobado" : "candidato", "title", title(rule), "observed", InteractionReport.safe(observed, 300), "count", 1, "evidence", new JSONArray());
        if (!expected.isEmpty()) x.put("expected", expected);
        if (!limits.isEmpty()) x.put("limits", limits);
        if (!image.isEmpty()) {
            x.put("image", image).put("screen", InteractionReport.safe(titles.getOrDefault(image, ""), 80));
            evidence(x, "captura", image);
            if (stepOf.containsKey(image)) { JSONObject r = steps(beforeCapture(image)); if (route) r.put("kind", "ruta").put("file", "route.json").put("until_step", stepOf.get(image)); x.put("repro", r); }
        }
        issues.put(id, x);
        return x;
    }
    private static void evidence(JSONObject x, String kind, String image) throws JSONException { x.getJSONArray("evidence").put(AuditFiles.of("kind", kind, "image", image)); }
    private static void evidenceFile(JSONObject x, String file, String ref) throws JSONException { JSONObject o = AuditFiles.of("kind", "datos", "file", file); if (!ref.isEmpty()) o.put("ref", ref); x.getJSONArray("evidence").put(o); }
    private JSONObject interaction(int order) { for (int i = 0; i < interactions.length(); i++) if (interactions.optJSONObject(i).optInt("order") == order) return interactions.optJSONObject(i); return null; }
    private int beforeCapture(String image) {
        int order = 0;
        for (int i = 0; i < interactions.length(); i++) { JSONObject x = interactions.optJSONObject(i); if (image.equals(imageOfState.get(x.optString("to"))) && !x.optString("to").equals(x.optString("from"))) return x.optInt("order"); }
        return order;
    }
    /** What was done from the last start of the app up to an action, that one included. */
    private JSONObject steps(int order) throws JSONException {
        LinkedList<JSONObject> l = new LinkedList<>();
        for (int i = 0; i < interactions.length(); i++) {
            JSONObject x = interactions.getJSONObject(i);
            if (x.optInt("order") > order) break;
            if (x.optString("action").equals("reiniciar")) l.clear();
            if (Boolean.FALSE.equals(x.opt("performed"))) continue;
            JSONObject c = x.optJSONObject("control"), s = AuditFiles.of("order", x.optInt("order"), "at_ms", x.optLong("at_ms"), "action", x.optString("action"), "origin", x.optString("origin"));
            if (c != null && !c.optString("name").isEmpty()) s.put("control", c.optString("name"));
            if (c != null && !c.optString("resource_id").isEmpty()) s.put("resource_id", c.optString("resource_id"));
            String image = imageOfState.get(x.optString("from"));
            if (image != null) s.put("image", image);
            l.add(s);
            if (l.size() > STEPS) l.removeFirst();
        }
        return AuditFiles.of("kind", "manual", "steps", new JSONArray(l));
    }
    /** Ties an issue to the action it was seen after. */
    private void tie(JSONObject x, int order) throws JSONException {
        JSONObject i = interaction(order);
        if (i == null) return;
        x.put("interaction", order).put("at_ms", i.optLong("at_ms"));
        String from = imageOfState.get(i.optString("from")), to = imageOfState.get(i.optString("to"));
        if (from == null && to == null && x.optString("image").isEmpty()) x.put("unplaced", true);
        for (String s : new String[]{from, to}) if (s != null && !x.getJSONArray("evidence").toString().contains("\"" + s.replace("/", "\\/") + "\"") && !x.getJSONArray("evidence").toString().contains("\"" + s + "\"")) evidence(x, "captura", s);
        JSONObject r = steps(order), v = i.optJSONObject("video");
        if (route && from != null && stepOf.containsKey(from)) r.put("kind", "ruta").put("file", "route.json").put("until_step", stepOf.get(from));
        x.put("repro", r);
        if (v != null) x.getJSONArray("evidence").put(AuditFiles.of("kind", "video", "file", v.optString("file"), "clip_ms", Math.max(0, v.optLong("at_ms"))));
        evidenceFile(x, InteractionReport.FILE, String.valueOf(order));
    }

    // ---------- stability ----------
    private void errors(JSONObject e) throws JSONException {
        JSONArray l = e.getJSONArray("events");
        for (int i = 0; i < l.length(); i++) {
            JSONObject v = l.getJSONObject(i);
            String type = v.getString("type"), severity, thrown = v.optString("exception"), message = v.optString("message");
            boolean proven = false;
            switch (type) {
                case "crash": case "anr": case "fallo_nativo": severity = "alta"; proven = true; break;
                case "sin_memoria": severity = "alta"; proven = true; break;
                case "excepcion": severity = "media"; break;
                case "consola_web": case "red_web": severity = v.optInt("count") > 2 ? "media" : "baja"; break;
                case "proceso_terminado": severity = "baja"; break;
                default: continue;
            }
            String first = v.optJSONArray("frames") == null ? "" : v.optJSONArray("frames").optString(0);
            JSONObject after = v.optJSONObject("after");
            String seen = (thrown.isEmpty() ? message : thrown + (message.isEmpty() ? "" : ": " + message)) + (first.isEmpty() ? "" : Txt.t(" en ", " at ") + first) + (v.optInt("count") > 1 ? " (×" + v.optInt("count") + ")" : "")
                    + (after == null ? "" : Txt.t(". Ocurrió ", ". It happened ") + ms(after.optLong("gap_ms")) + Txt.t(" después de la acción ", " after action ") + after.optInt("order"));
            JSONObject x = add(v.getString("id"), type, "estabilidad", severity, proven ? "alta" : "media", proven, v.optString("image"), seen.trim(), proven ? Txt.t("La app no se cierra ni se bloquea.", "The app neither closes nor freezes.") : "",
                    Txt.t("Va unido a la última acción por tiempo; eso no prueba que la causara.", "It is linked to the last action by time; that does not prove it was the cause."));
            if (x == null) continue;
            if (after != null) tie(x, after.optInt("order"));
            x.put("at_ms", v.optLong("at_ms")).put("count", v.optInt("count", 1));
            evidenceFile(x, AuditFiles.ERRORS, v.getString("id"));
        }
    }

    // ---------- what is seen ----------
    private void visual(JSONObject v) throws JSONException {
        JSONArray screens = v.getJSONArray("screens");
        for (int i = 0; i < screens.length(); i++) {
            JSONObject s = screens.getJSONObject(i); JSONArray l = s.optJSONArray("findings");
            for (int k = 0; l != null && k < l.length(); k++) {
                JSONObject f = l.getJSONObject(k), w = f.getJSONObject("where");
                String rule = f.getString("rule"), id = w.optString("resource_id"), name = w.optString("control"), image = s.getString("image");
                String place = ScreenSignature.normalize(titles.getOrDefault(image, s.optString("title")));
                // The same control on several screens is one issue; colours stand for texts without a name of their own.
                String key = !id.isEmpty() ? id : rule.equals("contraste_bajo") ? place + "|" + f.optString("foreground") + "/" + f.optString("background") : place + "|" + w.optString("class") + "|" + (name.isEmpty() ? w.optString("bounds") : ScreenSignature.normalize(name));
                String who = name.isEmpty() ? id.isEmpty() ? Txt.t("Un control sin nombre", "An unnamed control") : id : "«" + name + "»";
                JSONObject x = add(key, rule, rule.equals("objetivo_pequeno") || rule.equals("sin_etiqueta") || rule.equals("contraste_bajo") || rule.equals("depende_del_color") ? "accesibilidad" : "visual",
                        f.getString("severity"), f.getString("confidence"), false, image, who + ": " + measured(f), expected(rule, f), limits(rule));
                if (x == null) continue;
                x.put("where", w);
                if (f.has("measured")) x.put("measured", f.getDouble("measured")); if (f.has("required")) x.put("required", f.getDouble("required")); if (f.has("unit")) x.put("unit", f.getString("unit"));
                x.getJSONArray("evidence").getJSONObject(0).put("bounds", w.getJSONArray("bounds"));
                evidenceFile(x, AuditFiles.ACCESSIBILITY, "");
            }
        }
    }
    private static String num(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.1f", v); }
    static String ms(long v) { return v < 1000 ? v + " ms" : String.format(Locale.ROOT, "%.1f s", v / 1000.0); }
    private static String measured(JSONObject f) {
        double m = f.optDouble("measured", 0);
        switch (f.optString("rule")) {
            case "objetivo_pequeno": return Txt.t("mide ", "it measures ") + num(m) + Txt.t(" dp en su lado menor", " dp on its short side");
            case "sin_etiqueta": return Txt.t("no tiene texto ni descripción para un lector de pantalla", "it has no text or description for a screen reader");
            case "contraste_bajo": return Txt.t("contraste de ", "contrast of ") + num(m) + ":1 (#" + f.optString("foreground") + Txt.t(" sobre #", " on #") + f.optString("background") + ")";
            case "texto_recortado": return Txt.t("las letras llegan hasta el borde de su caja", "the letters reach the edge of their box");
            case "solapamiento": return Txt.t("comparte ", "it shares ") + num(m) + Txt.t(" % de su caja con otro texto", "% of its box with another text");
            case "desborde": return Txt.t("se sale ", "it goes ") + num(m) + Txt.t(" dp de su sitio", " dp out of its place");
            case "alineacion": return Txt.t("está ", "it is ") + num(m) + Txt.t(" dp fuera de la línea de los demás", " dp out of line with the rest");
            case "margen_incoherente": return Txt.t("deja un hueco de ", "it leaves a gap of ") + num(m) + " dp";
            case "depende_del_color": return Txt.t("lo elegido solo se distingue del resto por el color", "what is chosen only differs from the rest by colour");
            default: return "";
        }
    }
    private static String expected(String rule, JSONObject f) {
        double r = f.optDouble("required", 0);
        switch (rule) {
            case "objetivo_pequeno": return Txt.t("Al menos 48 dp por lado (guía de Android).", "At least 48 dp per side (Android guideline).");
            case "sin_etiqueta": return Txt.t("Un nombre que diga para qué sirve.", "A name that says what it is for.");
            case "contraste_bajo": return Txt.t("Al menos ", "At least ") + num(r) + Txt.t(":1 (WCAG 2, nivel AA).", ":1 (WCAG 2, level AA).");
            case "margen_incoherente": return Txt.t("Los demás huecos miden ", "The other gaps measure ") + num(r) + " dp.";
            case "depende_del_color": return Txt.t("Otra señal además del color.", "Some other sign besides colour.");
            default: return "";
        }
    }
    private static String limits(String rule) {
        switch (rule) {
            case "objetivo_pequeno": return Txt.t("La app puede ampliar la zona táctil sin que se vea desde fuera.", "The app may enlarge the touch area without it being visible from outside.");
            case "contraste_bajo": return Txt.t("Medido en la imagen, con los colores que más destacan en su caja.", "Measured on the image, with the colours that stand out most in its box.");
            case "sin_etiqueta": return "";
            default: return Txt.t("Puede ser intencionado: hay que mirarlo en la captura.", "It may be on purpose: look at it in the capture.");
        }
    }
    static String title(String rule) {
        switch (rule) {
            case "crash": return Txt.t("La app se cerró por un error", "The app crashed");
            case "anr": return Txt.t("La app dejó de responder", "The app stopped responding");
            case "fallo_nativo": return Txt.t("La app se cerró por un fallo nativo", "The app crashed in native code");
            case "sin_memoria": return Txt.t("Android cerró la app por falta de memoria", "Android closed the app for lack of memory");
            case "excepcion": return Txt.t("Excepción registrada sin cierre", "Exception logged without a crash");
            case "proceso_terminado": return Txt.t("El proceso de la app terminó", "The process of the app ended");
            case "consola_web": return Txt.t("Error en el contenido web", "Error in the web content");
            case "red_web": return Txt.t("Fallo de red en el contenido web", "Network failure in the web content");
            case "objetivo_pequeno": return Txt.t("Control difícil de pulsar por su tamaño", "Control hard to press because of its size");
            case "sin_etiqueta": return Txt.t("Control sin nombre", "Control without a name");
            case "contraste_bajo": return Txt.t("Texto con poco contraste", "Text with low contrast");
            case "texto_recortado": return Txt.t("Texto que parece cortado", "Text that looks cut");
            case "solapamiento": return Txt.t("Textos encima de otros", "Texts on top of each other");
            case "desborde": return Txt.t("Elemento que se sale de su sitio", "Element out of its place");
            case "alineacion": return Txt.t("Elemento fuera de línea", "Element out of line");
            case "margen_incoherente": return Txt.t("Separación distinta a la de los demás", "Gap unlike the others");
            case "depende_del_color": return Txt.t("Estado que solo se distingue por el color", "State told only by colour");
            case "sin_respuesta": return Txt.t("Control sin respuesta visible", "Control without a visible response");
            case "sin_salida": return Txt.t("Pantalla de la que no se vio salir", "Screen nobody was seen leaving");
            case "bucle": return Txt.t("Vueltas por las mismas pantallas", "Going round the same screens");
            case "camino_redundante": return Txt.t("Varios controles llevan al mismo sitio", "Several controls lead to the same place");
            case "respuesta_lenta": return Txt.t("Respuesta lenta", "Slow response");
            case "carga_sin_fin": return Txt.t("Carga que no terminó", "Loading that did not end");
            case "texto_de_error": return Txt.t("Apareció un texto que parece un error", "A text that reads like an error appeared");
            case "arranque_lento": return Txt.t("Arranque lento", "Slow start");
            case "tirones": return Txt.t("Movimiento a tirones", "Jerky motion");
            case "memoria_creciente": return Txt.t("La memoria crece al repetir el recorrido", "Memory grows when the run is repeated");
            case "trabajo_en_segundo_plano": return Txt.t("Sigue trabajando después de salir", "It keeps working after leaving");
            case "bloqueo_de_reposo": return Txt.t("Impide que el móvil descanse después de salir", "It keeps the phone awake after leaving");
            default: return rule;
        }
    }

    // ---------- what is done ----------
    private void navigation(JSONObject n) throws JSONException {
        JSONArray l = n.getJSONArray("no_response");
        Map<String, JSONObject> screens = new HashMap<>();
        for (int i = 0; i < n.getJSONArray("screens").length(); i++) screens.put(n.getJSONArray("screens").getJSONObject(i).getString("id"), n.getJSONArray("screens").getJSONObject(i));
        for (int i = 0; i < l.length(); i++) {
            JSONObject s = l.getJSONObject(i);
            int times = s.getInt("times"), good = s.getInt("responded");
            String name = s.optString("control"), id = s.optString("resource_id");
            JSONObject x = add(s.getString("screen") + "|" + (id.isEmpty() && name.isEmpty() ? s.optString("bounds") : id + "|" + ScreenSignature.normalize(name)), "sin_respuesta", "interaccion", times > 1 && good == 0 ? "media" : "baja", times > 1 && good == 0 ? "media" : "baja", false, s.optString("image"),
                    (name.isEmpty() ? id.isEmpty() ? Txt.t("Un control sin nombre", "An unnamed control") : id : "«" + name + "»") + Txt.t(": no se vio ningún cambio en ", ": no change was seen in ") + times + Txt.t(" de ", " of ") + (times + good) + Txt.t(times + good == 1 ? " pulsación" : " pulsaciones", times + good == 1 ? " tap" : " taps"),
                    Txt.t("Algo visible tras pulsarlo.", "Something visible after pressing it."), Txt.t("Puede actuar sin mostrarlo (sonido, guardado, envío).", "It may act without showing it (sound, saving, sending)."));
            if (x == null) continue;
            JSONObject w = new JSONObject(); if (!name.isEmpty()) w.put("control", name); if (!id.isEmpty()) w.put("resource_id", id); if (s.has("bounds")) w.put("bounds", s.get("bounds"));
            x.put("where", w); tie(x, s.getJSONArray("orders").getInt(0)); evidenceFile(x, AuditFiles.NAVIGATION, "");
        }
        for (JSONObject s : screens.values()) if (s.optString("exit_state").equals("sin_respuesta")) {
            JSONObject x = add(s.getString("id"), "sin_salida", "interaccion", "baja", "baja", false, s.optString("image"), Txt.t("Se probaron controles y ninguno llevó a otra pantalla.", "Controls were tried and none led to another screen."), "", Txt.t("Cobertura parcial: puede haber salidas que no se probaron.", "Partial coverage: there may be exits nobody tried."));
            if (x != null) { if (s.optString("image").isEmpty()) x.put("unplaced", true); evidenceFile(x, AuditFiles.NAVIGATION, s.getString("id")); }
        }
        l = n.getJSONArray("loops");
        for (int i = 0; i < l.length(); i++) {
            JSONObject o = l.getJSONObject(i);
            StringBuilder key = new StringBuilder(), who = new StringBuilder();
            for (int k = 0; k < o.getJSONArray("screens").length(); k++) { String id = o.getJSONArray("screens").getString(k); key.append(id); who.append(k == 0 ? "" : " → ").append(screens.containsKey(id) ? screens.get(id).optString("title") : "?"); }
            JSONObject x = add(key.toString(), "bucle", "interaccion", "info", "media", false, o.optString("image"), who + Txt.t(", ", ", ") + o.getInt("times") + Txt.t(" veces seguidas", " times in a row"), "", Txt.t("Lo pudo hacer la persona o el motor a propósito.", "The person or the engine may have done it on purpose."));
            // It names several screens: it only travels when all of them do.
            if (x != null) { x.put("unplaced", true); tie(x, o.getJSONArray("orders").getInt(0)); }
        }
        l = n.getJSONArray("redundant");
        for (int i = 0; i < l.length(); i++) {
            JSONObject o = l.getJSONObject(i); List<String> names = new ArrayList<>();
            for (int k = 0; k < Math.min(4, o.getJSONArray("controls").length()); k++) names.add("«" + o.getJSONArray("controls").getString(k) + "»");
            String to = screens.containsKey(o.getString("to")) ? screens.get(o.getString("to")).optString("title") : "?";
            // Rows of a list that open the same kind of screen are not two ways to one place.
            if (o.getJSONArray("controls").length() > 3) continue;
            JSONObject x = add(o.getString("from") + o.getString("to"), "camino_redundante", "interaccion", "info", "baja", false, o.optString("image"), String.join(", ", names) + Txt.t(" llevan a «", " lead to “") + to + Txt.t("»", "”"), "", Txt.t("Puede ser un atajo útil.", "It may be a useful shortcut."));
            if (x != null) { x.put("unplaced", true); evidenceFile(x, AuditFiles.NAVIGATION, ""); }
        }
        for (int i = 0; i < interactions.length(); i++) {
            JSONObject t = interactions.getJSONObject(i), c = t.optJSONObject("control");
            if (t.optString("action").equals("cambio") || t.optString("action").equals("reiniciar")) continue;
            long r = t.optLong("response_ms", -1);
            String from = imageOfState.getOrDefault(t.optString("from"), ""), name = c == null ? "" : c.optString("name"), key = titleKey(from) + "|" + t.optString("action") + "|" + ScreenSignature.normalize(name) + (c == null ? "" : c.optString("resource_id")), who = name.isEmpty() ? Txt.t("La acción ", "Action ") + t.optInt("order") : "«" + name + "»";
            JSONObject x = null;
            if (r >= 1000) x = add(key, "respuesta_lenta", "rendimiento", r >= 3000 ? "media" : "baja", "media", false, from, who + Txt.t(": ", ": ") + ms(r) + Txt.t(" hasta el primer cambio visto", " until the first change seen"), Txt.t("Menos de 1 s, o una señal de que está trabajando.", "Under 1 s, or a sign that it is working."), Txt.t("Tiempo entre miradas al árbol de la pantalla, no del reloj de la app.", "Time between looks at the tree of the screen, not from the clock of the app."));
            else if (t.optString("outcome").equals("indeterminado") && t.optString("reason").equals("carga")) x = add(key, "carga_sin_fin", "rendimiento", "media", "baja", false, from, who + Txt.t(": seguía cargando a los ", ": it was still loading after ") + ms(t.optLong("observed_ms")), "", Txt.t("Puede depender de la red.", "It may depend on the network."));
            else if (t.optString("outcome").equals("error")) x = add(key, "texto_de_error", "interaccion", "media", "baja", false, from, who + Txt.t(": después se vio un texto que parece un error", ": then a text that reads like an error was seen"), "", Txt.t("Puede ser un aviso correcto.", "It may be a proper warning."));
            if (x != null) tie(x, t.optInt("order"));
        }
    }
    private String titleKey(String image) { return ScreenSignature.normalize(titles.getOrDefault(image, "")); }

    // ---------- speed ----------
    private void performance(JSONObject p) throws JSONException {
        JSONArray s = p.optJSONArray("startup");
        for (int i = 0; s != null && i < s.length(); i++) {
            JSONObject o = s.getJSONObject(i); long t = o.optLong("total_ms", -1); String kind = o.optString("kind");
            long most = kind.equals("caliente") ? 1500 : kind.equals("templado") ? 2000 : 5000;
            if (t < most) continue;
            JSONObject x = add(kind, "arranque_lento", "rendimiento", t >= most * 2 ? "alta" : "media", "alta", false, "", Txt.t("Tardó ", "It took ") + ms(t) + Txt.t(" en mostrar la primera pantalla", " to show the first screen"), Txt.t("Menos de ", "Under ") + ms(most) + Txt.t(" (umbral de Android vitals).", " (Android vitals threshold)."), "");
            if (x != null) { x.put("at_ms", o.optLong("at_ms")).put("measured", t).put("required", most).put("unit", "ms"); evidenceFile(x, AuditFiles.PERFORMANCE, "startup"); }
        }
        JSONObject f = p.optJSONObject("frames");
        if (f != null && f.optInt("total") >= 120 && f.has("janky_percent") && f.optDouble("janky_percent") >= 15) {
            double j = f.getDouble("janky_percent");
            JSONObject x = add("total", "tirones", "rendimiento", j >= 40 ? "media" : "baja", "media", false, "", num(j) + Txt.t(" % de ", "% of ") + f.optInt("total") + Txt.t(" fotogramas llegaron tarde", " frames were late") + (f.has("p95_ms") ? Txt.t("; el 95 % tardó hasta ", "; 95% took up to ") + num(f.getDouble("p95_ms")) + " ms" : ""), "", Txt.t("Medir ya pesa algo, y en la pantalla virtual el ritmo puede variar.", "Measuring has a cost of its own, and the pace may differ on the virtual display."));
            if (x != null) { x.put("measured", j).put("unit", "porcentaje"); evidenceFile(x, AuditFiles.PERFORMANCE, "frames"); }
        }
        JSONObject g = p.optJSONObject("growth");
        if (g != null && g.optString("verdict").equals("crece")) {
            JSONObject x = add("ruta", "memoria_creciente", "rendimiento", "media", "baja", false, "", Txt.t("Sube ", "It goes up ") + num(g.getDouble("total_kb") / 1024) + Txt.t(" MB en ", " MB in ") + g.getInt("rounds") + Txt.t(" vueltas", " rounds"), Txt.t("Se mantiene al repetir el mismo recorrido.", "It stays level when the same run is repeated."), Txt.t("Es un indicio de fuga, no una prueba: también puede ser caché. Se confirma con un volcado de memoria de la app.", "It is a sign of a leak, not a proof: it may also be a cache. A heap dump of the app settles it."));
            if (x != null) { x.put("measured", g.getDouble("total_kb") / 1024).put("unit", "mb"); evidenceFile(x, AuditFiles.PERFORMANCE, "growth"); }
        }
        JSONObject b = p.optJSONObject("background");
        if (b != null && b.optBoolean("measured")) {
            if (b.optDouble("cpu_percent", 0) >= 5) { JSONObject x = add("cpu", "trabajo_en_segundo_plano", "rendimiento", "media", "media", false, "", Txt.t("Usa ", "It uses ") + num(b.getDouble("cpu_percent")) + Txt.t(" % de un núcleo sin estar en pantalla", "% of one core while off screen"), "", Txt.t("Medido poco después de salir: puede estar terminando algo.", "Measured shortly after leaving: it may be finishing something.")); if (x != null) evidenceFile(x, AuditFiles.PERFORMANCE, "background"); }
            if (b.optInt("wakelocks") > 0) { JSONObject x = add("wakelock", "bloqueo_de_reposo", "rendimiento", "media", "media", false, "", b.optInt("wakelocks") + Txt.t(" bloqueos de reposo activos sin estar en pantalla", " wake locks held while off screen"), "", ""); if (x != null) evidenceFile(x, AuditFiles.PERFORMANCE, "background"); }
        }
    }
}

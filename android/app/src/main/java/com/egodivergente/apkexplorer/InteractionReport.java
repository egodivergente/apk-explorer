package com.egodivergente.apkexplorer;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

/**
 * interactions.json once written: what may be in it, what of it leaves the phone and how it reads. Everything that is
 * exported is rebuilt field by field from here; nothing of the original file is copied as it is.
 */
final class InteractionReport {
    static final String FILE = "interactions.json";
    static final int SCHEMA = 1, MAX_INTERACTIONS = 3000, MAX_STATES = 2 * MAX_INTERACTIONS + 2;
    static final String HIDDEN = "[oculto]";

    static final Set<String> ACTIONS = set("pulsar", "pulsacion_larga", "desplazar", "atras", "reiniciar", "cambio");
    static final Set<String> ORIGINS = set("usuario", "motor", "disparador", "desconocido");
    static final Set<String> OUTCOMES = set("navegacion", "dialogo_panel", "seleccion", "contenido", "scroll", "error", "salida_app", "sin_cambio_visible", "indeterminado");
    static final Set<String> REASONS = set("otra_accion", "sin_estado_previo", "carga", "sin_estabilizar", "animacion", "no_visible", "fin_sesion", "no_realizada");
    private static final Set<String> ROLES = set("elemento", "campo", "interruptor", "casilla", "pestana", "boton", "lista", "imagen");
    private static final Set<String> DETAILS = set("ventana_nueva", "ventana_cerrada", "panel_en_la_misma_ventana", "panel_cerrado", "titulo", "seleccion", "textos", "numeros",
            "desplazamiento", "controles", "teclado_abierto", "teclado_cerrado", "texto_de_error", "solo_imagen");
    private static final Set<String> SOURCES = set("eventos_de_la_app", "acciones_del_motor");

    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cf}\\s]+");
    private static final Pattern MONEY = Pattern.compile("[€$£]\\s?\\d[\\d., ]*|\\d[\\d., ]*\\s?([€$£]|(EUR|USD|GBP)\\b)");
    private static final Pattern LONG_NUMBER = Pattern.compile("\\d(?:[ .,-]?\\d){4,}");
    private static final Pattern SECRET = Pattern.compile("(?i)\\b(contrase(ñ|n)a|password|passcode|pin|otp|token|clave|c(ó|o)digo)\\b\\s*[:=]\\s*\\S+");
    private static final Pattern ERROR = Pattern.compile("^error\\b.*|.*\\b(no se (pudo|puede|ha podido|han podido|pudieron)|algo (salio|ha salido|ha ido|fue) mal|ha ocurrido un error|se ha producido un error|sin conexion|intentalo de nuevo|vuelve a intentarlo|something went wrong|an error occurred|failed to|could ?n.?t|could not|unable to|no (internet )?connection|try again)\\b.*");

    private InteractionReport() {}
    private static Set<String> set(String... v) { return new HashSet<>(Arrays.asList(v)); }

    // ---------- text ----------
    /** One line, short, and without what identifies a person or an amount. */
    static String safe(String raw, int max) {
        if (raw == null) return "";
        String s = CONTROL.matcher(raw.length() > 600 ? raw.substring(0, 600) : raw).replaceAll(" ").trim();
        if (s.isEmpty()) return "";
        if (ExportReview.personal(s)) return HIDDEN;
        s = SECRET.matcher(s).replaceAll(HIDDEN);
        s = MONEY.matcher(s).replaceAll("#");
        s = LONG_NUMBER.matcher(s).replaceAll("#");
        return s.length() > max ? s.substring(0, max - 1).trim() + "…" : s;
    }
    /** It reads like an error. That something failed is for whoever reviews it to say. */
    static boolean looksLikeError(String raw) {
        if (raw == null || raw.length() > 160) return false;
        String s = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        return ERROR.matcher(s).matches();
    }

    // ---------- checks ----------
    /** Why the log cannot be trusted, or "" when it can. @param files names of the archive, or null not to look at them */
    static String problem(JSONObject log, Set<String> files) {
        String bad = Txt.t("no es válido", "it is not valid");
        if (log == null || !Integer.valueOf(SCHEMA).equals(log.opt("schema"))) return Txt.t("versión no admitida", "version not supported");
        JSONArray states = log.optJSONArray("states"), list = log.optJSONArray("interactions");
        if (states == null || list == null || states.length() > MAX_STATES || list.length() > MAX_INTERACTIONS) return bad;
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < states.length(); i++) {
            JSONObject s = states.optJSONObject(i);
            if (s == null || !s.optString("id").matches("e[0-9]{1,5}") || !ids.add(s.optString("id"))) return bad;
            for (String k : new String[]{"image", "xml"}) if (files != null && s.has(k) && !files.contains(s.optString(k))) return Txt.t("cita un archivo que falta", "it refers to a missing file");
        }
        int order = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.optJSONObject(i);
            if (x == null || !(x.opt("order") instanceof Integer) || x.optInt("order") <= order || !number(x, "at_ms")) return bad;
            order = x.optInt("order");
            if (!ACTIONS.contains(x.optString("action")) || !ORIGINS.contains(x.optString("origin")) || !OUTCOMES.contains(x.optString("outcome"))) return bad;
            for (String k : new String[]{"from", "to"}) if (!x.isNull(k) && !ids.contains(x.optString(k))) return bad;
            if (x.optString("outcome").equals("indeterminado") != x.has("reason")) return bad;
            if (x.has("reason") && !REASONS.contains(x.optString("reason"))) return bad;
            JSONObject v = x.optJSONObject("video");
            if (v != null && files != null && !files.contains(v.optString("file"))) return Txt.t("cita un archivo que falta", "it refers to a missing file");
        }
        return "";
    }
    private static boolean number(JSONObject o, String k) { return o.opt(k) instanceof Number && o.optLong(k, -1) >= 0; }

    /** Within the size of a JSON file of the archive: first without indentation, then without the texts of the screens. Null if not even so. */
    static byte[] bytes(JSONObject log) throws JSONException {
        byte[] out = log.toString(2).getBytes(StandardCharsets.UTF_8);
        if (out.length > ActionPolicy.MAX_JSON_BYTES) out = log.toString().getBytes(StandardCharsets.UTF_8);
        if (out.length > ActionPolicy.MAX_JSON_BYTES) {
            JSONArray states = log.getJSONArray("states");
            for (int i = 0; i < states.length(); i++) states.getJSONObject(i).remove("texts");
            out = log.put("truncated", "states.texts").toString().getBytes(StandardCharsets.UTF_8);
        }
        return out.length <= ActionPolicy.MAX_JSON_BYTES ? out : null;
    }

    /** How agent.json announces the log. */
    static JSONObject declared(JSONObject log) throws JSONException {
        return new JSONObject().put("file", FILE).put("schema", SCHEMA).put("count", log.getJSONArray("interactions").length());
    }

    // ---------- export ----------
    /**
     * The log as it may leave the phone. A state whose capture was left out says nothing of itself, and neither does what was
     * pressed on it. A state nobody captured keeps its title and the names of its controls, without the rest of its texts,
     * and only when every capture travels: with a partial choice there is no telling whether it belongs to what was left out.
     *
     * @param files source image or video name to its name in the export; what is not here does not travel
     */
    static JSONObject exported(JSONObject log, Map<String, String> files, boolean everything, String pkg) throws JSONException {
        JSONObject out = new JSONObject().put("schema", SCHEMA).put("package", pkg).put("export_reviewed", true);
        JSONObject session = log.optJSONObject("session"), about = new JSONObject();
        if (session != null) {
            for (String k : new String[]{"width", "height", "density_dpi", "app_version_code"}) if (number(session, k)) about.put(k, session.optLong(k));
            for (String k : new String[]{"engine", "revision", "app_version", "font_scale", "orientation", "mode"}) {
                String v = session.optString(k);
                if (!v.isEmpty() && v.matches("[\\w .+()-]{1,64}")) about.put(k, v);
            }
        }
        out.put("session", about).put("coverage", coverage(log.optJSONObject("coverage")));

        Map<String, JSONObject> shown = new HashMap<>();
        Set<String> captured = new HashSet<>();
        JSONArray states = new JSONArray(), from = log.getJSONArray("states");
        for (int i = 0; i < from.length(); i++) {
            JSONObject s = from.getJSONObject(i), t = new JSONObject().put("id", s.getString("id"));
            if (number(s, "at_ms")) t.put("at_ms", s.optLong("at_ms"));
            String image = s.optString("image"), name = files.get(image);
            boolean open = image.isEmpty() ? everything : name != null;
            if (open) {
                if (s.has("title")) t.put("title", safe(s.optString("title"), InteractionLook.TITLE + 20));
                if (number(s, "windows")) t.put("windows", s.optLong("windows"));
                if (name != null) {
                    t.put("image", name);
                    if (s.has("xml") && name.endsWith(".png") && files.containsKey(s.optString("xml"))) t.put("xml", files.get(s.optString("xml")));
                    texts(s, t, "texts", InteractionLook.TEXTS);
                    captured.add(s.getString("id"));
                }
                texts(s, t, "selected", 6);
                shown.put(s.getString("id"), t);
            } else t.put("hidden", true);
            states.put(t);
        }
        out.put("states", states);

        JSONArray list = new JSONArray(), all = log.getJSONArray("interactions");
        for (int i = 0; i < all.length(); i++) {
            JSONObject x = all.getJSONObject(i), y = new JSONObject();
            String a = x.isNull("from") ? "" : x.optString("from"), b = x.isNull("to") ? "" : x.optString("to");
            for (String k : new String[]{"order", "at_ms", "until_ms", "repeat", "response_ms", "observed_ms", "from_age_ms", "added_count", "removed_count"}) if (number(x, k)) y.put(k, x.optLong(k));
            y.put("action", x.getString("action")).put("origin", x.getString("origin")).put("outcome", x.getString("outcome"));
            y.put("origin_basis", x.optString("origin_basis").equals("observado") ? "observado" : "inferido");
            if (x.has("reason")) y.put("reason", x.getString("reason"));
            if (Boolean.FALSE.equals(x.opt("performed"))) y.put("performed", false);
            y.put("from", a.isEmpty() ? JSONObject.NULL : a).put("to", b.isEmpty() ? JSONObject.NULL : b);
            JSONArray changes = new JSONArray(), was = x.optJSONArray("changes");
            for (int j = 0; was != null && j < was.length() && j < 20; j++) if (DETAILS.contains(was.optString(j))) changes.put(was.optString(j));
            y.put("changes", changes);
            boolean open = a.isEmpty() ? everything : shown.containsKey(a);
            for (String k : new String[]{"control", "control_hint"}) {
                JSONObject c = x.optJSONObject(k);
                if (c != null) y.put(k, open ? control(c) : new JSONObject().put("hidden", true));
            }
            if (captured.contains(b)) { texts(x, y, "added", InteractionLook.TEXTS); }
            if (captured.contains(a)) { texts(x, y, "removed", InteractionLook.TEXTS); }
            if (shown.containsKey(b)) texts(x, y, "selected", 6);
            JSONObject v = x.optJSONObject("video");
            String clip = v == null ? null : files.get(v.optString("file"));
            if (clip != null) y.put("video", new JSONObject().put("file", clip).put("at_ms", Math.max(0, v.optLong("at_ms"))).put("approximate", true));
            list.put(y);
        }
        return out.put("interactions", list);
    }

    private static JSONObject coverage(JSONObject c) throws JSONException {
        JSONObject out = new JSONObject().put("complete", false);
        if (c == null) return out;
        if (SOURCES.contains(c.optString("source"))) out.put("source", c.optString("source"));
        for (String k : new String[]{"taps_observed", "changes_without_action", "not_recorded"}) if (number(c, k)) out.put(k, c.optLong(k));
        for (String k : new String[]{"taps_exposed", "resumed"}) if (c.opt(k) instanceof Boolean) out.put(k, c.optBoolean(k));
        return out;
    }

    private static JSONObject control(JSONObject c) throws JSONException {
        JSONObject out = new JSONObject();
        if (ROLES.contains(c.optString("role"))) out.put("role", c.optString("role"));
        if (c.has("name")) out.put("name", safe(c.optString("name"), InteractionLook.NAME));
        String id = InteractionLook.resource(c.optString("resource_id")), cls = c.optString("class");
        if (!id.isEmpty()) out.put("resource_id", id);
        if (cls.matches("[\\w.$]{1,120}")) out.put("class", cls);
        for (String k : new String[]{"enabled", "selected"}) if (c.opt(k) instanceof Boolean) out.put(k, c.optBoolean(k));
        for (String k : new String[]{"bounds", "relative_bounds"}) {
            JSONArray b = c.optJSONArray(k);
            if (b != null && b.length() == 4 && numbers(b)) out.put(k, new JSONArray(b.toString()));
        }
        JSONObject p = c.optJSONObject("point");
        if (p == null) out.put("point", JSONObject.NULL);
        else {
            JSONObject q = new JSONObject();
            for (String k : new String[]{"x", "y", "relative_x", "relative_y"}) if (p.opt(k) instanceof Number) q.put(k, p.get(k));
            out.put("point", q.put("estimated", !Boolean.FALSE.equals(p.opt("estimated"))));
        }
        if (c.optString("basis").equals("seleccion") || c.optString("basis").equals("titulo")) out.put("basis", c.optString("basis"));
        return out;
    }
    private static boolean numbers(JSONArray a) { for (int i = 0; i < a.length(); i++) if (!(a.opt(i) instanceof Number)) return false; return true; }

    private static void texts(JSONObject from, JSONObject to, String key, int max) throws JSONException {
        JSONArray in = from.optJSONArray(key);
        if (in == null) return;
        JSONArray out = new JSONArray();
        for (int i = 0; i < in.length() && i < max; i++) { String s = in.opt(i) instanceof String ? safe(in.optString(i), InteractionLook.NAME) : ""; if (!s.isEmpty()) out.put(s); }
        to.put(key, out);
    }

    // ---------- REPORT.md ----------
    private static final int ROWS = 120, CANDIDATES = 30;

    /** The sequence of actions and what followed each one. Empty when there is no log. */
    static String markdown(JSONObject log) {
        if (log == null || log.optJSONArray("interactions") == null) return "";
        JSONArray list = log.optJSONArray("interactions");
        JSONObject cover = log.optJSONObject("coverage");
        Map<String, JSONObject> states = new HashMap<>();
        JSONArray all = log.optJSONArray("states");
        for (int i = 0; all != null && i < all.length(); i++) if (all.optJSONObject(i) != null) states.put(all.optJSONObject(i).optString("id"), all.optJSONObject(i));
        boolean manual = cover != null && cover.optString("source").equals("eventos_de_la_app");
        StringBuilder s = new StringBuilder(Txt.t("\n## Acciones y resultados\n\n", "\n## Actions and results\n\n"));
        s.append(Txt.t("Qué se hizo y qué se vio después, en orden. El detalle está en interactions.json. La relación es de tiempo: que algo cambie tras una acción no prueba que lo causara, y que no cambie no prueba un fallo.\n\n",
                "What was done and what was seen next, in order. The detail is in interactions.json. The relation is one of time: a change after an action does not prove the action caused it, and no change does not prove a failure.\n\n"));
        if (manual) {
            s.append(Txt.t("Cobertura parcial: solo constan los toques que la app comunica a Android. ", "Partial coverage: only the taps the app reports to Android are here. "));
            if (Boolean.FALSE.equals(cover.opt("taps_exposed"))) s.append(Txt.t("Esta app no comunicó ninguno en esta sesión; los cambios que se vieron figuran como «cambio» de origen desconocido. ", "This app reported none in this session; the changes that were seen appear as “change” of unknown origin. "));
            s.append(Txt.t("El punto exacto del dedo no se conoce: se da el rectángulo del control y su centro, marcado como estimado.\n\n", "The exact point of the finger is not known: the rectangle of the control and its centre, marked as estimated, are given.\n\n"));
        }
        if (cover != null && cover.optLong("not_recorded") > 0) s.append(Txt.t("Acciones que no caben en el registro: ", "Actions that did not fit in the log: ")).append(cover.optLong("not_recorded")).append(".\n\n");
        if (list.length() == 0) return s.append(Txt.t("No hay ninguna acción registrada.\n", "No action was recorded.\n")).toString();
        for (int i = 0; i < Math.min(ROWS, list.length()); i++) if (list.optJSONObject(i) != null) s.append(row(list.optJSONObject(i), states)).append('\n');
        if (list.length() > ROWS) s.append(Txt.t("- … y ", "- … and ")).append(list.length() - ROWS).append(Txt.t(" más en interactions.json\n", " more in interactions.json\n"));

        s.append(Txt.t("\n### Candidatos a revisar\n\n", "\n### Worth a look\n\n"));
        int found = 0;
        StringBuilder more = new StringBuilder();
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.optJSONObject(i);
            String why = x == null ? "" : review(x);
            if (why.isEmpty()) continue;
            if (++found <= CANDIDATES) more.append("- ").append(x.optInt("order")).append(". ").append(what(x)).append(": ").append(why).append('\n');
        }
        if (found == 0) return s.append(Txt.t("Ninguno.\n", "None.\n")).toString();
        s.append(Txt.t("No son fallos probados: hay que mirarlos.\n\n", "They are not proven failures: someone has to look at them.\n\n")).append(more);
        if (found > CANDIDATES) s.append(Txt.t("- … y ", "- … and ")).append(found - CANDIDATES).append(Txt.t(" más\n", " more\n"));
        return s.toString();
    }

    private static String review(JSONObject x) {
        switch (x.optString("outcome")) {
            case "sin_cambio_visible": return Txt.t("no se vio ningún cambio en ", "no change was seen in ") + seconds(x.optLong("observed_ms"));
            case "error": return Txt.t("apareció un texto que parece un error", "a text that reads like an error appeared");
            case "salida_app": return x.optString("action").equals("cambio") ? "" : Txt.t("la app dejó de estar delante", "the app was no longer in front");
            case "indeterminado": return x.optString("reason").equals("carga") ? Txt.t("la carga no terminó en ", "loading did not end in ") + seconds(x.optLong("observed_ms")) : "";
            default: return "";
        }
    }
    private static String row(JSONObject x, Map<String, JSONObject> states) {
        StringBuilder s = new StringBuilder("- ").append(x.optInt("order")).append(". [").append(seconds(x.optLong("at_ms"))).append("] ").append(what(x));
        String from = place(states.get(x.optString("from"))), to = place(states.get(x.optString("to")));
        if (!from.isEmpty()) s.append(Txt.t(" en ", " on ")).append(from);
        s.append(" → ").append(result(x));
        if (!to.isEmpty() && !x.optString("outcome").equals("sin_cambio_visible") && !x.optString("to").equals(x.optString("from"))) s.append(" · ").append(to);
        JSONArray added = x.optJSONArray("added");
        if (added != null && added.length() > 0 && !x.optString("outcome").equals("navegacion")) {
            List<String> some = new ArrayList<>();
            for (int i = 0; i < Math.min(3, added.length()); i++) some.add("«" + inline(added.optString(i)) + "»");
            s.append(Txt.t(" · aparece ", " · shows ")).append(String.join(", ", some));
        }
        if (x.opt("response_ms") instanceof Number) s.append(" · ").append(x.optLong("response_ms")).append(" ms");
        return s.toString();
    }
    private static String place(JSONObject state) {
        if (state == null) return "";
        if (state.optBoolean("hidden")) return Txt.t("una pantalla no incluida", "a screen left out");
        String t = "«" + inline(state.optString("title")) + "»";
        return state.has("image") ? t + " (`" + state.optString("image") + "`)" : t;
    }
    private static String what(JSONObject x) {
        String who;
        switch (x.optString("origin")) {
            case "usuario": who = Txt.t("La persona", "The person"); break;
            case "motor": who = Txt.t("El motor", "The engine"); break;
            case "disparador": who = Txt.t("El disparador", "The trigger"); break;
            default: who = Txt.t("Origen desconocido", "Unknown origin");
        }
        String did;
        switch (x.optString("action")) {
            case "pulsar": did = Txt.t("pulsa", "taps"); break;
            case "pulsacion_larga": did = Txt.t("mantiene pulsado", "long-presses"); break;
            case "desplazar": did = Txt.t("desplaza", "scrolls"); break;
            case "atras": did = Txt.t("va atrás", "goes back"); break;
            case "reiniciar": did = Txt.t("reinicia la app", "restarts the app"); break;
            default: did = Txt.t("cambio sin acción conocida", "change without a known action");
        }
        JSONObject c = x.optJSONObject("control"), hint = x.optJSONObject("control_hint");
        String more = c == null ? "" : " " + control(c, x.optString("action"));
        if (hint != null && !hint.optBoolean("hidden")) more += Txt.t(" (podría ser ", " (it could be ") + control(hint, "pulsar") + ")";
        if (Boolean.FALSE.equals(x.opt("performed"))) more += Txt.t(" (no se llegó a hacer)", " (not carried out)");
        return who + (x.optString("action").equals("cambio") ? ": " : " ") + did + more;
    }
    private static String control(JSONObject c, String action) {
        if (c.optBoolean("hidden")) return Txt.t("un control de una pantalla no incluida", "a control on a screen left out");
        String name = inline(c.optString("name")), id = c.optString("resource_id");
        if (!name.isEmpty()) return "«" + name + "»";
        if (!id.isEmpty()) return "`" + id + "`";
        return action.equals("desplazar") ? "" : Txt.t("un control sin nombre", "an unnamed control");
    }
    private static String result(JSONObject x) {
        switch (x.optString("outcome")) {
            case "navegacion": return Txt.t("cambia de pantalla", "the screen changes");
            case "dialogo_panel": return x.optJSONArray("changes") != null && (x.optJSONArray("changes").toString().contains("cerrad")) ? Txt.t("se cierra un diálogo o panel", "a dialog or panel closes") : Txt.t("aparece un diálogo o panel", "a dialog or panel appears");
            case "seleccion": return Txt.t("cambia la selección", "the selection changes");
            case "contenido": return Txt.t("cambia el contenido", "the content changes");
            case "scroll": return Txt.t("se desplaza el contenido", "the content scrolls");
            case "error": return Txt.t("aparece un texto que parece un error", "a text that reads like an error appears");
            case "salida_app": return Txt.t("la app deja de estar delante", "the app is no longer in front");
            case "sin_cambio_visible": return Txt.t("sin cambio visible en ", "no visible change in ") + seconds(x.optLong("observed_ms"));
            default: return Txt.t("indeterminado: ", "undetermined: ") + reason(x.optString("reason"));
        }
    }
    private static String reason(String code) {
        switch (code) {
            case "otra_accion": return Txt.t("llegó otra acción antes de poder verlo", "another action came before it could be seen");
            case "sin_estado_previo": return Txt.t("no se conoce la pantalla de antes", "the screen before it is not known");
            case "carga": return Txt.t("seguía cargando", "it was still loading");
            case "sin_estabilizar": return Txt.t("la pantalla no paró de cambiar", "the screen kept changing");
            case "animacion": return Txt.t("solo cambia la imagen y hay una animación o un contador", "only the picture changes, with an animation or a counter on screen");
            case "no_visible": return Txt.t("la app estaba tapada", "the app was covered");
            case "no_realizada": return Txt.t("el control no aceptó la acción o ya no era el mismo", "the control did not take the action or was no longer the same");
            default: return Txt.t("terminó la sesión", "the session ended");
        }
    }
    private static String inline(String s) { return s.replace('`', '\'').replace('|', '/').replace('<', '‹').replace('>', '›').replace("[", "(").replace("]", ")"); }
    private static String seconds(long ms) { return String.format(Locale.ROOT, "%.1f s", ms / 1000.0); }
}

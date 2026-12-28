package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;

/** How an audit reads and what is drawn over its captures. Plain Java; positions go from 0 to 1 so they fit any size of the image. */
final class AuditLook {
    static final int HIGH = 0xffff8a80, MEDIUM = 0xffffc857, LOW = 0xff8ab4f8, INFO = 0xffa3a9b4, BOX = 0xff7fd1c1, TEXT = 0xffb9a7ff;
    enum Shape { BOX, DOT, RING, LINE }

    static final class Mark {
        final Shape shape; final float x1, y1, x2, y2; final int color; final float weight;
        /** @param weight width of the line, or for a dot how big it is, from 0 to 1 */
        Mark(Shape shape, double x1, double y1, double x2, double y2, int color, double weight) { this.shape = shape; this.x1 = (float) x1; this.y1 = (float) y1; this.x2 = (float) x2; this.y2 = (float) y2; this.color = color; this.weight = (float) weight; }
    }
    private AuditLook() { }

    static int color(String severity) { return severity.equals("alta") ? HIGH : severity.equals("media") ? MEDIUM : severity.equals("baja") ? LOW : INFO; }

    // ---------- over the capture ----------
    /** The layout: what can be pressed, what is text and what holds the rest. */
    static List<Mark> boxes(String xml, int w, int h) throws Exception {
        List<Mark> l = new ArrayList<>();
        for (int[] b : VisualAudit.boxes(xml)) l.add(new Mark(Shape.BOX, b[0] / (double) w, b[1] / (double) h, b[2] / (double) w, b[3] / (double) h, (b[4] & 1) != 0 ? BOX : (b[4] & 2) != 0 ? TEXT : 0x66ffffff, (b[4] & 3) != 0 ? 1.5 : .75));
        return l;
    }
    static List<Mark> issues(List<JSONObject> issues, String image, String chosen, int w, int h) {
        List<Mark> l = new ArrayList<>();
        for (JSONObject x : issues) {
            JSONArray b = null; boolean mine = x.optString("id").equals(chosen);
            for (JSONObject e : AuditMarkdown.list(x.optJSONArray("evidence"))) if (e.optString("image").equals(image) && e.optJSONArray("bounds") != null) b = e.optJSONArray("bounds");
            if (b == null && x.optString("image").equals(image) && x.optJSONObject("where") != null) b = x.optJSONObject("where").optJSONArray("bounds");
            if (b == null || b.length() != 4) continue;
            l.add(new Mark(Shape.BOX, b.optDouble(0) / w, b.optDouble(1) / h, b.optDouble(2) / w, b.optDouble(3) / h, color(x.optString("severity")), mine ? 4 : 2));
        }
        return l;
    }
    /** Where it was pressed: full when the point is known, a ring in the middle of the control when it is not. */
    static List<Mark> touches(JSONObject screen) {
        List<Mark> l = new ArrayList<>();
        if (screen == null) return l;
        int most = 1;
        List<JSONObject> points = AuditMarkdown.list(screen.optJSONArray("points"));
        for (JSONObject p : points) most = Math.max(most, p.optInt("count"));
        for (JSONObject p : AuditMarkdown.list(screen.optJSONArray("paths"))) l.add(new Mark(Shape.LINE, p.optDouble("x1"), p.optDouble("y1"), p.optDouble("x2"), p.optDouble("y2"), BOX, 3));
        for (JSONObject p : points) l.add(new Mark(p.optBoolean("exact") ? Shape.DOT : Shape.RING, p.optDouble("x"), p.optDouble("y"), 0, 0, heat(p.optInt("count") / (double) most), p.optInt("count") / (double) most));
        return l;
    }
    /** From blue, once, to red, the most pressed. */
    static int heat(double part) {
        double t = Math.max(0, Math.min(1, part));
        int r = (int) (t < .5 ? 80 + 350 * t : 255), g = (int) (t < .5 ? 150 + 100 * t : 200 - 260 * (t - .5)), b = (int) (t < .5 ? 255 - 400 * t : 55 - 20 * (t - .5));
        return 0xff000000 | Math.min(255, r) << 16 | Math.max(0, Math.min(255, g)) << 8 | Math.max(0, b);
    }

    // ---------- lists ----------
    /** Issues under a heading each, by how serious they are or by screen, the most serious first. */
    static LinkedHashMap<String, List<JSONObject>> groups(JSONObject issues, boolean byScreen) {
        LinkedHashMap<String, List<JSONObject>> m = new LinkedHashMap<>();
        List<JSONObject> l = AuditMarkdown.list(issues == null ? null : issues.optJSONArray("issues"));
        l.sort(Comparator.comparingInt(x -> AuditAnalysis.SEVERITIES.indexOf(x.optString("severity"))));
        for (JSONObject x : l) {
            String screen = x.optString("screen"), k = !byScreen ? AuditMarkdown.severity(x.optString("severity")) : !screen.isEmpty() ? screen : x.optString("image").isEmpty() ? Txt.t("Toda la app", "The whole app") : Txt.t("Pantalla sin nombre", "Unnamed screen");
            m.computeIfAbsent(k, z -> new ArrayList<>()).add(x);
        }
        return m;
    }
    static String about(JSONObject x) {
        return AuditMarkdown.area(x.optString("area")) + " · " + (x.optString("status").equals("comprobado") ? Txt.t("comprobado", "proven") : Txt.t("candidato, confianza ", "candidate, confidence ") + AuditMarkdown.level(x.optString("confidence"))) + (x.optInt("count") > 1 ? " · ×" + x.optInt("count") : "");
    }
    /** What a person reads of an issue, as heading and text. */
    static List<String[]> sheet(JSONObject x) {
        List<String[]> l = new ArrayList<>();
        part(l, Txt.t("Observado", "Observed"), x.optString("observed")); part(l, Txt.t("Esperado", "Expected"), x.optString("expected"));
        JSONObject r = x.optJSONObject("repro"); StringBuilder s = new StringBuilder();
        if (r != null) {
            int n = 0;
            for (JSONObject t : AuditMarkdown.list(r.optJSONArray("steps"))) s.append(s.length() == 0 ? "" : "\n").append(++n).append(". ").append(capital(AuditMarkdown.step(t)));
            if (r.optString("kind").equals("ruta")) s.append(s.length() == 0 ? "" : "\n").append(Txt.t("Está en el paso ", "It is at step ")).append(r.optInt("until_step")).append(Txt.t(" del recorrido guardado.", " of the saved run."));
        }
        part(l, Txt.t("Cómo llegar", "How to get there"), s.toString()); part(l, Txt.t("Ten en cuenta", "Keep in mind"), x.optString("limits"));
        return l;
    }
    private static void part(List<String[]> l, String title, String text) { if (!text.isEmpty()) l.add(new String[]{title, text}); }
    static String capital(String s) { return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1); }

    /** One action of the timeline: when and what, then what came of it. */
    static String[] moment(JSONObject t) {
        JSONObject step = AuditFiles.of("action", t.optString("action"), "control", t.optString("control"));
        String out = outcome(t.optString("outcome"), t.optString("reason"));
        long took = t.has("until_ms") ? t.optLong("until_ms") - t.optLong("at_ms") : -1;
        if (took > 0 && !t.optString("outcome").matches("indeterminado|sin_cambio_visible")) out += " · " + AuditAnalysis.ms(took);
        return new String[]{VideoPane.clock(t.optLong("at_ms")) + "  " + capital(AuditMarkdown.step(step)), capital(out)};
    }
    static String outcome(String code, String reason) {
        switch (code) {
            case "navegacion": return Txt.t("cambia de pantalla", "the screen changes");
            case "dialogo_panel": return Txt.t("se abre o se cierra un diálogo o panel", "a dialog or panel opens or closes");
            case "seleccion": return Txt.t("cambia la selección", "the selection changes");
            case "contenido": return Txt.t("cambia el contenido", "the content changes");
            case "scroll": return Txt.t("se desplaza el contenido", "the content scrolls");
            case "error": return Txt.t("aparece un texto que parece un error", "a text that reads like an error appears");
            case "salida_app": return Txt.t("la app deja de estar delante", "the app is no longer in front");
            case "sin_cambio_visible": return Txt.t("sin cambio visible", "no visible change");
            default: return Txt.t("no se pudo saber: ", "it could not be told: ") + InteractionReport.reason(reason);
        }
    }
    static String place(JSONObject s) {
        int v = s.optInt("visits");
        return v + (v == 1 ? Txt.t(" visita", " visit") : Txt.t(" visitas", " visits")) + (s.optLong("stay_ms") > 0 ? " · " + AuditAnalysis.ms(s.optLong("stay_ms")) : "") + " · " + exit(s.optString("exit_state"));
    }
    static String exit(String s) {
        switch (s) {
            case "con_salida": return Txt.t("lleva a otras pantallas", "it leads to other screens");
            case "sin_salida_vista": return Txt.t("no se vio salir de aquí", "nobody was seen leaving");
            case "sin_respuesta": return Txt.t("lo probado no respondió", "what was tried did not answer");
            default: return Txt.t("sin probar", "not tried");
        }
    }
    /** What this phone can measure of the app and what not, with the reason. */
    static String[] able(JSONArray capabilities) {
        List<String> yes = new ArrayList<>(), no = new ArrayList<>();
        for (JSONObject c : AuditMarkdown.list(capabilities)) if (c.optBoolean("available")) yes.add(AuditMarkdown.metric(c.optString("id"))); else no.add(AuditMarkdown.metric(c.optString("id")) + ": " + AuditMarkdown.reason(c.optString("reason")));
        return new String[]{String.join(", ", yes), String.join("\n", no)};
    }
    static String rounds(String text) {
        String t = text == null ? "" : text.trim();
        return t.matches("\\d{1,4}") && Integer.parseInt(t) >= 1 && Integer.parseInt(t) <= AuditRequest.MAX_ROUNDS ? "" : Txt.t("Escribe un número de 1 a ", "Enter a number from 1 to ") + AuditRequest.MAX_ROUNDS + ".";
    }
}

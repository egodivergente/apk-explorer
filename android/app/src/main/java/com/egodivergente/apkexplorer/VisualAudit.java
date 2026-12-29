package com.egodivergente.apkexplorer;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.parsers.*;
import org.json.*;
import org.w3c.dom.*;

/**
 * Looks at one capture with the geometry of its hierarchy and the pixels of its image. Every finding says what was measured
 * and against what, and how sure it is. Whatever cannot be told apart from normal use (a control cut by a list that scrolls,
 * a text on a photograph) is left out or counted as not measured. Plain Java: pixels come through {@link Pixels}.
 */
final class VisualAudit {
    interface Pixels { int width(); int height(); int argb(int x, int y); }
    static final int TOUCH_DP = 48, TOUCH_MIN_DP = 24, PER_SCREEN = 60, MAX_NODES = 4000;
    private static final Pattern DRAWN = Pattern.compile(".*(Image(View|Button)?|Icon|Canvas|SurfaceView|TextureView|VideoView)$");

    static final class Node {
        Node parent; final List<Node> kids = new ArrayList<>();
        int[] r; String text = "", desc = "", cls = "", id = ""; int window, order;
        boolean clickable, scrollable, enabled = true, selected, checked, checkable;
        int w() { return r[2] - r[0]; }
        int h() { return r[3] - r[1]; }
        boolean under(Node p) { for (Node n = parent; n != null; n = n.parent) if (n == p) return true; return false; }
        String shortCls() { return cls.substring(cls.lastIndexOf('.') + 1); }
        String label(int depth) {
            StringBuilder s = new StringBuilder(text.isEmpty() ? desc : text);
            if (depth < 8) for (Node k : kids) { if (s.length() > 80) break; String t = k.label(depth + 1); if (!t.isEmpty()) s.append(s.length() == 0 ? "" : " ").append(t); }
            return s.toString();
        }
        boolean web() { for (Node n = this; n != null; n = n.parent) if (n.cls.endsWith("WebView")) return true; return false; }
        boolean input() { return cls.endsWith("EditText") || cls.contains("AutoComplete"); }
    }
    private static final class Finding { String rule, confidence, severity, unit = ""; Node on, other; double measured = Double.NaN, required = Double.NaN; String fg, bg; }

    private final List<Node> all = new ArrayList<>();
    private final List<Finding> found = new ArrayList<>();
    private final Pixels px; private final double dp; private final int w, h;
    private int measured, unknown;

    private VisualAudit(Pixels px, int w, int h, int densityDpi) { this.px = px; this.w = w; this.h = h; dp = 160.0 / (densityDpi > 0 ? densityDpi : 320); }

    /** @param px the image, or null to work with the geometry only */
    static JSONObject screen(String image, String title, String xml, Pixels px, int w, int h, int densityDpi) throws JSONException {
        JSONObject o = AuditFiles.of("image", image, "title", InteractionReport.safe(title, 80));
        VisualAudit a = new VisualAudit(px, w, h, densityDpi);
        try { a.read(xml); } catch (Exception e) { return AuditFiles.put(o, "state", "sin_analizar", "reason", "jerarquia_ilegible"); }
        if (a.all.isEmpty()) return AuditFiles.put(o, "state", "sin_analizar", "reason", "sin_nodos");
        a.touch(); a.labels(); a.contrast(); a.overlap(); a.overflow(); a.siblings(); a.colourOnly();
        int controls = 0, texts = 0, web = 0;
        for (Node n : a.all) { if (n.clickable) controls++; if (!n.text.isEmpty()) texts++; if (n.web()) web++; }
        JSONArray list = new JSONArray();
        a.found.sort(Comparator.comparingInt(f -> Arrays.asList("alta", "media", "baja", "info").indexOf(f.severity)));
        for (Finding f : a.found) {
            if (list.length() >= PER_SCREEN) break;
            JSONObject x = AuditFiles.of("rule", f.rule, "where", where(f.on), "measured", f.measured, "required", f.required, "confidence", f.confidence, "severity", f.severity, "foreground", f.fg, "background", f.bg);
            if (!f.unit.isEmpty()) x.put("unit", f.unit);
            if (f.other != null) x.put("other", where(f.other));
            list.put(x);
        }
        return AuditFiles.put(o, "state", px == null ? "solo_geometria" : "analizada", "nodes", a.all.size(), "controls", controls, "texts", texts, "web_nodes", web,
                "contrast_measured", a.measured, "contrast_unknown", a.unknown, "findings", list);
    }
    private static JSONObject where(Node n) throws JSONException {
        JSONObject o = new JSONObject().put("bounds", new JSONArray(n.r));
        String l = n.input() ? "" : InteractionReport.safe(n.label(0), 80), id = InteractionLook.resource(n.id);
        if (!l.isEmpty()) o.put("control", l);
        if (!id.isEmpty()) o.put("resource_id", id);
        if (n.cls.matches("[\\w.$]{1,120}")) o.put("class", n.cls);
        return o;
    }

    // ---------- hierarchy ----------
    private void read(String xml) throws Exception {
        if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) throw new IllegalArgumentException("DOCTYPE");
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) { }
        f.setExpandEntityReferences(false);
        walk(f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement(), null);
    }
    private void walk(Element e, Node parent) {
        Node me = parent;
        if (e.getTagName().equals("node") && all.size() < MAX_NODES) {
            int[] r = ScreenTree.bounds(e.getAttribute("bounds"));
            if (r != null && r[2] > r[0] && r[3] > r[1]) {
                Node n = new Node(); n.r = r; n.parent = parent; n.order = all.size();
                n.text = e.getAttribute("text"); n.desc = e.getAttribute("content-desc"); n.cls = e.getAttribute("class"); n.id = e.getAttribute("resource-id");
                n.clickable = is(e, "clickable"); n.scrollable = is(e, "scrollable"); n.selected = is(e, "selected"); n.checked = is(e, "checked"); n.checkable = is(e, "checkable");
                n.enabled = !"false".equals(e.getAttribute("enabled"));
                try { n.window = Integer.parseInt(e.getAttribute("window")); } catch (NumberFormatException x) { n.window = 0; }
                if (parent != null) parent.kids.add(n);
                all.add(n); me = n;
            }
        }
        for (org.w3c.dom.Node k = e.getFirstChild(); k != null; k = k.getNextSibling()) if (k instanceof Element) walk((Element) k, me);
    }
    private static boolean is(Element e, String k) { return "true".equals(e.getAttribute(k)); }

    /** It touches the edge of the screen or of something that scrolls: what is seen may be only a part of it. */
    private boolean cut(Node n) {
        if (n.r[0] <= 0 && n.w() < w || n.r[2] >= w && n.w() < w || n.r[1] <= 0 || n.r[3] >= h) return true;
        for (Node p = n.parent; p != null; p = p.parent) if (p.scrollable && (n.r[1] <= p.r[1] + 1 || n.r[3] >= p.r[3] - 1 || n.r[0] <= p.r[0] && n.w() < p.w() || n.r[2] >= p.r[2] && n.w() < p.w())) return true;
        return false;
    }
    /** Something else is drawn on top of it, in this window or in one above. */
    private boolean covered(Node n) {
        int cx = (n.r[0] + n.r[2]) / 2, cy = (n.r[1] + n.r[3]) / 2;
        for (Node o : all) {
            if (o == n || n.under(o) || o.under(n)) continue;
            boolean above = o.window < n.window || o.window == n.window && o.order > n.order;
            // An empty container covers nothing: only what is drawn or pressed does.
            above &= o.window != n.window || o.clickable || !o.text.isEmpty() || DRAWN.matcher(o.cls).matches();
            if (above && o.r[0] <= cx && cx < o.r[2] && o.r[1] <= cy && cy < o.r[3]) return true;
        }
        return false;
    }
    private Finding add(String rule, Node on, Node other, double measured, double required, String unit, String severity, String confidence) {
        Finding f = new Finding(); f.rule = rule; f.on = on; f.other = other; f.measured = measured; f.required = required; f.unit = unit; f.severity = severity; f.confidence = confidence;
        found.add(f);
        return f;
    }

    // ---------- rules ----------
    private void touch() {
        for (Node n : all) {
            if (!n.clickable || !n.enabled || cut(n) || covered(n)) continue;
            // A control inside another one of the same meaning is pressed through the big one.
            boolean inside = false;
            for (Node p = n.parent; p != null && !inside; p = p.parent) inside = p.clickable && p.label(0).equals(n.label(0));
            // A link within a paragraph follows the text: the guidelines leave it out.
            if (inside || n.web() && n.shortCls().equals("View") && n.h() * dp < 30 && n.w() > n.h() * 3) continue;
            double side = Math.min(n.w(), n.h()) * dp;
            if (side < TOUCH_DP - 0.75) add("objetivo_pequeno", n, null, side, TOUCH_DP, "dp", side < TOUCH_MIN_DP ? "media" : side < 40 ? "baja" : "info", "media");
        }
    }
    private void labels() {
        for (Node n : all) {
            if (!n.clickable || !n.enabled || n.input() || cut(n) || covered(n) || !n.label(0).trim().isEmpty()) continue;
            boolean drawn = DRAWN.matcher(n.cls).matches();
            for (Node k : n.kids) drawn |= DRAWN.matcher(k.cls).matches();
            boolean inside = false;
            for (Node p = n.parent; p != null; p = p.parent) inside |= p.clickable && !p.label(0).trim().isEmpty();
            if (inside || n.w() > w * .9 && n.h() > h * .5) continue;
            add("sin_etiqueta", n, null, Double.NaN, Double.NaN, "", n.checkable || drawn ? "media" : "baja", drawn || n.checkable ? "alta" : "media");
        }
    }

    /** Colours of a rectangle: the one that fills it and the one drawn on it that stands out most. */
    private double[] ink(Node n) {
        int x0 = Math.max(0, n.r[0]), x1 = Math.min(px.width(), n.r[2]), y0 = Math.max(0, n.r[1]), y1 = Math.min(px.height(), n.r[3]);
        if (x1 - x0 < 6 || y1 - y0 < 6) return null;
        int step = Math.max(1, (int) Math.sqrt((x1 - x0) * (double) (y1 - y0) / 24000));
        Map<Integer, long[]> h = new HashMap<>();
        int all = 0;
        for (int y = y0; y < y1; y += step) for (int x = x0; x < x1; x += step) {
            int c = px.argb(x, y), k = (c >> 20 & 15) << 8 | (c >> 12 & 15) << 4 | (c >> 4 & 15);
            long[] s = h.computeIfAbsent(k, z -> new long[4]);
            s[0]++; s[1] += c >> 16 & 255; s[2] += c >> 8 & 255; s[3] += c & 255; all++;
        }
        long[] bg = null;
        for (long[] s : h.values()) if (bg == null || s[0] > bg[0]) bg = s;
        int back = mean(bg), fore = back; double best = 1; long near = 0, inked = 0;
        for (long[] s : h.values()) {
            double c = contrast(mean(s), back);
            if (c < 1.12) near += s[0]; else inked += s[0];
            // Antialiasing leaves many colours with few pixels: only one with some weight can be the ink.
            if (s[0] >= Math.max(3, all * .004) && c > best) { best = c; fore = mean(s); }
        }
        return new double[]{best, fore, back, near / (double) all, inked / (double) all};
    }
    private static int mean(long[] s) { return 0xff000000 | (int) (s[1] / s[0]) << 16 | (int) (s[2] / s[0]) << 8 | (int) (s[3] / s[0]); }
    static double luminance(int c) { return .2126 * linear(c >> 16 & 255) + .7152 * linear(c >> 8 & 255) + .0722 * linear(c & 255); }
    private static double linear(int v) { double s = v / 255.0; return s <= .03928 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4); }
    static double contrast(int a, int b) { double x = luminance(a), y = luminance(b); return (Math.max(x, y) + .05) / (Math.min(x, y) + .05); }
    private static String hex(int c) { return String.format(Locale.ROOT, "%06X", c & 0xffffff); }

    private void contrast() {
        if (px == null) return;
        for (Node n : all) {
            if (n.text.trim().isEmpty() || !n.enabled || !n.kids.isEmpty() || n.input() || n.text.matches("[•●*.]+") || covered(n)) continue;
            double[] i = ink(n);
            // A photograph, a gradient or an empty box: there is no background to compare with.
            if (i == null || i[3] < .5 || i[4] < .004 || i[0] < 1.12) { unknown++; continue; }
            measured++;
            double tall = n.h() * dp;
            // Half of a box that is taller than its line is margin: size can only be told when it is surely large.
            boolean large = tall >= 34 && n.text.length() < 40;
            double need = large ? 3 : 4.5;
            if (i[0] >= need - .1) continue;
            Finding f = add("contraste_bajo", n, null, i[0], need, "ratio", i[0] < 2 ? "alta" : i[0] < 3 ? "media" : "baja", i[3] > .7 ? "media" : "baja");
            f.fg = hex((int) i[1]); f.bg = hex((int) i[2]);
        }
        for (Node n : all) {
            if (n.text.trim().length() < 2 || !n.kids.isEmpty() || n.input() || cut(n) || covered(n) || n.web()) continue;
            double[] i = ink(n);
            if (i == null || i[3] < .5 || i[0] < 1.8) continue;
            double low = edge(n, true, (int) i[2]), high = edge(n, false, (int) i[2]);
            if (Math.max(low, high) >= .06 && Math.min(n.h(), n.w()) * dp >= 8 && !background(n, (int) i[2])) add("texto_recortado", n, null, Math.max(low, high) * 100, Double.NaN, "porcentaje", "media", "baja");
        }
    }
    /** Part of the first or last rows with something drawn on them. */
    private double edge(Node n, boolean bottom, int back) {
        int y0 = bottom ? Math.min(px.height(), n.r[3]) - 1 : Math.max(0, n.r[1]), dir = bottom ? -1 : 1, x0 = Math.max(0, n.r[0]), x1 = Math.min(px.width(), n.r[2]);
        double least = 1;
        for (int k = 0; k < 2; k++) { int on = 0, y = y0 + dir * k; if (y < 0 || y >= px.height()) return 0; for (int x = x0; x < x1; x++) if (contrast(px.argb(x, y), back) > 1.8) on++; least = Math.min(least, on / (double) Math.max(1, x1 - x0)); }
        return least;
    }
    /** The ink goes on beyond the box or fills the whole edge: a line, a chip or a picture, not letters. */
    private boolean background(Node n, int back) { return edge(n, true, back) > .6 || edge(n, false, back) > .6; }

    private void overlap() {
        List<Node> texts = new ArrayList<>();
        for (Node n : all) if (!n.text.trim().isEmpty() && n.kids.isEmpty()) texts.add(n);
        for (int i = 0; i < texts.size(); i++) for (int j = i + 1; j < texts.size(); j++) {
            Node a = texts.get(i), b = texts.get(j);
            if (a.window != b.window || a.text.equals(b.text) || a.web() || b.web()) continue;
            long x = Math.min(a.r[2], b.r[2]) - Math.max(a.r[0], b.r[0]), y = Math.min(a.r[3], b.r[3]) - Math.max(a.r[1], b.r[1]);
            if (x <= 0 || y <= 0) continue;
            double part = x * y / (double) Math.min((long) a.w() * a.h(), (long) b.w() * b.h());
            // A small overlap of boxes is only their margins.
            if (part < .25 || y * dp < 6) continue;
            Boolean drawn = inkIn(a, b);
            if (Boolean.FALSE.equals(drawn)) continue;
            add("solapamiento", b, a, part * 100, 0, "porcentaje", part > .5 ? "media" : "baja", drawn == null ? "baja" : "media");
        }
    }
    /** Whether something is drawn where both boxes meet. Null without the image. */
    private Boolean inkIn(Node a, Node b) {
        if (px == null) return null;
        Node m = new Node(); m.r = new int[]{Math.max(a.r[0], b.r[0]), Math.max(a.r[1], b.r[1]), Math.min(a.r[2], b.r[2]), Math.min(a.r[3], b.r[3])};
        double[] i = ink(m);
        return i != null && i[4] > .02;
    }
    private void overflow() {
        for (Node n : all) {
            if (n.text.trim().isEmpty() && !n.clickable || n.w() >= w * 1.5) continue;
            int out = Math.max(-n.r[0], n.r[2] - w);
            boolean slides = false;
            for (Node p = n.parent; p != null; p = p.parent) slides |= p.scrollable || p.cls.contains("Pager");
            if (!slides && out * dp > 4) add("desborde", n, null, out * dp, 0, "dp", "media", "media");
            Node p = n.parent;
            if (slides || p == null || p.window != n.window || n.web()) continue;
            int beyond = Math.max(Math.max(p.r[0] - n.r[0], n.r[2] - p.r[2]), Math.max(p.r[1] - n.r[1], n.r[3] - p.r[3]));
            if (beyond * dp > 8 && !n.text.trim().isEmpty() && out <= 0) add("desborde", n, p, beyond * dp, 0, "dp", "baja", "baja");
        }
    }
    private static boolean odd(int[] v, int[] who, double least, double most) {
        for (int i = 0; i < v.length; i++) {
            int same = 0, ref = v[i == 0 ? 1 : 0];
            for (int k = 0; k < v.length; k++) if (k != i && v[k] == ref) same++;
            int d = Math.abs(v[i] - ref);
            if (same == v.length - 1 && d >= least && d <= most) { who[0] = i; who[1] = d; return true; }
        }
        return false;
    }
    /** Children of the same kind in a column: one that is out of line, or one gap unlike the rest. */
    private void siblings() {
        for (Node p : all) {
            Map<String, List<Node>> kinds = new LinkedHashMap<>();
            for (Node k : p.kids) kinds.computeIfAbsent(k.cls + "|" + k.clickable, z -> new ArrayList<>()).add(k);
            for (List<Node> l : kinds.values()) {
                if (l.size() < 4 || p.web()) continue;
                boolean column = true;
                for (int i = 1; i < l.size(); i++) column &= l.get(i).r[1] >= l.get(i - 1).r[3] - 1;
                if (!column) continue;
                int[] left = new int[l.size()], gap = new int[l.size() - 1], who = new int[2];
                for (int i = 0; i < left.length; i++) { left[i] = l.get(i).r[0]; if (i > 0) gap[i - 1] = l.get(i).r[1] - l.get(i - 1).r[3]; }
                if (odd(left, who, 1.5 / dp, 12 / dp)) add("alineacion", l.get(who[0]), null, who[1] * dp, 0, "dp", "baja", "media");
                if (l.size() >= 5 && odd(gap, who, 1.5 / dp, 10 / dp)) add("margen_incoherente", l.get(who[0] + 1), l.get(who[0]), gap[who[0]] * dp, gap[who[0] == 0 ? 1 : 0] * dp, "dp", "info", "baja");
            }
        }
    }
    /** What is chosen differs from the rest only by a colour that looks the same in grey. */
    private void colourOnly() {
        if (px == null) return;
        for (Node p : all) {
            Node on = null, off = null; int marked = 0;
            for (Node k : p.kids) { if (!k.clickable && !k.checkable) continue; if (k.selected || k.checked) { on = k; marked++; } else off = k; }
            if (on == null || off == null || marked != 1 || p.kids.size() < 2 || !on.cls.equals(off.cls) || cut(on) || cut(off)) continue;
            if (Math.abs(on.h() - off.h()) > 2) continue;
            double[] a = ink(on), b = ink(off);
            if (a == null || b == null || a[0] < 1.3 || b[0] < 1.3) continue;
            int fa = (int) a[1], fb = (int) b[1], ba = (int) a[2], bb = (int) b[2];
            boolean fore = contrast(fa, fb) < 1.35 && hue(fa, fb) > 60, back = contrast(ba, bb) < 1.2 && hue(ba, bb) > 60;
            if ((fore && contrast(ba, bb) < 1.2 || back && contrast(fa, fb) < 1.35) && Math.abs(a[4] - b[4]) < .06) {
                Finding f = add("depende_del_color", on, off, Math.max(contrast(fa, fb), contrast(ba, bb)), 3, "ratio", "baja", "baja");
                f.fg = hex(fore ? fa : ba); f.bg = hex(fore ? fb : bb);
            }
        }
    }
    private static int hue(int a, int b) { return Math.max(Math.abs((a >> 16 & 255) - (b >> 16 & 255)), Math.max(Math.abs((a >> 8 & 255) - (b >> 8 & 255)), Math.abs((a & 255) - (b & 255)))); }

    // ---------- the file ----------
    static JSONObject file(String pkg, int densityDpi, double fontScale, List<JSONObject> screens) throws JSONException {
        Map<String, Integer> n = new LinkedHashMap<>();
        for (JSONObject s : screens) for (int i = 0; s.optJSONArray("findings") != null && i < s.optJSONArray("findings").length(); i++) n.merge(s.optJSONArray("findings").optJSONObject(i).optString("rule"), 1, Integer::sum);
        JSONArray counts = new JSONArray();
        for (Map.Entry<String, Integer> e : n.entrySet()) counts.put(AuditFiles.of("rule", e.getKey(), "count", e.getValue()));
        return AuditFiles.put(AuditFiles.start(pkg), "density_dpi", densityDpi, "font_scale", fontScale, "screens", new JSONArray(screens), "counts", counts,
                "limits", new JSONArray(Arrays.asList("candidatos_por_revisar", "zona_tactil_ampliada_no_visible", "contraste_estimado_de_la_imagen", "capturas_largas_y_videos_sin_analizar", "sin_lector_de_pantalla")));
    }

    // ---------- viewing ----------
    /** Bounds of every node for the viewer, outer ones first, with 1 when it is pressed, 2 when it has text and 4 when it scrolls. */
    static List<int[]> boxes(String xml) throws Exception {
        VisualAudit a = new VisualAudit(null, 0, 0, 0);
        a.read(xml);
        List<int[]> l = new ArrayList<>();
        for (Node n : a.all) l.add(new int[]{n.r[0], n.r[1], n.r[2], n.r[3], (n.clickable ? 1 : 0) | (n.text.trim().isEmpty() ? 0 : 2) | (n.scrollable ? 4 : 0)});
        return l;
    }
    static final double[][] PROTAN = {{.152286, 1.052583, -.204868}, {.114503, .786281, .099216}, {-.003882, -.048116, 1.051998}},
            DEUTAN = {{.367322, .860646, -.227968}, {.280085, .672501, .047413}, {-.01182, .04294, .968881}},
            TRITAN = {{1.255528, -.076749, -.178779}, {-.078411, .930809, .147602}, {.004733, .691367, .3039}};
    /** 4x5 matrix for the viewer; the picture itself is never changed. Kinds: 0 none, 1 protanopia, 2 deuteranopia, 3 tritanopia, 4 grey. */
    static float[] vision(int kind) {
        double[][] m = kind == 1 ? PROTAN : kind == 2 ? DEUTAN : kind == 3 ? TRITAN : kind == 4 ? new double[][]{{.2126, .7152, .0722}, {.2126, .7152, .0722}, {.2126, .7152, .0722}} : new double[][]{{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
        float[] f = new float[20];
        for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) f[r * 5 + c] = (float) m[r][c];
        f[18] = 1;
        return f;
    }
}

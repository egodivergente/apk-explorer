package com.egodivergente.apkexplorer;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * What an agent reads next to a screenshot: the controls and texts of a capture's hierarchy (the .xml the engine stores),
 * with their bounds in pixels and their size in dp. Masked fields stay masked. Plain Java, tested on the JVM.
 */
final class ScreenTree {
    private static final Pattern BOUNDS = Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

    private ScreenTree() { }

    static JSONObject summary(String xml, int densityDpi, int limit) throws Exception {
        // The engine never writes a DOCTYPE; refusing it here does not depend on what the platform parser supports.
        if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) throw new IllegalArgumentException("DOCTYPE not allowed");
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) { }
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        Element root = b.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        double scale = 160.0 / (densityDpi > 0 ? densityDpi : 320);
        JSONArray controls = new JSONArray(), texts = new JSONArray();
        int[] count = new int[1];
        boolean[] truncated = new boolean[1];
        walk(root, controls, texts, scale, limit, count, truncated, false);
        return new JSONObject().put("density_dpi", densityDpi).put("nodes", count[0]).put("controls", controls).put("texts", texts)
                .put("truncated", truncated[0]);
    }

    private static void walk(Element e, JSONArray controls, JSONArray texts, double scale, int limit, int[] count, boolean[] truncated,
                             boolean insideControl) throws JSONException {
        boolean control = false;
        if ("node".equals(e.getTagName())) {
            count[0]++;
            int[] r = bounds(e.getAttribute("bounds"));
            boolean clickable = "true".equals(e.getAttribute("clickable"));
            String text = e.getAttribute("text"), desc = e.getAttribute("content-desc");
            if (clickable || "true".equals(e.getAttribute("scrollable"))) {
                control = clickable;
                if (controls.length() + texts.length() >= limit) truncated[0] = true;
                else {
                    String label = clickable ? label(e, 0).trim() : first(text, desc);
                    JSONObject c = new JSONObject().put("label", label).put("class", shortClass(e.getAttribute("class")));
                    String id = e.getAttribute("resource-id");
                    if (!id.isEmpty()) c.put("id", id);
                    if (!clickable) c.put("scrollable", true);
                    if (!desc.isEmpty() && !desc.equals(label)) c.put("description", desc);
                    if ("false".equals(e.getAttribute("enabled"))) c.put("enabled", false);
                    if ("true".equals(e.getAttribute("selected"))) c.put("selected", true);
                    if ("true".equals(e.getAttribute("checked"))) c.put("checked", true);
                    if ("true".equals(e.getAttribute("checkable"))) c.put("checkable", true);
                    window(c, e);
                    place(c, r, scale);
                    controls.put(c);
                }
            } else if (!insideControl && !(text.isEmpty() && desc.isEmpty())) {
                if (controls.length() + texts.length() >= limit) truncated[0] = true;
                else {
                    JSONObject t = new JSONObject().put("text", first(text, desc));
                    if (!text.isEmpty() && !desc.isEmpty() && !desc.equals(text)) t.put("description", desc);
                    window(t, e);
                    place(t, r, scale);
                    texts.put(t);
                }
            }
        }
        NodeList kids = e.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k instanceof Element) walk((Element) k, controls, texts, scale, limit, count, truncated, insideControl || control);
        }
    }

    private static void window(JSONObject o, Element e) throws JSONException {
        String w = e.getAttribute("window");
        if (w.matches("[1-9][0-9]{0,3}")) o.put("window", Integer.parseInt(w));
    }

    private static void place(JSONObject o, int[] r, double scale) throws JSONException {
        if (r == null) return;
        o.put("bounds", new JSONArray(r));
        o.put("size_dp", new JSONArray(new int[]{(int) Math.round((r[2] - r[0]) * scale), (int) Math.round((r[3] - r[1]) * scale)}));
    }

    /** Same idea as the engine's labels: the control's own text and description, then its children's, depth-limited. */
    private static String label(Element e, int depth) {
        if (depth > 12) return "";
        StringBuilder s = new StringBuilder();
        String text = e.getAttribute("text"), desc = e.getAttribute("content-desc");
        if (!text.isEmpty()) s.append(text).append(' ');
        if (!desc.isEmpty() && !desc.equals(text)) s.append(desc).append(' ');
        NodeList kids = e.getChildNodes();
        for (int i = 0; i < kids.getLength() && s.length() < 200; i++)
            if (kids.item(i) instanceof Element) s.append(label((Element) kids.item(i), depth + 1)).append(' ');
        return s.toString().replaceAll("\\s+", " ");
    }

    private static String first(String a, String b) { return a.isEmpty() ? b : a; }

    private static String shortClass(String cls) {
        int dot = cls.lastIndexOf('.');
        return dot < 0 ? cls : cls.substring(dot + 1);
    }

    static int[] bounds(String s) {
        Matcher m = BOUNDS.matcher(s == null ? "" : s);
        if (!m.matches()) return null;
        return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))};
    }
}

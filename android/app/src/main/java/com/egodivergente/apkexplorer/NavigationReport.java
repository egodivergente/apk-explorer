package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;

/**
 * The map of what was done: screens, what leads from one to another, where it was pressed and what did not answer. It only
 * tells what was seen in this session: what nobody pressed is not a dead end, and an exit never tried is not a missing exit.
 */
final class NavigationReport {
    private NavigationReport() { }
    /** The one path of a finger the engine knows for certain: the drag it makes itself when repeating a run, in its 720x1600 frame. */
    static final double[] ENGINE_DRAG = {.5, 1250 / 1600.0, .5, 450 / 1600.0};
    static final int ENGINE_DRAG_MS = 350, LOOP_TIMES = 3;

    private static final class Place {
        String id, title = "", image = ""; int visits, entries, exits, tried, changed; long stay;
        final Map<String, double[]> points = new LinkedHashMap<>(); final Map<String, JSONObject> pointInfo = new HashMap<>();
        final JSONArray paths = new JSONArray();
    }
    private static final class Edge { String from, to, image = "", toImage = "", action, control = "", id = "", outcome; int count, timed; long ms; final JSONArray orders = new JSONArray(); }

    static JSONObject of(JSONObject log, String pkg, int width, int height, int pending) throws JSONException {
        JSONArray states = log.getJSONArray("states"), list = log.getJSONArray("interactions");
        Map<String, Place> places = new LinkedHashMap<>(), byState = new HashMap<>();
        Map<String, String> images = new HashMap<>();
        for (int i = 0; i < states.length(); i++) {
            JSONObject s = states.getJSONObject(i);
            String title = s.optString("title"), n = ScreenSignature.normalize(title), key = n.isEmpty() ? s.getString("id") : n + "|" + Math.min(2, s.optInt("windows", 1));
            Place p = places.get(key);
            if (p == null) { p = new Place(); p.id = AuditFiles.id("S-", n.isEmpty() ? "?" + i : key); p.title = title; places.put(key, p); }
            String image = s.optString("image");
            if (p.image.isEmpty()) p.image = image;
            if (!image.isEmpty()) images.put(s.getString("id"), image);
            byState.put(s.getString("id"), p);
        }
        Map<String, Edge> edges = new LinkedHashMap<>();
        Map<String, JSONObject> silent = new LinkedHashMap<>();
        Map<String, Set<String>> ways = new LinkedHashMap<>();
        List<Object[]> trail = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        JSONArray timeline = new JSONArray();
        int animated = 0, unsettled = 0, loading = 0; long entered = 0; Place at = null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.getJSONObject(i);
            String from = x.isNull("from") ? "" : x.optString("from"), to = x.isNull("to") ? "" : x.optString("to"), action = x.optString("action"), outcome = x.optString("outcome");
            Place a = byState.get(from), b = byState.get(to);
            JSONObject c = x.optJSONObject("control");
            String name = c == null ? "" : c.optString("name"), id = c == null ? "" : c.optString("resource_id");
            int order = x.getInt("order");
            JSONObject t = AuditFiles.of("order", order, "at_ms", x.optLong("at_ms"), "action", action, "origin", x.optString("origin"), "outcome", outcome);
            if (x.has("until_ms")) t.put("until_ms", x.optLong("until_ms"));
            if (a != null) t.put("from", a.id); if (b != null) t.put("to", b.id);
            if (x.has("reason")) t.put("reason", x.optString("reason"));
            if (images.containsKey(from)) t.put("image", images.get(from));
            if (images.containsKey(to)) t.put("to_image", images.get(to));
            if (!name.isEmpty()) t.put("control", name);
            JSONObject v = x.optJSONObject("video");
            if (v != null) t.put("video", v.optString("file")).put("video_at_ms", Math.max(0, v.optLong("at_ms")));
            timeline.put(t);
            if (x.optString("reason").equals("animacion")) animated++; else if (x.optString("reason").equals("sin_estabilizar")) unsettled++; else if (x.optString("reason").equals("carga")) loading++;
            if (x.opt("response_ms") instanceof Number && !action.equals("cambio")) times.add(x.optLong("response_ms"));
            if (at == null && a != null) { at = a; a.visits++; entered = x.optLong("at_ms"); }
            boolean moved = b != null && a != null && a != b;
            if (a != null && !action.equals("cambio") && !Boolean.FALSE.equals(x.opt("performed")) && !action.equals("reiniciar") && !action.equals("desplazar")) {
                a.tried++;
                if (!outcome.equals("sin_cambio_visible") && !outcome.equals("indeterminado")) a.changed++;
            }
            if (moved) {
                a.exits++; b.entries++; b.visits++; a.stay += Math.max(0, x.optLong("at_ms") - (at == a ? entered : x.optLong("at_ms"))); at = b; entered = x.optLong("until_ms", x.optLong("at_ms"));
                trail.add(new Object[]{a, b, order});
            }
            if (a != null && c != null) spot(a, x, c);
            if (a != null && action.equals("desplazar") && x.optString("origin").equals("motor") && a.paths.length() < 200)
                a.paths.put(AuditFiles.of("order", order, "x1", ENGINE_DRAG[0], "y1", ENGINE_DRAG[1], "x2", ENGINE_DRAG[2], "y2", ENGINE_DRAG[3], "ms", ENGINE_DRAG_MS, "exact", true));
            if (a != null && b != null && !outcome.equals("indeterminado")) {
                String key = a.id + "|" + b.id + "|" + action + "|" + id + "|" + ScreenSignature.normalize(name) + "|" + outcome;
                Edge e = edges.get(key);
                if (e == null) { e = new Edge(); e.from = a.id; e.to = b.id; e.action = action; e.control = name; e.id = id; e.outcome = outcome; e.image = images.getOrDefault(from, ""); e.toImage = images.getOrDefault(to, ""); edges.put(key, e); }
                e.count++;
                if (x.opt("response_ms") instanceof Number) { e.timed++; e.ms += x.optLong("response_ms"); }
                if (e.orders.length() < 40) e.orders.put(order);
                if (moved && action.equals("pulsar") && !name.isEmpty()) ways.computeIfAbsent(a.id + "|" + b.id + "|" + images.getOrDefault(from, ""), z -> new LinkedHashSet<>()).add(name);
            }
            if (a != null && c != null && action.startsWith("puls") && !Boolean.FALSE.equals(c.opt("enabled")) && !Boolean.FALSE.equals(x.opt("performed"))) {
                String key = a.id + "|" + (id.isEmpty() && name.isEmpty() ? c.optString("bounds") : id + "|" + ScreenSignature.normalize(name));
                JSONObject s = silent.get(key);
                if (s == null) { s = AuditFiles.of("screen", a.id, "control", name, "times", 0, "responded", 0, "orders", new JSONArray()); if (!id.isEmpty()) s.put("resource_id", id); if (c.has("bounds")) s.put("bounds", c.get("bounds")); silent.put(key, s); }
                if (images.containsKey(from) && !s.has("image")) s.put("image", images.get(from));
                if (outcome.equals("sin_cambio_visible")) { s.put("times", s.getInt("times") + 1); if (s.getJSONArray("orders").length() < 40) s.getJSONArray("orders").put(order); }
                // Pressing what is already chosen changes nothing, and that is right.
                else if (!outcome.equals("indeterminado")) s.put("responded", s.getInt("responded") + 1);
                if (outcome.equals("sin_cambio_visible") && Boolean.TRUE.equals(c.opt("selected"))) s.put("chosen", true);
            }
        }
        JSONArray screens = new JSONArray(), all = new JSONArray(), quiet = new JSONArray(), extra = new JSONArray();
        Map<String, String> imageOf = new HashMap<>();
        for (Place p : places.values()) {
            imageOf.put(p.id, p.image);
            JSONArray points = new JSONArray();
            for (Map.Entry<String, double[]> e : p.points.entrySet()) { if (points.length() >= 400) break; double[] q = e.getValue(); points.put(AuditFiles.put(p.pointInfo.get(e.getKey()), "x", q[0], "y", q[1], "count", (int) q[2], "no_change", (int) q[3])); }
            String exit = p.exits > 0 ? "con_salida" : p.tried == 0 ? "sin_probar" : p.changed > 0 ? "sin_salida_vista" : p.entries > 0 && p.tried >= 2 ? "sin_respuesta" : "sin_probar";
            JSONObject o = AuditFiles.of("id", p.id, "title", p.title, "visits", p.visits, "entries", p.entries, "exits", p.exits, "exit_state", exit, "stay_ms", p.stay, "width", width, "height", height, "points", points, "paths", p.paths);
            if (!p.image.isEmpty()) o.put("image", p.image);
            screens.put(o);
        }
        for (Edge e : edges.values()) {
            JSONObject o = AuditFiles.of("from", e.from, "to", e.to, "action", e.action, "control", e.control, "outcome", e.outcome, "count", e.count, "orders", e.orders);
            if (!e.id.isEmpty()) o.put("resource_id", e.id); if (e.timed > 0) o.put("response_ms_avg", e.ms / e.timed);
            if (!e.image.isEmpty()) o.put("image", e.image); if (!e.toImage.isEmpty()) o.put("to_image", e.toImage);
            if (all.length() < 6000) all.put(o);
        }
        for (JSONObject s : silent.values()) if (s.getInt("times") > 0 && !s.has("chosen") && quiet.length() < 400) quiet.put(s.put("state", s.getInt("responded") > 0 ? "a_veces" : s.getInt("times") > 1 ? "repetido" : "una_vez"));
        for (Map.Entry<String, Set<String>> e : ways.entrySet()) {
            if (e.getValue().size() < 2 || extra.length() >= 200) continue;
            String[] k = e.getKey().split("\\|", -1);
            JSONObject o = AuditFiles.of("from", k[0], "to", k[1], "controls", new JSONArray(new ArrayList<>(e.getValue()).subList(0, Math.min(12, e.getValue().size()))));
            if (!k[2].isEmpty()) o.put("image", k[2]);
            extra.put(o);
        }
        Collections.sort(times);
        JSONObject cover = log.optJSONObject("coverage"), moves = AuditFiles.of("measured", times.size(), "animated", animated, "unsettled", unsettled, "loading", loading);
        if (!times.isEmpty()) AuditFiles.put(moves, "median_ms", times.get(times.size() / 2), "p95_ms", times.get(Math.min(times.size() - 1, (int) Math.ceil(times.size() * .95) - 1)), "max_ms", times.get(times.size() - 1));
        JSONObject about = AuditFiles.of("complete", false, "source", cover == null ? "acciones_del_motor" : cover.optString("source"), "pending_actions", pending < 0 ? null : (Object) pending);
        if (cover != null && cover.has("taps_exposed")) about.put("taps_exposed", cover.optBoolean("taps_exposed"));
        return AuditFiles.start(pkg).put("coverage", about).put("screens", screens).put("edges", all).put("loops", withStalls(loops(trail, imageOf), list, byState)).put("redundant", extra).put("no_response", quiet).put("timeline", timeline).put("transitions", moves);
    }
    private static void spot(Place a, JSONObject x, JSONObject c) throws JSONException {
        JSONObject p = c.optJSONObject("point");
        if (p == null || !(p.opt("relative_x") instanceof Number) || x.optString("action").equals("desplazar")) return;
        double px = p.optDouble("relative_x"), py = p.optDouble("relative_y");
        String key = Math.round(px * 100) + "," + Math.round(py * 100) + x.optString("action");
        double[] q = a.points.get(key);
        if (q == null) {
            a.points.put(key, q = new double[]{px, py, 0, 0});
            boolean exact = Boolean.FALSE.equals(p.opt("estimated"));
            JSONObject o = AuditFiles.of("exact", exact, "basis", exact ? "coordenada_registrada" : "centro_del_control", "action", x.optString("action"));
            JSONArray b = c.optJSONArray("relative_bounds"); if (b != null && b.length() == 4) o.put("bounds", b);
            a.pointInfo.put(key, o);
        }
        q[2]++; if (x.optString("outcome").equals("sin_cambio_visible")) q[3]++;
    }
    // Recovery can loop without ever producing a transition. Compare the raw
    // state IDs, not titles shared by different views. Keep one entry per run.
    private static JSONArray withStalls(JSONArray out, JSONArray list, Map<String, Place> states) throws JSONException {
        String last = "";
        int count = 0;
        JSONArray orders = new JSONArray();
        for (int i = 0; i <= list.length() && out.length() < 200; i++) {
            JSONObject x = list.optJSONObject(i);
            String id = x == null ? "" : x.optString("from");
            boolean stalled = x != null && !id.isEmpty() && states.containsKey(id) && id.equals(x.optString("to"))
                    && x.optBoolean("performed", true) && "motor".equals(x.optString("origin"))
                    && "sin_cambio_visible".equals(x.optString("outcome"))
                    && ("atras".equals(x.optString("action")) || "reiniciar".equals(x.optString("action")));
            if (!stalled || !last.equals(id)) {
                if (count >= LOOP_TIMES) {
                    Place place = states.get(last);
                    JSONObject loop = AuditFiles.of("screens", new JSONArray().put(place.id), "times", count, "orders", orders);
                    if (!place.image.isEmpty()) loop.put("image", place.image);
                    out.put(loop);
                }
                if (count > 0) orders = new JSONArray();
                count = 0;
            }
            if (stalled) {
                last = id;
                if (++count <= 60) orders.put(x.getInt("order"));
            }
        }
        return out;
    }

    /** The same way round, several times in a row. */
    private static JSONArray loops(List<Object[]> trail, Map<String, String> imageOf) throws JSONException {
        JSONArray out = new JSONArray();
        for (int i = 0; i < trail.size(); i++) {
            for (int size = 2; size <= 6; size++) {
                if (trail.get(i)[0] != (i + size - 1 < trail.size() ? trail.get(i + size - 1)[1] : null)) continue;
                int times = 1;
                while (i + (times + 1) * size <= trail.size() && same(trail, i, i + times * size, size)) times++;
                if (times < LOOP_TIMES) continue;
                JSONArray s = new JSONArray(), o = new JSONArray();
                for (int k = 0; k < size; k++) s.put(((Place) trail.get(i + k)[0]).id);
                for (int k = 0; k < Math.min(60, size * times); k++) o.put(trail.get(i + k)[2]);
                String image = imageOf.get(((Place) trail.get(i)[0]).id);
                JSONObject l = AuditFiles.of("screens", s, "times", times, "orders", o);
                if (image != null && !image.isEmpty()) l.put("image", image);
                if (out.length() < 200) out.put(l);
                i += size * times - 1;
                break;
            }
        }
        return out;
    }
    private static boolean same(List<Object[]> t, int a, int b, int n) { for (int k = 0; k < n; k++) if (t.get(a + k)[0] != t.get(b + k)[0] || t.get(a + k)[1] != t.get(b + k)[1]) return false; return true; }
}

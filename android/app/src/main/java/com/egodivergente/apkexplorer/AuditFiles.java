package com.egodivergente.apkexplorer;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

/**
 * The technical files of a full audit. Each one has a versioned shape written down here once: it is what a reader may trust,
 * and also the only thing that is exported. An exported file is rebuilt from the shape, so a field nobody described never
 * leaves the phone, and neither does what is tied to a capture that was left out.
 */
final class AuditFiles {
    static final int SCHEMA = 1;
    static final String PERFORMANCE = "performance.json", NAVIGATION = "navigation.json", ERRORS = "errors.json",
            ACCESSIBILITY = "accessibility.json", ENVIRONMENT = "environment.json", ISSUES = "issues.json";
    static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(ISSUES, PERFORMANCE, NAVIGATION, ERRORS, ACCESSIBILITY, ENVIRONMENT));

    private enum Kind { INT, NUM, BOOL, CODE, ID, NAME, TEXT, IMAGE, PLACE, FILE, NUMBERS, OBJECT, LIST }
    private static final class Spec {
        final Kind kind; final int max; final Map<String, Spec> fields; final Spec item;
        Spec(Kind kind, int max, Map<String, Spec> fields, Spec item) { this.kind = kind; this.max = max; this.fields = fields; this.item = item; }
    }
    private static final Spec INT = new Spec(Kind.INT, 0, null, null), NUM = new Spec(Kind.NUM, 0, null, null), BOOL = new Spec(Kind.BOOL, 0, null, null),
            CODE = new Spec(Kind.CODE, 0, null, null), ID = new Spec(Kind.ID, 0, null, null), NAME = new Spec(Kind.NAME, 0, null, null),
            /** Without this capture the whole entry stays behind. */
            IMAGE = new Spec(Kind.IMAGE, 0, null, null),
            /** Without this capture the entry travels, but without its texts and marked as hidden. */
            PLACE = new Spec(Kind.PLACE, 0, null, null),
            FILE = new Spec(Kind.FILE, 0, null, null);
    private static Spec text(int max) { return new Spec(Kind.TEXT, max, null, null); }
    private static Spec numbers(int max) { return new Spec(Kind.NUMBERS, max, null, null); }
    private static Spec list(int max, Spec item) { return new Spec(Kind.LIST, max, null, item); }
    private static Spec obj(Object... kv) {
        Map<String, Spec> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], (Spec) kv[i + 1]);
        return new Spec(Kind.OBJECT, 0, m, null);
    }

    private static final Pattern CODE_P = Pattern.compile("[a-z0-9_]{1,48}"), ID_P = Pattern.compile("[A-Za-z0-9_.:+-]{1,64}"),
            NAME_P = Pattern.compile("[\\w .,:()/$+<>-]{1,160}");
    /** What says something of a screen besides its texts. */
    private static final Set<String> TIED = new HashSet<>(Arrays.asList("resource_id", "class", "bounds", "points", "paths", "where"));
    private static final Map<String, Spec> FILES = new HashMap<>();
    static {
        Spec where = obj("control", text(80), "resource_id", NAME, "class", NAME, "bounds", numbers(4));
        Spec step = obj("order", INT, "at_ms", INT, "action", CODE, "origin", CODE, "control", text(80), "resource_id", NAME, "image", PLACE);
        FILES.put(ISSUES, obj("schema", INT, "package", ID, "issues", list(1000, obj("id", ID, "rule", CODE, "area", CODE, "severity", CODE, "confidence", CODE, "status", CODE,
                "title", text(120), "observed", text(300), "expected", text(300), "limits", text(300), "screen", text(80), "image", IMAGE, "unplaced", BOOL, "at_ms", INT, "interaction", INT,
                "count", INT, "where", where, "measured", NUM, "required", NUM, "unit", CODE,
                "repro", obj("kind", CODE, "file", FILE, "until_step", INT, "steps", list(40, step)),
                "evidence", list(20, obj("kind", CODE, "file", FILE, "image", IMAGE, "ref", ID, "at_ms", INT, "clip_ms", INT, "bounds", numbers(4))))),
                "by_severity", obj("alta", INT, "media", INT, "baja", INT, "info", INT), "not_listed", INT, "coverage", list(20, obj("area", CODE, "state", CODE, "reason", CODE, "count", INT))));

        Spec frames = obj("total", INT, "janky", INT, "janky_percent", NUM, "p50_ms", NUM, "p90_ms", NUM, "p95_ms", NUM, "p99_ms", NUM, "missed_vsync", INT, "slow_ui_thread", INT, "slow_draw", INT, "slow_bitmap_uploads", INT, "gpu_p50_ms", NUM, "gpu_p95_ms", NUM);
        Spec memory = obj("pss_kb", INT, "java_heap_kb", INT, "native_heap_kb", INT, "graphics_kb", INT, "code_kb", INT, "stack_kb", INT, "views", INT, "activities", INT);
        FILES.put(PERFORMANCE, obj("schema", INT, "package", ID, "started_ms", INT, "ended_ms", INT, "interval_ms", INT, "display_ms", NUM,
                "sources", list(20, obj("metric", CODE, "source", NAME, "unit", CODE, "scope", CODE, "available", BOOL, "reason", CODE, "samples", INT)),
                "startup", list(200, obj("at_ms", INT, "kind", CODE, "total_ms", INT, "wait_ms", INT, "source", NAME)),
                "samples", list(6000, obj("at_ms", INT, "after", INT, "image", PLACE, "cpu_percent", NUM, "memory", memory, "frames", frames, "threads", INT, "processes", INT)),
                "frames", frames, "cpu", obj("average_percent", NUM, "max_percent", NUM, "cpu_ms", INT, "cores", INT), "memory", obj("first_kb", INT, "last_kb", INT, "max_kb", INT, "min_kb", INT),
                "actions", list(3000, obj("order", INT, "at_ms", INT, "action", CODE, "image", PLACE, "to_image", PLACE, "outcome", CODE, "response_ms", INT, "observed_ms", INT, "frames", frames)),
                "screens", list(2000, obj("image", IMAGE, "title", text(80), "visits", INT, "response_ms_avg", INT, "response_ms_max", INT, "pss_kb_max", INT, "cpu_percent_max", NUM, "janky_percent", NUM, "frames_total", INT)),
                "rounds", list(100, obj("round", INT, "at_ms", INT, "pss_kb", INT, "java_heap_kb", INT, "native_heap_kb", INT, "views", INT, "activities", INT)),
                "growth", obj("verdict", CODE, "rounds", INT, "pss_kb_per_round", NUM, "total_kb", NUM, "threshold_kb", INT),
                "battery", obj("scope", CODE, "level_start", INT, "level_end", INT, "temperature_start_c", NUM, "temperature_end_c", NUM, "plugged", BOOL, "app_mah", NUM, "app_scope", CODE),
                "background", obj("measured", BOOL, "reason", CODE, "at_ms", INT, "alive", BOOL, "pss_kb", INT, "cpu_percent", NUM, "services", INT, "foreground_services", INT, "jobs", INT, "wakelocks", INT),
                "overdraw", obj("measured", BOOL, "reason", CODE),
                "webview", obj("seen", BOOL, "provider", NAME, "version", NAME, "debuggable", BOOL, "reason", CODE, "console_errors", INT, "network_errors", INT,
                        "pages", list(20, obj("host", NAME, "ready", CODE, "load_ms", INT, "dom_ms", INT, "first_byte_ms", INT, "first_paint_ms", INT, "resources", INT, "failed_images", INT, "images_without_alt", INT, "inputs_without_label", INT, "lang", BOOL, "viewport", BOOL, "slowest_ms", INT, "transfer_kb", INT))),
                "limits", list(20, CODE)));

        FILES.put(NAVIGATION, obj("schema", INT, "package", ID, "coverage", obj("complete", BOOL, "source", CODE, "taps_exposed", BOOL, "pending_actions", INT),
                "screens", list(3000, obj("id", ID, "title", text(80), "image", PLACE, "visits", INT, "entries", INT, "exits", INT, "exit_state", CODE, "stay_ms", INT, "width", INT, "height", INT,
                        "points", list(400, obj("x", NUM, "y", NUM, "count", INT, "exact", BOOL, "basis", CODE, "action", CODE, "no_change", INT, "bounds", numbers(4))),
                        "paths", list(200, obj("order", INT, "x1", NUM, "y1", NUM, "x2", NUM, "y2", NUM, "ms", INT, "exact", BOOL)))),
                "edges", list(6000, obj("from", ID, "to", ID, "image", PLACE, "to_image", PLACE, "action", CODE, "control", text(80), "resource_id", NAME, "outcome", CODE, "count", INT, "response_ms_avg", INT, "orders", numbers(40))),
                "loops", list(200, obj("screens", list(12, ID), "times", INT, "orders", numbers(60), "image", PLACE)),
                "redundant", list(200, obj("from", ID, "to", ID, "image", PLACE, "controls", list(12, text(80)))),
                "no_response", list(400, obj("screen", ID, "image", PLACE, "control", text(80), "resource_id", NAME, "bounds", numbers(4), "times", INT, "responded", INT, "orders", numbers(40), "state", CODE)),
                "timeline", list(3000, obj("order", INT, "at_ms", INT, "until_ms", INT, "action", CODE, "origin", CODE, "from", ID, "to", ID, "outcome", CODE, "reason", CODE, "image", PLACE, "to_image", PLACE, "control", text(80), "video", FILE, "video_at_ms", INT)),
                "transitions", obj("measured", INT, "median_ms", INT, "p95_ms", INT, "max_ms", INT, "animated", INT, "unsettled", INT, "loading", INT)));

        FILES.put(ERRORS, obj("schema", INT, "package", ID, "sources", list(12, obj("source", NAME, "available", BOOL, "reason", CODE)),
                "events", list(600, obj("id", ID, "type", CODE, "at_ms", INT, "level", CODE, "tag", NAME, "exception", NAME, "message", text(240), "frames", list(40, NAME), "count", INT, "last_ms", INT, "process", CODE,
                        "after", obj("order", INT, "gap_ms", INT, "causal", BOOL), "image", PLACE)),
                "counts", obj("fatal", INT, "error", INT, "warning", INT, "other", INT), "not_listed", INT));

        FILES.put(ACCESSIBILITY, obj("schema", INT, "package", ID, "density_dpi", INT, "font_scale", NUM,
                "screens", list(3000, obj("image", IMAGE, "title", text(80), "state", CODE, "reason", CODE, "nodes", INT, "controls", INT, "texts", INT, "contrast_measured", INT, "contrast_unknown", INT, "web_nodes", INT,
                        "findings", list(200, obj("rule", CODE, "where", where, "other", where, "measured", NUM, "required", NUM, "unit", CODE, "confidence", CODE, "severity", CODE, "foreground", ID, "background", ID)))),
                "counts", list(30, obj("rule", CODE, "count", INT)), "limits", list(20, CODE)));

        FILES.put(ENVIRONMENT, obj("schema", INT, "package", ID, "mode", CODE,
                "app", obj("version", NAME, "version_code", INT, "target_sdk", INT, "min_sdk", INT, "debuggable", BOOL, "profileable", BOOL),
                "engine", obj("version", NAME, "revision", ID),
                "device", obj("model", NAME, "manufacturer", NAME, "sdk", INT, "release", NAME, "abi", NAME, "cores", INT, "ram_mb", INT, "refresh_hz", NUM, "emulator", BOOL),
                "display", obj("width", INT, "height", INT, "density_dpi", INT, "render_density_dpi", INT, "orientation", CODE, "virtual", BOOL),
                "settings", obj("font_scale", NUM, "locale", ID, "night", BOOL, "rtl", BOOL, "animator_scale", NUM, "transition_scale", NUM, "window_scale", NUM, "power_save", BOOL),
                "network", obj("kind", CODE, "metered", BOOL), "scenario", CODE,
                "capabilities", list(40, obj("id", CODE, "available", BOOL, "source", NAME, "reason", CODE, "needs", CODE))));
    }

    private AuditFiles() { }

    static boolean is(String name) { return FILES.containsKey(name); }
    private static boolean report(String name) { return is(name) || name.equals("route.json") || name.equals(InteractionReport.FILE); }

    // ---------- checks ----------
    /** Why a file cannot be trusted, or "" when it can. @param files names of the archive, or null not to look at them */
    static String problem(String name, JSONObject o, String pkg, Set<String> files) {
        if (o == null || !Integer.valueOf(SCHEMA).equals(o.opt("schema"))) return Txt.t("versión no admitida", "version not supported");
        if (pkg != null && !pkg.equals(o.optString("package"))) return Txt.t("pertenece a otra app", "it belongs to another app");
        return bad(FILES.get(name), o, files);
    }
    private static String bad(Spec s, Object v, Set<String> files) {
        String no = Txt.t("no es válido", "it is not valid");
        switch (s.kind) {
            case OBJECT:
                if (!(v instanceof JSONObject)) return no;
                for (Map.Entry<String, Spec> e : s.fields.entrySet()) {
                    Object x = ((JSONObject) v).opt(e.getKey());
                    if (x == null || x == JSONObject.NULL) continue;
                    String why = bad(e.getValue(), x, files);
                    if (!why.isEmpty()) return why;
                }
                return "";
            case LIST:
                if (!(v instanceof JSONArray) || ((JSONArray) v).length() > s.max) return no;
                for (int i = 0; i < ((JSONArray) v).length(); i++) { String why = bad(s.item, ((JSONArray) v).opt(i), files); if (!why.isEmpty()) return why; }
                return "";
            case IMAGE: case PLACE: case FILE:
                if (!(v instanceof String)) return no;
                // A report may be missing for its size: that takes nothing from what quotes it.
                if (s.kind == Kind.FILE && report((String) v)) return "";
                return files == null || files.contains(v) ? "" : Txt.t("cita un archivo que falta", "it refers to a missing file");
            case TEXT: return v instanceof String && ((String) v).length() <= s.max + 20 ? "" : no;
            default: return plain(s, v) == null ? no : "";
        }
    }
    /** The value when it is what the shape says, or null. */
    private static Object plain(Spec s, Object v) {
        switch (s.kind) {
            case INT: return v instanceof Number && ((Number) v).doubleValue() >= 0 && ((Number) v).doubleValue() == Math.rint(((Number) v).doubleValue()) && ((Number) v).doubleValue() < 1e15 ? v : null;
            case NUM: return v instanceof Number && !Double.isNaN(((Number) v).doubleValue()) && !Double.isInfinite(((Number) v).doubleValue()) ? v : null;
            case BOOL: return v instanceof Boolean ? v : null;
            case CODE: return v instanceof String && CODE_P.matcher((String) v).matches() ? v : null;
            case ID: return v instanceof String && ID_P.matcher((String) v).matches() ? v : null;
            case NAME: return v instanceof String && NAME_P.matcher((String) v).matches() ? v : null;
            case NUMBERS:
                if (!(v instanceof JSONArray) || ((JSONArray) v).length() > s.max) return null;
                for (int i = 0; i < ((JSONArray) v).length(); i++) if (!(((JSONArray) v).opt(i) instanceof Number)) return null;
                return v;
            default: return null;
        }
    }

    // ---------- export ----------
    /** @param files source name of what travels to its name in the export  @param everything every capture travels */
    static JSONObject exported(String name, JSONObject o, Map<String, String> files, boolean everything) throws JSONException {
        JSONObject out = (JSONObject) rebuilt(FILES.get(name), o, files, everything, false);
        if (out == null) throw new JSONException(name);
        return out.put("export_reviewed", true);
    }
    private static Object rebuilt(Spec s, Object v, Map<String, String> files, boolean everything, boolean hidden) throws JSONException {
        if (v == null || v == JSONObject.NULL) return null;
        switch (s.kind) {
            case OBJECT: {
                if (!(v instanceof JSONObject)) return null;
                JSONObject from = (JSONObject) v, to = new JSONObject();
                boolean lost = false, tied = false;
                for (Map.Entry<String, Spec> e : s.fields.entrySet()) {
                    String image = from.optString(e.getKey());
                    if (e.getValue().kind == Kind.IMAGE && !image.isEmpty() && !files.containsKey(image)) return null;
                    if (e.getValue().kind == Kind.PLACE) { tied = true; if (!image.isEmpty() && !files.containsKey(image)) lost = true; }
                }
                if (from.optBoolean("unplaced") && !everything) return null;
                // Nobody captured where it happened: with a partial choice there is no telling whether it was left out on purpose.
                boolean blank = tied && !everything && nowhere(s, from);
                boolean quiet = hidden || lost || blank;
                for (Map.Entry<String, Spec> e : s.fields.entrySet()) {
                    if (quiet && TIED.contains(e.getKey())) continue;
                    Object x = rebuilt(e.getValue(), from.opt(e.getKey()), files, everything, quiet);
                    if (x != null) to.put(e.getKey(), x);
                }
                if ((lost || blank) && !hidden) to.put("hidden", true);
                // The route only travels whole: without it, what is left are the steps by hand.
                if (to.has("until_step") && !to.has("file")) { to.remove("until_step"); to.put("kind", "manual"); }
                return to;
            }
            case LIST: {
                if (!(v instanceof JSONArray)) return null;
                JSONArray out = new JSONArray();
                for (int i = 0; i < ((JSONArray) v).length() && out.length() < s.max; i++) { Object x = rebuilt(s.item, ((JSONArray) v).opt(i), files, everything, hidden); if (x != null) out.put(x); }
                return out;
            }
            case TEXT: { String t = hidden || !(v instanceof String) ? "" : InteractionReport.safe((String) v, s.max); return t.isEmpty() ? null : t; }
            case IMAGE: case PLACE: return v instanceof String ? files.get(v) : null;
            case FILE: return !(v instanceof String) ? null : files.get(v);
            default: return plain(s, v);
        }
    }
    private static boolean nowhere(Spec s, JSONObject o) {
        for (Map.Entry<String, Spec> e : s.fields.entrySet()) if (e.getValue().kind == Kind.PLACE && !o.optString(e.getKey()).isEmpty()) return false;
        return true;
    }

    /** Within the size of a JSON file of the archive; the longest lists go first. */
    static byte[] bytes(String name, JSONObject o) throws JSONException { return ActionPolicy.fitting(o, "samples", "timeline", "actions"); }

    /** The files of an archive that hold up, by name. An audit is an extra: what cannot be trusted is left out. */
    static Map<String, JSONObject> read(java.util.zip.ZipFile zip, String pkg) throws java.io.IOException {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        Set<String> names = new HashSet<>();
        for (Enumeration<? extends java.util.zip.ZipEntry> all = zip.entries(); all.hasMoreElements(); ) names.add(all.nextElement().getName());
        for (String n : ALL) {
            if (!names.contains(n)) continue;
            JSONObject o = parse(ExportReview.read(zip, n, ActionPolicy.MAX_JSON_BYTES));
            if (problem(n, o, pkg, names).isEmpty()) out.put(n, o);
        }
        return out;
    }
    /** What travels of an audit with a choice of captures, by name. Issues go last: they quote the others. */
    static Map<String, byte[]> chosen(Map<String, JSONObject> from, Map<String, String> captures, Collection<String> reports, boolean everything, Map<String, JSONObject> kept) throws JSONException {
        Map<String, String> files = new HashMap<>(captures);
        for (String r : reports) files.put(r, r);
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (int i = ALL.size() - 1; i >= 0; i--) {
            String n = ALL.get(i);
            if (!from.containsKey(n)) continue;
            JSONObject o = exported(n, from.get(n), files, everything);
            byte[] b = bytes(n, o);
            if (b == null) continue;
            out.put(n, b); kept.put(n, o); files.put(n, n);
        }
        return out;
    }

    /** How agent.json announces them. */
    static JSONObject declared(Collection<String> names) throws JSONException {
        JSONArray a = new JSONArray();
        for (String n : ALL) if (names.contains(n)) a.put(n);
        return new JSONObject().put("schema", SCHEMA).put("files", a);
    }
    static JSONObject parse(byte[] bytes) {
        try { return bytes == null ? null : new JSONObject(new String(bytes, StandardCharsets.UTF_8)); } catch (JSONException e) { return null; }
    }
    static JSONObject start(String pkg) {
        try { return new JSONObject().put("schema", SCHEMA).put("package", pkg); } catch (JSONException e) { throw new IllegalStateException(e); }
    }
    /** put() for the classes that build these files: their keys and values are always right. Null, NaN and infinite are left out. */
    static JSONObject put(JSONObject o, Object... kv) {
        try {
            for (int i = 0; i < kv.length; i += 2) {
                Object v = kv[i + 1];
                if (v == null || v instanceof Double && (((Double) v).isNaN() || ((Double) v).isInfinite())) continue;
                o.put((String) kv[i], v instanceof Double ? (Object) (Math.round((Double) v * 100) / 100.0) : v);
            }
            return o;
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }
    static JSONObject of(Object... kv) { return put(new JSONObject(), kv); }
    /** An identity that survives another run and another version: it only depends on what it describes. */
    static String id(String prefix, String... parts) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(String.join("\u0001", parts).getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder(prefix);
            for (int i = 0; i < 5; i++) s.append(String.format(Locale.ROOT, "%02x", h[i]));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}

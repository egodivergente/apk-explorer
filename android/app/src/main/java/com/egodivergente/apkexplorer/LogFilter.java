package com.egodivergente.apkexplorer;

import java.util.*;
import java.util.regex.*;
import org.json.*;

/**
 * Turns the system log into the errors of the audited app. Only lines of its own processes are read, plus the few in which
 * Android itself names it. A message is reduced to its shape: what was in quotes, numbers, addresses, paths and
 * anything that looks like a key are taken out before it is kept. Informative lines are counted and nothing else.
 */
final class LogFilter {
    private static final Pattern LINE = Pattern.compile("^\\s*(\\d{9,11})\\.(\\d{3})\\d*\\s+(?:(\\S+)\\s+)?(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+(.*?)\\s*: ?(.*)$");
    private static final Pattern THROWN = Pattern.compile("^(?:Caused by: )?([a-zA-Z_][\\w$]*(?:\\.[\\w$]+)+(?:Exception|Error|Throwable|Failure|Death|ANR|Died|Killed|Cancelled|Timeout)[\\w$]*)(?::\\s*(.*))?$");
    private static final Pattern FRAME = Pattern.compile("^\\s*at ([\\w.$<>/-]+)\\(([\\w.$ :<>-]*)\\)");
    private static final Pattern NATIVE = Pattern.compile("#\\d+ pc [0-9a-f]+\\s+(\\S+)(?: \\(([^)]{1,80})\\))?");
    private static final Pattern URL = Pattern.compile("(?i)\\b(https?|wss?|content|file|data|intent):[^\\s\"'<>]+");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|'[^']{2,}'|“[^”]*”|«[^»]*»");
    private static final Pattern JSONISH = Pattern.compile("[{\\[][^{}\\[\\]]{12,}[}\\]]");
    private static final Pattern PATHS = Pattern.compile("(/(data|storage|sdcard|mnt|system|vendor|apex|proc|dev)/)\\S+");
    private static final Pattern KEYISH = Pattern.compile("(?i)\\b(bearer|basic|authorization|cookie|token|secret|api[_-]?key|session|jwt|signature|password|passwd|pwd|email|user(name|id)?|phone|iban|card|clave|contraseña|usuario|correo|nombre|direcci[oó]n)\\b\\s*[:=]?\\s*\\S+");
    private static final Pattern BLOB = Pattern.compile("\\b(?=[A-Za-z0-9_+/=-]*\\d)[A-Za-z0-9_+/=-]{20,}|\\b[0-9a-fA-F]{12,}\\b|@[0-9a-f]{5,}");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,:]\\d+)*");
    static final int MAX = 300, FRAMES = 24, MESSAGE = 160;

    static final class Event {
        String type = "", level = "", tag = "", exception = "", message = "", process = "app";
        long at, last; int count = 1;
        final List<String> frames = new ArrayList<>();
        /** Two of the same kind are one, seen twice. */
        String key() { return type + "|" + tag + "|" + exception + "|" + (exception.isEmpty() ? message : "") + "|" + (frames.isEmpty() ? "" : frames.get(0)); }
    }
    private final String pkg;
    private final Set<String> typed = new HashSet<>();
    private final Map<String, Event> events = new LinkedHashMap<>();
    /** The exception being read in each thread: its lines come one by one. */
    private final Map<String, Event> open = new HashMap<>();
    final List<long[]> displayed = new ArrayList<>();
    int fatal, errors, warnings, other, left;
    int consoleErrors, webNetworkErrors;

    LogFilter(String pkg) { this.pkg = pkg; }

    /** What was typed during the session is never kept, wherever it shows up. */
    synchronized void typed(Collection<String> values) { for (String v : values) if (v != null && v.trim().length() >= 3 && typed.size() < 500) typed.add(v.trim().toLowerCase(Locale.ROOT)); }

    /** @param own the lines come from the processes of the app; otherwise only those of Android about it count  @param start epoch ms of the start of the session */
    synchronized void read(String out, boolean own, long start) {
        if (out == null) return;
        for (String raw : out.split("\n")) {
            Matcher m = LINE.matcher(raw);
            if (!m.matches()) continue;
            long at = Long.parseLong(m.group(1)) * 1000 + Integer.parseInt(m.group(2)) - start;
            if (at < 0) continue;
            line(at, m.group(4) + ":" + m.group(5), m.group(6), m.group(7).trim(), m.group(8), own);
        }
    }
    private void line(long at, String thread, String level, String tag, String msg, boolean own) {
        if (!own) { android(at, thread, level, tag, msg); return; }
        if (level.equals("E")) errors++; else if (level.equals("W")) warnings++; else if (level.equals("F") || level.equals("A")) fatal++; else other++;
        boolean serious = "WEFA".contains(level), crash = tag.equals("AndroidRuntime") && level.equals("E");
        if (tag.equals("chromium") || tag.equals("cr_Console")) { console(at, level, msg); return; }
        if (!serious) return;
        if (crash && msg.startsWith("FATAL EXCEPTION")) { Event e = event("crash", at, "F", tag); open.put(thread, e); fatal++; return; }
        String key = thread + tag;
        Event going = crash ? open.get(thread) : open.get(key);
        if (crash && msg.startsWith("Process: ")) return;
        Matcher f = FRAME.matcher(msg);
        if (f.find()) { if (going != null && going.frames.size() < FRAMES) going.frames.add(frame(f)); return; }
        if (msg.trim().startsWith("... ")) return;
        Matcher t = THROWN.matcher(msg.trim());
        if (t.matches()) {
            // The deepest cause is the one worth reading first.
            if (going != null && (going.exception.isEmpty() || msg.trim().startsWith("Caused by"))) { going.exception = t.group(1); going.message = clean(t.group(2)); if (msg.trim().startsWith("Caused by")) going.frames.clear(); return; }
            Event e = event("excepcion", at, level, tag); e.exception = t.group(1); e.message = clean(t.group(2)); open.put(key, e); return;
        }
        if (tag.equals("libc") && msg.startsWith("Fatal signal")) { Event e = event("fallo_nativo", at, "F", tag); Matcher s = Pattern.compile("\\((SIG[A-Z]+)\\)").matcher(msg); if (s.find()) e.exception = s.group(1); return; }
        if (level.equals("W")) return;
        Event e = event("registro_error", at, level, tag); e.message = clean(msg); open.put(key, e);
    }
    /** What Android says of the app: that it does not answer, that it died or how long it took to appear. */
    private void android(long at, String thread, String level, String tag, String msg) {
        if ((tag.equals("ActivityTaskManager") || tag.equals("ActivityManager")) && (msg.startsWith("Displayed ") || msg.startsWith("Fully drawn "))) {
            Matcher m = Pattern.compile("(Displayed|Fully drawn) " + Pattern.quote(pkg) + "/\\S+(?:,cp=\\S+)?: (\\+\\S+)").matcher(msg);
            if (m.find()) { long ms = PerfParser.duration(m.group(2)); if (ms >= 0 && displayed.size() < 200) displayed.add(new long[]{at, ms, msg.startsWith("Fully") ? 1 : 0}); }
            return;
        }
        if (tag.equals("ActivityManager") && Pattern.compile("^ANR in " + Pattern.quote(pkg) + "\\b").matcher(msg).find()) { open.put("anr", event("anr", at, "E", tag)); return; }
        Event anr = open.get("anr");
        if (tag.equals("ActivityManager") && msg.startsWith("Reason: ") && anr != null && anr.message.isEmpty() && at - anr.at < 5000) { anr.message = clean(msg.substring(8)); return; }
        if (tag.equals("ActivityManager") && Pattern.compile("^Process " + Pattern.quote(pkg) + "(:\\S+)? \\(pid \\d+\\) has died").matcher(msg).find()) { event("proceso_terminado", at, "W", tag); return; }
        if (tag.equals("DEBUG")) {
            if (msg.contains(">>> " + pkg + " <<<") || msg.contains(">>> " + pkg + ":")) { open.put("tomb" + thread, event("fallo_nativo", at, "F", tag)); return; }
            Event e = open.get("tomb" + thread);
            if (e == null) return;
            Matcher s = Pattern.compile("signal \\d+ \\((SIG[A-Z]+)\\)").matcher(msg);
            if (e.exception.isEmpty() && s.find()) e.exception = s.group(1);
            Matcher n = NATIVE.matcher(msg);
            if (n.find() && e.frames.size() < FRAMES) { String lib = n.group(1); e.frames.add((lib.substring(lib.lastIndexOf('/') + 1) + (n.group(2) == null ? "" : " (" + n.group(2).replaceAll("[^\\w:+<>, ]", "") + ")")).replaceAll("[^\\w .,:()/$+<>-]", "")); }
        }
    }
    /** Messages of web content: the page writes them, so only their shape, line and host are kept. */
    private void console(long at, String level, String msg) {
        Matcher m = Pattern.compile("\\[(INFO|WARNING|ERROR):CONSOLE\\((\\d+)\\)\\] \"(.*?)\"?, source: (\\S*) \\((\\d+)\\)").matcher(msg);
        if (m.find()) {
            boolean error = Pattern.compile("(?i)uncaught|error|failed|refused|blocked|denied").matcher(m.group(3)).find();
            if (!error) return;
            consoleErrors++;
            Event e = event("consola_web", at, "E", "WebView"); e.message = clean(m.group(3).replace("\"", "")); e.process = "web";
            return;
        }
        Matcher net = Pattern.compile("net::(ERR_[A-Z_]+)|handshake failed").matcher(msg);
        if (net.find()) { webNetworkErrors++; Event e = event("red_web", at, "E", "WebView"); e.exception = net.group(1) == null ? "ERR_SSL_HANDSHAKE" : net.group(1); e.process = "web"; return; }
        if ("EFA".contains(level)) { Event e = event("registro_error", at, level, "WebView"); e.message = clean(msg.replaceFirst("^\\[[^\\]]*\\]\\s*", "")); e.process = "web"; }
    }
    private Event event(String type, long at, String level, String tag) {
        Event e = new Event(); e.type = type; e.at = e.last = at; e.level = level.equals("F") || level.equals("A") ? "fatal" : level.equals("E") ? "error" : "warning";
        e.tag = tag.replaceAll("[^\\w .:/$-]", "").trim(); if (e.tag.length() > 60) e.tag = e.tag.substring(0, 60);
        String k = "p" + System.identityHashCode(e);
        if (events.size() >= 4 * MAX) { left++; return e; }
        events.put(k, e);
        return e;
    }
    private static String frame(Matcher f) { String s = f.group(1) + "(" + f.group(2) + ")"; return s.length() > 160 ? s.substring(0, 160) : s; }

    /** The shape of a message, without anything that may be personal or secret. */
    String clean(String raw) {
        if (raw == null) return "";
        String s = raw.length() > 400 ? raw.substring(0, 400) : raw, low = s.toLowerCase(Locale.ROOT);
        for (String t : typed) if (low.contains(t)) return InteractionReport.HIDDEN;
        Matcher u = URL.matcher(s);
        StringBuffer b = new StringBuffer();
        while (u.find()) u.appendReplacement(b, Matcher.quoteReplacement(u.group(1).toLowerCase(Locale.ROOT) + ":[url]"));
        u.appendTail(b);
        s = KEYISH.matcher(b.toString()).replaceAll(InteractionReport.HIDDEN);
        s = JSONISH.matcher(s).replaceAll("{…}");
        s = QUOTED.matcher(s).replaceAll("«…»");
        s = PATHS.matcher(s).replaceAll("$1…");
        s = BLOB.matcher(s).replaceAll("…");
        s = NUMBER.matcher(s).replaceAll("#");
        return InteractionReport.safe(s, MESSAGE);
    }

    /** Android's own record of how the processes of the app ended (Android 11 and later). */
    synchronized void exits(String out, long start, java.util.TimeZone zone) {
        if (out == null) return;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
        f.setTimeZone(zone);
        for (String r : out.split("ApplicationExitInfo #\\d+:")) {
            Matcher t = Pattern.compile("timestamp=(\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3})").matcher(r), why = Pattern.compile("reason=(\\d+)").matcher(r);
            if (!t.find() || !why.find()) continue;
            long at;
            try { at = f.parse(t.group(1)).getTime() - start; } catch (java.text.ParseException e) { continue; }
            if (at < 0) continue;
            int reason = Integer.parseInt(why.group(1));
            String type = reason == 6 ? "anr" : reason == 4 ? "crash" : reason == 5 ? "fallo_nativo" : reason == 3 ? "sin_memoria" : "";
            if (type.isEmpty()) continue;
            boolean known = false;
            for (Event e : events.values()) known |= e.type.equals(type) && Math.abs(e.at - at) < 15000;
            if (!known) event(type, at, "F", "ApplicationExitInfo");
        }
    }

    /** The file, with each event next to the last action before it. Being next to it in time says nothing of the cause. */
    synchronized JSONObject json(String app, JSONArray interactions, JSONArray sources, Map<String, String> imageOfState) throws JSONException {
        Map<String, Event> joined = new LinkedHashMap<>();
        for (Event e : events.values()) {
            Event was = joined.get(e.key());
            if (was == null) joined.put(e.key(), e); else { was.count += e.count; was.last = Math.max(was.last, e.at); }
        }
        List<Event> all = new ArrayList<>(joined.values());
        List<String> rank = Arrays.asList("crash", "anr", "fallo_nativo", "sin_memoria", "excepcion", "proceso_terminado", "consola_web", "red_web", "registro_error");
        all.sort((a, b) -> rank.indexOf(a.type) != rank.indexOf(b.type) ? rank.indexOf(a.type) - rank.indexOf(b.type) : Long.compare(a.at, b.at));
        JSONArray list = new JSONArray();
        for (Event e : all) {
            if (list.length() >= MAX) { left++; continue; }
            JSONObject o = AuditFiles.of("id", AuditFiles.id("E-", e.key()), "type", e.type, "at_ms", e.at, "level", e.level, "count", e.count, "process", e.process);
            if (!e.tag.isEmpty()) o.put("tag", e.tag);
            if (!e.exception.isEmpty()) o.put("exception", e.exception);
            if (!e.message.isEmpty()) o.put("message", e.message);
            if (!e.frames.isEmpty()) o.put("frames", new JSONArray(e.frames));
            if (e.count > 1) o.put("last_ms", e.last);
            JSONObject x = before(interactions, e.at);
            if (x != null) {
                o.put("after", AuditFiles.of("order", x.optInt("order"), "gap_ms", e.at - x.optLong("at_ms"), "causal", false));
                String image = imageOfState.get(x.isNull("to") ? x.optString("from") : x.optString("to"));
                if (image == null) image = imageOfState.get(x.optString("from"));
                if (image != null) o.put("image", image);
            }
            list.put(o);
        }
        return AuditFiles.start(app).put("sources", sources).put("events", list).put("counts", AuditFiles.of("fatal", fatal, "error", errors, "warning", warnings, "other", other)).put("not_listed", left);
    }
    /** The last action that had already begun. */
    static JSONObject before(JSONArray interactions, long at) {
        JSONObject best = null;
        for (int i = 0; interactions != null && i < interactions.length(); i++) {
            JSONObject x = interactions.optJSONObject(i);
            if (x == null || x.optString("action").equals("cambio")) continue;
            if (x.optLong("at_ms") <= at) best = x; else break;
        }
        return best;
    }
}

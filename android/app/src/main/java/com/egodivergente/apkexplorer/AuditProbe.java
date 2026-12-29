package com.egodivergente.apkexplorer;

import java.util.*;
import java.util.function.LongSupplier;
import org.json.*;

/**
 * Measures the audited app while an audit lasts, and only then. Every command only reads: no counter is reset, no setting
 * is changed and no other app is looked at. What Android does not give is listed as not available, with the reason.
 */
final class AuditProbe {
    /** Where the figures come from: the shell on the phone, texts written by hand in the tests. */
    interface Source {
        /** What a command prints, or null when it fails, is refused or takes longer than that. */
        String run(long waitMs, String... command);
        /** A file of /proc, or null. */
        String file(String path);
        /** What the web content of a process says of itself, when its app lets it be inspected. Null when it does not answer. */
        default JSONArray web(int pid) { return null; }
    }
    static final long INTERVAL_MS = 2000, REST_MS = 3000;
    private static final int MEMORY_EVERY = 3, LOGS_EVERY = 5, MAX_SAMPLES = 5000, MAX_PROCESSES = 6;

    private static final class Sample { long at; double cpu = Double.NaN; JSONObject memory; PerfParser.Frames frames; int threads, processes; }
    /** What is known of a metric: how many readings it gave and why it gave none. */
    private static final class Metric { final String id, source, unit, scope; int got; String reason = ""; Metric(String id, String source, String unit, String scope) { this.id = id; this.source = source; this.unit = unit; this.scope = scope; } }

    private final String pkg; private final int uid; private final boolean shared; private final Source source; private final LongSupplier clock; private final long epoch, hz; private final int cores;
    final LogFilter logs;
    private final Map<String, Metric> metrics = new LinkedHashMap<>();
    private final List<Sample> samples = new ArrayList<>();
    private final List<JSONObject> startup = new ArrayList<>(), rounds = new ArrayList<>();
    private final Map<Integer, long[]> ticks = new HashMap<>();
    private final Set<Integer> pids = new TreeSet<>(), everPids = new TreeSet<>();
    private final Object gate = new Object(), work = new Object();
    private final TreeSet<String> limits = new TreeSet<>();
    private Thread worker;
    private volatile boolean over, asked;
    private PerfParser.Frames lastFrames, allFrames;
    private int framesOf = -1, turn;
    private long lastCpuAt = -1, startedMs, endedMs, cpuMs, cpuSpan;
    private double cpuMax = Double.NaN;
    private boolean firstLook = true, readWhole;
    private double[] batteryStart, batteryEnd; private double energyStart = Double.NaN, energyEnd = Double.NaN;
    private JSONObject background; private String[] webEngine; private volatile boolean webSeen, webAsk; private boolean webOpen; private final JSONArray webPages = new JSONArray(); private String webReason = "";
    private String since; private final Map<String, Set<String>> readUpTo = new HashMap<>(); private final Map<String, String> readStamp = new HashMap<>();

    /** @param epoch epoch ms at which the clock of the session is 0  @param shared other apps run with the same user, so names tell */
    AuditProbe(String pkg, int uid, boolean shared, Source source, LongSupplier clock, long epoch, long hz, int cores) {
        this.pkg = pkg; this.uid = uid; this.shared = shared; this.source = source; this.clock = clock; this.epoch = epoch; this.hz = hz; this.cores = cores;
        logs = new LogFilter(pkg);
        metric("cpu", "/proc/PID/stat", "porcentaje", "app"); metric("memoria", "dumpsys meminfo PID", "kb", "app"); metric("fotogramas", "dumpsys gfxinfo", "ms", "app");
        metric("arranque", "am start -W, logcat", "ms", "app"); metric("registro", "logcat --pid", "lineas", "app"); metric("cierres", "dumpsys activity exit-info", "eventos", "app");
        metric("bateria", "dumpsys battery", "porcentaje", "movil"); metric("energia", "dumpsys batterystats", "mah", "app"); metric("segundo_plano", "dumpsys activity services, jobscheduler, power", "cuenta", "app"); metric("web", "dumpsys webviewupdate", "version", "movil");
    }
    private void metric(String id, String from, String unit, String scope) { metrics.put(id, new Metric(id, from, unit, scope)); }
    private void got(String id) { metrics.get(id).got++; }
    private void missing(String id, String reason) { Metric m = metrics.get(id); if (m.got == 0) m.reason = reason; }

    // ---------- life ----------
    void start() {
        startedMs = clock.getAsLong();
        since = String.format(Locale.ROOT, "%d.%03d", (epoch + startedMs) / 1000, (epoch + startedMs) % 1000);
        // The app was not running when the audit began, so every frame of its first process belongs to it.
        readWhole = processes().isEmpty();
    }
    void run() {
        start();
        worker = new Thread(this::loop, "audit-probe"); worker.setDaemon(true); worker.setPriority(Thread.MIN_PRIORITY); worker.start();
    }
    void before() {
        batteryStart = PerfParser.battery(ask(4000, "dumpsys", "battery"));
        if (batteryStart[2] == 0) energyStart = energy();
        webEngine = PerfParser.webview(ask(4000, "dumpsys", "webviewupdate"));
    }
    private void loop() {
        try { synchronized (work) { before(); } } catch (RuntimeException e) { limits.add("medicion_interrumpida"); }
        while (!over) {
            try { sample(); } catch (RuntimeException e) { limits.add("medicion_interrumpida"); }
            synchronized (gate) { try { if (!over && !asked) gate.wait(INTERVAL_MS); } catch (InterruptedException e) { return; } asked = false; }
        }
    }
    /** An action has just settled: what it cost is read now, before the next one mixes with it. */
    void look() { synchronized (gate) { asked = true; gate.notifyAll(); } }
    /** Stops measuring and reads what is only known at the end. Nothing keeps running afterwards. */
    void end(java.util.TimeZone zone) {
        over = true; synchronized (gate) { gate.notifyAll(); }
        try { if (worker != null) worker.join(20000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        synchronized (work) {
            endedMs = clock.getAsLong();
            readLogs();
            String exits = ask(5000, "dumpsys", "activity", "exit-info", pkg);
            if (exits != null && exits.contains("ApplicationExitInfo")) { got("cierres"); logs.exits(exits, epoch, zone); } else missing("cierres", "sin_registro");
            batteryEnd = PerfParser.battery(ask(4000, "dumpsys", "battery"));
            if (!Double.isNaN(batteryEnd[0])) got("bateria"); else missing("bateria", "sin_respuesta");
            if (batteryEnd[2] == 0 && !Double.isNaN(energyStart)) energyEnd = energy();
            if (batteryStart == null || batteryStart[2] != 0 || batteryEnd[2] != 0) missing("energia", "enchufado"); else if (Double.isNaN(energyEnd) || energyEnd < energyStart) missing("energia", "sin_estimacion"); else got("energia");
            if (webEngine != null) got("web"); else missing("web", "sin_respuesta");
        }
    }
    private double energy() { return PerfParser.energy(ask(8000, "dumpsys", "batterystats", "-c", pkg), uid); }
    private String ask(long wait, String... command) {
        String s = source.run(wait, command);
        return s == null || s.contains("Permission Denial") || s.contains("Can't find service") ? null : s;
    }

    // ---------- readings ----------
    /** Processes of the app that are alive; the sandboxed ones of its web content have another user and are not counted. */
    private Map<Integer, String> processes() {
        Map<Integer, String> all = new TreeMap<>();
        String out = ask(4000, "ps", "-A", "-o", "UID,PID,NAME");
        if (out == null) return all;
        for (String l : out.split("\n")) {
            String[] f = l.trim().split("\\s+", 3);
            if (f.length < 3 || !f[0].equals(String.valueOf(uid)) || !f[1].matches("\\d{1,9}")) continue;
            if (shared && !f[2].equals(pkg) && !f[2].startsWith(pkg + ":")) continue;
            all.put(Integer.parseInt(f[1]), f[2]);
        }
        return all;
    }
    private int main(Map<Integer, String> p) { for (Map.Entry<Integer, String> e : p.entrySet()) if (e.getValue().equals(pkg)) return e.getKey(); return p.isEmpty() ? -1 : p.keySet().iterator().next(); }
    void sample() {
        synchronized (work) {
            Map<Integer, String> alive = processes();
            pids.clear(); pids.addAll(alive.keySet()); everPids.addAll(pids);
            Sample s = new Sample();
            s.processes = alive.size(); s.at = clock.getAsLong();
            if (alive.isEmpty()) { missing("cpu", "app_parada"); missing("memoria", "app_parada"); missing("fotogramas", "app_parada"); }
            else { cpu(s); int main = main(alive); if (turn % MEMORY_EVERY == 0) s.memory = memory(); frames(s, main); web(); }
            if (turn % LOGS_EVERY == LOGS_EVERY - 1) readLogs();
            turn++; firstLook = false;
            if (alive.isEmpty() && samples.isEmpty()) return;
            if (samples.size() < MAX_SAMPLES) samples.add(s); else limits.add("muestras_recortadas");
        }
    }
    private void cpu(Sample s) {
        long spent = 0, now = clock.getAsLong(); boolean known = false;
        for (int pid : pids) {
            String stat = source.file("/proc/" + pid + "/stat");
            long t = PerfParser.ticks(stat), born = PerfParser.born(stat);
            if (t < 0) continue;
            s.threads += Math.max(0, PerfParser.threads(stat));
            long[] was = ticks.get(pid);
            if (was != null && was[1] == born && t >= was[0]) { spent += t - was[0]; known = true; }
            // A process that appeared since the last look: all it has spent is new.
            else if (!firstLook) { spent += t; known = true; }
            ticks.put(pid, new long[]{t, born});
        }
        if (ticks.isEmpty()) { missing("cpu", "sin_permiso"); return; }
        if (known && lastCpuAt >= 0 && now > lastCpuAt) {
            s.cpu = PerfParser.cpu(0, spent, now - lastCpuAt, hz);
            cpuMs += spent * 1000 / hz; cpuSpan += now - lastCpuAt; cpuMax = Double.isNaN(cpuMax) ? s.cpu : Math.max(cpuMax, s.cpu); got("cpu");
        }
        lastCpuAt = now;
    }
    /** Of all its processes together. */
    private JSONObject memory() {
        JSONObject all = null; int n = 0;
        for (int pid : pids) {
            if (n++ >= MAX_PROCESSES) { limits.add("procesos_recortados"); break; }
            JSONObject o = PerfParser.memory(ask(5000, "dumpsys", "meminfo", String.valueOf(pid)));
            if (o == null) continue;
            if (all == null) all = o; else for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); AuditFiles.put(all, k, all.optLong(k) + o.optLong(k)); }
        }
        if (all == null) missing("memoria", "sin_respuesta"); else got("memoria");
        return all;
    }
    private void frames(Sample s, int main) {
        PerfParser.Frames now = PerfParser.frames(ask(5000, "dumpsys", "gfxinfo", pkg));
        if (now == null) { missing("fotogramas", "sin_contadores"); return; }
        PerfParser.Frames d = main == framesOf ? now.since(lastFrames) : readWhole || framesOf > 0 ? now : null;
        if (firstLook) readWhole = false;
        framesOf = main; lastFrames = now;
        got("fotogramas");
        if (d == null) return;
        if (d.total > 0) s.frames = d;
        allFrames = d.plus(allFrames);
    }
    private void web() {
        if (!webSeen || webEngine == null || !webAsk) return;
        String unix = source.file("/proc/net/unix");
        if (unix == null) { webReason = "sin_permiso"; return; }
        webAsk = false;
        for (int pid : pids) if (PerfParser.inspectable(unix, Collections.singleton(pid))) {
            webOpen = true;
            JSONArray pages = source.web(pid);
            if (pages == null) webReason = "sin_acceso";
            else for (int i = 0; i < pages.length() && webPages.length() < 20; i++) webPages.put(pages.opt(i));
        }
    }
    /** A capture had web content: it is asked about only if the app itself opened it to inspection. */
    void webSeen() { webSeen = webAsk = true; }

    private void readLogs() {
        String tags = ask(6000, "logcat", "-d", "-v", "epoch", "-b", "main,system,crash", "-T", readStamp.getOrDefault("*", since), "-s", "ActivityManager:V", "ActivityTaskManager:V", "DEBUG:V", "AndroidRuntime:E");
        if (tags == null) { missing("registro", "sin_permiso"); return; }
        got("registro");
        // A process that starts and dies between two looks is only known by the notice of its own failure.
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("AndroidRuntime: Process: " + java.util.regex.Pattern.quote(pkg) + "(?::\\S+)?, PID: (\\d{1,9})").matcher(tags);
        while (m.find()) everPids.add(Integer.parseInt(m.group(1)));
        logs.read(fresh("*", tags), false, epoch);
        for (int pid : everPids) logs.read(fresh("p" + pid, ask(6000, "logcat", "-d", "-v", "epoch", "-b", "main,system,crash", "--pid=" + pid, "-T", readStamp.getOrDefault("p" + pid, since))), true, epoch);
    }
    /** What had not been read yet: the last instant is asked for again, because it may have had more lines. */
    private String fresh(String key, String out) {
        if (out == null) return null;
        Set<String> known = readUpTo.getOrDefault(key, Collections.emptySet()), last = new HashSet<>(known);
        String stamp = readStamp.get(key), newest = stamp;
        StringBuilder b = new StringBuilder();
        for (String l : out.split("\n")) {
            String t = l.trim(); int sp = t.indexOf(' ');
            if (sp < 0 || !t.substring(0, sp).matches("\\d+\\.\\d+")) continue;
            String at = t.substring(0, sp);
            int old = later(at, stamp), now = later(at, newest);
            if (old < 0 || old == 0 && known.contains(l)) continue;
            b.append(l).append('\n');
            if (now > 0) { newest = at; last.clear(); }
            if (now >= 0) last.add(l);
        }
        if (newest != null) { readStamp.put(key, newest); readUpTo.put(key, last); }
        return b.toString();
    }

    private static int later(String a, String b) { return b == null ? 1 : Double.compare(Double.parseDouble(a), Double.parseDouble(b)); }

    // ---------- moments the engine knows about ----------
    /** What am start -W printed when the engine opened the app. */
    void launched(long at, String out) {
        long[] t = PerfParser.launch(out);
        if (t == null || startup.size() >= 100) return;
        JSONObject o = AuditFiles.of("at_ms", at, "kind", PerfParser.launchKind(out), "source", "am start -W");
        if (t[0] >= 0) AuditFiles.put(o, "total_ms", t[0]); if (t[1] >= 0) AuditFiles.put(o, "wait_ms", t[1]);
        synchronized (work) { startup.add(o); got("arranque"); }
    }
    /** Memory at the same place of the route in every round. */
    void round(int n) {
        synchronized (work) {
            Map<Integer, String> alive = processes(); pids.clear(); pids.addAll(alive.keySet()); everPids.addAll(pids);
            JSONObject m = memory(), o = AuditFiles.of("round", n, "at_ms", clock.getAsLong());
            if (m == null || rounds.size() >= 100) return;
            for (String k : new String[]{"pss_kb", "java_heap_kb", "native_heap_kb", "views", "activities"}) if (m.has(k)) AuditFiles.put(o, k, m.optLong(k));
            rounds.add(o);
        }
    }
    /** The app has just been left: what it goes on doing. */
    void rest(Runnable wait) {
        synchronized (work) {
            Map<Integer, String> alive = processes(); pids.clear(); pids.addAll(alive.keySet());
            background = AuditFiles.of("measured", true, "at_ms", clock.getAsLong(), "alive", !alive.isEmpty());
            if (!alive.isEmpty()) {
                Map<Integer, Long> before = new HashMap<>(); long at = clock.getAsLong();
                for (int pid : pids) before.put(pid, PerfParser.ticks(source.file("/proc/" + pid + "/stat")));
                wait.run();
                long spent = 0, ms = clock.getAsLong() - at; boolean known = false;
                for (int pid : pids) { long a = before.get(pid), b = PerfParser.ticks(source.file("/proc/" + pid + "/stat")); if (a >= 0 && b >= a) { spent += b - a; known = true; } }
                if (known) AuditFiles.put(background, "cpu_percent", PerfParser.cpu(0, spent, ms, hz));
                JSONObject m = memory(); if (m != null) AuditFiles.put(background, "pss_kb", m.optLong("pss_kb"));
            }
            int[] services = PerfParser.services(ask(5000, "dumpsys", "activity", "services", pkg), pkg);
            if (services != null) AuditFiles.put(background, "services", services[0], "foreground_services", services[1]);
            int jobs = PerfParser.jobs(ask(5000, "dumpsys", "jobscheduler", pkg), pkg), locks = PerfParser.wakelocks(ask(5000, "dumpsys", "power"), uid);
            if (jobs >= 0) AuditFiles.put(background, "jobs", jobs); if (locks >= 0) AuditFiles.put(background, "wakelocks", locks);
            got("segundo_plano");
        }
    }
    void noRest(String reason) { background = AuditFiles.of("measured", false, "reason", reason); missing("segundo_plano", reason); }

    // ---------- files ----------
    JSONArray logSources() {
        JSONArray a = new JSONArray();
        for (String id : new String[]{"registro", "cierres"}) { Metric m = metrics.get(id); JSONObject o = AuditFiles.of("source", m.source, "available", m.got > 0); if (m.got == 0) AuditFiles.put(o, "reason", m.reason.isEmpty() ? "sin_datos" : m.reason); a.put(o); }
        return a;
    }
    /** @param log interactions.json  @param titles capture to its title  @param observed the person used the app: how long it takes to open is only known by the log */
    JSONObject performance(JSONObject log, Map<String, String> titles, boolean observed) throws JSONException {
        synchronized (work) {
            JSONArray acts = log.getJSONArray("interactions");
            Map<String, String> imageOf = AuditAnalysis.imagesOf(log);
            if (observed) for (long[] d : logs.displayed) if (startup.size() < 200) { startup.add(AuditFiles.of("at_ms", d[0], "kind", d[2] == 1 ? "completo" : "desconocido", "total_ms", d[1], "source", d[2] == 1 ? "logcat Fully drawn" : "logcat Displayed")); got("arranque"); }
            missing("arranque", "sin_arranque");
            Map<Integer, PerfParser.Frames> byAction = new HashMap<>();
            Map<String, Object[]> byScreen = new LinkedHashMap<>();
            JSONArray list = new JSONArray();
            long first = -1, last = -1, max = -1, min = -1;
            for (Sample s : samples) {
                JSONObject o = AuditFiles.of("at_ms", s.at, "cpu_percent", s.cpu, "processes", s.processes), before = LogFilter.before(acts, s.at);
                if (s.threads > 0) o.put("threads", s.threads);
                if (s.memory != null) { long kb = s.memory.optLong("pss_kb"); o.put("memory", s.memory); if (first < 0) first = kb; last = kb; max = Math.max(max, kb); min = min < 0 ? kb : Math.min(min, kb); }
                if (s.frames != null) o.put("frames", s.frames.json());
                if (before != null) { o.put("after", before.optInt("order")); if (s.frames != null) byAction.merge(before.optInt("order"), s.frames, PerfParser.Frames::plus); }
                String image = placeAt(acts, imageOf, s.at);
                if (image != null) {
                    o.put("image", image);
                    Object[] p = place(byScreen, image);
                    if (s.memory != null) p[2] = Math.max((Long) p[2], s.memory.optLong("pss_kb"));
                    if (!Double.isNaN(s.cpu)) p[3] = Math.max((Double) p[3], s.cpu);
                    if (s.frames != null) p[4] = s.frames.plus((PerfParser.Frames) p[4]);
                }
                list.put(o);
            }
            JSONArray actions = new JSONArray();
            for (int i = 0; i < acts.length(); i++) {
                JSONObject x = acts.getJSONObject(i);
                String from = imageOf.get(x.optString("from")), to = imageOf.get(x.optString("to"));
                if (to != null && !x.optString("to").equals(x.optString("from"))) { Object[] p = place(byScreen, to); p[0] = (Integer) p[0] + 1; if (x.has("response_ms")) ((List<Long>) list(p[1])).add(x.optLong("response_ms")); }
                if (x.optString("action").equals("cambio") || actions.length() >= 3000) continue;
                JSONObject o = AuditFiles.of("order", x.optInt("order"), "at_ms", x.optLong("at_ms"), "action", x.optString("action"));
                if (from != null) o.put("image", from); if (to != null) o.put("to_image", to);
                for (String k : new String[]{"outcome", "response_ms", "observed_ms"}) if (x.has(k) && !x.isNull(k)) o.put(k, x.get(k));
                PerfParser.Frames f = byAction.get(x.optInt("order")); if (f != null && f.total > 0) o.put("frames", f.json());
                actions.put(o);
            }
            JSONArray screens = new JSONArray();
            for (Map.Entry<String, Object[]> e : byScreen.entrySet()) {
                Object[] p = e.getValue(); List<Long> t = list(p[1]);
                JSONObject o = AuditFiles.of("image", e.getKey(), "visits", Math.max(1, (Integer) p[0]));
                String title = InteractionReport.safe(titles.getOrDefault(e.getKey(), ""), 80); if (!title.isEmpty()) o.put("title", title);
                if (!t.isEmpty()) { long sum = 0, most = 0; for (long v : t) { sum += v; most = Math.max(most, v); } o.put("response_ms_avg", sum / t.size()).put("response_ms_max", most); }
                if ((Long) p[2] >= 0) o.put("pss_kb_max", p[2]); if ((Double) p[3] >= 0) AuditFiles.put(o, "cpu_percent_max", p[3]);
                PerfParser.Frames f = (PerfParser.Frames) p[4]; if (f != null && f.total > 0) AuditFiles.put(o, "frames_total", f.total, "janky_percent", f.jankPercent());
                screens.put(o);
            }
            JSONObject out = AuditFiles.start(pkg).put("started_ms", startedMs).put("ended_ms", endedMs).put("interval_ms", INTERVAL_MS).put("sources", sources()).put("startup", new JSONArray(startup)).put("samples", list)
                .put("actions", actions).put("screens", screens);
            if (allFrames != null && allFrames.total > 0) out.put("frames", allFrames.json());
            if (cpuSpan > 0) out.put("cpu", AuditFiles.of("average_percent", cpuMs * 100.0 / cpuSpan, "max_percent", cpuMax, "cpu_ms", cpuMs, "cores", cores));
            if (first >= 0) out.put("memory", AuditFiles.of("first_kb", first, "last_kb", last, "max_kb", max, "min_kb", min));
            if (!rounds.isEmpty()) { List<Long> kb = new ArrayList<>(); for (JSONObject r : rounds) kb.add(r.optLong("pss_kb")); out.put("rounds", new JSONArray(rounds)).put("growth", PerfParser.growth(kb)); }
            JSONObject b = AuditFiles.of("scope", "movil");
            if (batteryStart != null && batteryEnd != null) {
                if (!Double.isNaN(batteryStart[0])) b.put("level_start", (long) batteryStart[0]); if (!Double.isNaN(batteryEnd[0])) b.put("level_end", (long) batteryEnd[0]);
                AuditFiles.put(b, "temperature_start_c", batteryStart[1], "temperature_end_c", batteryEnd[1]);
                if (!Double.isNaN(batteryEnd[2])) b.put("plugged", batteryEnd[2] == 1);
                if (metrics.get("energia").got > 0) AuditFiles.put(b, "app_mah", energyEnd - energyStart, "app_scope", "estimacion_de_android");
            }
            out.put("battery", b);
            if (background != null) out.put("background", background);
            out.put("overdraw", AuditFiles.of("measured", false, "reason", "exige_ajuste_global"));
            JSONObject w = AuditFiles.of("seen", webSeen || logs.consoleErrors + logs.webNetworkErrors > 0, "debuggable", webOpen, "console_errors", logs.consoleErrors, "network_errors", logs.webNetworkErrors);
            if (webEngine != null) AuditFiles.put(w, "provider", webEngine[0], "version", webEngine[1]);
            if (webPages.length() > 0) w.put("pages", webPages); else w.put("reason", !webReason.isEmpty() ? webReason : webOpen ? "sin_acceso" : "la_app_no_lo_permite");
            out.put("webview", w);
            limits.add("medir_tiene_coste"); limits.add("web_en_procesos_aparte_no_se_suma"); if (allFrames != null) limits.add("fotogramas_por_tramo");
            return out.put("limits", new JSONArray(limits));
        }
    }
    @SuppressWarnings("unchecked") private static List<Long> list(Object o) { return (List<Long>) o; }
    private static Object[] place(Map<String, Object[]> m, String image) { return m.computeIfAbsent(image, k -> new Object[]{0, new ArrayList<Long>(), -1L, -1.0, null}); }
    private static String placeAt(JSONArray acts, Map<String, String> imageOf, long at) {
        JSONObject best = null;
        for (int i = 0; i < acts.length(); i++) { JSONObject x = acts.optJSONObject(i); if (x == null || x.optLong("at_ms") > at) break; best = x; }
        if (best == null) return acts.length() == 0 ? null : imageOf.get(acts.optJSONObject(0).optString("from"));
        return imageOf.get(best.isNull("to") || best.optString("to").isEmpty() ? best.optString("from") : best.optString("to"));
    }
    private JSONArray sources() {
        JSONArray a = new JSONArray();
        for (Metric m : metrics.values()) { JSONObject o = AuditFiles.of("metric", m.id, "source", m.source, "unit", m.unit, "scope", m.scope, "available", m.got > 0, "samples", m.got); if (m.got == 0) AuditFiles.put(o, "reason", m.reason.isEmpty() ? "sin_datos" : m.reason); a.put(o); }
        return a;
    }

    // ---------- capabilities ----------
    /** What an audit of this app can measure on this phone, asked before it starts. Nothing is opened. */
    static JSONArray capabilities(String pkg, Source source, int sdk) {
        JSONArray a = new JSONArray();
        cap(a, "pantalla", true, "UiAutomation", "", ""); cap(a, "interaccion", true, "UiAutomation", "", "");
        String mem = source.run(5000, "dumpsys", "meminfo", "--help"), log = source.run(4000, "logcat", "-d", "-t", "1", "-v", "epoch"), stat = source.file("/proc/1/stat");
        cap(a, "memoria", mem != null, "dumpsys meminfo", "sin_respuesta", ""); cap(a, "cpu", stat != null, "/proc", "sin_permiso", ""); cap(a, "fotogramas", source.run(4000, "dumpsys", "-l") != null, "dumpsys gfxinfo", "sin_respuesta", "");
        cap(a, "registro", log != null, "logcat", "sin_permiso", ""); cap(a, "cierres", sdk >= 30, "dumpsys activity exit-info", "android_antiguo", "");
        double[] b = PerfParser.battery(source.run(4000, "dumpsys", "battery"));
        cap(a, "bateria", !Double.isNaN(b[0]), "dumpsys battery", "sin_respuesta", ""); cap(a, "energia", b[2] == 0, "dumpsys batterystats", "enchufado", "desenchufar");
        cap(a, "segundo_plano", true, "dumpsys activity", "", ""); cap(a, "web", PerfParser.webview(source.run(4000, "dumpsys", "webviewupdate")) != null, "dumpsys webviewupdate", "sin_respuesta", "");
        cap(a, "contenido_web", false, "WebView", "depende_de_la_app", "app_depurable"); cap(a, "sobredibujado", false, "debug.hwui.overdraw", "exige_ajuste_global", "adb_de_pruebas"); cap(a, "condiciones", false, "ADB", "exige_ajuste_global", "adb_de_pruebas");
        return a;
    }
    private static void cap(JSONArray a, String id, boolean yes, String from, String why, String needs) {
        JSONObject o = AuditFiles.of("id", id, "available", yes, "source", from);
        if (!yes) { AuditFiles.put(o, "reason", why); if (!needs.isEmpty()) AuditFiles.put(o, "needs", needs); }
        a.put(o);
    }
}

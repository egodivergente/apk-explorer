package com.egodivergente.apkexplorer;

import java.util.*;
import java.util.regex.*;
import org.json.JSONObject;

/**
 * Reads what Android prints about one process. What a phone does not print stays absent: a figure is never made up or
 * filled with a zero. Plain Java, tested with synthetic outputs.
 */
final class PerfParser {
    private PerfParser() { }

    // ---------- memory ----------
    private static final String[][] MEMORY = {{"Java Heap", "java_heap_kb"}, {"Native Heap", "native_heap_kb"}, {"Graphics", "graphics_kb"}, {"Code", "code_kb"}, {"Stack", "stack_kb"}};
    /** dumpsys meminfo of one process: PSS in kB, by category and the objects it keeps. Null when it has no total. */
    static JSONObject memory(String out) {
        if (out == null) return null;
        Matcher total = Pattern.compile("(?m)^\\s*TOTAL(?: PSS)?:?\\s+([\\d,]+)").matcher(out);
        if (!total.find()) return null;
        JSONObject o = AuditFiles.of("pss_kb", number(total.group(1)));
        int summary = out.indexOf("App Summary");
        String s = summary < 0 ? "" : out.substring(summary);
        for (String[] m : MEMORY) { Matcher x = Pattern.compile("(?m)^\\s*" + m[0] + ":\\s+([\\d,]+)").matcher(s); if (x.find()) AuditFiles.put(o, m[1], number(x.group(1))); }
        Matcher v = Pattern.compile("\\bViews:\\s+(\\d+)").matcher(out), a = Pattern.compile("\\bActivities:\\s+(\\d+)").matcher(out);
        if (v.find()) AuditFiles.put(o, "views", number(v.group(1)));
        if (a.find()) AuditFiles.put(o, "activities", number(a.group(1)));
        return o;
    }
    private static long number(String s) { return Long.parseLong(s.replace(",", "")); }

    // ---------- processor ----------
    /** User plus system time of a process in clock ticks, out of /proc/PID/stat; -1 when it cannot be read. */
    static long ticks(String stat) {
        int end = stat == null ? -1 : stat.lastIndexOf(')');
        if (end < 0) return -1;
        String[] f = stat.substring(end + 1).trim().split("\\s+");
        try { return f.length < 13 ? -1 : Long.parseLong(f[11]) + Long.parseLong(f[12]); } catch (NumberFormatException e) { return -1; }
    }
    /** Clock tick at which the process started: tells a restarted process from the same one. */
    static long born(String stat) {
        int end = stat == null ? -1 : stat.lastIndexOf(')');
        if (end < 0) return -1;
        String[] f = stat.substring(end + 1).trim().split("\\s+");
        try { return f.length < 20 ? -1 : Long.parseLong(f[19]); } catch (NumberFormatException e) { return -1; }
    }
    static int threads(String stat) {
        int end = stat == null ? -1 : stat.lastIndexOf(')');
        String[] f = end < 0 ? new String[0] : stat.substring(end + 1).trim().split("\\s+");
        return f.length > 17 && f[17].matches("\\d{1,6}") ? Integer.parseInt(f[17]) : -1;
    }
    /** 100 % is one core busy all the time, so it can be over 100. NaN when it cannot be told. */
    static double cpu(long ticksBefore, long ticksAfter, long ms, long hz) {
        return ticksBefore < 0 || ticksAfter < ticksBefore || ms <= 0 || hz <= 0 ? Double.NaN : (ticksAfter - ticksBefore) * 1000.0 / hz * 100 / ms;
    }

    // ---------- frames ----------
    /** Frame counters since the process started. Two of them give what happened between them, without resetting anything. */
    static final class Frames {
        long total = -1, janky = -1, vsync = -1, ui = -1, bitmaps = -1, draw = -1;
        TreeMap<Integer, Long> times = new TreeMap<>(), gpu = new TreeMap<>();

        /** What came after another reading. Null when it is not the same process or there is nothing to compare. */
        Frames since(Frames b) {
            if (b == null || total < b.total) return null;
            Frames f = new Frames();
            f.total = total - b.total; f.janky = less(janky, b.janky); f.vsync = less(vsync, b.vsync); f.ui = less(ui, b.ui); f.bitmaps = less(bitmaps, b.bitmaps); f.draw = less(draw, b.draw);
            f.times = less(times, b.times); f.gpu = less(gpu, b.gpu);
            return f;
        }
        Frames plus(Frames b) {
            if (b == null) return this;
            Frames f = new Frames();
            f.total = total + b.total; f.janky = more(janky, b.janky); f.vsync = more(vsync, b.vsync); f.ui = more(ui, b.ui); f.bitmaps = more(bitmaps, b.bitmaps); f.draw = more(draw, b.draw);
            f.times = more(times, b.times); f.gpu = more(gpu, b.gpu);
            return f;
        }
        private static long less(long a, long b) { return a < 0 || b < 0 || a < b ? -1 : a - b; }
        private static long more(long a, long b) { return a < 0 || b < 0 ? -1 : a + b; }
        private static TreeMap<Integer, Long> less(TreeMap<Integer, Long> a, TreeMap<Integer, Long> b) {
            TreeMap<Integer, Long> o = new TreeMap<>();
            for (Map.Entry<Integer, Long> e : a.entrySet()) { long n = e.getValue() - b.getOrDefault(e.getKey(), 0L); if (n > 0) o.put(e.getKey(), n); }
            return o;
        }
        private static TreeMap<Integer, Long> more(TreeMap<Integer, Long> a, TreeMap<Integer, Long> b) {
            TreeMap<Integer, Long> o = new TreeMap<>(a);
            for (Map.Entry<Integer, Long> e : b.entrySet()) o.merge(e.getKey(), e.getValue(), Long::sum);
            return o;
        }
        static double percentile(TreeMap<Integer, Long> h, double p) {
            long all = 0, seen = 0;
            for (long n : h.values()) all += n;
            if (all == 0) return Double.NaN;
            for (Map.Entry<Integer, Long> e : h.entrySet()) { seen += e.getValue(); if (seen >= Math.ceil(all * p)) return e.getKey(); }
            return h.lastKey();
        }
        double jankPercent() { return total <= 0 || janky < 0 ? Double.NaN : janky * 100.0 / total; }
        JSONObject json() {
            JSONObject o = AuditFiles.of("total", total, "janky_percent", jankPercent(), "p50_ms", percentile(times, .5), "p90_ms", percentile(times, .9), "p95_ms", percentile(times, .95), "p99_ms", percentile(times, .99),
                    "gpu_p50_ms", percentile(gpu, .5), "gpu_p95_ms", percentile(gpu, .95));
            if (janky >= 0) AuditFiles.put(o, "janky", janky);
            if (vsync >= 0) AuditFiles.put(o, "missed_vsync", vsync);
            if (ui >= 0) AuditFiles.put(o, "slow_ui_thread", ui);
            if (bitmaps >= 0) AuditFiles.put(o, "slow_bitmap_uploads", bitmaps);
            if (draw >= 0) AuditFiles.put(o, "slow_draw", draw);
            return o;
        }
    }
    /** dumpsys gfxinfo PACKAGE. An app with several processes prints one block for each: they are added up. */
    static Frames frames(String out) {
        if (out == null) return null;
        Frames all = null;
        // Only the block of the process, not those of each window, which repeat the same frames.
        for (String part : out.split("\\*\\* Graphics info for pid ")) {
            Matcher t = Pattern.compile("Total frames rendered: (\\d+)").matcher(part);
            if (!t.find()) continue;
            Frames f = new Frames();
            f.total = Long.parseLong(t.group(1));
            f.janky = count(part, "Janky frames: (\\d+)"); f.vsync = count(part, "Number Missed Vsync: (\\d+)"); f.ui = count(part, "Number Slow UI thread: (\\d+)");
            f.bitmaps = count(part, "Number Slow bitmap uploads: (\\d+)"); f.draw = count(part, "Number Slow issue draw commands: (\\d+)");
            f.times = histogram(part, "(?m)^HISTOGRAM: (.*)$"); f.gpu = histogram(part, "(?m)^GPU HISTOGRAM: (.*)$");
            all = f.plus(all);
        }
        return all;
    }
    private static long count(String s, String p) { Matcher m = Pattern.compile(p).matcher(s); return m.find() ? Long.parseLong(m.group(1)) : -1; }
    private static TreeMap<Integer, Long> histogram(String s, String p) {
        TreeMap<Integer, Long> h = new TreeMap<>();
        Matcher m = Pattern.compile(p).matcher(s);
        if (m.find()) { Matcher b = Pattern.compile("(\\d+)ms=(\\d+)").matcher(m.group(1)); while (b.find()) h.put(Integer.parseInt(b.group(1)), Long.parseLong(b.group(2))); }
        return h;
    }

    // ---------- start ----------
    /** am start -W. {total, wait}; -1 where it says nothing. Null when it gives no time at all. */
    static long[] launch(String out) {
        if (out == null) return null;
        long total = count(out, "TotalTime: (\\d+)"), wait = count(out, "WaitTime: (\\d+)");
        return total < 0 && wait < 0 ? null : new long[]{total, wait};
    }
    static String launchKind(String out) {
        Matcher m = Pattern.compile("LaunchState: (\\w+)").matcher(out == null ? "" : out);
        String k = m.find() ? m.group(1) : "";
        return k.equals("COLD") ? "frio" : k.equals("WARM") ? "templado" : k.equals("HOT") ? "caliente" : "desconocido";
    }
    /** "+1s234ms" as Android writes it. -1 when it is not that. */
    static long duration(String s) {
        Matcher m = Pattern.compile("\\+(?:(\\d+)m)?(?:(\\d+)s)?(?:(\\d+)ms)?").matcher(s == null ? "" : s.trim());
        if (!m.matches() || m.group(1) == null && m.group(2) == null && m.group(3) == null) return -1;
        return (m.group(1) == null ? 0 : Long.parseLong(m.group(1)) * 60000) + (m.group(2) == null ? 0 : Long.parseLong(m.group(2)) * 1000) + (m.group(3) == null ? 0 : Long.parseLong(m.group(3)));
    }

    // ---------- battery ----------
    /** dumpsys battery: {level %, temperature °C, plugged 1/0}; NaN where it says nothing. It is of the whole phone. */
    static double[] battery(String out) {
        double[] b = {Double.NaN, Double.NaN, Double.NaN};
        if (out == null) return b;
        long level = count(out, "(?m)^\\s*level: (\\d+)"), heat = count(out, "(?m)^\\s*temperature: (\\d+)");
        if (level >= 0) b[0] = level;
        if (heat >= 0) b[1] = heat / 10.0;
        if (out.contains("AC powered:")) b[2] = Pattern.compile("(AC|USB|Wireless|Dock) powered: true").matcher(out).find() ? 1 : 0;
        return b;
    }
    /** Energy Android estimates for one app since the last full charge, in mAh, out of dumpsys batterystats -c. NaN when it is not there. */
    static double energy(String out, int uid) {
        Matcher m = Pattern.compile("(?m)^\\d+,(\\d+),l,pwi,uid,([\\d.]+)").matcher(out == null ? "" : out);
        while (m.find()) if (m.group(1).equals(String.valueOf(uid))) try { return Double.parseDouble(m.group(2)); } catch (NumberFormatException e) { return Double.NaN; }
        return Double.NaN;
    }

    // ---------- background ----------
    /** {services, in the foreground} of one app out of dumpsys activity services PACKAGE. Null when it could not be read. */
    static int[] services(String out, String pkg) {
        if (out == null || !out.contains("ACTIVITY MANAGER SERVICES")) return null;
        int all = 0, front = 0;
        for (String s : out.split("\\* ServiceRecord\\{")) {
            int nl = s.indexOf('\n');
            if (!(nl < 0 ? s : s.substring(0, nl)).contains(" " + pkg + "/")) continue;
            all++;
            if (s.contains("isForeground=true")) front++;
        }
        return new int[]{all, front};
    }
    static int jobs(String out, String pkg) {
        if (out == null) return -1;
        int n = 0;
        Matcher m = Pattern.compile("(?m)^\\s*JOB #\\S+: \\S+ (\\S+)/").matcher(out);
        while (m.find()) if (m.group(1).equals(pkg)) n++;
        return n;
    }
    /** Wake locks held by one uid out of dumpsys power. */
    static int wakelocks(String out, int uid) {
        int from = out == null ? -1 : out.indexOf("Wake Locks: size=");
        if (from < 0) return -1;
        int n = 0;
        for (String l : out.substring(from).split("\n")) { if (l.trim().isEmpty()) break; if (l.contains("WAKE_LOCK") && Pattern.compile("\\buid=" + uid + "\\b").matcher(l).find()) n++; }
        return n;
    }

    // ---------- growth ----------
    static final int GROWTH_KB = 6144, GROWTH_ROUNDS = 4;
    /**
     * Memory at the end of each round of the same route. The first round is left out: caches fill up in it. Growing in nearly
     * every round and by a noticeable amount is a sign to look into, never a proof of a leak.
     */
    static JSONObject growth(List<Long> kb) {
        if (kb.size() < GROWTH_ROUNDS) return AuditFiles.of("verdict", "sin_datos", "rounds", kb.size(), "threshold_kb", GROWTH_KB);
        List<Long> v = kb.subList(1, kb.size());
        int n = v.size(), up = 0;
        double sx = 0, sy = 0, sxy = 0, sxx = 0;
        for (int i = 0; i < n; i++) { sx += i; sy += v.get(i); sxy += i * (double) v.get(i); sxx += (double) i * i; if (i > 0 && v.get(i) > v.get(i - 1)) up++; }
        double slope = (n * sxy - sx * sy) / (n * sxx - sx * sx), total = v.get(n - 1) - v.get(0);
        boolean grows = total >= GROWTH_KB && slope > 0 && up >= Math.ceil((n - 1) * .75) && total >= v.get(0) * .03;
        return AuditFiles.of("verdict", grows ? "crece" : "estable", "rounds", kb.size(), "pss_kb_per_round", slope, "total_kb", total, "threshold_kb", GROWTH_KB);
    }

    /** Web engine in use out of dumpsys webviewupdate: {package, version}, or null. */
    static String[] webview(String out) {
        Matcher m = Pattern.compile("Current WebView package \\(name, version\\): \\(([\\w.]+), ([\\w.]+)\\)").matcher(out == null ? "" : out);
        return m.find() ? new String[]{m.group(1), m.group(2)} : null;
    }
    /** Whether the app itself opened its web content to inspection: Android only offers this socket when it did. */
    static boolean inspectable(String unixSockets, Collection<Integer> pids) {
        for (int pid : pids) if (unixSockets != null && Pattern.compile("@webview_devtools_remote_" + pid + "\\b").matcher(unixSockets).find()) return true;
        return false;
    }
}

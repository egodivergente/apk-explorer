package com.egodivergente.apkexplorer;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Sessions started by agents. Each one has its own folder under {@link #ROOT}, named after its id, apart from the app's
 * working copies: the app never moves or deletes them, and an agent never touches the app's. Plain Java, tested on the JVM.
 */
final class AgentSessions {
    static final String ROOT = "/data/local/tmp/apk-explorer-agent";
    /** Sessions kept on the phone after a new one has run; older ones are deleted. */
    static final int KEEP = 10;
    /** Report files the engine writes next to the captures (see Engine.writeReports). */
    static final List<String> REPORTS = Arrays.asList("agent.json", "route.json", "interactions.json", "issues.json", "performance.json", "navigation.json", "errors.json", "accessibility.json", "environment.json", "AUDIT.md", "REPORT.md", "index.html", "exploration.json");

    private static final Pattern ID = Pattern.compile("(explore|observe|replay)-[0-9]{1,19}");
    private static final Pattern EXPLORE_FILE = Pattern.compile("screens/([a-z0-9-]{1,60})/([0-9]{3,4})-([a-z0-9-]{1,80})\\.png");
    private static final Pattern REPLAY_FILE = Pattern.compile("screen-([0-9]{4})\\.png");

    private AgentSessions() { }

    static boolean validId(String id) { return id != null && ID.matcher(id).matches(); }

    /** Folder of a session; refuses anything that is not a session id, so no path can be smuggled in. */
    static File folder(File root, String id) {
        if (!validId(id)) throw new IllegalArgumentException(Txt.t("Sesión desconocida: ", "Unknown session: ") + id);
        return new File(root, id);
    }

    /** The engine's report, or null while the session runs (it is written when it ends) or when it cannot be read. */
    static JSONObject report(File folder) {
        File f = new File(folder, "agent.json");
        if (!f.isFile() || f.length() > ActionPolicy.MAX_JSON_BYTES) return null;
        try { return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)); }
        catch (IOException | JSONException e) { return null; }
    }

    /** Captures in the order they were taken. From the report when there is one, otherwise from the files on disk. */
    static List<JSONObject> screens(File folder) throws JSONException {
        List<JSONObject> out = new ArrayList<>();
        JSONObject report = report(folder);
        JSONArray states = report == null ? null : report.optJSONArray("states");
        if (states != null) {
            for (int i = 0; i < states.length(); i++) {
                JSONObject s = states.getJSONObject(i);
                String image = s.optString("image");
                if (!ActionPolicy.exportableEntry(image)) continue;
                JSONObject o = new JSONObject().put("number", out.size() + 1).put("title", s.optString("title"))
                        .put("image", image).put("xml", s.optString("xml"));
                for (String key : new String[]{"section", "screen_id", "route", "depth", "route_step", "capture_mode", "kind", "video", "duration_ms"})
                    if (s.has(key)) o.put(key, s.get(key));
                out.add(o);
            }
            return out;
        }
        List<String[]> found = new ArrayList<>();
        File[] sections = new File(folder, "screens").listFiles(File::isDirectory);
        if (sections != null) for (File section : sections) {
            File[] files = section.listFiles();
            if (files != null) for (File f : files) {
                Matcher m = EXPLORE_FILE.matcher("screens/" + section.getName() + "/" + f.getName());
                if (m.matches()) found.add(new String[]{m.group(2), m.group(0), m.group(1), m.group(3)});
            }
        }
        File[] flat = folder.listFiles();
        if (flat != null) for (File f : flat) {
            Matcher m = REPLAY_FILE.matcher(f.getName());
            if (m.matches()) found.add(new String[]{m.group(1), m.group(0), "", ""});
        }
        found.sort(Comparator.comparingInt((String[] a) -> Integer.parseInt(a[0])).thenComparing(a -> a[1]));
        for (String[] f : found) {
            String image = f[1];
            out.add(new JSONObject().put("number", out.size() + 1).put("title", f[3].replace('-', ' ')).put("section", f[2])
                    .put("image", image).put("xml", image.substring(0, image.length() - 4) + ".xml"));
        }
        return out;
    }

    /** A file of the session named by one of its screens; null when the name is not one the engine writes. */
    static File entry(File folder, String name) {
        if (!ActionPolicy.exportableEntry(name)) return null;
        File f = new File(folder, name);
        return f.isFile() && !Files.isSymbolicLink(f.toPath()) ? f : null;
    }

    /** Sessions on disk, newest first. */
    static List<JSONObject> list(File root) throws JSONException {
        List<JSONObject> out = new ArrayList<>();
        File[] dirs = root.listFiles(f -> f.isDirectory() && validId(f.getName()));
        if (dirs == null) return out;
        Arrays.sort(dirs, Comparator.comparingLong(AgentSessions::started).reversed());
        for (File d : dirs) {
            JSONObject report = report(d);
            JSONObject o = new JSONObject().put("session_id", d.getName()).put("mode", d.getName().substring(0, d.getName().indexOf('-')))
                    .put("bytes", size(d)).put("captures", screens(d).size()).put("finished", report != null);
            if (report != null) o.put("package", report.optString("package")).put("status", report.optString("status"))
                    .put("app_version", report.optString("app_version"));
            o.put("started_at", started(d));
            out.add(o);
        }
        return out;
    }

    static long started(File folder) {
        String name = folder.getName();
        try { return Long.parseLong(name.substring(name.indexOf('-') + 1)); } catch (RuntimeException e) { return folder.lastModified(); }
    }

    /** Deletes old sessions, keeping the newest {@code keep} besides {@code spare}, which is never deleted. */
    static int prune(File root, int keep, String spare) throws JSONException {
        int kept = 0, deleted = 0;
        for (JSONObject s : list(root)) {
            String id = s.getString("session_id");
            if (id.equals(spare) || kept++ < keep) continue;
            if (delete(new File(root, id))) deleted++;
        }
        return deleted;
    }

    /** Removes a session folder and its export. Never follows a symbolic link. */
    static boolean delete(File folder) {
        deleteTree(folder);
        return !folder.exists();
    }

    private static void deleteTree(File f) {
        if (!Files.isSymbolicLink(f.toPath())) { File[] kids = f.listFiles(); if (kids != null) for (File k : kids) deleteTree(k); }
        f.delete();
    }

    private static long size(File f) {
        if (Files.isSymbolicLink(f.toPath())) return 0;
        if (f.isFile()) return f.length();
        File[] kids = f.listFiles();
        long n = 0;
        if (kids != null) for (File k : kids) n += size(k);
        return n;
    }

    /** Name of the archive {@link #zip} writes for a session, inside its folder. */
    static String archiveName(String id) { return id + ".zip"; }

    /** Same layout as the app's export: reports at the top, captures as the engine stored them. */
    static void zip(File folder, OutputStream target) throws IOException {
        ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(target, 64 * 1024));
        for (String name : REPORTS) {
            File f = new File(folder, name);
            if (f.isFile() && !Files.isSymbolicLink(f.toPath())) put(z, name, f);
        }
        List<String> names = new ArrayList<>();
        collect(folder, "", names);
        names.sort(null);
        for (String name : names) put(z, name, new File(folder, name));
        z.finish();
        z.flush();
    }

    private static void collect(File dir, String prefix, List<String> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (Files.isSymbolicLink(k.toPath())) continue;
            String name = prefix + k.getName();
            if (k.isDirectory()) { if (!prefix.isEmpty() || k.getName().equals("screens")) collect(k, name + "/", out); }
            else if (ActionPolicy.exportableEntry(name)) out.add(name);
        }
    }

    private static void put(ZipOutputStream z, String name, File f) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        Files.copy(f.toPath(), z);
        z.closeEntry();
    }

    static String human(long bytes) {
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }
}

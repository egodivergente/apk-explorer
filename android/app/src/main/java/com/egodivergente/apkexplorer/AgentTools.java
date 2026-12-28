package com.egodivergente.apkexplorer;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import com.egodivergente.apkexplorer.McpServer.Result;
import com.egodivergente.apkexplorer.McpServer.ToolError;

/**
 * The MCP tools on the phone. Every session runs the same {@link Engine} as the app, with the same safety rules, in a
 * folder of its own under {@link AgentSessions#ROOT}. One session at a time; the engine lock also keeps it apart from the app.
 */
final class AgentTools implements McpServer.Tools {
    private static final int TREE_LIMIT = 160, OVERVIEW_PAGE = 9;
    /** Above this a PNG goes as JPEG: base64 grows it by a third, and clients refuse images over about 5 MB. */
    private static final int MAX_PNG_BYTES = 3_500_000;
    private static final java.util.regex.Pattern XML_PACKAGE = java.util.regex.Pattern.compile("package=\"([A-Za-z][\\w.]{0,254})\"");
    private final Context context;
    private final AgentPolicy policy;
    private final File root;
    private final Object lock = new Object();
    /** The session this server started last, and the thread that runs it and then writes its reports. */
    private Engine current;
    private Thread worker;

    AgentTools(Context context, AgentPolicy policy, File root) { this.context = context; this.policy = policy; this.root = root; }

    @Override public JSONArray list() throws JSONException { return AgentToolSpec.tools(); }

    @Override public Result call(String name, JSONObject a) throws Exception {
        switch (name) {
            case "list_apps": return listApps(a.optBoolean("all"));
            case "explore": return start(false, a);
            case "observe": return start(true, a);
            case "replay": return replay(a);
            case "start_audit": return startAudit(a);
            case "get_audit": return getAudit(a);
            case "compare_audits": return compareAudits(a);
            case "capture": return capture(a);
            case "status": return status(a);
            case "stop": return stop(a);
            case "list_screens": return listScreens(a);
            case "get_screen": return getScreen(a);
            case "get_overview": return overview(a);
            case "export": return export(a);
            case "list_sessions": return listSessions();
            case "delete_session": return delete(a);
            default: throw new McpServer.UnknownTool(name);
        }
    }

    /** Called when the client goes away: a session left running would keep its virtual display. */
    void shutdown(long waitMs) {
        Engine e; Thread w;
        synchronized (lock) { e = current; w = worker; }
        if (e == null || w == null || !w.isAlive()) return;
        e.halt();
        try { w.join(waitMs); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    // ---------- apps ----------
    private boolean debuggable(ApplicationInfo ai) { return (ai.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0; }

    private void checkAllowed(String pkg) throws ToolError {
        ApplicationInfo ai;
        try { ai = context.getPackageManager().getApplicationInfo(pkg, 0); }
        catch (PackageManager.NameNotFoundException e) { throw new ToolError(Txt.t("App no instalada: ", "App not installed: ") + pkg); }
        if (!policy.allows(pkg, debuggable(ai))) throw new ToolError(policy.refusal(pkg));
    }

    /** Whether the agent may explore the app now; an app no longer installed counts as not debuggable. */
    private boolean allowedNow(String pkg) {
        try { return policy.allows(pkg, debuggable(context.getPackageManager().getApplicationInfo(pkg, 0))); }
        catch (PackageManager.NameNotFoundException e) { return policy.allows(pkg, false); }
    }

    /** The app a session captured: from the running engine, its report or, for an interrupted one, its first hierarchy. */
    private String sessionPackage(String id, File folder) throws Exception {
        Engine e = live(id);
        if (e != null) return e.packageName();
        JSONObject report = AgentSessions.report(folder);
        if (report != null && !report.optString("package").isEmpty()) return report.optString("package");
        for (JSONObject s : AgentSessions.screens(folder)) {
            File xml = AgentSessions.entry(folder, s.optString("xml"));
            if (xml == null || xml.length() > ActionPolicy.MAX_JSON_BYTES * 4L) continue;
            java.util.regex.Matcher m = XML_PACKAGE.matcher(new String(Files.readAllBytes(xml.toPath()), StandardCharsets.UTF_8));
            if (m.find()) return m.group(1);
        }
        return "";
    }

    /**
     * A session whose captures may go to the agent: reading them sends them to its model, so the same rule as exploring
     * applies, with the configuration the server has now (a session made earlier with --allow-any stays closed without it).
     */
    private File readable(String id) throws Exception {
        File folder = existing(id);
        String pkg = sessionPackage(id, folder);
        if (!pkg.isEmpty() && !allowedNow(pkg)) throw new ToolError(policy.refusal(pkg));
        return folder;
    }

    private Result listSessions() throws Exception {
        JSONArray out = new JSONArray();
        for (JSONObject s : AgentSessions.list(root)) {
            String pkg = s.optString("package");
            if (!pkg.isEmpty()) s.put("readable", allowedNow(pkg));
            out.put(s);
        }
        return Result.json(new JSONObject().put("folder", root.getPath()).put("sessions", out));
    }

    private Result listApps(boolean all) throws Exception {
        PackageManager pm = context.getPackageManager();
        List<ResolveInfo> found = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Map<String, JSONObject> apps = new TreeMap<>();
        for (ResolveInfo r : found) {
            ApplicationInfo ai = r.activityInfo == null ? null : r.activityInfo.applicationInfo;
            if (ai == null || apps.containsKey(ai.packageName)) continue;
            boolean dbg = debuggable(ai), ok = policy.allows(ai.packageName, dbg);
            if (!all && !ok) continue;
            JSONObject o = new JSONObject().put("package", ai.packageName).put("label", String.valueOf(pm.getApplicationLabel(ai)))
                    .put("debuggable", dbg).put("allowed", ok);
            try { o.put("version", pm.getPackageInfo(ai.packageName, 0).versionName); } catch (PackageManager.NameNotFoundException ignored) { }
            apps.put(ai.packageName, o);
        }
        JSONObject out = new JSONObject().put("allowed", policy.describe()).put("apps", new JSONArray(apps.values()));
        if (apps.isEmpty()) out.put("hint", Txt.t("No hay apps permitidas: instala una compilación depurable o pide a la persona que arranque el servidor con --allow PAQUETE.",
                "No app is allowed: install a debuggable build or ask the person to start the server with --allow PACKAGE."));
        return Result.json(out);
    }

    // ---------- sessions ----------
    private Result start(boolean observe, JSONObject a) throws Exception {
        String pkg = AgentPolicy.packageArg(a);
        checkAllowed(pkg);
        return launch(observe ? Engine.observe(context, pkg) : new Engine(context, pkg, AgentPolicy.maxScreens(a)));
    }

    private Result replay(JSONObject a) throws Exception {
        String plan = planOf(a), pkg = planPackage(plan);
        checkAllowed(pkg);
        Engine e;
        try { e = new Engine(context, pkg, plan); }
        catch (IOException ex) { throw new ToolError(ex.getMessage()); }
        return launch(e);
    }
    private static String planPackage(String plan) throws ToolError {
        try { return ActionPolicy.parsePlan(plan, null).optString("package"); }
        catch (IllegalArgumentException e) { throw new ToolError(e.getMessage()); }
    }
    /** What to repeat: a finished session of this server or the content of an export. */
    private String planOf(JSONObject a) throws Exception {
        String plan;
        if (a.has("route")) {
            Object r = a.get("route");
            String bad = Txt.t("«route» debe ser el agent.json o el route.json de un ZIP exportado.", "\"route\" must be the agent.json or the route.json of an exported ZIP.");
            JSONObject given;
            try { given = r instanceof JSONObject ? (JSONObject) r : new JSONObject(String.valueOf(r)); }
            catch (JSONException x) { throw new ToolError(bad); }
            // agent.json carries the route and the screens the reference kept; route.json alone keeps one at every step.
            JSONObject inner = given.optJSONObject("route");
            try { plan = (inner != null && given.has("states") ? ActionPolicy.withCaptureSteps(new JSONObject(inner.toString()), given.optJSONArray("states")) : given).toString(); }
            catch (JSONException x) { throw new ToolError(bad); }
        } else {
            File folder = existing(AgentPolicy.sessionArg(a, "reference_session_id"));
            File route = new File(folder, "route.json");
            JSONObject report = AgentSessions.report(folder);
            if (!route.isFile() || report == null || route.length() > ActionPolicy.MAX_JSON_BYTES)
                throw new ToolError(Txt.t("Esa sesión no tiene un recorrido terminado que repetir.", "That session has no finished run to repeat."));
            JSONObject parsed = new JSONObject(new String(Files.readAllBytes(route.toPath()), StandardCharsets.UTF_8));
            plan = ActionPolicy.withCaptureSteps(parsed, report.optJSONArray("states")).toString();
        }
        return plan;
    }

    // ---------- audits ----------
    private Result startAudit(JSONObject a) throws Exception {
        AuditRequest r = AgentAudit.request(a, AgentAudit.mode(a).equals("replay") ? planOf(a) : "");
        checkAllowed(r.pkg);
        Engine e;
        try { e = Engine.audit(context, r); }
        catch (IOException ex) { throw new ToolError(ex.getMessage()); }
        return launch(e);
    }

    /** The technical files of a finished audit, checked the same way as those of an archive. */
    private Map<String, JSONObject> audit(String id) throws Exception {
        Engine e = live(id);
        if (e != null && !ended(e)) throw new ToolError(Txt.t("Esa sesión sigue en marcha: espera con status o llama a stop.", "That session is still running: wait with status or call stop."));
        File folder = readable(id);
        JSONObject report = AgentSessions.report(folder);
        Map<String, JSONObject> f = AgentAudit.read(folder, report == null ? null : report.optString("package"));
        if (!f.containsKey(AuditFiles.ISSUES)) throw new ToolError(Txt.t("Esa sesión no es una auditoría terminada: empieza una con start_audit.", "That session is not a finished audit: start one with start_audit."));
        return f;
    }
    private Result getAudit(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        return Result.json(AgentAudit.part(audit(id), a).put("session_id", id));
    }
    private Result compareAudits(JSONObject a) throws Exception {
        String before = AgentPolicy.sessionArg(a, "before"), after = AgentPolicy.sessionArg(a, "after");
        if (before.equals(after)) throw new ToolError(Txt.t("Son la misma sesión.", "Both are the same session."));
        return Result.json(AgentAudit.compare(audit(before), audit(after), a.optString("issue_id").trim()).put("before", before).put("after", after));
    }

    private Result launch(Engine e) throws Exception {
        synchronized (lock) {
            if (worker != null && worker.isAlive())
                throw new ToolError(Txt.t("Ya hay una sesión en marcha: ", "A session is already running: ") + current.id()
                        + Txt.t(". Espera a que termine o llama a stop.", ". Wait for it to end or call stop."));
            if (!root.isDirectory() && !root.mkdirs()) throw new ToolError(Txt.t("No se pudo crear ", "Could not create ") + root);
            e.inFolder(AgentSessions.folder(root, e.id()));
            current = e;
            worker = new Thread(() -> {
                e.run();
                try { e.writeReports(); } catch (Exception x) { System.err.println("apk-explorer mcp: reports not written: " + x); }
                // Old sessions go only after this one ran: a refused one (busy) must not delete anything.
                if (!e.refusedAtStart()) {
                    try { AgentSessions.prune(root, AgentSessions.KEEP - 1, e.id()); } catch (Exception x) { System.err.println("apk-explorer mcp: prune: " + x); }
                }
            }, "agent-" + e.id());
            worker.start();
        }
        // A refusal (another session, the app open on the main screen…) comes within the first moments: report it now.
        long until = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < until && "preparing".equals(e.statusData().optString("state")) && worker.isAlive()) Thread.sleep(100);
        JSONObject s = statusOf(e);
        if (s.optBoolean("running")) s.put("next", Txt.t("Llama a status con session_id y wait_seconds=50 hasta que termine.", "Call status with session_id and wait_seconds=50 until it ends."));
        return Result.json(s);
    }

    private JSONObject statusOf(Engine e) throws JSONException {
        // Read the engine first: if it ends right now, the worker is still alive writing its reports, and that is "saving".
        JSONObject s = e.statusData();
        Thread w;
        synchronized (lock) { w = e == current ? worker : null; }
        if (!s.optBoolean("running") && w != null && w.isAlive()) s.put("state", "saving").put("running", true);
        s.put("folder", e.sessionFolder().getPath());
        if (!s.optBoolean("running")) {
            JSONObject report = AgentSessions.report(e.sessionFolder());
            if (report != null) addOutcome(s, report);
            else if (e.refusedAsBusy()) s.put("status", "busy");
        }
        return s;
    }

    private static void addOutcome(JSONObject s, JSONObject report) throws JSONException {
        s.put("status", report.optString("status"));
        if (report.has("error")) s.put("error", report.optString("error"));
        if (report.has("app_version")) s.put("app_version", report.optString("app_version"));
        if (report.has("terminal_reason")) s.put("reason", report.optString("terminal_reason"));
    }

    private Engine live(String id) {
        synchronized (lock) { return current != null && current.id().equals(id) ? current : null; }
    }

    private boolean ended(Engine e) {
        synchronized (lock) { return e != current || worker == null || !worker.isAlive(); }
    }

    private File existing(String id) throws ToolError {
        File folder = AgentSessions.folder(root, id);
        if (!folder.isDirectory() && live(id) == null) throw new ToolError(Txt.t("No existe la sesión ", "There is no session ") + id);
        return folder;
    }

    private Result status(JSONObject a) throws Exception {
        String id = a.optString("session_id", "").trim();
        if (id.isEmpty()) {
            synchronized (lock) { if (current != null) id = current.id(); }
            if (id.isEmpty()) {
                List<JSONObject> all = AgentSessions.list(root);
                if (all.isEmpty()) return Result.json(new JSONObject().put("state", "idle").put("running", false).put("sessions", 0));
                id = all.get(0).getString("session_id");
            }
        } else id = AgentPolicy.sessionArg(a, "session_id");
        Engine e = live(id);
        if (e != null) {
            long until = System.currentTimeMillis() + AgentPolicy.waitSeconds(a) * 1000L;
            while (!ended(e) && System.currentTimeMillis() < until) Thread.sleep(250);
            return Result.json(statusOf(e));
        }
        File folder = existing(id);
        JSONObject report = AgentSessions.report(folder);
        JSONObject s = new JSONObject().put("session_id", id).put("running", false).put("mode", id.substring(0, id.indexOf('-')))
                .put("captures", AgentSessions.screens(folder).size()).put("folder", folder.getPath());
        if (report == null) s.put("state", "interrupted").put("reason", Txt.t("el servidor se cerró antes de que terminara", "the server closed before it ended"));
        else {
            s.put("state", "error".equals(report.optString("status")) ? "error" : "finished").put("package", report.optString("package"));
            addOutcome(s, report);
        }
        return Result.json(s);
    }

    private Result stop(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        Engine e = live(id);
        if (e == null || ended(e)) throw new ToolError(Txt.t("Esa sesión no está en marcha.", "That session is not running."));
        e.halt();
        long until = System.currentTimeMillis() + 15000;
        while (!ended(e) && System.currentTimeMillis() < until) Thread.sleep(200);
        return Result.json(statusOf(e));
    }

    private Result capture(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        Engine e = live(id);
        if (e == null || !e.running) throw new ToolError(Txt.t("Esa sesión no está en marcha.", "That session is not running."));
        if (!"observe".equals(e.mode())) throw new ToolError(Txt.t("capture solo sirve en una sesión de observe.", "capture only works in an observe session."));
        String answer = e.requestCapture();
        JSONObject s = e.statusData();
        return Result.json(new JSONObject().put("result", answer).put("captured", answer.startsWith(Txt.t("Capturada ", "Captured ")))
                .put("refused", Engine.isRefusal(answer)).put("captures", s.optInt("captures")));
    }

    private Result delete(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        Engine e = live(id);
        if (e != null && !ended(e)) throw new ToolError(Txt.t("Esa sesión sigue en marcha: llama antes a stop.", "That session is still running: call stop first."));
        File folder = existing(id);
        boolean gone = AgentSessions.delete(folder);
        synchronized (lock) { if (current != null && current.id().equals(id)) { current = null; worker = null; } }
        return Result.json(new JSONObject().put("session_id", id).put("deleted", gone));
    }

    private Result export(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        Engine e = live(id);
        if (e != null && !ended(e)) throw new ToolError(Txt.t("Esa sesión sigue en marcha.", "That session is still running."));
        File folder = readable(id);
        if (AgentSessions.report(folder) == null) throw new ToolError(Txt.t("Esa sesión no terminó bien y no tiene informe.", "That session did not end properly and has no report."));
        // A name of its own: two exports at once must not write into the same file.
        File zip = new File(folder, AgentSessions.archiveName(id)), tmp = new File(folder, AgentSessions.archiveName(id) + "." + System.nanoTime() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { AgentSessions.zip(folder, out); }
        catch (IOException x) { tmp.delete(); throw x; }
        if (!tmp.renameTo(zip)) { tmp.delete(); throw new ToolError(Txt.t("No se pudo guardar el ZIP", "The ZIP could not be saved")); }
        return Result.json(new JSONObject().put("session_id", id).put("path", zip.getPath()).put("bytes", zip.length())
                .put("size", AgentSessions.human(zip.length())).put("adb", "adb pull " + zip.getPath())
                .put("termux", "rish -c 'cat " + zip.getPath() + "' > " + zip.getName()));
    }

    // ---------- captures ----------
    private Result listScreens(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        File folder = readable(id);
        Engine e = live(id);
        JSONObject out = new JSONObject().put("session_id", id).put("running", e != null && !ended(e)).put("screens", new JSONArray(AgentSessions.screens(folder)));
        JSONObject report = AgentSessions.report(folder);
        if (report != null) {
            out.put("package", report.optString("package")).put("status", report.optString("status"));
            if (report.has("pending_actions")) out.put("pending_actions", report.optInt("pending_actions"));
            if (report.has("stop_reason")) out.put("stop_reason", report.optString("stop_reason"));
        }
        return Result.json(out);
    }

    private JSONObject screen(File folder, int number) throws Exception {
        List<JSONObject> all = AgentSessions.screens(folder);
        if (number < 1 || number > all.size())
            throw new ToolError(Txt.t("No hay captura ", "There is no capture ") + number + Txt.t("; la sesión tiene ", "; the session has ") + all.size());
        return all.get(number - 1);
    }

    private int density(File folder, String id) {
        JSONObject report = AgentSessions.report(folder);
        JSONObject env = report == null ? null : report.optJSONObject("environment");
        if (env != null && env.optInt("density_dpi") > 0) return env.optInt("density_dpi");
        return id.startsWith("observe-") ? context.getResources().getConfiguration().densityDpi : 320;
    }

    private Result getScreen(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        File folder = readable(id);
        int number = AgentPolicy.positive(a, "number", 0, 9999);
        if (number == 0) throw new ToolError("number: 1-9999");
        JSONObject s = screen(folder, number);
        File image = AgentSessions.entry(folder, s.getString("image"));
        if (image == null) throw new ToolError(Txt.t("Falta la imagen de la captura ", "The image of capture is missing: ") + number);
        String format = a.optString("format", "jpeg");
        if (!format.equals("jpeg") && !format.equals("png")) throw new ToolError("format: jpeg or png");
        int maxSide = AgentPolicy.positive(a, "max_side", 0, 4000);
        if (maxSide != 0 && maxSide < 160) throw new ToolError("max_side: 160-4000");
        byte[] png = Files.readAllBytes(image.toPath());
        if (!completePng(png)) throw new ToolError(Txt.t("La captura aún se está guardando; pídela otra vez en un momento.", "The capture is still being saved; ask for it again in a moment."));
        boolean tooLarge = format.equals("png") && maxSide == 0 && png.length > MAX_PNG_BYTES;
        if (tooLarge) format = "jpeg";
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(png, 0, png.length, bounds);
        BitmapFactory.Options fit = new BitmapFactory.Options();
        fit.inSampleSize = sample(bounds.outWidth, bounds.outHeight, maxSide);
        String data, mime;
        int w = bounds.outWidth, h = bounds.outHeight;
        if (format.equals("png") && (maxSide == 0 || Math.max(w, h) <= maxSide)) { data = Base64.encodeToString(png, Base64.NO_WRAP); mime = "image/png"; }
        else {
            Bitmap b = BitmapFactory.decodeByteArray(png, 0, png.length, fit);
            if (b == null) throw new ToolError(Txt.t("La captura no se puede leer", "The capture cannot be read"));
            Bitmap out = b;
            w = b.getWidth(); h = b.getHeight();
            if (maxSide > 0 && Math.max(w, h) > maxSide) {
                double k = maxSide / (double) Math.max(w, h);
                out = Bitmap.createScaledBitmap(b, Math.max(1, (int) Math.round(w * k)), Math.max(1, (int) Math.round(h * k)), true);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            boolean jpeg = format.equals("jpeg");
            out.compress(jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, jpeg ? 88 : 100, bytes);
            w = out.getWidth(); h = out.getHeight();
            if (out != b) out.recycle();
            b.recycle();
            data = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
            mime = jpeg ? "image/jpeg" : "image/png";
        }
        JSONObject info = new JSONObject(s.toString()).put("session_id", id).put("width", w).put("height", h)
                .put("captured_size", new JSONArray(new int[]{bounds.outWidth, bounds.outHeight}));
        if (maxSide == 0 && w < bounds.outWidth) info.put("size_note", Txt.t("Captura larga: va a menor tamaño. El PNG entero está en la exportación.", "Long capture: sent smaller. The whole PNG is in the export."));
        if (tooLarge) info.put("format_note", Txt.t("El PNG pasa de 3,5 MB: va en JPEG. Para PNG, indica max_side.", "The PNG is over 3.5 MB: sent as JPEG. For PNG, give max_side."));
        if (a.optBoolean("include_tree", true)) {
            File xml = AgentSessions.entry(folder, s.optString("xml"));
            if (xml != null) {
                try { info.put("tree", ScreenTree.summary(new String(Files.readAllBytes(xml.toPath()), StandardCharsets.UTF_8), density(folder, id), TREE_LIMIT)); }
                catch (Exception x) { info.put("tree_error", Txt.t("La jerarquía de esta captura no se puede leer", "The hierarchy of this capture cannot be read")); }
            }
            info.put("note", Txt.t("Los límites están en píxeles de la captura original. [oculto] = texto de un campo o contraseña, tapado en la imagen.",
                    "Bounds are in pixels of the original capture. [oculto] = text of a field or password, painted black in the image."));
        }
        return new Result().addImage(data, mime).addText(info.toString());
    }

    /** Long captures are decoded smaller from the start, so none of them is ever held whole in memory. */
    static int sample(int w, int h, int maxSide) {
        int k = 1;
        while ((long) (w / k) * (h / k) > 12_000_000L || maxSide > 0 && Math.max(w, h) / (k * 2) >= maxSide) k *= 2;
        return k;
    }

    private Result overview(JSONObject a) throws Exception {
        String id = AgentPolicy.sessionArg(a, "session_id");
        File folder = readable(id);
        int page = AgentPolicy.positive(a, "page", 1, 999);
        List<JSONObject> all = AgentSessions.screens(folder);
        int pages = Math.max(1, (all.size() + OVERVIEW_PAGE - 1) / OVERVIEW_PAGE);
        if (all.isEmpty()) throw new ToolError(Txt.t("La sesión aún no tiene capturas.", "The session has no captures yet."));
        if (page > pages) throw new ToolError(Txt.t("Solo hay ", "There are only ") + pages + Txt.t(" páginas", " pages"));
        List<JSONObject> batch = all.subList((page - 1) * OVERVIEW_PAGE, Math.min(all.size(), page * OVERVIEW_PAGE));
        final int cellW = 240, cellH = 534, label = 40, gap = 12;
        int cols = Math.min(3, batch.size()), rows = (batch.size() + 2) / 3;
        Bitmap sheet = Bitmap.createBitmap(cols * cellW + (cols + 1) * gap, rows * (cellH + label) + (rows + 1) * gap, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sheet);
        canvas.drawColor(Color.rgb(0x11, 0x15, 0x1d));
        Paint ink = new Paint();
        ink.setColor(Color.rgb(0xe5, 0xea, 0xfa));
        Paint frame = new Paint(Paint.FILTER_BITMAP_FLAG);
        JSONArray listed = new JSONArray();
        for (int i = 0; i < batch.size(); i++) {
            JSONObject s = batch.get(i);
            int x = gap + (i % 3) * (cellW + gap), y = gap + (i / 3) * (cellH + label + gap);
            for (int[] r : numberBlocks(s.getInt("number"), x + 2, y + 8, 5)) canvas.drawRect(r[0], r[1], r[2], r[3], ink);
            File image = AgentSessions.entry(folder, s.getString("image"));
            Bitmap b = image == null ? null : decodeSmall(image, cellW, cellH);
            if (b != null) {
                double k = Math.min(cellW / (double) b.getWidth(), cellH / (double) b.getHeight());
                int dw = (int) Math.round(b.getWidth() * k), dh = (int) Math.round(b.getHeight() * k);
                int dx = x + (cellW - dw) / 2, dy = y + label + (cellH - dh) / 2;
                canvas.drawBitmap(b, null, new Rect(dx, dy, dx + dw, dy + dh), frame);
                b.recycle();
            }
            listed.put(new JSONObject().put("number", s.getInt("number")).put("title", s.optString("title")));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        sheet.compress(Bitmap.CompressFormat.JPEG, 85, bytes);
        sheet.recycle();
        return new Result().addImage(Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP), "image/jpeg")
                .addText(new JSONObject().put("session_id", id).put("page", page).put("pages", pages).put("screens", listed).toString());
    }

    /** 3×5 dot digits, row by row. */
    private static final String[] DIGITS = {"111101101101111", "010110010010111", "111001111100111", "111001111001111", "101101111001001",
            "111100111001111", "111100111101111", "111001001001001", "111101111101111", "111101111001111"};

    /**
     * Squares that draw a capture number (at least two digits) from (x, y), each dot cell px wide.
     * The sheet does not draw text: a shell process cannot load the system fonts on recent Android,
     * and drawText then aborts it, so the titles go in the text of the reply.
     */
    static List<int[]> numberBlocks(int number, int x, int y, int cell) {
        String digits = String.format(java.util.Locale.ROOT, "%02d", Math.max(0, number));
        List<int[]> out = new java.util.ArrayList<>();
        for (int d = 0; d < digits.length(); d++) {
            String glyph = DIGITS[digits.charAt(d) - '0'];
            int left = x + d * 4 * cell;
            for (int i = 0; i < glyph.length(); i++)
                if (glyph.charAt(i) == '1') {
                    int cx = left + (i % 3) * cell, cy = y + (i / 3) * cell;
                    out.add(new int[]{cx, cy, cx + cell, cy + cell});
                }
        }
        return out;
    }

    /** The whole file is there: PNG signature at the start and the IEND chunk at the end. */
    static boolean completePng(byte[] b) {
        int n = b.length;
        return n >= 20 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                && b[n - 8] == 'I' && b[n - 7] == 'E' && b[n - 6] == 'N' && b[n - 5] == 'D';
    }

    /** Decodes at about the size it will be drawn, so a page of nine captures never holds nine full bitmaps. */
    private static Bitmap decodeSmall(File f, int w, int h) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int sample = 1;
        while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getPath(), d);
    }
}

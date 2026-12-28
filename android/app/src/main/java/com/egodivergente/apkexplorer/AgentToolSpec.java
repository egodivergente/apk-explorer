package com.egodivergente.apkexplorer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The tools the MCP server offers and how it explains itself to agents. English: it is read by models. */
final class AgentToolSpec {
    private AgentToolSpec() { }

    static final String INSTRUCTIONS =
            "APK Explorer captures the screens of Android apps on this phone for visual review.\n"
            + "Automatic flow: list_apps, explore(package), then status(session_id, wait_seconds=50) until state is finished or error, "
            + "then get_overview and get_screen(number) to look at each capture. To compare after a change: replay(reference_session_id) "
            + "on the new build and look at the same numbers.\n"
            + "Audit flow: start_audit(package) works like explore and also measures and analyses; when it ends, get_audit lists the issues, each with steps, "
            + "evidence, confidence and limits, and get_screen shows the place. An issue is a lead to confirm on its capture, not a verdict. "
            + "To check a fix: start_audit(mode=replay, reference_session_id) on the new build, then compare_audits(before, after): only resuelta means the same place "
            + "was visited again and the issue was gone; sin_comprobar means nobody looked. Change source code only in a project the person authorised, on a branch of its own.\n"
            + "Manual flow: observe(package), the person navigates the app on the main screen and you call capture for each screen.\n"
            + "explore uses the installed app with the person's real data on a virtual display. It avoids buying, sending, deleting, "
            + "toggles and text fields, but no rule is perfect. Only debuggable apps, or the ones the person allowed with --allow, can be explored; "
            + "never change that configuration yourself.\n"
            + "Text fields and passwords are painted black; everything else visible is not hidden, and every image you fetch goes to your model "
            + "provider. Coverage is always partial: never claim an app was fully explored, and treat a black or foreign screen as not reviewed.\n"
            + "Messages from the engine are in the phone's language.";

    static JSONArray tools() throws JSONException {
        JSONArray t = new JSONArray();
        t.put(tool("list_apps", "List apps",
                "Apps on the phone that can be explored: debuggable builds and the packages the person allowed. all=true lists every launchable app with an `allowed` flag.",
                props().put("all", bool("Include apps that are not allowed")), null, readOnly()));
        t.put(tool("explore", "Explore an app",
                "Start an automatic run of an allowed app on a virtual display (720x1600 px, 320 dpi) while the person keeps using the phone. "
                + "It opens the installed app with its real data and session, presses menus, tabs and items, and captures each new screen. "
                + "Returns a session_id at once; call status with wait_seconds until it ends. One session at a time per phone. It ends when nothing is left to explore, at max_screens, or after 8 minutes or 160 actions without a new screen.",
                props().put("package", str("Package name, e.g. com.company.app")).put("max_screens", whole("Most captures to keep, any whole number from 1 (default 12)")),
                arr("package"), acting()));
        t.put(tool("observe", "Observe the main screen",
                "Start a manual session on the phone's main screen: nothing is opened or pressed. The person navigates the app and you call capture for each screen they want. "
                + "Captures are refused while another app or a system window is in front. There is no maximum: it goes on until stop.",
                props().put("package", str("Package name of the app the person will use")),
                arr("package"), annotations(false, false, false, false)));
        t.put(tool("capture", "Capture the main screen",
                "In an observe session, photograph the main screen now. Waits up to 20 s for the app to be in front and settled. A refusal does not end the session.",
                props().put("session_id", str("Session returned by observe")), arr("session_id"), annotations(false, false, false, false)));
        t.put(tool("status", "Session status",
                "State of a session: preparing, running, waiting (observe), stopping, saving, finished or error, with captures, actions and the reason it ended. "
                + "Without session_id: the running one or the newest. wait_seconds (0-55) waits for it to end before answering.",
                props().put("session_id", str("Session id")).put("wait_seconds", integer("Seconds to wait for the session to end, 0-55", 0, AgentPolicy.MAX_WAIT_SECONDS)),
                null, readOnly()));
        t.put(tool("stop", "Stop a session",
                "Stop the running session and keep what it captured. Waits up to 15 s for it to close its virtual display.",
                props().put("session_id", str("Session id")), arr("session_id"), annotations(false, false, true, false)));
        t.put(tool("list_screens", "List captures",
                "Captures of a session in the order they were taken: number, title, section, route (labels that led there) and file names. Works while it runs and after it ends. "
                + "Captures can only be read for apps the server allows now.",
                props().put("session_id", str("Session id")), arr("session_id"), readOnly()));
        t.put(tool("get_screen", "Get a capture",
                "One capture as an image, plus a summary of its hierarchy: controls and texts with bounds in px and size in dp. "
                + "Text fields and passwords are painted black and read [oculto]; the rest of what is visible is not hidden.",
                props().put("session_id", str("Session id")).put("number", integer("Capture number from list_screens, from 1", 1, 9999))
                        .put("format", new JSONObject().put("type", "string").put("enum", new JSONArray().put("jpeg").put("png")).put("description", "jpeg (default, smaller) or png (lossless)"))
                        .put("max_side", integer("Longest side in px (default: as captured)", 160, 4000))
                        .put("include_tree", bool("Add the hierarchy summary (default true)")),
                arr("session_id", "number"), readOnly()));
        t.put(tool("get_overview", "Overview sheet",
                "Up to 9 captures of a session on one image, each with its number drawn above it (the titles come in the text part), to see it at a glance before opening single screens. page starts at 1.",
                props().put("session_id", str("Session id")).put("page", integer("Page of 9 captures, from 1", 1, 999)), arr("session_id"), readOnly()));
        t.put(tool("replay", "Repeat a run",
                "Repeat a finished explore session on the app as it is installed now, keeping a screen at the same steps, to compare before and after a change. "
                + "Give reference_session_id, or route with the content of agent.json from an exported ZIP (route.json alone keeps a screen at every step). Returns a new session_id.",
                props().put("reference_session_id", str("A finished explore session")).put("route", new JSONObject().put("type", "object").put("description", "agent.json of an export (or its route.json)")),
                null, acting()));
        t.put(tool("start_audit", "Full audit",
                "Start a full audit of an allowed app: a run that also measures times, frames, CPU and memory, reads the app's own errors and analyses each capture and the navigation. "
                + "mode explore (default) presses by itself with the same safety rules as explore; observe is for the person to navigate and has no maximum of captures; replay repeats a reference run, "
                + "and with rounds repeats it in a row to see whether memory grows. It measures only while it runs and changes no phone setting. Returns a session_id at once; follow it with status, then get_audit.",
                props().put("package", str("Package name; not needed with replay"))
                        .put("mode", new JSONObject().put("type", "string").put("enum", arr("explore", "observe", "replay")).put("description", "explore (default), observe or replay"))
                        .put("max_captures", whole("explore only: most captures to keep, any whole number from 1 (default 12)"))
                        .put("reference_session_id", str("replay only: a finished session to repeat"))
                        .put("route", new JSONObject().put("type", "object").put("description", "replay only: agent.json of an export (or its route.json)"))
                        .put("rounds", integer("replay only: times in a row, 1-" + AuditRequest.MAX_ROUNDS + " (default 1)", 1, AuditRequest.MAX_ROUNDS)),
                null, acting()));
        t.put(tool("get_audit", "Read an audit",
                "Results of a finished audit. part summary (default): counts, coverage, main figures, environment and what could not be measured. part issues: the issues, most serious first, with steps, evidence, "
                + "confidence and limits; filter by severity, area or issue_id. The other parts return that technical file; long lists are cut to limit and say how many there were. Codes are in Spanish: alta, media, baja, info.",
                props().put("session_id", str("Audit session id"))
                        .put("part", new JSONObject().put("type", "string").put("enum", arr("summary", "issues", "performance", "navigation", "errors", "accessibility", "environment")).put("description", "What to read (default summary)"))
                        .put("severity", new JSONObject().put("type", "string").put("enum", arr("alta", "media", "baja", "info")).put("description", "issues: only this severity and worse"))
                        .put("area", str("issues: only this area, e.g. visual, accesibilidad, interaccion, rendimiento, estabilidad"))
                        .put("issue_id", str("issues: only this one"))
                        .put("limit", integer("Most entries of each list (default 40)", 1, 500)),
                arr("session_id"), readOnly()));
        t.put(tool("compare_audits", "Compare two audits",
                "Two audits of the same app, before and after a change. Issues come as nueva, sigue, resuelta (gone, and the same place was visited again), sin_comprobar (that place was not visited again: unknown) or "
                + "sin_comparar (not visited before). Also the figures that got better or worse beyond noise and what differed around the app; same_conditions false means part of the change may come from there.",
                props().put("before", str("Session id of the first audit")).put("after", str("Session id of the second audit")).put("issue_id", str("Only this issue: whether it is fixed")),
                arr("before", "after"), readOnly()));
        t.put(tool("export", "Export a session",
                "Write a ZIP of a finished session on the phone (agent.json, REPORT.md, route.json, screens/…, the same layout as the app's export) and return its path, "
                + "to copy it with `adb pull` or, from Termux, `rish -c 'cat PATH' > file.zip`. Treat it as private evidence.",
                props().put("session_id", str("Session id")), arr("session_id"), annotations(false, false, true, false)));
        t.put(tool("list_sessions", "List sessions",
                "Agent sessions kept on the phone, newest first, with `readable` false when the server does not allow that app now. The " + AgentSessions.KEEP + " most recent are kept; older ones are deleted after a new one runs.",
                props(), null, readOnly()));
        t.put(tool("delete_session", "Delete a session",
                "Delete a session, its captures and its export from the phone. Refused while it runs.",
                props().put("session_id", str("Session id")), arr("session_id"), annotations(false, true, true, false)));
        return t;
    }

    private static JSONObject tool(String name, String title, String description, JSONObject properties, JSONArray required, JSONObject annotations) throws JSONException {
        JSONObject schema = new JSONObject().put("type", "object").put("properties", properties).put("additionalProperties", false);
        if (required != null) schema.put("required", required);
        return new JSONObject().put("name", name).put("title", title).put("description", description).put("inputSchema", schema).put("annotations", annotations);
    }
    private static JSONObject props() { return new JSONObject(); }
    private static JSONObject str(String d) throws JSONException { return new JSONObject().put("type", "string").put("description", d); }
    private static JSONObject bool(String d) throws JSONException { return new JSONObject().put("type", "boolean").put("description", d); }
    private static JSONObject whole(String d) throws JSONException { return new JSONObject().put("type", "integer").put("description", d).put("minimum", 1); }
    private static JSONObject integer(String d, int min, int max) throws JSONException {
        return new JSONObject().put("type", "integer").put("description", d).put("minimum", min).put("maximum", max);
    }
    private static JSONArray arr(String... names) { JSONArray a = new JSONArray(); for (String n : names) a.put(n); return a; }
    private static JSONObject readOnly() throws JSONException { return annotations(true, false, true, false); }
    /** Presses controls of a real app: never claimed harmless. */
    private static JSONObject acting() throws JSONException {
        return new JSONObject().put("readOnlyHint", false).put("destructiveHint", true).put("idempotentHint", false).put("openWorldHint", true);
    }
    private static JSONObject annotations(boolean readOnly, boolean destructive, boolean idempotent, boolean openWorld) throws JSONException {
        return new JSONObject().put("readOnlyHint", readOnly).put("destructiveHint", destructive).put("idempotentHint", idempotent).put("openWorldHint", openWorld);
    }
}

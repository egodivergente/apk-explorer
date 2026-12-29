package com.egodivergente.apkexplorer;

import java.util.*;

/** Human-readable outputs of an exploration: REPORT.md (agents and people) and index.html (gallery). */
public final class AuditReport {
    private AuditReport() {}

    public static final class Meta {
        public String pkg = "", appVersion = "", device = "", status = "", stopReason = "", mode = "";
        public long durationMs; public int captureLimit; public boolean resumed;
        public double avgSettleMs, maxSettleMs; public int settleSamples;
        /** Manual observation: captures the person asked for and how many were refused (app not visible, repeated…). */
        public int captureRequests, captureRejected;
        /** Screen id to its video, in the archive. */
        public final Map<String, String> videos = new HashMap<>();
        /** What was done and what followed (interactions.json), or null. */
        public org.json.JSONObject interactions;
    }

    public static boolean observe(Meta meta) { return "observe".equals(meta.mode); }

    /** What the screens add after the capture count. Whoever pressed Stop does not need to be told so; the report still says it. */
    static String shownReason(String status, String stopReason) {
        String reason = terminalReason(status, stopReason);
        return reason.endsWith("por la persona") || reason.endsWith("by the person") ? "" : reason;
    }

    /** Human terminal reason; never empty once a session ended. */
    public static String terminalReason(String status, String stopReason) {
        if (stopReason != null && !stopReason.isEmpty()) return stopReason.equals(ExplorationModel.COMPLETE) ? Txt.t("no quedan acciones seguras pendientes", "no safe actions left") : stopReason;
        switch (status == null ? "" : status) {
            case "stopped": return Txt.t("detenido por la persona","stopped by the person");
            case "error": return Txt.t("error del motor","engine error");
            case "external_boundary": return Txt.t("la app salió a otra app","the app switched to another app");
            case "replay_complete": return Txt.t("recorrido repetido completo","the whole run was repeated");
            case "": return "";
            default: return Txt.t("fin de la sesión","end of the session");
        }
    }

    /** What the status codes of agent.json mean, for people. */
    static String result(String status) {
        switch (status == null ? "" : status) {
            case "finished_complete": case "replay_complete": return Txt.t("completo", "complete");
            case "stopped": return Txt.t("detenido", "stopped");
            case "error": return "error";
            case "external_boundary": return Txt.t("parado al salir de la app", "stopped on leaving the app");
            default: return Txt.t("parcial", "partial");
        }
    }

    /** Machine-readable status for the UI. Every key is always present. */
    public static org.json.JSONObject statusJson(String sessionId, String state, String mode, String pkg, String message,
                                                 int captures, int actions, int max, String reason, String lastCapture) {
        try {
            return new org.json.JSONObject().put("session_id", sessionId).put("state", state)
                    .put("running", !state.equals("idle") && !state.equals("finished") && !state.equals("error"))
                    .put("mode", mode).put("package", pkg).put("message", message).put("captures", captures).put("actions", actions)
                    .put("max", max).put("reason", reason).put("coverage_complete", false).put("last_capture", lastCapture);
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }

    public static String markdown(ExplorationModel m, Meta meta) {
        StringBuilder s = new StringBuilder();
        s.append(Txt.t("# Auditoría visual · ","# Visual audit · ")).append(meta.pkg).append("\n\n");
        s.append(Txt.t("- Versión de la app: ","- App version: ")).append(meta.appVersion).append("\n");
        s.append(Txt.t("- Dispositivo: ","- Device: ")).append(meta.device).append("\n");
        s.append(Txt.t("- Resultado: **", "- Result: **")).append(result(meta.status)).append("**\n");
        s.append(Txt.t("- Modo: ","- Mode: ")).append(observe(meta) ? Txt.t("observación manual de la pantalla principal (sin pulsar nada; solo se desplaza al pedir una captura larga)", "manual observation of the main screen (nothing is pressed; it only scrolls when a long capture is asked for)") : meta.mode.equals("replay") ? Txt.t("repetición de recorrido", "repeated run") : Txt.t("exploración automática en pantalla virtual", "automatic exploration on a virtual display")).append("\n");
        s.append(Txt.t("- Motivo de fin: ","- Reason it ended: ")).append(terminalReason(meta.status, meta.stopReason)).append("\n");
        s.append(Txt.t("- Duración: ","- Duration: ")).append(String.format(Locale.ROOT, "%.1f s", meta.durationMs / 1000.0)).append(meta.resumed ? Txt.t(" (sesión reanudada)", " (resumed session)") : "").append("\n\n");

        s.append(Txt.t("## Resumen\n\n| Métrica | Valor |\n|---|---|\n", "## Summary\n\n| Metric | Value |\n|---|---|\n"));
        s.append(Txt.t("| Pantallas distintas encontradas | ","| Different screens found | ")).append(m.screens.size()).append(" |\n");
        s.append(observe(meta) ? Txt.t("| Capturas guardadas (una por petición, aunque se repitan) | ","| Captures saved (one per request, even if repeated) | ") : Txt.t("| Capturas guardadas (todas con información nueva) | ","| Captures saved (all with new information) | ")).append(m.capturedCount()).append(" |\n");
        if (!observe(meta)) s.append(Txt.t("| Observaciones repetidas descartadas (sin captura) | ","| Repeated observations discarded (no capture) | ")).append(m.duplicateObservations).append(" |\n");
        if (observe(meta)) s.append(Txt.t("| Capturas pedidas / rechazadas | ","| Captures requested / refused | ")).append(meta.captureRequests).append(" / ").append(meta.captureRejected).append(" |\n");
        else s.append(Txt.t("| Acciones realizadas | ","| Actions performed | ")).append(m.actionsDone).append(" (").append(m.navigationActions).append(Txt.t(" de desplazamiento) |\n"," to move around) |\n"));
        if (!observe(meta)) {
            s.append(Txt.t("| Reinicios de la app | ","| App restarts | ")).append(m.restarts).append(" |\n");
            s.append(Txt.t("| Bucles detectados | ","| Loops detected | ")).append(m.loops).append(" |\n");
            s.append(Txt.t("| Salidas fuera de la app | ","| Exits from the app | ")).append(m.externalExits).append(" |\n");
            s.append(Txt.t("| Acciones pendientes sin explorar | ","| Pending actions not explored | ")).append(m.pendingCount()).append(" |\n");
        }
        if (meta.settleSamples > 0)
            s.append(Txt.t("| Espera adaptativa media / máxima | ","| Adaptive wait, average / maximum | ")).append(String.format(Locale.ROOT, "%.0f ms / %.0f ms", meta.avgSettleMs, meta.maxSettleMs)).append(" |\n");
        s.append("\n");

        s.append(Txt.t("## Pantallas exploradas\n","## Screens explored\n"));
        Map<String, List<ExplorationModel.Screen>> bySection = new LinkedHashMap<>();
        for (ExplorationModel.Screen x : m.screens.values()) bySection.computeIfAbsent(x.section.isEmpty() ? "general" : x.section, k -> new ArrayList<>()).add(x);
        for (Map.Entry<String, List<ExplorationModel.Screen>> e : bySection.entrySet()) {
            s.append("\n### ").append(e.getKey()).append("\n\n");
            for (ExplorationModel.Screen x : e.getValue()) {
                s.append("- **").append(x.id).append("** «").append(x.title).append(Txt.t("» · nivel ","» · level ")).append(x.depth)
                        .append(" · ").append(x.visits).append(x.visits == 1 ? Txt.t(" visita", " visit") : Txt.t(" visitas", " visits"))
                        .append(x.captured ? " · `" + (meta.videos.containsKey(x.id) ? meta.videos.get(x.id) : x.image) + "`" : Txt.t(" · sin captura"," · no capture")).append("\n");
                s.append(Txt.t("  - Ruta: ","  - Route: ")).append(String.join(" › ", m.routeTo(x))).append("\n");
                if (observe(meta)) continue;
                int done = 0, pending = 0, skipped = 0;
                for (ExplorationModel.Act a : x.acts) { if (a.status.equals("done")) done++; else if (a.status.equals("pending")) pending++; else skipped++; }
                s.append(Txt.t("  - Controles: ","  - Controls: ")).append(done).append(Txt.t(" recorridos, "," tried, ")).append(pending).append(Txt.t(" pendientes, "," pending, ")).append(skipped).append(Txt.t(" omitidos\n"," skipped\n"));
            }
        }

        s.append(Txt.t("\n## Omitido\n\n","\n## Skipped\n\n"));
        if (observe(meta)) s.append(Txt.t("No aplica: en observación manual el motor no pulsa controles.\n","Not applicable: in manual observation the engine does not press controls.\n"));
        Map<String, List<String>> byReason = new TreeMap<>();
        if (!observe(meta)) for (ExplorationModel.Screen x : m.screens.values())
            for (ExplorationModel.Act a : x.acts)
                if (a.status.equals("skipped")) byReason.computeIfAbsent(reasonGroup(a.reason), k -> new ArrayList<>()).add(x.id + " «" + a.label + "»");
        if (byReason.isEmpty() && !observe(meta)) s.append(Txt.t("Nada.\n","Nothing.\n"));
        for (Map.Entry<String, List<String>> e : byReason.entrySet()) {
            s.append("- **").append(e.getKey()).append("** (").append(e.getValue().size()).append("): ");
            List<String> v = e.getValue();
            s.append(String.join("; ", v.subList(0, Math.min(8, v.size())))).append(v.size() > 8 ? "; … " + (v.size() - 8) + Txt.t(" más", " more") : "").append("\n");
        }
        if (!observe(meta)) s.append(Txt.t("- **Observaciones repetidas**: ","- **Repeated observations**: ")).append(m.duplicateObservations).append(Txt.t(" veces se volvió a una pantalla ya capturada y no se guardó otra imagen.\n"," times it returned to a screen already captured and no other image was saved.\n"));

        s.append(Txt.t("\n## Errores y avisos\n\n","\n## Errors and warnings\n\n"));
        boolean any = false;
        for (ExplorationModel.Event e : m.events) { any = true; s.append("- [").append(e.type).append(Txt.t("] paso ","] step ")).append(e.step).append(e.screen.isEmpty() ? "" : " (" + e.screen + ")").append(": ").append(e.message).append("\n"); }
        if (!any) s.append(Txt.t("Sin errores ni avisos.\n","No errors or warnings.\n"));

        s.append(InteractionReport.markdown(meta.interactions));
        s.append(Txt.t("\n## Rutas visitadas\n\n","\n## Path followed\n\n")).append(String.join(" → ", m.visitedPath.subList(0, Math.min(m.visitedPath.size(), 80)))).append(m.visitedPath.size() > 80 ? " → …" : "").append("\n");
        s.append(Txt.t("\n## Cobertura\n\n","\n## Coverage\n\n"));
        if (observe(meta)) {
            s.append(Txt.t("La cobertura es parcial: solo contiene las pantallas que se pidió capturar mientras la app estaba visible. El motor no abrió, reinició ni pulsó nada; en las capturas largas solo desplazó el contenido. ","Coverage is partial: it only contains the screens someone asked to capture while the app was visible. The engine opened, restarted and pressed nothing; in long captures it only scrolled the content. "));
            s.append(Txt.t("Los campos de texto, contraseñas y ventanas ajenas sobre la app aparecen tapados; las ventanas protegidas de la app pueden salir en negro.\n","Text fields, passwords and windows of other apps on top are covered; protected windows of the app may come out black.\n"));
        } else {
            s.append(Txt.t("La cobertura es parcial por diseño: no se pulsan acciones sensibles, campos de texto, interruptores de ajustes ni elementos repetidos de listas. ","Coverage is partial by design: sensitive actions, text fields, setting switches and repeated list items are never pressed. "));
            s.append(m.pendingCount() > 0 ? Txt.t("Acciones pendientes: ", "Pending actions: ") + m.pendingCount() + Txt.t(". La sesión puede reanudarse.", ". The session can be resumed.") : Txt.t("No quedan acciones seguras pendientes.", "There are no safe actions left.")).append("\n");
        }
        return s.toString();
    }

    private static String reasonGroup(String r) {
        int i = r.indexOf(':');
        String base = i > 0 ? r.substring(0, i) : r;
        int p = base.indexOf('(');
        return p > 0 ? base.substring(0, p).trim() : base.trim();
    }

    public static String html(ExplorationModel m, Meta meta) {
        StringBuilder h = new StringBuilder("<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width'><title>APK Explorer</title><style>body{background:#171a20;color:#e8e9f0;font:15px sans-serif;padding:20px}img{max-width:100%;max-height:70vh;border-radius:14px}article{display:inline-block;vertical-align:top;width:230px;margin:10px}h2{font-size:15px;margin:6px 0}a{color:#d9b98a}small{color:#a3a9b4}</style><h1>APK Explorer</h1><p>");
        h.append(ActionPolicy.html(meta.pkg)).append(" · ").append(ActionPolicy.html(result(meta.status))).append(" · ").append(Txt.captures(m.capturedCount())).append(observe(meta) ? "" : " · " + m.duplicateObservations + Txt.t(" repeticiones descartadas", " repeats discarded")).append(Txt.t(" · ver REPORT.md</p>", " · see REPORT.md</p>"));
        Map<String, List<ExplorationModel.Screen>> bySection = new LinkedHashMap<>();
        for (ExplorationModel.Screen x : m.screens.values()) if (x.captured) bySection.computeIfAbsent(x.section.isEmpty() ? "general" : x.section, k -> new ArrayList<>()).add(x);
        for (Map.Entry<String, List<ExplorationModel.Screen>> e : bySection.entrySet()) {
            h.append("<h2>").append(ActionPolicy.html(e.getKey())).append("</h2>");
            for (ExplorationModel.Screen x : e.getValue())
                h.append("<article><a href='").append(ActionPolicy.html(x.image)).append("'><img src='").append(ActionPolicy.html(x.image)).append("'></a><h2>")
                        .append(ActionPolicy.html(x.id + " · " + x.title)).append("</h2><small>").append(ActionPolicy.html(String.join(" › ", m.routeTo(x)))).append("</small>").append(meta.videos.containsKey(x.id) ? "<p><a href='" + ActionPolicy.html(meta.videos.get(x.id)) + "'>" + Txt.t("Ver vídeo","Watch video") + "</a></p>" : "").append("</article>");
        }
        return h.toString();
    }
}

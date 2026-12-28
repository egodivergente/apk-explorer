package com.egodivergente.apkexplorer;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONObject;

/**
 * What an agent may explore, decided by the person in the command that starts the server. By default only debuggable
 * builds, the apps someone is developing; any other app must be named with --allow, or every app opened with --allow-any.
 * This stops an agent's mistake or an injected instruction, not someone who already has a shell on the phone.
 */
final class AgentPolicy {
    static final int DEFAULT_SCREENS = 12, MAX_WAIT_SECONDS = 55;
    static final String USAGE = "apk-explorer mcp [--allow PACKAGE[,PACKAGE…]]… [--allow-any] [--lang es|en]\n"
            + "  Without --allow only debuggable apps can be explored.";

    final Set<String> allowed;
    final boolean any, help;
    final String language;

    private AgentPolicy(Set<String> allowed, boolean any, boolean help, String language) {
        this.allowed = Collections.unmodifiableSet(allowed); this.any = any; this.help = help; this.language = language;
    }

    static AgentPolicy parse(String[] args) {
        Set<String> allowed = new LinkedHashSet<>();
        boolean any = false, help = false;
        String language = "";
        for (int i = 0; i < args.length; i++) {
            String a = args[i], value = null;
            int eq = a.indexOf('=');
            if (a.startsWith("--") && eq > 0) { value = a.substring(eq + 1); a = a.substring(0, eq); }
            switch (a) {
                case "--allow":
                    if (value == null) { if (++i >= args.length) throw new IllegalArgumentException("--allow needs a package"); value = args[i]; }
                    for (String p : value.split(",")) {
                        p = p.trim();
                        if (p.isEmpty()) continue;
                        if (!ActionPolicy.validPackage(p)) throw new IllegalArgumentException("Invalid package for --allow: " + p);
                        allowed.add(p);
                    }
                    break;
                case "--allow-any": any = true; break;
                case "--lang":
                    if (value == null) { if (++i >= args.length) throw new IllegalArgumentException("--lang needs es or en"); value = args[i]; }
                    if (!value.equals("es") && !value.equals("en")) throw new IllegalArgumentException("--lang must be es or en");
                    language = value;
                    break;
                case "--help": case "-h": help = true; break;
                default: throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        return new AgentPolicy(allowed, any, help, language);
    }

    boolean allows(String pkg, boolean debuggable) { return any || debuggable || allowed.contains(pkg); }

    String refusal(String pkg) {
        return Txt.t("No está permitido explorar ", "Exploring ") + pkg + Txt.t(
                ". Solo se pueden explorar apps depurables o las que la persona añada al arrancar el servidor con --allow " + pkg + ". No cambies tú esa configuración: pídeselo.",
                " is not allowed. Only debuggable apps can be explored, or those the person adds when starting the server with --allow " + pkg + ". Do not change that setting yourself: ask them.");
    }

    String describe() {
        if (any) return Txt.t("cualquier app (--allow-any)", "any app (--allow-any)");
        String debuggable = Txt.t("apps depurables", "debuggable apps");
        return allowed.isEmpty() ? debuggable : debuggable + " + " + String.join(", ", allowed);
    }

    // ---------- arguments ----------
    static String packageArg(JSONObject a) throws McpServer.ToolError {
        String p = a.optString("package", "").trim();
        if (!ActionPolicy.validPackage(p)) throw new McpServer.ToolError(Txt.t("Indica «package», p. ej. com.empresa.app", "Give a \"package\", e.g. com.company.app"));
        return p;
    }

    private static String notWhole() { return Txt.t("max_screens: un entero de 1 en adelante", "max_screens: a whole number from 1 up"); }
    static int maxScreens(JSONObject a) throws McpServer.ToolError {
        if (!a.has("max_screens")) return DEFAULT_SCREENS;
        Object v = a.opt("max_screens");
        if (!(v instanceof Number) || ((Number) v).doubleValue() != ((Number) v).intValue()) throw new McpServer.ToolError(notWhole());
        int n = ((Number) v).intValue();
        if (n < 1) throw new McpServer.ToolError(notWhole());
        return n;
    }

    /** Clamped, never refused: an agent asking to wait longer just waits the maximum. */
    static int waitSeconds(JSONObject a) {
        double w = a.optDouble("wait_seconds", 0);
        if (Double.isNaN(w) || w < 0) return 0;
        return (int) Math.min(MAX_WAIT_SECONDS, Math.round(w));
    }

    static String sessionArg(JSONObject a, String key) throws McpServer.ToolError {
        String id = a.optString(key, "").trim();
        if (!AgentSessions.validId(id)) throw new McpServer.ToolError(Txt.t("Indica «" + key + "» (lo devuelve explore, observe, replay o list_sessions)", "Give \"" + key + "\" (explore, observe, replay or list_sessions return it)"));
        return id;
    }

    static int positive(JSONObject a, String key, int fallback, int max) throws McpServer.ToolError {
        if (!a.has(key)) return fallback;
        Object v = a.opt(key);
        if (!(v instanceof Number) || ((Number) v).doubleValue() != ((Number) v).intValue() || ((Number) v).intValue() < 1 || ((Number) v).intValue() > max)
            throw new McpServer.ToolError(key + ": 1-" + max);
        return ((Number) v).intValue();
    }
}

package com.egodivergente.apkexplorer;

import org.json.*;

/** What a person or an agent asks of a full audit. Everything is checked before anything starts, and nothing is corrected in silence. */
final class AuditRequest {
    static final int MAX_ROUNDS = 50;
    final String pkg, mode, plan, scenario; final int max, rounds;

    private AuditRequest(String pkg, String mode, int max, String plan, int rounds, String scenario) { this.pkg = pkg; this.mode = mode; this.max = max; this.plan = plan; this.rounds = rounds; this.scenario = scenario; }

    /** @throws IllegalArgumentException with the reason, written for people */
    static AuditRequest parse(String json) {
        JSONObject o;
        try { o = new JSONObject(json == null ? "" : json); } catch (JSONException e) { throw new IllegalArgumentException(Txt.t("La petición no es válida.", "The request is not valid.")); }
        String mode = o.optString("mode"), plan = o.optString("plan"), pkg = o.optString("package"), scenario = o.optString("scenario", "normal");
        if (!mode.equals("explore") && !mode.equals("observe") && !mode.equals("replay")) throw new IllegalArgumentException(Txt.t("Elige un alcance: automático, manual o repetición.", "Choose a scope: automatic, manual or repeat."));
        if (mode.equals("replay")) {
            JSONObject p = ActionPolicy.parsePlan(plan, pkg.isEmpty() ? null : pkg);
            pkg = p.optString("package");
        }
        if (!ActionPolicy.validPackage(pkg)) throw new IllegalArgumentException(Txt.t("No se puede explorar esa app.", "That app can't be explored."));
        if (mode.equals("explore")) {
            String why = CaptureLimit.problem(o.isNull("max") ? "" : String.valueOf(o.opt("max")));
            if (!why.isEmpty()) throw new IllegalArgumentException(why);
        } else if (o.has("max")) throw new IllegalArgumentException(Txt.t("El máximo de capturas solo vale para el recorrido automático.", "The maximum of captures only applies to the automatic run."));
        int rounds = 1;
        if (o.has("rounds")) {
            Object r = o.opt("rounds");
            if (!mode.equals("replay") || !(r instanceof Integer) || (Integer) r < 1 || (Integer) r > MAX_ROUNDS) throw new IllegalArgumentException(Txt.t("Las rondas van de 1 a " + MAX_ROUNDS + " y solo valen al repetir un recorrido.", "Rounds go from 1 to " + MAX_ROUNDS + " and only apply when repeating a run."));
            rounds = (Integer) r;
        }
        if (!scenario.matches("[a-z0-9_]{1,48}")) throw new IllegalArgumentException(Txt.t("El nombre del escenario no es válido.", "The scenario name is not valid."));
        return new AuditRequest(pkg, mode, mode.equals("explore") ? CaptureLimit.value(String.valueOf(o.opt("max"))) : 0, plan, rounds, scenario);
    }
    static String of(String pkg, String mode, int max, String plan, int rounds) {
        JSONObject o = AuditFiles.of("package", pkg, "mode", mode);
        if (mode.equals("explore")) AuditFiles.put(o, "max", max);
        if (mode.equals("replay")) AuditFiles.put(o, "plan", plan, "rounds", rounds);
        return o.toString();
    }
}

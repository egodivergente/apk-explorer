package com.egodivergente.apkexplorer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.*;

/**
 * The brain of the explorer. It owns what has been seen and decides what to do next, but never
 * touches a device, so a whole exploration can be simulated in a JVM test.
 *
 * Screens are identified by {@link ScreenSignature} (hierarchy) and {@link PerceptualHash} (pixels).
 * Navigation is a graph search over transitions that were really observed; the next target is the
 * pending action with the lowest cost (rank + depth + travel distance), which explores tabs and
 * menus (breadth) before drilling into content, and keeps travel short.
 */
public final class ExplorationModel {
    /** Stop code: every safe action was tried. {@link AuditReport#terminalReason} turns it into words. */
    static final String COMPLETE = "completo";
    private static final String UNTITLED_ES = "pantalla", UNTITLED_EN = "screen";
    /** Title of a screen that shows no heading. */
    static String untitled() { return Txt.t(UNTITLED_ES, UNTITLED_EN); }
    private static boolean isUntitled(String heading) { return heading.equals(UNTITLED_ES) || heading.equals(UNTITLED_EN); }
    /** A menu shows no heading of its own: it is named after the control that opened it.
     *  @param loose the title is only the first text found, far from the top, so a short opener describes the screen better. */
    static String titleOr(String title, boolean loose, String opener) {
        String o = opener == null ? "" : opener.trim();
        boolean named = title != null && !title.isEmpty() && !isUntitled(title);
        if (named && !(loose && !o.isEmpty() && o.length() <= 40)) return title;
        return o.isEmpty() ? untitled() : o.length() > 40 ? o.substring(0, 40).trim() : o;
    }

    public static final int MAX_NO_PROGRESS = 18, MAX_RESTARTS = 5;

    public static final class Act {
        public String key = "", label = "", kind = Candidate.OTHER, cls = "", resId = "", status = "pending", reason = "", dest = "";
        public double rank;
        public int attempts, broken, missing, hopTries, left, top, right, bottom;
    }

    public static final class Screen {
        public String heading = "", id = "", title = "", section = "", parent = "", via = "", image = "", xml = "";
        public int depth, visits = 1;
        public boolean captured, unreachable;
        public ScreenSignature sig;
        public long[] hash;
        public final List<Act> acts = new ArrayList<>();
        public Act act(String key) { for (Act a : acts) if (a.key.equals(key)) return a; return null; }
    }

    public static final class Edge {
        public String from = "", to = "", key = "", label = "", outcome = "";
        public int step;
    }

    public static final class Event {
        public final String type, message, screen; public final int step;
        public Event(String type, String message, String screen, int step) { this.type = type; this.message = message; this.screen = screen; this.step = step; }
    }

    public static final class Seen {
        public Screen screen; public boolean isNew; public String matchedBy = "";
    }

    public static final class Decision {
        public enum Type { CLICK, BACK, RESTART, STOP }
        public Type type; public Act act; public Candidate cand; public String reason = "", target = ""; public boolean exploring;
        static Decision stop(String why) { Decision d = new Decision(); d.type = Type.STOP; d.reason = why; return d; }
        static Decision of(Type t, String why) { Decision d = new Decision(); d.type = t; d.reason = why; return d; }
    }

    private static final class Pending { String type = "", from = "", actKey = "", label = ""; boolean explore; }
    private static final class Hop { String type; Act act; Screen from, to; }

    public final Map<String, Screen> screens = new LinkedHashMap<>();
    public final List<Edge> edges = new ArrayList<>();
    public final List<Event> events = new ArrayList<>();
    public final Map<String, String> tabDest = new HashMap<>(), backDest = new HashMap<>();
    public final Set<String> backBroken = new HashSet<>();
    public final List<String> visitedPath = new ArrayList<>();
    public int maxDepth = 4, observations, duplicateObservations, actionsDone, navigationActions, restarts, loops, noProgress, externalExits;
    /** Since the last new screen: a long run that keeps finding some is not a loop. */
    private int recentRestarts, recentLoops;
    public String current = "", landing = "", stopReason = "";
    public boolean forceRestart;
    private Pending last, lastClick;
    private final Deque<String> recent = new ArrayDeque<>();
    /** The app has just been restarted: doing it again would change nothing. */
    private boolean freshStart;
    /** Actions not found on screen during the current decision; skipped for good only after repeated absence. */
    private final Set<Act> excluded = new HashSet<>();

    public Seen observe(ScreenSignature sig, long[] hash, List<Candidate> cands, String title, String sectionHint) {
        return observe(sig, hash, cands, title, title, sectionHint);
    }

    /** @param heading the screen heading without tab/filter suffix; two nearly identical frames under one heading are one screen. */
    public Seen observe(ScreenSignature sig, long[] hash, List<Candidate> cands, String title, String heading, String sectionHint) {
        return observe(sig, hash, cands, title, false, heading, sectionHint);
    }
    public Seen observe(ScreenSignature sig, long[] hash, List<Candidate> cands, String title, boolean looseTitle, String heading, String sectionHint) {
        observations++;
        Screen best = null; int bestDistance = Integer.MAX_VALUE; String how = "";
        for (Screen s : screens.values()) {
            int d = PerceptualHash.distance(s.hash, hash);
            boolean twin = d <= PerceptualHash.TWIN && s.sig.windows == sig.windows && s.sig.selected.equals(sig.selected);
            // Same heading, same window layout and a nearly identical picture: a filter or content variation, not a new screen.
            if (!twin && d <= PerceptualHash.LOOSE && s.sig.windows == sig.windows && heading != null && !heading.isEmpty() && !isUntitled(heading) && heading.equals(s.heading)) twin = true;
            // A small menu over a dimmed page looks like the page, but none of its controls are the same.
            if (twin && !s.sig.interactive.isEmpty() && !sig.interactive.isEmpty() && Collections.disjoint(s.sig.interactive, sig.interactive)) twin = false;
            boolean same = s.sig.sameScreen(sig);
            if ((twin || same) && d < bestDistance) { best = s; bestDistance = d; how = twin ? "visual" : "estructura"; }
        }
        Seen seen = new Seen();
        Pending p = last; last = null;
        Screen from = p == null ? null : screens.get(p.from);
        if (best == null) {
            Screen s = new Screen();
            s.id = String.format(Locale.ROOT, "s%03d", screens.size() + 1);
            s.sig = sig; s.hash = hash; s.heading = heading == null ? "" : heading; s.title = titleOr(title, looseTitle, p != null && p.type.equals("click") ? p.label : "");
            if (from != null && p != null && p.type.equals("click")) {
                Act a = from.act(p.actKey);
                boolean tab = a != null && Candidate.TAB.equals(a.kind) && sig.windows == from.sig.windows;
                s.parent = tab ? from.parent : from.id;
                s.depth = tab ? from.depth : from.depth + 1;
                s.via = p.label;
                s.section = sectionHint != null && !sectionHint.isEmpty() ? sectionHint : from.section;
            } else {
                s.section = sectionHint != null && !sectionHint.isEmpty() ? sectionHint : slug(s.title);
            }
            screens.put(s.id, s);
            registerActs(s, cands);
            seen.screen = s; seen.isNew = true; seen.matchedBy = "nueva";
            noProgress = 0; recentRestarts = 0; recentLoops = 0;
        } else {
            best.visits++;
            registerActs(best, cands);
            seen.screen = best; seen.matchedBy = how;
            duplicateObservations++;
        }
        Screen s = seen.screen;
        if (p != null) resolve(p, from, s, seen.isNew);
        if (!seen.isNew && p != null && p.explore) noProgress++;
        s.unreachable = false;
        freshStart = p != null && p.type.equals("restart");
        if (freshStart) landing = s.id;
        if (landing.isEmpty()) landing = s.id;
        if (!s.id.equals(current)) visitedPath.add(s.id);
        current = s.id;
        detectCycle(s, seen.isNew);
        return seen;
    }

    /**
     * A capture the person asked for: always a screen of its own, even when it is identical to one already stored. The
     * comparison of {@link #observe} is only for exploring alone.
     */
    public Screen manual(ScreenSignature sig, long[] hash, List<Candidate> cands, String title, boolean looseTitle, String heading, String sectionHint) {
        observations++;
        Screen s = new Screen();
        s.id = String.format(Locale.ROOT, "s%03d", screens.size() + 1);
        s.sig = sig; s.hash = hash; s.heading = heading == null ? "" : heading; s.title = titleOr(title, looseTitle, "");
        s.section = sectionHint != null && !sectionHint.isEmpty() ? sectionHint : slug(s.title);
        screens.put(s.id, s);
        registerActs(s, cands);
        if (landing.isEmpty()) landing = s.id;
        visitedPath.add(s.id);
        current = s.id;
        return s;
    }

    private void resolve(Pending p, Screen from, Screen to, boolean isNew) {
        Edge e = new Edge();
        e.from = p.from; e.to = to.id; e.key = p.actKey; e.label = p.label; e.step = actionsDone;
        if (p.type.equals("back")) {
            if (to == from) {
                if (backDest.remove(from.id) != null) {
                    loops++;
                    events.add(new Event("loop", Txt.t("Atrás dejó de avanzar. Se descarta la ruta anterior", "Back stopped working. Retiring the previous route"), from.id, actionsDone));
                }
                backBroken.add(from.id); e.outcome = "sin_cambio"; warn(Txt.t("Atrás no cambió la pantalla ", "Back did not change screen ") + from.id, from.id); }
            else { backBroken.remove(p.from); backDest.put(p.from, to.id); e.outcome = isNew ? "nueva" : "conocida"; }
        } else if (p.type.equals("click") && from != null) {
            Act a = from.act(p.actKey);
            if (to == from) {
                e.outcome = "sin_efecto";
                if (a != null && !a.status.equals("done")) { a.status = "skipped"; a.reason = Txt.t("sin efecto visible","no visible effect"); }
                else if (a != null) { a.broken++; }
            } else {
                e.outcome = isNew ? "nueva" : (isAncestor(to, from) ? "vuelta" : "conocida");
                if (a != null) {
                    if (a.status.equals("done") && !a.dest.isEmpty() && !a.dest.equals(to.id)) { a.broken++; warn(Txt.t("La acción «", "The action «") + a.label + Txt.t("» ya no lleva a ", "» no longer leads to ") + a.dest + Txt.t(" sino a ", " but to ") + to.id, from.id); }
                    else { a.status = "done"; a.dest = to.id; a.hopTries = 0; }
                    if (Candidate.TAB.equals(a.kind)) tabDest.put(a.key, to.id);
                }
            }
        } else return;
        edges.add(e);
    }

    private boolean isAncestor(Screen candidate, Screen of) {
        Set<String> guard = new HashSet<>();
        String id = of.parent;
        while (!id.isEmpty() && guard.add(id)) { if (id.equals(candidate.id)) return true; Screen s = screens.get(id); id = s == null ? "" : s.parent; }
        return false;
    }

    private void registerActs(Screen s, List<Candidate> cands) {
        for (Candidate c : cands) {
            Act a = s.act(c.key);
            if (a != null) { a.left = c.left; a.top = c.top; a.right = c.right; a.bottom = c.bottom; continue; }
            a = new Act();
            a.key = c.key; a.label = c.label; a.kind = c.kind; a.cls = c.cls; a.resId = c.resId; a.rank = c.rank;
            a.left = c.left; a.top = c.top; a.right = c.right; a.bottom = c.bottom;
            if (c.skipReason != null) { a.status = "skipped"; a.reason = c.skipReason; }
            else if (s.depth >= maxDepth && !Candidate.TAB.equals(c.kind)) { a.status = "skipped"; a.reason = Txt.t("profundidad máxima (", "maximum depth (") + maxDepth + ")"; }
            s.acts.add(a);
        }
    }

    private void detectCycle(Screen s, boolean isNew) {
        if (isNew) { recent.clear(); return; }
        recent.addLast(s.id);
        while (recent.size() > 10) recent.removeFirst();
        if (recent.size() >= 8 && noProgress >= 6) {
            Set<String> distinct = new HashSet<>(recent);
            if (distinct.size() <= 2) {
                loops++; recentLoops++;
                events.add(new Event("loop", Txt.t("Bucle de navegación entre ", "Navigation loop between ") + String.join(" ↔ ", distinct) + Txt.t(": se reinicia la app para salir", ": the app is restarted to get out"), s.id, actionsDone));
                forceRestart = true;
                for (String id : distinct) { Screen x = screens.get(id); if (x != null) for (Act a : x.acts) if (a.status.equals("done") && distinct.contains(a.dest)) a.broken++; }
                recent.clear();
            }
        }
    }

    /**
     * Tabs and filter chips lead to the same place from every screen that shows them. Once one click
     * revealed where a tab goes, the copies on the other screens are not clicked again (no N x N tab clicking).
     */
    private void resolveKnownTabs() {
        for (Screen s : screens.values())
            for (Act a : s.acts) {
                if (!a.status.equals("pending") || !Candidate.TAB.equals(a.kind)) continue;
                String d = tabDest.get(a.key);
                if (d == null || !screens.containsKey(d)) continue;
                if (d.equals(s.id)) { a.status = "skipped"; a.reason = Txt.t("pestaña de esta misma pantalla","tab of this same screen"); }
                else { a.status = "done"; a.dest = d; }
            }
    }

    /** A chain of screens can never be longer than the captures allowed, so a larger maximum is not cut short by the depth. */
    public static int depthFor(int maxCaptures) { return Math.max(4, maxCaptures); }
    /** Raises the depth of a session being resumed and brings back what was left out only for being too deep. */
    public void deepen(int depth) {
        if (depth <= maxDepth) return;
        maxDepth = depth;
        for (Screen s : screens.values()) if (s.depth < depth) for (Act a : s.acts)
            if (a.status.equals("skipped") && (a.reason.startsWith("profundidad máxima (") || a.reason.startsWith("maximum depth ("))) { a.status = "pending"; a.reason = ""; }
    }

    // Repeated controls across variants of a screen lose priority but remain reachable.
    private final Map<String, Integer> explored = new HashMap<>();
    private double priority(Act a) {
        return a.rank + 12.0 * Math.min(6, explored.getOrDefault(a.key, 0));
    }

    public Act bestPending(Screen s) {
        Act best = null;
        for (Act a : s.acts) if (a.status.equals("pending") && a.attempts < 2 && !excluded.contains(a) && (best == null || priority(a) < priority(best))) best = a;
        return best;
    }

    public Decision next(List<Candidate> cands) {
        if (noProgress >= MAX_NO_PROGRESS) return stop(noProgress + Txt.t(" acciones seguidas sin pantallas nuevas", " actions in a row without new screens"));
        if (recentLoops >= 3) return stop(Txt.t("bucle persistente de navegación","persistent navigation loop"));
        if (forceRestart) { forceRestart = false; if (recentRestarts < MAX_RESTARTS) return restart(Txt.t("salir de un bucle","get out of a loop")); }
        excluded.clear();
        resolveKnownTabs();
        for (int attempt = 0; attempt < 64; attempt++) {
            Screen cur = screens.get(current);
            if (cur == null) return stop(Txt.t("sin pantalla actual","no current screen"));
            Map<String, Integer> dist = new HashMap<>(); Map<String, Hop> first = new HashMap<>();
            ArrayDeque<Screen> queue = new ArrayDeque<>();
            dist.put(cur.id, 0); queue.add(cur);
            while (!queue.isEmpty()) {
                Screen x = queue.poll();
                for (Hop h : neighbors(x)) {
                    if (dist.containsKey(h.to.id)) continue;
                    dist.put(h.to.id, dist.get(x.id) + 1);
                    first.put(h.to.id, x == cur ? h : first.get(x.id));
                    queue.add(h.to);
                }
            }
            double bestScore = Double.MAX_VALUE; Screen bestScreen = null; Act bestAct = null;
            List<Screen> unreachable = new ArrayList<>(); boolean abandoned = false;
            for (Screen x : screens.values()) {
                Act a = bestPending(x);
                if (a == null) continue;
                if (x.unreachable) { abandoned = true; continue; }
                Integer d = dist.get(x.id);
                if (d == null) { unreachable.add(x); continue; }
                double score = priority(a) + 12.0 * x.depth + 4.0 * d;
                if (score < bestScore) { bestScore = score; bestScreen = x; bestAct = a; }
            }
            if (bestScreen == null) {
                if (unreachable.isEmpty()) return stop(abandoned ? noRoute() : excluded.isEmpty() ? COMPLETE : Txt.t("quedan acciones pendientes que no están visibles ahora","there are pending actions that are not visible now"));
                if (recentRestarts < MAX_RESTARTS && !freshStart) return restart(Txt.t("llegar a pantallas pendientes","reach pending screens"));
                for (Screen x : unreachable) { x.unreachable = true; events.add(new Event("error", Txt.t("Pantalla inalcanzable desde la app: ", "Screen that cannot be reached from the app: ") + x.id + " «" + x.title + "»", x.id, actionsDone)); }
                continue;
            }
            if (bestScreen == cur) {
                Candidate c = find(cands, bestAct.key);
                if (c == null) { if (++bestAct.missing >= 3) { bestAct.status = "skipped"; bestAct.reason = Txt.t("ya no está visible","no longer visible"); } else excluded.add(bestAct); continue; }
                Decision d = Decision.of(Decision.Type.CLICK, Txt.t("explorar","explore"));
                d.act = bestAct; d.cand = c; d.exploring = true; d.target = cur.id;
                return d;
            }
            Hop hop = first.get(bestScreen.id);
            d: {
                if (hop.type.equals("back")) { Decision d = Decision.of(Decision.Type.BACK, Txt.t("ir a ", "go to ") + bestScreen.id); d.target = bestScreen.id; return d; }
                Candidate c = find(cands, hop.act.key);
                // Left out of this decision only: a restart may bring it back. Missing in two decisions, it is retired.
                if (c == null) { excluded.add(hop.act); hop.act.broken++; warn(Txt.t("Ruta rota: «", "Broken route: «") + hop.act.label + Txt.t("» no está en ", "» is not on ") + cur.id, cur.id); break d; }
                Decision d = Decision.of(Decision.Type.CLICK, Txt.t("ir a ", "go to ") + bestScreen.id);
                d.act = hop.act; d.cand = c; d.exploring = false; d.target = bestScreen.id;
                return d;
            }
        }
        return stop(noRoute());
    }

    private static String noRoute() { return Txt.t("sin ruta fiable hacia las pantallas pendientes","no reliable route to the pending screens"); }

    private Decision stop(String why) { stopReason = why; return Decision.stop(why); }
    private Decision restart(String why) { restarts++; recentRestarts++; return Decision.of(Decision.Type.RESTART, why); }

    private Candidate find(List<Candidate> cands, String key) {
        for (Candidate c : cands) if (c.key.equals(key) && c.skipReason == null) return c;
        return null;
    }

    private List<Hop> neighbors(Screen x) {
        List<Hop> out = new ArrayList<>();
        for (Act a : x.acts) {
            if (a.broken >= 2 || excluded.contains(a)) continue;
            String d = !a.dest.isEmpty() ? a.dest : (Candidate.TAB.equals(a.kind) ? tabDest.get(a.key) : null);
            if (d == null || d.equals(x.id)) continue;
            Screen y = screens.get(d);
            if (y == null || y.unreachable) continue;
            Hop h = new Hop(); h.type = "click"; h.act = a; h.from = x; h.to = y; out.add(h);
        }
        if (backBroken.contains(x.id)) return out;
        String bd = backDest.get(x.id);
        if (bd == null && !x.parent.isEmpty()) bd = x.parent;
        if (bd != null && !bd.equals(x.id) && screens.containsKey(bd)) {
            Hop h = new Hop(); h.type = "back"; h.from = x; h.to = screens.get(bd); out.add(h);
        }
        return out;
    }

    /** Record that the engine is about to perform the decision. */
    public void performed(Decision d) {
        Pending p = new Pending();
        p.from = current;
        switch (d.type) {
            case CLICK: p.type = "click"; p.actKey = d.act.key; p.label = d.act.label; p.explore = d.exploring;
                if (d.exploring) explored.merge(d.act.key, 1, Integer::sum);
                d.act.attempts++;
                // A navigation hop that keeps failing to reach its destination is retired after three tries.
                if (!d.exploring) { d.act.hopTries++; if (d.act.hopTries >= 3) d.act.broken = Math.max(d.act.broken, 2); } actionsDone++; if (!d.exploring) navigationActions++; break;
            case BACK: p.type = "back"; p.label = Txt.t("Atrás","Back"); actionsDone++; navigationActions++; break;
            case RESTART: p.type = "restart"; p.label = Txt.t("Reinicio de la app","App restart"); break;
            default: return;
        }
        last = p;
        lastClick = p.type.equals("click") ? p : null;
    }

    /** The click could not be delivered. */
    public void actionFailed(Decision d, String why) {
        last = null; lastClick = null;
        if (d.act != null) { d.act.status = "skipped"; d.act.reason = Txt.t("no se pudo pulsar: ", "could not be tapped: ") + why; }
        events.add(new Event("error", Txt.t("No se pudo pulsar «", "Could not tap «") + (d.act == null ? "?" : d.act.label) + "»: " + why, current, actionsDone));
    }

    /**
     * The last action left the audited app (another package, launcher, system dialog).
     * @return whether the control that did it is known. An app that opens late looks at first like a tap without effect.
     */
    public boolean externalExit(String what) {
        Pending p = last; last = null;
        boolean late = p == null && lastClick != null && !edges.isEmpty() && edges.get(edges.size() - 1).outcome.equals("sin_efecto")
                && edges.get(edges.size() - 1).key.equals(lastClick.actKey) && edges.get(edges.size() - 1).from.equals(lastClick.from);
        if (late) { p = lastClick; edges.remove(edges.size() - 1); }
        lastClick = null;
        externalExits++;
        Screen from = p == null ? null : screens.get(p.from);
        if (p != null && p.type.equals("click") && from != null) {
            Act a = from.act(p.actKey);
            if (a != null && !a.status.equals("done")) { a.status = "skipped"; a.reason = Txt.t("sale de la app (", "leaves the app (") + what + ")"; }
            Edge e = new Edge(); e.from = p.from; e.to = "externo"; e.key = p.actKey; e.label = p.label; e.outcome = "externo"; e.step = actionsDone; edges.add(e);
        }
        events.add(new Event("warn", Txt.t("La acción llevó fuera de la app: ", "The action led out of the app: ") + what, current, actionsDone));
        Pending r = new Pending(); r.type = "recover"; r.from = current; last = r;
        return p != null && p.type.equals("click");
    }

    public void markCaptured(Screen s, String image, String xml) { s.captured = true; s.image = image; s.xml = xml; }
    public void warn(String msg, String screen) { events.add(new Event("warn", msg, screen, actionsDone)); }
    public void error(String msg, String screen) { events.add(new Event("error", msg, screen, actionsDone)); }

    public int capturedCount() { int n = 0; for (Screen s : screens.values()) if (s.captured) n++; return n; }

    public int pendingCount() {
        int n = 0;
        for (Screen s : screens.values()) if (!s.unreachable) for (Act a : s.acts) if (a.status.equals("pending") && a.attempts < 2) n++;
        return n;
    }

    public List<String> routeTo(Screen s) {
        LinkedList<String> labels = new LinkedList<>();
        Set<String> guard = new HashSet<>();
        Screen x = s;
        while (x != null && guard.add(x.id)) {
            labels.addFirst(x.via.isEmpty() ? x.title : x.via);
            x = x.parent.isEmpty() ? null : screens.get(x.parent);
        }
        return labels;
    }

    public static String slug(String s) {
        String n = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (n.length() > 40) n = n.substring(0, 40).replaceAll("-+$", "");
        return n.isEmpty() ? untitled() : n;
    }

    // ----- persistence (resume) -----

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("version", 1).put("current", current).put("landing", landing).put("max_depth", maxDepth)
                .put("observations", observations).put("duplicate_observations", duplicateObservations)
                .put("actions", actionsDone).put("navigation_actions", navigationActions).put("restarts", restarts)
                .put("loops", loops).put("no_progress", noProgress).put("external_exits", externalExits);
        JSONArray ss = new JSONArray();
        for (Screen s : screens.values()) {
            JSONObject j = new JSONObject();
            j.put("id", s.id).put("title", s.title).put("section", s.section).put("parent", s.parent).put("via", s.via)
                    .put("heading", s.heading).put("image", s.image).put("xml", s.xml).put("depth", s.depth).put("visits", s.visits)
                    .put("captured", s.captured).put("unreachable", s.unreachable).put("hash", PerceptualHash.toHex(s.hash))
                    .put("windows", s.sig.windows).put("texts", new JSONArray(s.sig.texts)).put("interactive", new JSONArray(s.sig.interactive))
                    .put("selected", new JSONArray(s.sig.selected));
            JSONArray as = new JSONArray();
            for (Act a : s.acts) as.put(new JSONObject().put("key", a.key).put("label", a.label).put("kind", a.kind).put("cls", a.cls)
                    .put("res", a.resId).put("status", a.status).put("reason", a.reason).put("dest", a.dest).put("rank", a.rank)
                    .put("attempts", a.attempts).put("broken", a.broken).put("b", new JSONArray(new int[]{a.left, a.top, a.right, a.bottom})));
            j.put("acts", as);
            ss.put(j);
        }
        o.put("screens", ss);
        JSONArray es = new JSONArray();
        for (Edge e : edges) es.put(new JSONObject().put("from", e.from).put("to", e.to).put("key", e.key).put("label", e.label).put("outcome", e.outcome).put("step", e.step));
        o.put("edges", es);
        JSONArray ev = new JSONArray();
        for (Event e : events) ev.put(new JSONObject().put("type", e.type).put("message", e.message).put("screen", e.screen).put("step", e.step));
        o.put("events", ev);
        o.put("tab_dest", new JSONObject(tabDest)).put("back_dest", new JSONObject(backDest)).put("back_broken", new JSONArray(backBroken));
        o.put("path", new JSONArray(visitedPath));
        return o;
    }

    public static ExplorationModel fromJson(JSONObject o) throws JSONException {
        ExplorationModel m = new ExplorationModel();
        m.current = o.optString("current"); m.landing = o.optString("landing"); m.maxDepth = o.optInt("max_depth", 4);
        m.observations = o.optInt("observations"); m.duplicateObservations = o.optInt("duplicate_observations");
        m.actionsDone = o.optInt("actions"); m.navigationActions = o.optInt("navigation_actions"); m.restarts = o.optInt("restarts");
        m.loops = o.optInt("loops"); m.noProgress = 0; m.externalExits = o.optInt("external_exits");
        JSONArray ss = o.getJSONArray("screens");
        for (int i = 0; i < ss.length(); i++) {
            JSONObject j = ss.getJSONObject(i);
            Screen s = new Screen();
            s.id = j.getString("id"); s.title = j.optString("title"); s.heading = j.optString("heading", s.title); s.section = j.optString("section"); s.parent = j.optString("parent");
            s.via = j.optString("via"); s.image = j.optString("image"); s.xml = j.optString("xml"); s.depth = j.optInt("depth");
            s.visits = j.optInt("visits", 1); s.captured = j.optBoolean("captured"); s.unreachable = false;
            s.hash = PerceptualHash.fromHex(j.getString("hash"));
            s.sig = ScreenSignature.restore(strings(j.getJSONArray("texts")), strings(j.getJSONArray("interactive")), strings(j.getJSONArray("selected")), j.optInt("windows", 1));
            JSONArray as = j.getJSONArray("acts");
            for (int k = 0; k < as.length(); k++) {
                JSONObject a = as.getJSONObject(k);
                Act x = new Act();
                x.key = a.getString("key"); x.label = a.optString("label"); x.kind = a.optString("kind"); x.cls = a.optString("cls"); x.resId = a.optString("res");
                x.status = a.optString("status", "pending"); x.reason = a.optString("reason"); x.dest = a.optString("dest"); x.rank = a.optDouble("rank");
                x.attempts = a.optInt("attempts"); x.broken = a.optInt("broken");
                JSONArray b = a.optJSONArray("b");
                if (b != null && b.length() == 4) { x.left = b.getInt(0); x.top = b.getInt(1); x.right = b.getInt(2); x.bottom = b.getInt(3); }
                s.acts.add(x);
            }
            m.screens.put(s.id, s);
        }
        JSONArray es = o.optJSONArray("edges");
        for (int i = 0; es != null && i < es.length(); i++) {
            JSONObject j = es.getJSONObject(i);
            Edge e = new Edge(); e.from = j.optString("from"); e.to = j.optString("to"); e.key = j.optString("key"); e.label = j.optString("label"); e.outcome = j.optString("outcome"); e.step = j.optInt("step");
            m.edges.add(e);
        }
        JSONArray ev = o.optJSONArray("events");
        for (int i = 0; ev != null && i < ev.length(); i++) { JSONObject j = ev.getJSONObject(i); m.events.add(new Event(j.optString("type"), j.optString("message"), j.optString("screen"), j.optInt("step"))); }
        putAll(m.tabDest, o.optJSONObject("tab_dest")); putAll(m.backDest, o.optJSONObject("back_dest"));
        JSONArray bb = o.optJSONArray("back_broken");
        for (int i = 0; bb != null && i < bb.length(); i++) m.backBroken.add(bb.getString(i));
        JSONArray path = o.optJSONArray("path");
        for (int i = 0; path != null && i < path.length(); i++) m.visitedPath.add(path.getString(i));
        return m;
    }

    private static List<String> strings(JSONArray a) throws JSONException { List<String> l = new ArrayList<>(); for (int i = 0; i < a.length(); i++) l.add(a.getString(i)); return l; }
    private static void putAll(Map<String, String> into, JSONObject o) throws JSONException { if (o == null) return; for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); into.put(k, o.getString(k)); } }
}

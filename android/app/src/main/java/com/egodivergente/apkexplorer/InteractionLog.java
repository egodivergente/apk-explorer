package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;

/**
 * What was done in the audited app and what was seen next. In a manual session it is fed with the events that app
 * reports to Android and with looks taken once the screen calms down; in an automatic one, with the actions of the
 * engine. It decides nothing about the session and acts on nothing.
 *
 * Every time is given from outside, in milliseconds of the session, so the rules are tested on a plain JVM. An action
 * gets an outcome only when the screen before and after it is known; otherwise it is left undetermined, with the reason.
 */
final class InteractionLog {
    /** A look has to end this long before the action to be the screen it was done on. */
    static final long MARGIN = 50;
    /** Time without any change after which an action is said to have had no visible one, and after which nothing more is waited for. */
    static final long NO_CHANGE = 2500, GIVE_UP = 8000;
    /** A list that moves this soon after a tap is moved by the app, not by a finger. */
    static final long ECHO = 600;
    private static final long TWICE = 40, PAUSE = 300, MOVING = 1200, CONFIRM = 1100, TICK = 5000, GAP = 200, CALM = 200, HURRY = 500, SLOW = 3000;
    private static final int LOOKS = 8, MAX_CHANGES = 1500, MAX_TYPED = 80;

    private static final class Pending {
        JSONObject json; long at, until, seen = -1, echo = -1; int times = 1;
        String name = "", key = ""; boolean scroll, hold, stale, own;
        InteractionLook before, weak;
    }

    private final boolean manual;
    private int w = 1, h = 1;
    private final List<JSONObject> list = new ArrayList<>(), states = new ArrayList<>();
    private final Map<String, JSONObject> known = new HashMap<>();
    private final Deque<InteractionLook> looks = new ArrayDeque<>();
    /** What is written in the text fields of the app: only in memory, to recognise it and leave it out of everything else. */
    private final Set<String> typed = new LinkedHashSet<>();
    private int order, taps, changes, noted, missed, idle;
    private boolean resumed, dragging;
    private Pending open;
    /** The last look, and the last one that shows the app at rest: what a change without an action is compared with. */
    private InteractionLook last, rest;
    private long sameSince, unsettledSince = -1, dirtySince = -1, activeAt = -1, stirredAt = -1, lastAction = -1, quietUntil = -1, tickAt = Long.MIN_VALUE / 2;
    private String tickKey = "";

    InteractionLog(boolean manual) { this.manual = manual; }
    synchronized void size(int width, int height) { w = Math.max(1, width); h = Math.max(1, height); }

    // ---------- what the app reports (manual sessions) ----------
    /** Something moved in the app. True when nothing was waiting to be looked at yet. */
    synchronized boolean activity(long at) {
        boolean first = dirtySince < 0;
        if (first) dirtySince = at;
        activeAt = Math.max(activeAt, at);
        if (stirredAt < 0) stirredAt = at;
        return first;
    }

    synchronized void tap(long at, boolean hold, InteractionLook.Control c) {
        if (!manual) return;
        String key = c == null ? "" : c.key();
        if (open != null && !open.scroll && open.hold == hold && at - open.at < TWICE && key.equals(open.key)) return;
        taps++;
        InteractionLook before = before(at);
        // On a keypad the key says what is being written: that something was pressed is all there is to tell.
        InteractionLook on = before == null ? last : before;
        if (c != null && (on == null ? InteractionLook.digit(c.name) : on.keypad && InteractionLook.key(c.name))) { InteractionLook.Control k = new InteractionLook.Control(); k.role = c.role; k.name = InteractionReport.HIDDEN; c = k; }
        // Until the screen is looked at again there is no telling whether that name is something just typed.
        if (c != null && last != null && last.keyboard && activeAt > last.from && !c.name.isEmpty()) c.name = InteractionReport.HIDDEN;
        boolean stale = before != null && !before.animating && idle < 2 && activeAt > before.from && dirtySince >= 0 && dirtySince < at - 3 * MARGIN;
        Pending p = begin(hold ? "pulsacion_larga" : "pulsar", "usuario", false, c, at, before);
        if (p != null) { p.hold = hold; p.key = key; p.stale = stale; }
        activity(at);
    }

    /** The scrolling already being followed goes on, so there is no need to know which list it is. */
    synchronized boolean scrolling() { return dragging || open != null && open.scroll; }
    /** @param sideways carousels and pagers also move on their own, so nobody is named as the one who did it */
    synchronized void scrolled(long at, InteractionLook.Control c, boolean sideways) {
        activity(at);
        if (!manual || dragging || at <= quietUntil || last == null || !last.present) return;
        if (open != null && open.scroll) {
            if (at < open.until) return;
            if (at - open.until > PAUSE) put(open.json, "repeat", ++open.times);
            open.until = lastAction = at; open.seen = -1; open.weak = null;
            put(open.json, "until_ms", at);
            return;
        }
        if (open != null && at - Math.max(open.at, open.echo) <= ECHO) { open.echo = at; return; }
        // A list that was not there is not being scrolled by anyone: it tells where it is as it appears.
        if (c == null || !last.scrolls(c)) return;
        Pending p = begin("desplazar", sideways ? "desconocido" : "usuario", false, c, at, before(at));
        if (p != null) p.scroll = true;
    }

    /** The trigger is about to scroll: whatever was waiting for its outcome will not see it. */
    synchronized void interrupt(long at) { close("otra_accion", at); dragging = true; }
    synchronized void release(long at) { if (dragging) { dragging = false; quietUntil = at + HURRY; } }
    /** The scrolls of one long capture, as one action. */
    synchronized void dragged(long at, long until, int times, InteractionLook a, InteractionLook b) {
        if (times <= 0) return;
        Pending p = begin("desplazar", "disparador", true, null, at, a);
        if (p == null) return;
        p.scroll = p.own = true; p.until = lastAction = until;
        put(p.json, "until_ms", until);
        if (times > 1) put(p.json, "repeat", times);
        judge(p, b, "");
    }

    // ---------- looks (manual sessions) ----------
    /** Milliseconds until the next look is worth taking, 0 for now, -1 when nothing calls for one. */
    synchronized long due(long now) {
        if (last == null) return 0;
        long gap = Math.max(GAP, 2 * (last.at - last.from)), at;
        if (open == null) {
            if (idle > 1) gap = Math.max(gap, Math.min(SLOW, GAP << Math.min(idle, 4)));
            if (unsettledSince >= 0 && last.at - unsettledSince > 6000) gap = Math.max(gap, SLOW);
        }
        if (dirtySince >= 0) at = Math.min(activeAt + CALM, dirtySince + HURRY);
        else if (!last.settled) at = last.at;
        else if (open != null) at = Math.min(last.at + HURRY, Math.max(last.at, open.until + NO_CHANGE));
        else return -1;
        return Math.max(0, Math.max(at, last.at + gap) - now);
    }

    /** @param sure the look comes from a capture, which already waited for the screen to settle */
    synchronized void look(InteractionLook l, boolean sure) {
        InteractionLook q = last;
        last = l;
        dirtySince = activeAt > l.from ? activeAt : -1;
        boolean same = q != null && q.present && l.present && q.key.equals(l.key) && q.title.equals(l.title);
        if (!same) sameSince = l.from;
        if (sure) l.settled = true;
        else if (!l.present) l.settled = q != null && !q.present && q.covered == l.covered;
        else if (same) {
            boolean still = InteractionLook.moved(q, l) <= StabilityTracker.STATIC_FRAME;
            if (open == null && (!still || !q.identity().equals(l.identity()))) { tickAt = l.at; tickKey = l.key; }
            if (still) l.settled = true;
            else if (l.at - sameSince >= MOVING) l.settled = l.animating = true;
        }
        if (l.present && tickKey.equals(l.key) && l.at - tickAt < TICK) l.animating = true;
        if (l.settled) unsettledSince = -1; else if (unsettledSince < 0) unsettledSince = l.from;
        looks.addLast(l);
        if (looks.size() > LOOKS) looks.removeFirst();

        if (open != null) { idle = 0; resolve(open, l); return; }
        if (!l.settled || !l.present && l.covered || l.loading) return;
        boolean moved = rest != null && rest.present && change(l);
        idle = moved || rest == null ? 0 : idle + 1;
        rest(l);
    }

    /** The screen an action was done on: the last look before it, only if the app was at rest and no other action came after. */
    private InteractionLook before(long at) {
        for (Iterator<InteractionLook> it = looks.descendingIterator(); it.hasNext(); ) {
            InteractionLook l = it.next();
            if (l.at > at - MARGIN) continue;
            return l.settled && l.present && l.from >= lastAction ? l : null;
        }
        return null;
    }

    private void resolve(Pending p, InteractionLook l) {
        if (l.from < p.until) return;
        long waited = l.at - p.until;
        boolean late = waited >= GIVE_UP;
        if (!l.present) {
            if (l.settled && !l.covered) finish(p, "salida_app", "", InteractionLook.compare(l, l, ""), l, l.at);
            else if (late) finish(p, "indeterminado", "no_visible", null, null, l.at);
            return;
        }
        InteractionLook.Change c = p.before == null ? null : InteractionLook.compare(p.before, l, p.name);
        if (c != null && !c.weak() && p.seen < 0) p.seen = l.at;
        if (!l.settled) { if (late) finish(p, "indeterminado", "sin_estabilizar", c, l, l.at); return; }
        if (l.loading) { if (late) finish(p, "indeterminado", "carga", c, l, l.at); return; }
        if (p.before == null) { finish(p, "indeterminado", "sin_estado_previo", null, l, l.at); return; }
        if (c == null) { if (waited >= NO_CHANGE) finish(p, "sin_cambio_visible", "", null, l, l.at); return; }
        if (p.before.loading) { finish(p, "indeterminado", "carga", c, l, l.at); return; }
        if (c.weak()) {
            if (p.before.animating || l.animating) { if (waited >= NO_CHANGE) finish(p, "indeterminado", "animacion", c, l, l.at); return; }
            // One more look later on: a clock or an animation keeps going, what the action changed stays.
            if (p.weak == null) { p.weak = l; return; }
            if (l.at - p.weak.at < CONFIRM) return;
            boolean goes = InteractionLook.compare(p.weak, l, "") != null;
            if (p.seen < 0) p.seen = p.weak.at;
            finish(p, goes ? "indeterminado" : c.outcome, goes ? "animacion" : "", c, l, l.at);
            return;
        }
        if (p.stale) { finish(p, "indeterminado", "sin_estado_previo", c, l, l.at); return; }
        finish(p, c.outcome, "", c, l, l.at);
    }

    /** Something changed and no action is known: by a finger the app does not report, or on its own. */
    private boolean change(InteractionLook l) {
        InteractionLook.Change c = InteractionLook.compare(rest, l, "");
        if (c == null || c.weak()) return false;
        changes++;
        if (noted >= MAX_CHANGES || list.size() >= InteractionReport.MAX_INTERACTIONS) { missed++; return true; }
        noted++;
        String[] basis = new String[1];
        InteractionLook.Control hint = l.present ? hint(rest, l, c, basis) : null;
        if (hint != null) c = InteractionLook.compare(rest, l, hint.name);
        long at = Math.max(rest.at, stirredAt < rest.at ? l.from : Math.min(stirredAt, l.from));
        JSONObject o = entry("cambio", "desconocido", false, at, rest);
        if (hint != null) put(o, "control_hint", put(control(hint), "basis", basis[0]));
        write(o, c.outcome, "", c, l);
        return true;
    }

    /** The only control of the screen before that explains the new one by its name; null when none or several do. */
    private static InteractionLook.Control hint(InteractionLook a, InteractionLook b, InteractionLook.Change c, String[] basis) {
        Set<String> fresh = new HashSet<>(), picked = new HashSet<>();
        String title = ScreenSignature.normalize(b.title);
        if (!title.equals(ScreenSignature.normalize(a.title))) fresh.add(title);
        for (String s : c.added) fresh.add(ScreenSignature.normalize(s));
        for (String s : c.selected) picked.add(ScreenSignature.normalize(s));
        InteractionLook.Control found = null;
        for (InteractionLook.Control k : a.pressable) {
            String n = ScreenSignature.normalize(k.name);
            if (n.length() < 3 || k.name.equals(InteractionReport.HIDDEN)) continue;
            boolean picks = picked.contains(n), names = fresh.contains(n) || b.names(n) && !a.names(n);
            if (!picks && !names) continue;
            if (found != null) return null;
            found = k; basis[0] = picks ? "seleccion" : "titulo";
        }
        return found;
    }

    // ---------- what the engine does (automatic sessions) ----------
    synchronized void act(String action, InteractionLook.Control c, InteractionLook before, long at) {
        Pending p = begin(action, "motor", true, c, at, before);
        if (p != null) p.scroll = action.equals("desplazar");
    }
    /** The engine chose an action and it could not be done, or Android refused it. */
    synchronized void refused(String action, InteractionLook.Control c, InteractionLook before, long at) {
        Pending p = begin(action, "motor", true, c, at, before);
        if (p == null) return;
        put(p.json, "performed", false);
        finish(p, "indeterminado", "no_realizada", null, null, at);
    }
    /** One of the looks taken while waiting: only to know when the first change was seen. */
    synchronized void peek(InteractionLook l) {
        if (manual || open == null || open.seen >= 0 || open.before == null || !open.before.present) return;
        InteractionLook.Change c = InteractionLook.compare(open.before, l, open.name);
        if (c != null && !c.weak()) open.seen = l.at;
    }
    synchronized boolean waiting() { return open != null && open.seen < 0; }
    /** @param trouble reason why the look says nothing for certain, or "" */
    synchronized void result(InteractionLook after, String trouble) { if (open != null) judge(open, after, trouble); }

    private void judge(Pending p, InteractionLook l, String trouble) {
        long now = l == null ? p.until : Math.max(l.at, p.until);
        if (l == null) { finish(p, "indeterminado", trouble.isEmpty() ? "no_visible" : trouble, null, null, now); return; }
        if (!l.present) {
            if (l.covered || !trouble.isEmpty()) finish(p, "indeterminado", trouble.isEmpty() ? "no_visible" : trouble, null, null, now);
            else finish(p, "salida_app", "", InteractionLook.compare(l, l, ""), l, now);
            return;
        }
        boolean back = p.before != null && !p.before.present && p.json.optString("action").equals("reiniciar");
        InteractionLook.Change c = p.before == null ? null : InteractionLook.compare(p.before, l, p.name);
        if (back) { c = new InteractionLook.Change(); c.outcome = "navegacion"; c.details.add("ventana_nueva"); }
        if (c != null && !c.weak() && p.seen < 0) p.seen = l.at;
        String why = !trouble.isEmpty() ? trouble : p.before == null || !p.before.present && !back ? "sin_estado_previo"
                : c != null && c.weak() && (p.before.animating || l.animating) ? "animacion" : c != null && p.before.loading ? "carga" : "";
        if (!why.isEmpty()) finish(p, "indeterminado", why, c, l, now);
        else if (c == null) finish(p, "sin_cambio_visible", "", null, l, now);
        else finish(p, c.outcome, "", c, l, now);
    }

    // ---------- both ----------
    /** The look belongs to a capture that is kept: the state gets its image and its tree. */
    synchronized void captured(InteractionLook l, String image, String xml) {
        JSONObject s = state(l);
        if (s == null || s.has("image")) return;
        put(s, "image", image);
        if (!xml.isEmpty()) put(s, "xml", xml);
    }
    /** Actions done while a clip was being recorded, with the moment of the clip they fall on. */
    synchronized void video(String file, long start, long end) {
        for (JSONObject o : list) {
            long at = o.optLong("at_ms");
            if (at >= start && at <= end && !o.has("video")) put(o, "video", put(put(put(new JSONObject(), "file", file), "at_ms", at - start), "approximate", true));
        }
    }
    synchronized void end(long at) { close("fin_sesion", at); dragging = false; }
    /** What a text field holds, so it is recognised if it shows up elsewhere. Never kept in the log. */
    synchronized void typed(Collection<String> raw) {
        for (String r : raw) {
            String s = ScreenSignature.normalize(r);
            if (s.isEmpty() || s.equals(ScreenSignature.normalize(InteractionReport.HIDDEN)) || !typed.add(s)) continue;
            if (typed.size() > MAX_TYPED) typed.remove(typed.iterator().next());
        }
    }

    private Pending begin(String action, String origin, boolean observed, InteractionLook.Control c, long at, InteractionLook before) {
        close("otra_accion", at);
        lastAction = Math.max(lastAction, at);
        idle = 0;
        if (list.size() >= InteractionReport.MAX_INTERACTIONS) { missed++; rest = null; return null; }
        Pending p = new Pending();
        p.at = p.until = at; p.before = before;
        InteractionLook.Control was = c == null || before == null ? null : match(before, c);
        if (was != null) {
            // As it was before the action, not after it.
            c.enabled = was.enabled; c.selected = was.selected;
            if (c.bounds == null) c.bounds = was.bounds;
        }
        p.name = c == null || c.name.equals(InteractionReport.HIDDEN) ? "" : c.name;
        p.json = entry(action, origin, observed, at, before);
        put(p.json, "control", c == null ? JSONObject.NULL : control(c));
        return open = p;
    }
    private static InteractionLook.Control match(InteractionLook l, InteractionLook.Control c) {
        InteractionLook.Control found = null;
        for (InteractionLook.Control k : l.pressable) {
            if (!k.id.equals(c.id) || !ScreenSignature.normalize(k.name).equals(ScreenSignature.normalize(c.name))) continue;
            if (c.bounds != null && Arrays.equals(k.bounds, c.bounds)) return k;
            if (c.name.isEmpty() && c.id.isEmpty()) continue;
            if (found != null) return null;
            found = k;
        }
        return found;
    }

    private void close(String reason, long at) { if (open != null) finish(open, "indeterminado", reason, null, null, Math.max(at, open.until)); }

    private void finish(Pending p, String outcome, String reason, InteractionLook.Change c, InteractionLook to, long now) {
        open = null;
        if (p.scroll && c != null && to != null && to.present && (p.own || !c.details.contains("titulo")) && !c.details.contains("ventana_nueva") && !c.details.contains("ventana_cerrada")) {
            // What comes into view when scrolling is not a panel, nor an error, nor another screen.
            c.details.remove("panel_en_la_misma_ventana"); c.details.remove("panel_cerrado"); c.details.remove("texto_de_error");
            if (reason.isEmpty()) outcome = "scroll";
        }
        put(p.json, "observed_ms", Math.max(0, now - p.until));
        if (p.seen >= 0 && c != null) put(p.json, "response_ms", Math.max(0, p.seen - p.at));
        write(p.json, outcome, reason, c, to);
        rest = null;
        if (to != null && (to.settled || !manual)) rest(to);
    }
    private void rest(InteractionLook l) { rest = l; stirredAt = activeAt > l.from ? activeAt : -1; }

    private JSONObject entry(String action, String origin, boolean observed, long at, InteractionLook before) {
        JSONObject o = new JSONObject();
        put(o, "order", ++order); put(o, "at_ms", Math.max(0, at)); put(o, "action", action); put(o, "origin", origin);
        put(o, "origin_basis", observed ? "observado" : "inferido");
        JSONObject from = before == null || !before.present ? null : state(before);
        put(o, "from", from == null ? JSONObject.NULL : from.optString("id"));
        if (before != null) put(o, "from_age_ms", Math.max(0, at - before.at));
        put(o, "to", JSONObject.NULL);
        // Valid from the start: a session cut short leaves it as what it is.
        put(o, "outcome", "indeterminado"); put(o, "reason", "fin_sesion");
        list.add(o);
        return o;
    }
    private void write(JSONObject o, String outcome, String reason, InteractionLook.Change c, InteractionLook to) {
        put(o, "outcome", outcome);
        if (reason.isEmpty()) o.remove("reason"); else put(o, "reason", reason);
        JSONObject s = to == null || !to.present ? null : state(to);
        put(o, "to", s == null ? JSONObject.NULL : s.optString("id"));
        put(o, "changes", new JSONArray(c == null ? new ArrayList<String>() : c.details));
        if (c == null) return;
        put(o, "added", texts(c.added)); put(o, "removed", texts(c.removed)); put(o, "selected", texts(c.selected));
        put(o, "added_count", c.addedCount); put(o, "removed_count", c.removedCount);
    }

    private JSONObject state(InteractionLook l) {
        String key = l.identity();
        JSONObject s = known.get(key);
        if (s != null) return s;
        if (states.size() >= InteractionReport.MAX_STATES) return null;
        s = new JSONObject();
        put(s, "id", "e" + (states.size() + 1)); put(s, "at_ms", Math.max(0, l.at)); put(s, "title", clean(l.title)); put(s, "windows", l.windows);
        put(s, "texts", texts(l.summary())); put(s, "selected", texts(l.selection()));
        states.add(s); known.put(key, s);
        return s;
    }

    private JSONObject control(InteractionLook.Control c) {
        JSONObject o = new JSONObject();
        put(o, "role", c.role); put(o, "name", clean(c.name));
        if (!c.id.isEmpty()) put(o, "resource_id", c.id);
        if (!c.cls.isEmpty()) put(o, "class", c.cls);
        if (c.enabled != null) put(o, "enabled", c.enabled);
        if (c.selected != null) put(o, "selected", c.selected);
        if (c.bounds == null) return put(o, "point", JSONObject.NULL);
        int[] b = c.bounds;
        put(o, "bounds", array(b[0], b[1], b[2], b[3]));
        put(o, "relative_bounds", array(part(b[0], w), part(b[1], h), part(b[2], w), part(b[3], h)));
        double x = (b[0] + b[2]) / 2.0, y = (b[1] + b[3]) / 2.0;
        JSONObject p = put(put(new JSONObject(), "x", Math.round(x)), "y", Math.round(y));
        return put(o, "point", put(put(put(p, "relative_x", part(x, w)), "relative_y", part(y, h)), "estimated", true));
    }
    private static double part(double v, int of) { return Math.round(v / of * 10000) / 10000.0; }
    private static JSONArray array(Number... v) { return new JSONArray(Arrays.asList(v)); }

    /** Hides what repeats something written in a text field. */
    private String clean(String s) {
        if (s.isEmpty() || typed.isEmpty()) return s;
        String n = ScreenSignature.normalize(s);
        for (String t : typed) if (t.length() < 3 ? n.equals(t) : n.contains(t)) return InteractionReport.HIDDEN;
        return s;
    }
    private JSONArray texts(List<String> raw) {
        JSONArray out = new JSONArray();
        for (String s : raw) out.put(clean(s));
        return out;
    }
    /** org.json declares an exception that only a null key or a number that is not one can cause. */
    private static JSONObject put(JSONObject o, String k, Object v) {
        try { return o.put(k, v); } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    // ---------- out and back ----------
    synchronized JSONObject json(String pkg, JSONObject session) {
        JSONObject cover = put(put(new JSONObject(), "complete", false), "source", manual ? "eventos_de_la_app" : "acciones_del_motor");
        if (manual) { put(cover, "taps_observed", taps); put(cover, "taps_exposed", taps > 0); put(cover, "changes_without_action", changes); }
        put(cover, "not_recorded", missed); put(cover, "resumed", resumed);
        JSONObject o = put(put(new JSONObject(), "schema", InteractionReport.SCHEMA), "package", pkg);
        if (session != null) put(o, "session", session);
        put(o, "coverage", cover); put(o, "states", new JSONArray(states));
        return put(o, "interactions", new JSONArray(list));
    }
    /** The log with what it takes to go on with it in another run. */
    synchronized JSONObject saved(String pkg) {
        JSONObject ids = new JSONObject();
        for (Map.Entry<String, JSONObject> e : known.entrySet()) put(ids, e.getKey(), e.getValue().optString("id"));
        JSONObject o = put(json(pkg, null), "identities", ids);
        // A manual log goes on being written by other threads while this one is stored.
        try { return manual ? new JSONObject(o.toString()) : o; } catch (JSONException e) { throw new IllegalStateException(e); }
    }
    /**
     * The log of a session that is over, as it was: nothing goes on from it. False when it had to be left behind.
     * @param there whether a file of the session is still in its folder; what points to one that is not is taken out
     */
    synchronized boolean recover(JSONObject o, java.util.function.Predicate<String> there) {
        restore(o);
        resumed = false;
        JSONObject cover = o == null ? null : o.optJSONObject("coverage");
        if (cover != null) { taps = cover.optInt("taps_observed"); changes = cover.optInt("changes_without_action"); }
        for (JSONObject s : states) if (s.has("image") && !(there.test(s.optString("image")) && (!s.has("xml") || there.test(s.optString("xml"))))) { s.remove("image"); s.remove("xml"); }
        for (JSONObject i : list) if (i.has("video") && (i.optJSONObject("video") == null || !there.test(i.optJSONObject("video").optString("file")))) i.remove("video");
        JSONArray had = o == null ? null : o.optJSONArray("interactions");
        return had != null && had.length() == list.size();
    }
    /** Goes on from a saved log. One that cannot be trusted is left behind: the session does not depend on it. */
    synchronized void restore(JSONObject o) {
        resumed = true;
        if (o == null || !InteractionReport.problem(o, null).isEmpty()) return;
        JSONArray s = o.optJSONArray("states"), x = o.optJSONArray("interactions");
        Map<String, JSONObject> byId = new HashMap<>();
        for (int i = 0; i < s.length(); i++) {
            // New ones are numbered by their place, so a gap would repeat a name.
            if (!s.optJSONObject(i).optString("id").equals("e" + (i + 1))) return;
            byId.put(s.optJSONObject(i).optString("id"), s.optJSONObject(i));
        }
        for (int i = 0; i < s.length(); i++) states.add(s.optJSONObject(i));
        for (int i = 0; i < x.length(); i++) { list.add(x.optJSONObject(i)); order = x.optJSONObject(i).optInt("order"); }
        JSONObject ids = o.optJSONObject("identities"), cover = o.optJSONObject("coverage");
        if (ids != null) for (Iterator<String> it = ids.keys(); it.hasNext(); ) { String k = it.next(); if (byId.containsKey(ids.optString(k))) known.put(k, byId.get(ids.optString(k))); }
        if (cover != null) missed = cover.optInt("not_recorded");
    }
}

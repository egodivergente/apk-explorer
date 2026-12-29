package com.egodivergente.apkexplorer;

import java.util.*;

/**
 * What the interaction log keeps of one look at the audited app: bounded, in memory and without the picture (only a
 * 64x128 thumbnail to tell whether something moved). No Android types, so the rules are tested on a plain JVM.
 */
final class InteractionLook {
    static final int THUMB_W = 64, THUMB_H = 128, TEXTS = 8, TEXT = 50, NAME = 80, TITLE = 60;
    private static final int MAX_NODES = 1500, SHIFT = 6;

    /** One control as the log describes it. Its name is what is read on it, never what was typed in it. */
    static final class Control {
        String role = "elemento", name = "", id = "", cls = "";
        int[] bounds;
        Boolean enabled, selected;

        static Control of(UiNode n) {
            Control c = new Control();
            c.cls = cut(n.cls, 120);
            c.id = resource(n.resId);
            c.role = role(n);
            c.name = n.editable || n.password ? "" : InteractionReport.safe(n.label.isEmpty() ? n.text.isEmpty() ? n.desc : n.text : n.label, NAME);
            if (n.width() > 0 && n.height() > 0) c.bounds = new int[]{n.left, n.top, n.right, n.bottom};
            c.enabled = n.enabled;
            c.selected = n.stateOn || n.selected || n.checked;
            return c;
        }
        private static String role(UiNode n) {
            String c = n.cls;
            if (n.editable || n.password) return "campo";
            if (n.toggleControl || c.endsWith("Switch") || c.endsWith("ToggleButton") || c.endsWith("RadioButton")) return "interruptor";
            if (n.checkable || n.checkableSub || c.endsWith("CheckBox")) return "casilla";
            if (c.contains("Tab")) return "pestana";
            if (c.endsWith("Button")) return "boton";
            if (n.scrollable) return "lista";
            if (c.endsWith("ImageView")) return "imagen";
            return "elemento";
        }
        String key() { return id + "|" + ScreenSignature.normalize(name) + "|" + (name.isEmpty() ? Arrays.toString(bounds) : ""); }
    }

    private static final class Spot { int count; int left, top, right, bottom; String raw = ""; boolean plain; }

    /** When the look started and ended, in the time of the session. */
    long from, at;
    /** False when the audited app is not in front: nothing of what is there is looked at. */
    boolean present = true;
    /** Not in front, but only covered or unknown: the person did not necessarily leave it. */
    boolean covered;
    boolean loading, keyboard;
    String title = "";
    int windows = 1;
    int[] thumb;
    /** Parts of the thumbnail that say nothing: typed text, the keyboard, the capture button and other apps. */
    private boolean[] blind;
    private final Map<String, Spot> texts = new LinkedHashMap<>();
    private final Set<String> controls = new LinkedHashSet<>(), selected = new LinkedHashSet<>();
    final List<Control> pressable = new ArrayList<>();
    String key = "";
    /** Every scrollable list on the screen. */
    private final List<Control> lists = new ArrayList<>();
    /** A number pad: what is pressed there is something being written. */
    boolean keypad;
    /** Set by the log: still, or only moving in pictures (an animation) with everything else in place. */
    boolean settled, animating;

    private InteractionLook() {}

    static InteractionLook away(long from, long at, boolean covered) {
        InteractionLook l = new InteractionLook();
        l.from = from; l.at = at;
        l.present = false; l.covered = covered;
        return l;
    }

    /** @param masks areas of the screen to leave out, in its own pixels */
    static InteractionLook of(List<UiNode> nodes, int windows, int w, int h, int[] thumb, List<int[]> masks, String title, long from, long at) {
        InteractionLook l = new InteractionLook();
        l.from = from; l.at = at; l.windows = windows; l.thumb = thumb;
        l.title = InteractionReport.safe(title, TITLE);
        if (thumb != null && masks != null && !masks.isEmpty() && w > 0 && h > 0) {
            l.blind = new boolean[THUMB_W * THUMB_H];
            for (int[] r : masks) {
                int x0 = Math.max(0, r[0] * THUMB_W / w - 1), x1 = Math.min(THUMB_W - 1, r[2] * THUMB_W / w + 1);
                int y0 = Math.max(0, r[1] * THUMB_H / h - 1), y1 = Math.min(THUMB_H - 1, r[3] * THUMB_H / h + 1);
                for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) l.blind[y * THUMB_W + x] = true;
            }
        }
        ScreenSignature sig = ScreenSignature.of(nodes, windows);
        l.loading = sig.loading;
        int seen = 0;
        Set<Character> digits = new HashSet<>();
        for (UiNode n : nodes) {
            if (!n.visible || n.progress || n.password || n.editable) continue;
            if (++seen > MAX_NODES) break;
            l.text(n, n.text);
            if (!n.desc.equals(n.text)) l.text(n, n.desc);
            if (n.scrollable && l.lists.size() < 40) l.lists.add(Control.of(n));
            if (!n.clickable) continue;
            Control c = Control.of(n);
            if (digit(c.name)) digits.add(c.name.charAt(0));
            if (l.pressable.size() < 200) l.pressable.add(c);
            l.controls.add((n.enabled ? "" : "off:") + c.key());
            if (n.stateOn || n.selected || n.checked) l.selected.add(c.name.isEmpty() ? c.key() : c.name);
        }
        l.keypad = digits.size() == 10;
        StringBuilder k = new StringBuilder().append(windows).append('\u0001');
        for (Map.Entry<String, Spot> e : l.texts.entrySet()) k.append(e.getKey()).append('x').append(e.getValue().count).append('\n');
        k.append('\u0001').append(l.controls).append('\u0001').append(l.selected);
        l.key = ScreenSignature.digest(k.toString());
        return l;
    }

    private void text(UiNode n, String raw) {
        String s = ScreenSignature.normalize(raw);
        if (s.isEmpty()) return;
        Spot p = texts.get(s);
        if (p == null) {
            if (texts.size() >= 400) return;
            texts.put(s, p = new Spot());
            p.left = n.left; p.top = n.top; p.right = n.right; p.bottom = n.bottom; p.raw = raw;
        }
        p.count++;
        p.plain |= !n.clickable && !n.inClickable;
    }

    /** "7" or "7 PQRS". */
    static boolean digit(String name) { return name.matches("[0-9](\\W*[A-Za-z]{1,4})?"); }
    /** What a key of a pad reads: a digit, a letter, a sign. */
    static boolean key(String name) { return digit(name) || name.length() <= 2; }

    /** The list that says it moved was already here. */
    boolean scrolls(Control c) {
        for (Control k : lists) if (k.cls.equals(c.cls) && k.id.equals(c.id) && (!c.id.isEmpty() || near(k.bounds, c.bounds))) return true;
        return false;
    }
    private static boolean near(int[] a, int[] b) {
        if (a == null || b == null) return false;
        for (int i = 0; i < 4; i++) if (Math.abs(a[i] - b[i]) > 4 * SHIFT) return false;
        return true;
    }

    /** That text is on the screen by itself, not on a control. */
    boolean names(String normalized) { Spot p = texts.get(normalized); return p != null && p.plain; }

    /** What is read on the screen, for the summary of its state. */
    List<String> summary() {
        List<String> out = new ArrayList<>();
        for (Spot p : texts.values()) { if (out.size() >= TEXTS) break; add(out, p.raw); }
        return out;
    }
    List<String> selection() { List<String> out = new ArrayList<>(); for (String s : selected) if (out.size() < 6 && !s.contains("|")) out.add(s); return out; }

    /** The same screen for the log, numbers included. */
    String identity() {
        StringBuilder k = new StringBuilder(key).append(title);
        for (Spot p : texts.values()) k.append('\n').append(p.raw);
        return ScreenSignature.digest(k.append(loading).append(keyboard).toString());
    }

    /** Fraction of the picture that differs, without the parts that say nothing in either look. */
    static double moved(InteractionLook a, InteractionLook b) {
        if (a.thumb == null || b.thumb == null || a.thumb.length != b.thumb.length) return 0;
        if (a.blind == null && b.blind == null) return PerceptualHash.changedFraction(a.thumb, b.thumb);
        int[] x = a.thumb.clone(), y = b.thumb.clone();
        for (int i = 0; i < x.length && i < THUMB_W * THUMB_H; i++)
            if (a.blind != null && a.blind[i] || b.blind != null && b.blind[i]) x[i] = y[i] = 0;
        return PerceptualHash.changedFraction(x, y);
    }

    /** What changed between two looks. The relation with the action is only of time: it proves no cause. */
    static final class Change {
        String outcome = "";
        final List<String> details = new ArrayList<>(), added = new ArrayList<>(), removed = new ArrayList<>(), selected = new ArrayList<>();
        int addedCount, removedCount;
        /** Only pictures, or only numbers, moved: with an animation or a counter on screen that says nothing. */
        boolean onlyPicture, onlyNumbers;
        boolean weak() { return onlyPicture || onlyNumbers; }
    }

    /** @param name the control that was used, or ""; @return null when nothing can be told apart. */
    static Change compare(InteractionLook a, InteractionLook b, String name) {
        Change c = new Change();
        if (!b.present) { c.outcome = "salida_app"; return c; }
        if (!a.present) return null;
        List<Spot> added = new ArrayList<>(), removed = new ArrayList<>();
        int common = 0, still = 0, shifted = 0, numbers = 0;
        boolean error = false;
        Map<Integer, Integer> shifts = new HashMap<>();
        for (Map.Entry<String, Spot> e : b.texts.entrySet()) {
            Spot now = e.getValue(), was = a.texts.get(e.getKey());
            if (was == null) {
                added.add(now); add(c.added, now.raw);
                error |= now.plain && InteractionReport.looksLikeError(now.raw);
                continue;
            }
            common++;
            if (!was.raw.equals(now.raw)) { numbers++; add(c.added, now.raw); add(c.removed, was.raw); }
            if (was.count != 1 || now.count != 1) { still++; continue; }
            int dx = now.left - was.left, dy = now.top - was.top;
            if (Math.abs(dx) <= SHIFT && Math.abs(dy) <= SHIFT) still++;
            else { shifted++; shifts.merge((dx / 12) * 10007 + dy / 12, 1, Integer::sum); }
        }
        for (Map.Entry<String, Spot> e : a.texts.entrySet()) if (!b.texts.containsKey(e.getKey())) { removed.add(e.getValue()); add(c.removed, e.getValue().raw); }
        c.addedCount = added.size(); c.removedCount = removed.size();
        for (String s : b.selected) if (!a.selected.contains(s) && !s.contains("|") && c.selected.size() < 6) c.selected.add(s);

        int union = a.texts.size() + b.texts.size() - common;
        double alike = union == 0 ? 1 : common / (double) union;
        boolean retitled = !a.title.isEmpty() && !b.title.isEmpty() && !ScreenSignature.normalize(a.title).equals(ScreenSignature.normalize(b.title));
        boolean picked = !a.selected.equals(b.selected), controls = !a.controls.equals(b.controls);
        int run = 0; for (int n : shifts.values()) run = Math.max(run, n);
        boolean slid = shifted >= 2 && run * 10 >= shifted * 6;

        // A panel drawn inside the same window: something appears on top of what is still there, or carries the name of the control.
        String called = ScreenSignature.normalize(name);
        Spot before = a.texts.get(called), after = b.texts.get(called);
        boolean names = called.length() >= 3 && after != null && after.plain && after.count > (before == null ? 0 : before.count);
        boolean unnames = called.length() >= 3 && before != null && before.plain && before.count > (after == null ? 0 : after.count);
        boolean opened = added.size() >= 2 && removed.size() * 100 <= 15 * a.texts.size() && still * 10 >= common * 8 && (names || over(added, a));
        boolean closed = removed.size() >= 2 && added.size() * 100 <= 15 * b.texts.size() && still * 10 >= common * 8 && (unnames || over(removed, b));

        if (b.windows > a.windows) c.details.add("ventana_nueva");
        if (b.windows < a.windows) c.details.add("ventana_cerrada");
        if (b.windows == a.windows && opened) c.details.add("panel_en_la_misma_ventana");
        if (b.windows == a.windows && closed) c.details.add("panel_cerrado");
        if (retitled) c.details.add("titulo");
        if (picked) c.details.add("seleccion");
        if (!added.isEmpty() || !removed.isEmpty()) c.details.add("textos");
        if (numbers > 0) c.details.add("numeros");
        if (slid) c.details.add("desplazamiento");
        if (controls && !picked) c.details.add("controles");
        if (b.keyboard != a.keyboard) c.details.add(b.keyboard ? "teclado_abierto" : "teclado_cerrado");
        if (error) c.details.add("texto_de_error");

        if (error) c.outcome = "error";
        else if (b.windows != a.windows) c.outcome = "dialogo_panel";
        else if (opened || closed) c.outcome = "dialogo_panel";
        else if (slid && !retitled && !picked) c.outcome = "scroll";
        else if (retitled && alike < 0.7 || alike < 0.35) c.outcome = "navegacion";
        else if (picked && alike >= 0.7) c.outcome = "seleccion";
        else if (!added.isEmpty() || !removed.isEmpty() || numbers > 0 || picked || controls || retitled || b.keyboard != a.keyboard) {
            c.outcome = "contenido";
            c.onlyNumbers = numbers > 0 && added.isEmpty() && removed.isEmpty() && !picked && !controls && !retitled && b.keyboard == a.keyboard;
        } else if (moved(a, b) >= StabilityTracker.STATIC_FRAME) { c.outcome = "contenido"; c.onlyPicture = true; c.details.add("solo_imagen"); }
        else return null;
        return c;
    }

    /** The new pieces fall on something that was already there and still is. */
    private static boolean over(List<Spot> pieces, InteractionLook on) {
        for (Spot p : pieces) for (Spot o : on.texts.values())
            if (Math.min(p.right, o.right) - Math.max(p.left, o.left) > SHIFT && Math.min(p.bottom, o.bottom) - Math.max(p.top, o.top) > SHIFT
                    && !(o.left <= p.left && o.top <= p.top && o.right >= p.right && o.bottom >= p.bottom && area(o) > 4 * area(p))) return true;
        return false;
    }
    private static long area(Spot s) { return Math.max(0, s.right - s.left) * (long) Math.max(0, s.bottom - s.top); }

    private static void add(List<String> out, String raw) {
        if (out.size() >= TEXTS) return;
        String s = InteractionReport.safe(raw, TEXT);
        if (!s.isEmpty() && !out.contains(s)) out.add(s);
    }
    static String cut(String s, int max) { return s == null ? "" : s.length() > max ? s.substring(0, max) : s; }
    /** A resource id or test id: only what one looks like, so nothing written by a person passes as one. */
    static String resource(String id) { return id != null && id.length() <= 160 && id.matches("[\\w.:/$-]+") ? InteractionReport.safe(id, 160).equals(id) ? id : "" : ""; }
}

package com.egodivergente.apkexplorer;

import java.util.*;

/**
 * Decides whether a recorded frame may be stored and what has to be painted over in it, without anything from Android so it
 * can be tested. The engine looks at the screen again and again; a frame is only good when every look from shortly before it
 * until the first one after it found the audited app in front and uncovered. Between looks a text field may have moved, so
 * everything between its two places is painted.
 */
final class MaskTrack {
    /** What the engine saw at one moment, in nanoseconds; rects are {left, top, right, bottom} on the screen. */
    static final class Look {
        final long at; final boolean ok; final int w, h; final int[][] rects;
        Look(long at, boolean ok, int w, int h, int[][] rects) { this.at = at; this.ok = ok; this.w = w; this.h = h; this.rects = rects; }
    }
    enum Answer { WAIT, NO, YES }
    static final class Verdict {
        final Answer answer; final int[][] rects; final long at;
        Verdict(Answer answer, int[][] rects, long at) { this.answer = answer; this.rects = rects; this.at = at; }
    }
    private static final Verdict WAIT = new Verdict(Answer.WAIT, null, 0), NO = new Verdict(Answer.NO, null, 0);
    /** The tree of an app may be a few frames ahead of what is on the glass. */
    static final long BEFORE = 200_000_000L;
    private static final int KEPT = 200;

    private final ArrayList<Look> looks = new ArrayList<>();
    private long lastOk;

    synchronized void add(Look look) {
        looks.add(look);
        if (look.ok) lastOk = look.at;
        if (looks.size() > KEPT) looks.subList(0, KEPT / 2).clear();
    }
    /** When the audited app was last seen in front, 0 if never. */
    synchronized long lastOk() { return lastOk; }
    synchronized Look last() { return looks.isEmpty() ? null : looks.get(looks.size() - 1); }

    /** For a frame that appeared at that moment and has been replaced since, or may be. */
    synchronized Verdict at(long time) {
        int from = -1, to = -1;
        for (int i = 0; i < looks.size(); i++) {
            if (looks.get(i).at <= time - BEFORE) from = i;
            if (to < 0 && looks.get(i).at >= time) to = i;
        }
        if (to < 0) return WAIT;
        return from < 0 ? NO : between(from, to, time);
    }
    /** For a frame that nothing has replaced: it is what the last looks saw, whatever was over it when it appeared. */
    synchronized Verdict still(long time) {
        int n = looks.size();
        return n < 2 || looks.get(n - 2).at < time ? WAIT : between(n - 2, n - 1, looks.get(n - 1).at);
    }
    private Verdict between(int from, int to, long time) {
        List<int[]> out = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            Look b = looks.get(i), a = i == from ? b : looks.get(i - 1);
            if (!b.ok || a.w != b.w || a.h != b.h) return NO;
            if (a.rects.length == b.rects.length)
                for (int k = 0; k < b.rects.length; k++) {
                    int[] p = a.rects[k], q = b.rects[k];
                    out.add(new int[]{Math.min(p[0], q[0]), Math.min(p[1], q[1]), Math.max(p[2], q[2]), Math.max(p[3], q[3])});
                }
            else { Collections.addAll(out, a.rects); Collections.addAll(out, b.rects); }
        }
        return new Verdict(Answer.YES, out.toArray(new int[0][]), time);
    }
}

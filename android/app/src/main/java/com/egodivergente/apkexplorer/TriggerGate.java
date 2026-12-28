package com.egodivergente.apkexplorer;

/**
 * What the floating button may do next, without anything from Android so it can be tested. One capture at a time and only
 * from clean taps: one is a capture, two a long capture and three a video, and nothing is decided before the taps are over.
 * Dragging, holding, cancelling or closing forgets the taps so far. Once closed nothing brings the button back, however
 * late an answer arrives. Main thread only.
 */
final class TriggerGate {
    enum State { HIDDEN, IDLE, PRESSED, DRAGGING, MENU, CAPTURING, CLOSED }
    enum Gesture { NONE, SHOT, LONG, VIDEO, STOP }
    /** How long another tap is waited for after the last one, and how long a press takes to be a hold. */
    static final long TAPS_MS = 300, HOLD_MS = 400;

    private State state = State.HIDDEN;
    private long token, ignoredTouch = -1, lastTap;
    private int taps;
    private boolean recording, put;

    State state() { return state; }
    boolean menuOpen() { return state == State.MENU; }
    boolean dragging() { return state == State.DRAGGING; }
    private boolean go(State from, State to) { if (state != from) return false; state = to; return true; }

    /** The engine is ready: true when the button has to be put on screen. */
    boolean show() { return !put && go(State.HIDDEN, State.IDLE); }
    /** The button is no longer on screen for a reason other than a capture. */
    void hide() { taps = 0; if (state != State.CLOSED && state != State.CAPTURING) state = State.HIDDEN; }
    /** The person put the button away, or asked for it again. The session goes on either way. */
    void putAway(boolean away) { put = away && state != State.CLOSED; if (put) hide(); }
    boolean isPutAway() { return put; }

    /** The touch that closed the menu also reaches the button when it falls on it: that one does nothing else. */
    boolean down(long time) { return time != ignoredTouch && go(State.IDLE, State.PRESSED); }
    boolean drag() { return go(State.PRESSED, State.DRAGGING) && forget(); }
    /** True for a tap: neither dragged nor held. */
    boolean tap() { return go(State.PRESSED, State.IDLE); }
    void release() { if (state == State.PRESSED || state == State.DRAGGING) { taps = 0; state = State.IDLE; } }
    /** Holding only opens the menu. */
    boolean hold() { return (go(State.PRESSED, State.MENU) || go(State.IDLE, State.MENU)) && forget(); }
    private boolean forget() { taps = 0; return true; }

    // ---------- one, two or three taps ----------
    /** After a clean tap. The third one and the one that stops a video are known at once; the rest wait for {@link #settled}. */
    Gesture tapped(long time) {
        if (state != State.IDLE) return Gesture.NONE;
        if (recording) { taps = 0; return Gesture.STOP; }
        lastTap = time;
        if (++taps < 3) return Gesture.NONE;
        taps = 0;
        return Gesture.VIDEO;
    }
    int taps() { return taps; }
    /** No more taps came in time. Nothing while a finger is down: that touch may still be the next tap. */
    Gesture settled() {
        if (state != State.IDLE || taps == 0) return Gesture.NONE;
        int n = taps; taps = 0;
        return n == 1 ? Gesture.SHOT : Gesture.LONG;
    }
    /** The taps before this touch were already over, although nobody had time to say so. */
    boolean overdue(long time) { return state == State.IDLE && taps > 0 && time - lastTap > TAPS_MS; }

    /** A video is being recorded: the button stays, a tap stops it and nothing else can be captured. */
    void recording(boolean now) { taps = 0; recording = now && state != State.CLOSED; }
    boolean recording() { return recording; }
    boolean dismiss(long time) { ignoredTouch = time; return go(State.MENU, State.IDLE); }

    /** Starts the only capture there can be, from the button or from the notification; 0 when it is not the moment. */
    long capture() {
        if (recording || state != State.IDLE && state != State.HIDDEN && state != State.MENU) return 0;
        taps = 0;
        state = State.CAPTURING;
        return ++token;
    }
    boolean capturing(long which) { return state == State.CAPTURING && which == token; }
    /** The answer to that capture. False when it no longer matters: nothing may be shown then. */
    boolean finish(long which) { return capturing(which) && go(State.CAPTURING, State.HIDDEN); }

    /** The session is over. Final. */
    void close() { taps = 0; recording = false; state = State.CLOSED; }
}

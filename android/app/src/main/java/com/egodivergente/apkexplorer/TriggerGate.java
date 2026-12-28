package com.egodivergente.apkexplorer;

/**
 * What the floating button may do next, without anything from Android so it can be tested. One capture at a time and only
 * from a clean tap; once closed nothing brings the button back, however late an answer arrives. Main thread only.
 */
final class TriggerGate {
    enum State { HIDDEN, IDLE, PRESSED, DRAGGING, MENU, CAPTURING, CLOSED }

    private State state = State.HIDDEN;
    private long token, ignoredTouch = -1;

    State state() { return state; }
    boolean menuOpen() { return state == State.MENU; }
    boolean dragging() { return state == State.DRAGGING; }
    private boolean go(State from, State to) { if (state != from) return false; state = to; return true; }

    /** The engine is ready: true when the button has to be put on screen. */
    boolean show() { return go(State.HIDDEN, State.IDLE); }
    /** The button is no longer on screen for a reason other than a capture. */
    void hide() { if (state != State.CLOSED && state != State.CAPTURING) state = State.HIDDEN; }

    /** The touch that closed the menu also reaches the button when it falls on it: that one does nothing else. */
    boolean down(long time) { return time != ignoredTouch && go(State.IDLE, State.PRESSED); }
    boolean drag() { return go(State.PRESSED, State.DRAGGING); }
    /** True for a tap: neither dragged nor held. */
    boolean tap() { return go(State.PRESSED, State.IDLE); }
    void release() { if (state == State.PRESSED || state == State.DRAGGING) state = State.IDLE; }
    /** Holding only opens the menu. */
    boolean hold() { return go(State.PRESSED, State.MENU) || go(State.IDLE, State.MENU); }
    boolean dismiss(long time) { ignoredTouch = time; return go(State.MENU, State.IDLE); }

    /** Starts the only capture there can be, from the button or from the notification; 0 when it is not the moment. */
    long capture() {
        if (state != State.IDLE && state != State.HIDDEN && state != State.MENU) return 0;
        state = State.CAPTURING;
        return ++token;
    }
    boolean capturing(long which) { return state == State.CAPTURING && which == token; }
    /** The answer to that capture. False when it no longer matters: nothing may be shown then. */
    boolean finish(long which) { return capturing(which) && go(State.CAPTURING, State.HIDDEN); }

    /** The session is over. Final. */
    void close() { state = State.CLOSED; }
}

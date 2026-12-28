package com.egodivergente.apkexplorer;

import org.junit.Test;
import com.egodivergente.apkexplorer.TriggerGate.State;
import static org.junit.Assert.*;

public class TriggerGateTest {
    private static TriggerGate shown() { TriggerGate g = new TriggerGate(); assertTrue(g.show()); return g; }

    @Test public void oneTapIsOneCapture() {
        TriggerGate g = shown();
        assertTrue(g.down(10)); assertTrue(g.tap());
        long first = g.capture();
        assertTrue(first > 0);
        assertEquals("a second request waits for the first", 0, g.capture());
        assertFalse(g.down(20)); assertFalse(g.tap()); assertFalse(g.hold()); assertFalse(g.show());
        assertTrue(g.finish(first));
        assertFalse("the same answer counts once", g.finish(first));
        assertTrue(g.show());
        assertTrue(g.capture() > first);
    }

    @Test public void draggingNeverCaptures() {
        TriggerGate g = shown();
        assertTrue(g.down(10)); assertTrue(g.drag()); assertFalse(g.hold()); assertFalse(g.tap()); assertEquals(0, g.capture());
        g.release();
        assertEquals(State.IDLE, g.state());
        assertTrue(g.down(20)); g.release();
        assertFalse("a cancelled touch is not a tap", g.tap());
    }

    @Test public void holdingOnlyOpensTheMenu() {
        TriggerGate g = shown();
        assertTrue(g.down(10)); assertTrue(g.hold());
        assertFalse(g.drag()); assertFalse(g.tap()); g.release();
        assertEquals("lifting the finger leaves the menu open", State.MENU, g.state());
        assertTrue(g.dismiss(50));
        assertFalse("the touch that closes the menu does not capture", g.down(50)); assertFalse(g.tap());
        assertTrue(g.down(90)); assertTrue(g.tap());
    }

    @Test public void theMenuAlsoClosesWhenTheButtonHearsTheTouchFirst() {
        TriggerGate g = shown();
        g.hold();
        assertFalse(g.down(50)); assertTrue(g.dismiss(50)); assertFalse(g.dismiss(50)); assertFalse(g.tap());
        assertEquals(State.IDLE, g.state());
    }

    @Test public void lateAnswersAreIgnored() {
        TriggerGate g = shown();
        long old = g.capture(); assertTrue(g.finish(old)); g.show();
        long now = g.capture();
        assertFalse(g.finish(old)); assertFalse(g.capturing(old)); assertTrue(g.capturing(now));
        g.hide();
        assertTrue("losing the button does not lose the capture", g.finish(now));
    }

    @Test public void nothingComesBackOnceClosed() {
        for (State from : State.values()) {
            TriggerGate g = new TriggerGate(); long token = 0;
            if (from != State.HIDDEN) g.show();
            if (from == State.PRESSED) g.down(1);
            if (from == State.DRAGGING) { g.down(1); g.drag(); }
            if (from == State.MENU) g.hold();
            if (from == State.CAPTURING) token = g.capture();
            if (from != State.CLOSED) assertEquals(from, g.state());
            g.close(); g.close();
            assertFalse(g.finish(token)); assertFalse(g.capturing(token)); assertFalse(g.show()); assertFalse(g.down(2)); assertFalse(g.hold()); assertFalse(g.dismiss(3)); assertEquals(0, g.capture());
            g.hide(); g.release();
            assertEquals(State.CLOSED, g.state());
        }
    }

    @Test public void theNotificationCapturesWithoutTheButton() {
        TriggerGate g = new TriggerGate();
        long token = g.capture();
        assertTrue(token > 0); assertTrue(g.finish(token));
        assertEquals(State.HIDDEN, g.state());
    }
}

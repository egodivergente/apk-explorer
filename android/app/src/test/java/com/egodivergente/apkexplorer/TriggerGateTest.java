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

    private static TriggerGate.Gesture touch(TriggerGate g, long t) { assertTrue(g.down(t)); assertTrue(g.tap()); return g.tapped(t); }

    @Test public void oneTwoAndThreeTapsAreThreeDifferentThings() {
        TriggerGate g = shown();
        assertEquals("nothing is captured before knowing there are no more taps", TriggerGate.Gesture.NONE, touch(g, 0));
        assertEquals(TriggerGate.Gesture.SHOT, g.settled()); assertEquals(TriggerGate.Gesture.NONE, g.settled());
        touch(g, 1000); assertEquals(TriggerGate.Gesture.NONE, touch(g, 1150));
        assertEquals(TriggerGate.Gesture.LONG, g.settled());
        assertEquals(TriggerGate.Gesture.NONE, touch(g, 2000)); assertEquals(TriggerGate.Gesture.NONE, touch(g, 2150));
        assertEquals("the third tap is known at once, without a capture before it", TriggerGate.Gesture.VIDEO, touch(g, 2300));
        assertEquals(TriggerGate.Gesture.NONE, g.settled());
    }

    @Test public void aFingerDownKeepsTheAnswerWaiting() {
        TriggerGate g = shown();
        touch(g, 0); assertTrue(g.down(280));
        assertEquals("the second tap is on its way", TriggerGate.Gesture.NONE, g.settled());
        assertTrue(g.tap()); g.tapped(350); assertEquals(TriggerGate.Gesture.LONG, g.settled());
        touch(g, 1000); assertFalse(g.overdue(1000 + TriggerGate.TAPS_MS)); assertTrue(g.overdue(1001 + TriggerGate.TAPS_MS));
    }

    @Test public void draggingHoldingCancellingHidingAndClosingForgetTheTaps() {
        for (int how = 0; how < 6; how++) {
            TriggerGate g = shown();
            touch(g, 0); if (how % 2 == 0) touch(g, 100);
            if (how != 4) assertTrue(g.down(200));
            if (how == 0) { g.drag(); g.release(); }
            if (how == 1) { g.hold(); g.dismiss(900); }
            if (how == 2) g.release();
            if (how == 3) { g.hide(); g.show(); }
            if (how == 4) g.capture();
            if (how == 5) g.close();
            assertEquals("case " + how, 0, g.taps()); assertEquals("case " + how, TriggerGate.Gesture.NONE, g.settled());
        }
    }

    @Test public void aTapStopsTheVideoAndNothingElseIsCapturedMeanwhile() {
        TriggerGate g = shown();
        g.recording(true);
        assertEquals(0, g.capture());
        assertEquals(TriggerGate.Gesture.STOP, touch(g, 0));
        assertEquals(TriggerGate.Gesture.NONE, g.settled());
        assertTrue("the menu is there while recording", g.hold()); g.dismiss(50);
        g.recording(false);
        touch(g, 1000); assertEquals(TriggerGate.Gesture.SHOT, g.settled());
        g.recording(true); g.close(); assertFalse(g.recording());
    }

    @Test public void aButtonPutAwayOnlyComesBackWhenAskedFor() {
        TriggerGate g = shown();
        g.hold(); g.putAway(true);
        assertEquals(State.HIDDEN, g.state()); assertTrue(g.isPutAway()); assertFalse(g.show());
        long token = g.capture(); assertTrue("the notification still captures", token > 0); assertTrue(g.finish(token)); assertFalse(g.show());
        g.putAway(false); assertTrue(g.show());
    }
}

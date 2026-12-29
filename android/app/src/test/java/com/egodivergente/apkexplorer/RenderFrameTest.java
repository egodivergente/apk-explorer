package com.egodivergente.apkexplorer;

import static org.junit.Assert.*;
import org.junit.Test;

public class RenderFrameTest {
    private static RenderFrame at(int dpi) { return RenderFrame.of(Engine.W, Engine.H, Engine.DPI, dpi); }

    @Test public void displayTakesTheMainDensityAndKeepsTheDp() {
        for (int dpi : new int[]{160, 240, 320, 420, 450, 480, 560, 600, 640}) {
            RenderFrame f = at(dpi);
            assertEquals(dpi, f.dpi);
            assertEquals("dp wide at " + dpi, 360, f.width * 160 / dpi);
            assertEquals("dp tall at " + dpi, 800, f.height * 160 / dpi);
        }
        assertEquals(1260, at(560).width);
        assertEquals(2800, at(560).height);
    }

    @Test public void sameDensityOrUnknownChangesNothing() {
        for (int dpi : new int[]{320, 0, -1}) {
            RenderFrame f = at(dpi);
            assertFalse(f.scales());
            assertEquals(320, f.dpi);
            assertArrayEquals(new int[]{-3, 7, 721, 1599}, f.bounds(-3, 7, 721, 1599));
        }
    }

    @Test public void boundsComeBackToTheFrame() {
        RenderFrame f = at(560);
        assertArrayEquals(new int[]{0, 0, 720, 1600}, f.bounds(0, 0, 1260, 2800));
        assertArrayEquals(new int[]{40, 176, 680, 400}, f.bounds(70, 308, 1190, 700));
    }

    @Test public void gesturesGoToTheRealDisplay() {
        assertEquals("360 1250", at(320).x(360) + " " + at(320).y(1250));
        assertEquals("630 2188", at(560).x(360) + " " + at(560).y(1250));
    }

    @Test public void privateFieldsStayCovered() {
        for (int dpi : new int[]{420, 450, 560, 600}) {
            RenderFrame f = at(dpi);
            double k = f.width / (double) f.outWidth;
            for (int left = -5; left < 40; left++) {
                int[] b = f.bounds(left, left, left + 101, left + 101);
                assertTrue(b[0] * k <= left + 1e-6 && b[2] * k >= left + 101 - 1e-6);
            }
        }
    }

    @Test public void emptyAndInvertedBoundsStayUnusable() {
        RenderFrame f = at(560);
        for (int left = 0; left < 20; left++) {
            int[] b = f.bounds(left, 2600, left, 2583);
            assertEquals(b[0], b[2]);
            assertTrue(b[3] < b[1]);
        }
    }
}

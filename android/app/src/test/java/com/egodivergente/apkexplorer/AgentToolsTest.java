package com.egodivergente.apkexplorer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class AgentToolsTest {
    private static byte[] png(int body) {
        byte[] b = new byte[8 + body + 12];
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        System.arraycopy(signature, 0, b, 0, 8);
        byte[] end = {0, 0, 0, 0, 'I', 'E', 'N', 'D', (byte) 0xae, 0x42, 0x60, (byte) 0x82};
        System.arraycopy(end, 0, b, b.length - 12, 12);
        return b;
    }

    @Test public void aCompletePngIsSent() throws Exception {
        assertTrue(AgentTools.completePng(png(40)));
    }

    @Test public void aPngStillBeingWrittenIsNot() throws Exception {
        byte[] whole = png(40);
        assertFalse(AgentTools.completePng(Arrays.copyOf(whole, whole.length - 6)));
        assertFalse(AgentTools.completePng(Arrays.copyOf(whole, 10)));
        assertFalse(AgentTools.completePng(new byte[0]));
        byte[] notPng = png(40);
        notPng[1] = 'X';
        assertFalse(AgentTools.completePng(notPng));
    }

    @Test public void numbersAreDrawnWithSquaresNotFonts() {
        // "07": the 0 has 12 dots, the 7 has 7; the 7 starts one glyph (3 cells + 1 gap) to the right.
        List<int[]> seven = AgentTools.numberBlocks(7, 10, 20, 5);
        assertEquals(19, seven.size());
        assertArrayEquals(new int[]{10, 20, 15, 25}, seven.get(0));
        int minX = Integer.MAX_VALUE, maxX = 0, minY = Integer.MAX_VALUE, maxY = 0;
        for (int[] r : seven) { minX = Math.min(minX, r[0]); maxX = Math.max(maxX, r[2]); minY = Math.min(minY, r[1]); maxY = Math.max(maxY, r[3]); }
        assertEquals(10, minX);
        assertEquals(10 + 7 * 5, maxX);
        assertEquals(20, minY);
        assertEquals(20 + 5 * 5, maxY);
        assertEquals(8 + 12 + 12, AgentTools.numberBlocks(100, 0, 0, 1).size());
    }
}

package com.egodivergente.apkexplorer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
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
}

package com.egodivergente.apkexplorer;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * One frame of a video: where it is scaled to, what is painted over and its colours as the encoder wants them (BT.709, limited
 * range). Nothing from Android, so it can be tested.
 */
final class VideoFrame {
    static final int BLACK = 0xff000000, SHORT_SIDE = 768;
    private static final int MARGIN = 6;

    final int w, h;
    final byte[] y, u, v;
    /** The same frame as pixels of one row at a time, for the cover. */
    interface Rows { void row(int[] argb) throws IOException; }

    VideoFrame(int w, int h) { this.w = w; this.h = h; y = new byte[w * h]; u = new byte[w * h / 4]; v = new byte[w * h / 4]; }

    /** {width, height} of the video of a screen: multiples of 16, no more than 768 on its short side. */
    static int[] size(int screenW, int screenH) {
        int shortest = Math.min(screenW, screenH), side = Math.max(16, Math.min(SHORT_SIDE, shortest) / 16 * 16);
        int other = Math.max(16, (int) Math.round(side * (double) Math.max(screenW, screenH) / shortest / 16) * 16);
        return screenW <= screenH ? new int[]{side, other} : new int[]{other, side};
    }
    /** Where a rectangle of the screen falls in the video: Android fits it whole and centred. A little wider, never narrower. */
    static int[] place(int[] r, int screenW, int screenH, int w, int h) {
        double scale = Math.min(w / (double) screenW, h / (double) screenH), dx = (w - screenW * scale) / 2, dy = (h - screenH * scale) / 2;
        return new int[]{Math.max(0, (int) Math.floor(r[0] * scale + dx) - MARGIN), Math.max(0, (int) Math.floor(r[1] * scale + dy) - MARGIN),
            Math.min(w, (int) Math.ceil(r[2] * scale + dx) + MARGIN), Math.min(h, (int) Math.ceil(r[3] * scale + dy) + MARGIN)};
    }

    /** Takes the pixels (R, G, B, A in memory), with those rectangles of the video already black. */
    void take(ByteBuffer pixels, int stride, int[][] covered, Rows cover) throws IOException {
        byte[] line = new byte[w * 4];
        int[] top = new int[w], bottom = new int[w];
        for (int row = 0; row < h; row++) {
            int[] now = row % 2 == 0 ? top : bottom;
            pixels.position(row * stride);
            pixels.get(line, 0, line.length);
            for (int x = 0, i = 0; x < w; x++, i += 4) now[x] = BLACK | (line[i] & 255) << 16 | (line[i + 1] & 255) << 8 | line[i + 2] & 255;
            for (int[] r : covered) if (row >= r[1] && row < r[3]) for (int x = r[0]; x < r[2]; x++) now[x] = BLACK;
            if (cover != null) cover.row(now);
            for (int x = 0, at = row * w; x < w; x++, at++) y[at] = (byte) luma(now[x]);
            if (row % 2 == 1) chroma(top, bottom, (row / 2) * (w / 2));
        }
    }
    private static int luma(int p) { return 16 + ((p >> 16 & 255) * 47 + (p >> 8 & 255) * 157 + (p & 255) * 16 + 128 >> 8); }
    private void chroma(int[] a, int[] b, int at) {
        for (int x = 0; x < w; x += 2, at++) {
            int p = a[x], q = a[x + 1], s = b[x], t = b[x + 1];
            int red = (p >> 16 & 255) + (q >> 16 & 255) + (s >> 16 & 255) + (t >> 16 & 255);
            int green = (p >> 8 & 255) + (q >> 8 & 255) + (s >> 8 & 255) + (t >> 8 & 255);
            int blue = (p & 255) + (q & 255) + (s & 255) + (t & 255);
            u[at] = (byte) (128 + (-26 * red - 86 * green + 112 * blue + 512 >> 10));
            v[at] = (byte) (128 + (112 * red - 102 * green - 10 * blue + 512 >> 10));
        }
    }

    /** One plane of the encoder's image, whatever the gaps between its rows and pixels. */
    static void put(byte[] plane, int w, int h, ByteBuffer to, int rowStride, int pixelStride) {
        int base = to.position();
        for (int row = 0; row < h; row++) {
            if (pixelStride == 1) { to.position(base + row * rowStride); to.put(plane, row * w, w); }
            else for (int x = 0, i = row * w, at = base + row * rowStride; x < w; x++, i++, at += pixelStride) to.put(at, plane[i]);
        }
    }
    /** The colour in the middle of a rectangle of raw pixels is that one, as far as scaling allows. */
    static boolean shows(ByteBuffer pixels, int stride, int[] r, int color) {
        long red = 0, green = 0, blue = 0, n = 0;
        for (int row = r[1]; row < r[3]; row++) for (int x = r[0]; x < r[2]; x++) {
            int i = row * stride + x * 4;
            red += pixels.get(i) & 255; green += pixels.get(i + 1) & 255; blue += pixels.get(i + 2) & 255; n++;
        }
        return n > 0 && Math.abs(red / n - (color >> 16 & 255)) <= 40 && Math.abs(green / n - (color >> 8 & 255)) <= 40 && Math.abs(blue / n - (color & 255)) <= 40;
    }
}

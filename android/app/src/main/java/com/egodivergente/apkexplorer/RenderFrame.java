package com.egodivergente.apkexplorer;

/**
 * Real size of the virtual display and the way back to the fixed frame of captures, hierarchies and thresholds.
 *
 * Some toolkits read the density of the main display while the rest of the app follows the display it is on. React Native
 * measures text with the first and draws it with the second, so with different densities every text box is too small and
 * its letters are cut. The display therefore has the density of the main one and room for the same dp as the frame.
 */
final class RenderFrame {
    final int width, height, dpi, outWidth, outHeight;

    private RenderFrame(int width, int height, int dpi, int outWidth, int outHeight) {
        this.width = width; this.height = height; this.dpi = dpi; this.outWidth = outWidth; this.outHeight = outHeight;
    }

    /** Frame of {@code outDpi} drawn at {@code mainDpi}; an unknown main density (0 or less) keeps the frame's own. */
    static RenderFrame of(int outWidth, int outHeight, int outDpi, int mainDpi) {
        int dpi = mainDpi > 0 ? mainDpi : outDpi;
        return new RenderFrame(up(outWidth, dpi, outDpi), up(outHeight, dpi, outDpi), dpi, outWidth, outHeight);
    }

    // Rounded up: one pixel less would leave the app with 359 dp instead of 360.
    private static int up(int size, int dpi, int outDpi) { return (int) ((size * (long) dpi + outDpi - 1) / outDpi); }

    /** Point of the frame on the real display, as the input command wants it. */
    String x(int x) { return String.valueOf(Math.round(x * width / (double) outWidth)); }
    String y(int y) { return String.valueOf(Math.round(y * height / (double) outHeight)); }

    boolean scales() { return width != outWidth || height != outHeight; }

    /**
     * Bounds in the frame, as left, top, right, bottom. They grow outwards so a private field stays fully covered; empty or
     * inverted bounds (what Android reports for clipped nodes) stay so.
     */
    int[] bounds(int left, int top, int right, int bottom) {
        if (!scales()) return new int[]{left, top, right, bottom};
        double x = outWidth / (double) width, y = outHeight / (double) height;
        boolean w = right > left, h = bottom > top;
        return new int[]{
            (int) (w ? Math.floor(left * x) : Math.round(left * x)), (int) (h ? Math.floor(top * y) : Math.round(top * y)),
            (int) (w ? Math.ceil(right * x) : Math.round(right * x)), (int) (h ? Math.ceil(bottom * y) : Math.round(bottom * y))};
    }
}

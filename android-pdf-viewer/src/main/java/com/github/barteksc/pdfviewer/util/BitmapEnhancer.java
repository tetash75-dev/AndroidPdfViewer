package com.github.barteksc.pdfviewer.util;

import android.graphics.Bitmap;

/**
 * Post-processing for rendered page bitmaps, useful for low-resolution scanned documents.
 * Applies an unsharp mask (edge sharpening) followed by a levels adjustment that pushes
 * light-grey paper to white and dark-grey text to black.
 */
public class BitmapEnhancer {

    /** Strength of the unsharp mask, 0 disables sharpening */
    public static float SHARPEN_AMOUNT = 1.0f;

    /** Channel values at or below this become black */
    public static int BLACK_POINT = 30;

    /** Channel values at or above this become white */
    public static int WHITE_POINT = 215;

    private BitmapEnhancer() {
    }

    public static void enhance(Bitmap bitmap) {
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w < 3 || h < 3 || !bitmap.isMutable()) {
            return;
        }

        int[] src = new int[w * h];
        bitmap.getPixels(src, 0, w, 0, 0, w, h);
        int[] dst = new int[w * h];

        int[] levels = buildLevels();
        float amount = SHARPEN_AMOUNT;

        for (int y = 0; y < h; y++) {
            int y0 = y > 0 ? y - 1 : y;
            int y1 = y < h - 1 ? y + 1 : y;
            for (int x = 0; x < w; x++) {
                int x0 = x > 0 ? x - 1 : x;
                int x1 = x < w - 1 ? x + 1 : x;

                int sr = 0, sg = 0, sb = 0;
                for (int ny = y0; ny <= y1; ny++) {
                    int row = ny * w;
                    for (int nx = x0; nx <= x1; nx++) {
                        int c = src[row + nx];
                        sr += (c >> 16) & 0xFF;
                        sg += (c >> 8) & 0xFF;
                        sb += c & 0xFF;
                    }
                }
                int n = (y1 - y0 + 1) * (x1 - x0 + 1);

                int c = src[y * w + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;

                r = levels[clamp(Math.round(r + amount * (r - (float) sr / n)))];
                g = levels[clamp(Math.round(g + amount * (g - (float) sg / n)))];
                b = levels[clamp(Math.round(b + amount * (b - (float) sb / n)))];

                dst[y * w + x] = (c & 0xFF000000) | (r << 16) | (g << 8) | b;
            }
        }

        bitmap.setPixels(dst, 0, w, 0, 0, w, h);
    }

    /**
     * Resamples a region of an image with bicubic (Catmull-Rom) interpolation, which keeps edges
     * crisper than bilinear filtering. Pixels outside the region are used as neighbours, so
     * adjacent regions join without seams. Runs as two separable passes.
     *
     * @param src    source ARGB pixels
     * @param srcX   left edge of the region in source pixels
     * @param srcY   top edge of the region in source pixels
     * @param scaleX source pixels per destination pixel horizontally
     * @param scaleY source pixels per destination pixel vertically
     * @return opaque ARGB pixels of size dstW * dstH
     */
    public static int[] resampleBicubic(int[] src, int srcW, int srcH, float srcX, float srcY,
                                        float scaleX, float scaleY, int dstW, int dstH) {
        int[] yIdx = new int[dstH * 4];
        float[] yW = new float[dstH * 4];
        computeTaps(srcH, srcY, scaleY, dstH, yIdx, yW);

        // only the source rows the vertical pass reads
        int rowMin = srcH - 1, rowMax = 0;
        for (int i : yIdx) {
            rowMin = Math.min(rowMin, i);
            rowMax = Math.max(rowMax, i);
        }
        int rows = rowMax - rowMin + 1;

        int[] xIdx = new int[dstW * 4];
        float[] xW = new float[dstW * 4];
        computeTaps(srcW, srcX, scaleX, dstW, xIdx, xW);

        // horizontal pass
        float[] tr = new float[rows * dstW];
        float[] tg = new float[rows * dstW];
        float[] tb = new float[rows * dstW];
        for (int y = 0; y < rows; y++) {
            int row = (rowMin + y) * srcW;
            int outRow = y * dstW;
            for (int x = 0; x < dstW; x++) {
                float r = 0, g = 0, b = 0;
                for (int k = 0; k < 4; k++) {
                    int c = src[row + xIdx[x * 4 + k]];
                    float w = xW[x * 4 + k];
                    r += w * ((c >> 16) & 0xFF);
                    g += w * ((c >> 8) & 0xFF);
                    b += w * (c & 0xFF);
                }
                tr[outRow + x] = r;
                tg[outRow + x] = g;
                tb[outRow + x] = b;
            }
        }

        // vertical pass
        int[] out = new int[dstW * dstH];
        for (int y = 0; y < dstH; y++) {
            int outRow = y * dstW;
            for (int x = 0; x < dstW; x++) {
                float r = 0, g = 0, b = 0;
                for (int k = 0; k < 4; k++) {
                    int i = (yIdx[y * 4 + k] - rowMin) * dstW + x;
                    float w = yW[y * 4 + k];
                    r += w * tr[i];
                    g += w * tg[i];
                    b += w * tb[i];
                }
                out[outRow + x] = 0xFF000000 | (clamp(Math.round(r)) << 16)
                        | (clamp(Math.round(g)) << 8) | clamp(Math.round(b));
            }
        }
        return out;
    }

    /** Fills source indices and Catmull-Rom weights for the 4 taps of each destination pixel */
    private static void computeTaps(int srcLen, float srcStart, float scale, int dstLen,
                                    int[] idx, float[] weights) {
        for (int i = 0; i < dstLen; i++) {
            float s = srcStart + (i + 0.5f) * scale - 0.5f;
            int base = (int) Math.floor(s);
            float t = s - base;
            for (int k = 0; k < 4; k++) {
                int si = base - 1 + k;
                idx[i * 4 + k] = si < 0 ? 0 : (si >= srcLen ? srcLen - 1 : si);
                weights[i * 4 + k] = cubic(Math.abs(k - 1 - t));
            }
        }
    }

    private static float cubic(float d) {
        final float a = -0.5f;
        if (d <= 1) {
            return ((a + 2) * d - (a + 3)) * d * d + 1;
        } else if (d < 2) {
            return ((a * d - 5 * a) * d + 8 * a) * d - 4 * a;
        }
        return 0;
    }

    private static int[] buildLevels() {
        int[] lut = new int[256];
        float range = Math.max(1, WHITE_POINT - BLACK_POINT);
        for (int i = 0; i < 256; i++) {
            lut[i] = clamp(Math.round((i - BLACK_POINT) * 255f / range));
        }
        return lut;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}

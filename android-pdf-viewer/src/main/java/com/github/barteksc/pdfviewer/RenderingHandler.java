/**
 * Copyright 2016 Bartosz Schiller
 * <p/>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p/>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p/>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.github.barteksc.pdfviewer;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;

import com.github.barteksc.pdfviewer.exception.PageRenderingException;
import com.github.barteksc.pdfviewer.model.PagePart;
import com.github.barteksc.pdfviewer.util.BitmapEnhancer;
import com.shockwave.pdfium.util.SizeF;

import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * A {@link Handler} that will process incoming {@link RenderingTask} messages
 * and alert {@link PDFView#onBitmapRendered(PagePart)} when the portion of the
 * PDF is ready to render.
 */
class RenderingHandler extends Handler {
    /**
     * {@link Message#what} kind of message this handler processes.
     */
    static final int MSG_RENDER_TASK = 1;

    private static final String TAG = RenderingHandler.class.getName();

    /**
     * Scans enlarged less than this are rendered normally. Tiles are rendered slightly larger than
     * the screen, so even the fit zoom level enlarges scans a little.
     */
    private static final float SCAN_MIN_ENLARGEMENT = 1.25f;

    private PDFView pdfView;

    private RectF renderBounds = new RectF();
    private Rect roundedRenderBounds = new Rect();
    private Matrix renderMatrix = new Matrix();
    private boolean running = false;

    /** Scanned pages rendered at their own resolution, least recently used first */
    private final LinkedHashMap<Integer, ScanPage> scanPages = new LinkedHashMap<>(8, 0.75f, true);
    private long scanPagesPixels = 0;

    RenderingHandler(Looper looper, PDFView pdfView) {
        super(looper);
        this.pdfView = pdfView;
    }

    void addRenderingTask(int page, float width, float height, RectF bounds, boolean thumbnail, int cacheOrder, boolean bestQuality, boolean annotationRendering) {
        RenderingTask task = new RenderingTask(width, height, bounds, page, thumbnail, cacheOrder, bestQuality, annotationRendering);
        Message msg = obtainMessage(MSG_RENDER_TASK, task);
        sendMessage(msg);
    }

    @Override
    public void handleMessage(Message message) {
        RenderingTask task = (RenderingTask) message.obj;
        try {
            final PagePart part = proceed(task);
            if (part != null) {
                if (running) {
                    pdfView.post(new Runnable() {
                        @Override
                        public void run() {
                            pdfView.onBitmapRendered(part);
                        }
                    });
                } else {
                    part.getRenderedBitmap().recycle();
                }
            }
        } catch (final PageRenderingException ex) {
            pdfView.post(new Runnable() {
                @Override
                public void run() {
                    pdfView.onPageError(ex);
                }
            });
        }
    }

    private PagePart proceed(RenderingTask renderingTask) throws PageRenderingException {
        PdfFile pdfFile = pdfView.pdfFile;
        pdfFile.openPage(renderingTask.page);

        int w = Math.round(renderingTask.width);
        int h = Math.round(renderingTask.height);

        if (w == 0 || h == 0 || pdfFile.pageHasError(renderingTask.page)) {
            return null;
        }

        Bitmap render = null;
        if (!renderingTask.thumbnail && pdfView.isSmoothScans()) {
            render = renderEnlargedScan(pdfFile, renderingTask, w, h);
        }

        if (render == null) {
            try {
                render = Bitmap.createBitmap(w, h, getConfig(renderingTask));
            } catch (IllegalArgumentException e) {
                Log.e(TAG, "Cannot create bitmap", e);
                return null;
            }
            calculateBounds(w, h, renderingTask.bounds);

            pdfFile.renderPageBitmap(render, renderingTask.page, roundedRenderBounds, renderingTask.annotationRendering);
        }

        if (pdfView.isSharpeningEnabled()) {
            BitmapEnhancer.enhance(render);
        }

        return new PagePart(renderingTask.page, render,
                renderingTask.bounds, renderingTask.thumbnail,
                renderingTask.cacheOrder);
    }

    private static Bitmap.Config getConfig(RenderingTask renderingTask) {
        return renderingTask.bestQuality ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
    }

    /**
     * Renders a tile of a scanned page that is zoomed past the scan's own resolution, by sampling
     * the page rendered once at that resolution with bicubic interpolation. PDFium itself would
     * enlarge the scan into blocky pixels.
     *
     * @return the tile, or null if the page is not an enlarged scan and should be rendered normally
     */
    private Bitmap renderEnlargedScan(PdfFile pdfFile, RenderingTask renderingTask, int w, int h) {
        float[] scanInfo = pdfFile.getScanInfo(renderingTask.page);
        RectF bounds = renderingTask.bounds;
        if (scanInfo == null || bounds.width() <= 0 || bounds.height() <= 0) {
            return null;
        }
        float imageScale = scanInfo[0];
        float pageWidthPt = scanInfo[1];
        float tileScale = (w / bounds.width()) / pageWidthPt;
        if (tileScale <= imageScale * SCAN_MIN_ENLARGEMENT) {
            // not enlarged enough to look blocky, normal rendering is cheaper
            return null;
        }

        ScanPage page = getScanPage(pdfFile, renderingTask, Math.round(pageWidthPt * imageScale));
        if (page == null) {
            return null;
        }

        try {
            int[] pixels = BitmapEnhancer.resampleBicubic(page.pixels, page.width, page.height,
                    bounds.left * page.width, bounds.top * page.height,
                    bounds.width() * page.width / w, bounds.height() * page.height / h, w, h);
            Bitmap render = Bitmap.createBitmap(w, h, getConfig(renderingTask));
            render.setPixels(pixels, 0, w, 0, 0, w, h);
            return render;
        } catch (OutOfMemoryError | IllegalArgumentException e) {
            Log.w(TAG, "Cannot render enlarged scan", e);
            return null;
        }
    }

    /** Returns the page rendered at the given width, rendering and caching it if needed */
    private ScanPage getScanPage(PdfFile pdfFile, RenderingTask renderingTask, int width) {
        ScanPage page = scanPages.get(renderingTask.page);
        if (page != null && page.width == width) {
            return page;
        }

        SizeF size = pdfFile.getPageSize(renderingTask.page);
        if (width <= 0 || size.getWidth() <= 0) {
            return null;
        }
        int height = Math.max(1, Math.round(width * size.getHeight() / size.getWidth()));
        long pixelCount = (long) width * height;
        long budget = getScanPagesBudget();
        if (pixelCount > budget) {
            return null;
        }

        if (page != null) {
            scanPages.remove(renderingTask.page);
            scanPagesPixels -= page.pixels.length;
        }
        Iterator<ScanPage> eldest = scanPages.values().iterator();
        while (scanPagesPixels + pixelCount > budget && eldest.hasNext()) {
            scanPagesPixels -= eldest.next().pixels.length;
            eldest.remove();
        }

        try {
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            pdfFile.renderPageBitmap(bitmap, renderingTask.page, new Rect(0, 0, width, height),
                    renderingTask.annotationRendering);
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            bitmap.recycle();
            page = new ScanPage(pixels, width, height);
        } catch (OutOfMemoryError | IllegalArgumentException e) {
            Log.w(TAG, "Cannot render scanned page", e);
            return null;
        }

        scanPages.put(renderingTask.page, page);
        scanPagesPixels += pixelCount;
        return page;
    }

    /** Pixel budget for cached scanned pages: 4 megapixels (16 MB) or a sixteenth of the heap */
    private static long getScanPagesBudget() {
        return Math.min(4_000_000L, Runtime.getRuntime().maxMemory() / 16 / 4);
    }

    private void calculateBounds(int width, int height, RectF pageSliceBounds) {
        renderMatrix.reset();
        renderMatrix.postTranslate(-pageSliceBounds.left * width, -pageSliceBounds.top * height);
        renderMatrix.postScale(1 / pageSliceBounds.width(), 1 / pageSliceBounds.height());

        renderBounds.set(0, 0, width, height);
        renderMatrix.mapRect(renderBounds);
        renderBounds.round(roundedRenderBounds);
    }

    void stop() {
        running = false;
    }

    void start() {
        running = true;
    }

    private static class ScanPage {

        final int[] pixels;

        final int width, height;

        ScanPage(int[] pixels, int width, int height) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
        }
    }

    private class RenderingTask {

        float width, height;

        RectF bounds;

        int page;

        boolean thumbnail;

        int cacheOrder;

        boolean bestQuality;

        boolean annotationRendering;

        RenderingTask(float width, float height, RectF bounds, int page, boolean thumbnail, int cacheOrder, boolean bestQuality, boolean annotationRendering) {
            this.page = page;
            this.width = width;
            this.height = height;
            this.bounds = bounds;
            this.thumbnail = thumbnail;
            this.cacheOrder = cacheOrder;
            this.bestQuality = bestQuality;
            this.annotationRendering = annotationRendering;
        }
    }
}

package com.shockwave.pdfium;

import android.util.Log;

import java.lang.reflect.Field;

/**
 * Extra PDFium queries not exposed by {@link PdfiumCore}. Lives in this package to reach the
 * native page pointers kept by {@link PdfDocument}.
 */
public class PdfiumExt {

    private static final String TAG = PdfiumExt.class.getSimpleName();

    private static boolean loaded;
    private static Object pdfiumLock;

    static {
        try {
            System.loadLibrary("pdfviewerext");
            loaded = true;
        } catch (Throwable e) {
            Log.e(TAG, "Native library not loaded", e);
        }
        try {
            // PDFium is not thread safe, share PdfiumCore's lock
            Field field = PdfiumCore.class.getDeclaredField("lock");
            field.setAccessible(true);
            pdfiumLock = field.get(null);
        } catch (Exception e) {
            Log.w(TAG, "PdfiumCore lock not found", e);
            pdfiumLock = PdfiumExt.class;
        }
    }

    private PdfiumExt() {
    }

    /**
     * Describes the content of an opened page.
     *
     * @return {page area covered by the largest image (0-1), its pixels per PDF point,
     * page width in points, page height in points, page area covered by visible text (0-1),
     * number of path objects}, or null if unavailable
     */
    public static float[] getPageContentInfo(PdfDocument document, int docPage) {
        if (!loaded) {
            return null;
        }
        synchronized (pdfiumLock) {
            Long pagePtr = document.mNativePagesPtr.get(docPage);
            if (pagePtr == null) {
                return null;
            }
            float[] out = new float[6];
            return nativeGetPageContentInfo(pagePtr, out) ? out : null;
        }
    }

    private static native boolean nativeGetPageContentInfo(long pagePtr, float[] out);
}

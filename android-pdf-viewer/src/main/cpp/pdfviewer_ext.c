/*
 * Extra PDFium queries not exposed by pdfium-android. PDFium functions are resolved at runtime
 * from libmodpdfium.so (already loaded by PdfiumCore), so no link-time dependency is needed.
 */
#include <jni.h>
#include <dlfcn.h>
#include <stdint.h>
#include <android/log.h>

#define TAG "PdfiumExt"
#define FPDF_PAGEOBJ_TEXT 1
#define FPDF_PAGEOBJ_PATH 2
#define FPDF_PAGEOBJ_IMAGE 3
#define FPDF_TEXTRENDERMODE_INVISIBLE 3

typedef void *FPDF_PAGE;
typedef void *FPDF_PAGEOBJECT;

typedef int (*CountObjects_t)(FPDF_PAGE);
typedef FPDF_PAGEOBJECT (*GetObject_t)(FPDF_PAGE, int);
typedef int (*GetType_t)(FPDF_PAGEOBJECT);
typedef int (*GetBounds_t)(FPDF_PAGEOBJECT, float *, float *, float *, float *);
typedef int (*GetPixelSize_t)(FPDF_PAGEOBJECT, unsigned int *, unsigned int *);
typedef double (*PageDimension_t)(FPDF_PAGE);
typedef int (*GetTextRenderMode_t)(FPDF_PAGEOBJECT);

static CountObjects_t pCountObjects;
static GetObject_t pGetObject;
static GetType_t pGetType;
static GetBounds_t pGetBounds;
static GetPixelSize_t pGetPixelSize;
static PageDimension_t pGetPageWidth;
static PageDimension_t pGetPageHeight;
static GetTextRenderMode_t pGetTextRenderMode;
static int resolved = 0;

static int resolve(void) {
    if (resolved) {
        return resolved > 0;
    }
    void *lib = dlopen("libmodpdfium.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) {
        lib = dlopen("libmodpdfium.so", RTLD_NOW);
    }
    if (lib) {
        pCountObjects = (CountObjects_t) dlsym(lib, "FPDFPage_CountObjects");
        pGetObject = (GetObject_t) dlsym(lib, "FPDFPage_GetObject");
        pGetType = (GetType_t) dlsym(lib, "FPDFPageObj_GetType");
        pGetBounds = (GetBounds_t) dlsym(lib, "FPDFPageObj_GetBounds");
        pGetPixelSize = (GetPixelSize_t) dlsym(lib, "FPDFImageObj_GetImagePixelSize");
        pGetPageWidth = (PageDimension_t) dlsym(lib, "FPDF_GetPageWidth");
        pGetPageHeight = (PageDimension_t) dlsym(lib, "FPDF_GetPageHeight");
        pGetTextRenderMode = (GetTextRenderMode_t) dlsym(lib, "FPDFTextObj_GetTextRenderMode");
    }
    int ok = lib && pCountObjects && pGetObject && pGetType && pGetBounds && pGetPixelSize
             && pGetPageWidth && pGetPageHeight && pGetTextRenderMode;
    if (!ok) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "PDFium functions not available");
    }
    resolved = ok ? 1 : -1;
    return ok;
}

/*
 * Describes the page content, to tell scanned pages from pages with real text and drawings.
 * out[0] = fraction of the page area covered by the largest image
 * out[1] = resolution of that image in image pixels per PDF point
 * out[2], out[3] = page width and height in points
 * out[4] = fraction of the page area covered by visible text
 * out[5] = number of path (vector drawing) objects
 */
JNIEXPORT jboolean JNICALL
Java_com_shockwave_pdfium_PdfiumExt_nativeGetPageContentInfo(JNIEnv *env, jclass clazz,
                                                              jlong pagePtr, jfloatArray out) {
    FPDF_PAGE page = (FPDF_PAGE) (intptr_t) pagePtr;
    if (!page || !resolve()) {
        return JNI_FALSE;
    }

    float pageW = (float) pGetPageWidth(page);
    float pageH = (float) pGetPageHeight(page);
    if (pageW <= 0 || pageH <= 0) {
        return JNI_FALSE;
    }

    float bestArea = 0;
    float bestScale = 0;
    float textArea = 0;
    int pathCount = 0;
    int count = pCountObjects(page);
    for (int i = 0; i < count; i++) {
        FPDF_PAGEOBJECT obj = pGetObject(page, i);
        if (!obj) {
            continue;
        }
        int type = pGetType(obj);
        if (type == FPDF_PAGEOBJ_PATH) {
            pathCount++;
            continue;
        }
        if (type != FPDF_PAGEOBJ_IMAGE && type != FPDF_PAGEOBJ_TEXT) {
            continue;
        }
        float left, bottom, right, top;
        if (!pGetBounds(obj, &left, &bottom, &right, &top)) {
            continue;
        }
        float w = right - left;
        float h = top - bottom;
        if (w <= 0 || h <= 0) {
            continue;
        }
        float area = w * h;
        if (type == FPDF_PAGEOBJ_TEXT) {
            // OCR layers of scans are invisible text
            if (pGetTextRenderMode(obj) != FPDF_TEXTRENDERMODE_INVISIBLE) {
                textArea += area;
            }
            continue;
        }
        unsigned int pxW, pxH;
        if (!pGetPixelSize(obj, &pxW, &pxH)) {
            continue;
        }
        if (area > bestArea) {
            bestArea = area;
            // max/max keeps the result correct for images rotated by 90 degrees
            float px = (float) (pxW > pxH ? pxW : pxH);
            bestScale = px / (w > h ? w : h);
        }
    }

    float pageArea = pageW * pageH;
    float result[6] = {bestArea / pageArea, bestScale, pageW, pageH, textArea / pageArea,
                       (float) pathCount};
    (*env)->SetFloatArrayRegion(env, out, 0, 6, result);
    return JNI_TRUE;
}

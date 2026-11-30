# Applied to apps using this library when they enable R8/ProGuard.

# PdfiumAndroid native code creates and reads these classes by name (Size, Bookmark, Link, ...),
# and PdfiumExt reads PdfiumCore's lock and PdfDocument's page pointers.
-keep class com.shockwave.pdfium.** { *; }

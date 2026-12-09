package com.shelfcurl.pdf.medical.ocr

import android.graphics.Bitmap

/**
 * Modular OCR abstraction for future scanned-PDF text recognition without
 * coupling heavy OCR SDKs to the core PdfRenderer / PdfBox engine.
 */
interface PdfOcrEngine {
    val isAvailable: Boolean
    suspend fun recognizeText(pageBitmap: Bitmap): String?
}

/** Default lightweight implementation when no offline OCR model is bundled. */
class NoOpPdfOcrEngine : PdfOcrEngine {
    override val isAvailable: Boolean = false
    override suspend fun recognizeText(pageBitmap: Bitmap): String? = null
}

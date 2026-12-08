package com.shelfcurl.pdf

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

/** Application entry point initializing PdfBox resources once. */
class ShelfApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}

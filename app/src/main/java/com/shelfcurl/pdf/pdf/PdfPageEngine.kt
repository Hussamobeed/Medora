package com.shelfcurl.pdf.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.shelfcurl.pdf.model.NormalizedRect
import com.shelfcurl.pdf.model.PdfWord
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.StringWriter
import kotlin.math.roundToInt

/**
 * Thread-safe PDF page renderer (via Android PdfRenderer) and word-coordinate
 * extractor (via PdfBox-Android) with in-memory LRU caching.
 */
class PdfPageEngine(private val pdfFile: File) : AutoCloseable {

    private val renderLock = Any()
    private val pfd: ParcelFileDescriptor =
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = PdfRenderer(pfd)

    private var pdDocument: PDDocument? = null
    private val textLock = Any()

    val pageCount: Int get() = renderer.pageCount

    private val bitmapCache = object : LruCache<String, Bitmap>(6) {
        override fun entryRemoved(evicted: Boolean, key: String?, oldValue: Bitmap?, newValue: Bitmap?) {
            if (evicted && oldValue != null && !oldValue.isRecycled) {
                oldValue.recycle()
            }
        }
    }

    private val wordsCache = LruCache<Int, List<PdfWord>>(12)

    fun renderPage(pageIndex: Int, targetWidth: Int): Bitmap? {
        if (pageIndex !in 0 until pageCount) return null
        val key = "${pageIndex}_$targetWidth"
        bitmapCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }

        return synchronized(renderLock) {
            bitmapCache.get(key)?.let { cached ->
                if (!cached.isRecycled) return@synchronized cached
            }
            renderer.openPage(pageIndex).use { page ->
                val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                val w = targetWidth.coerceIn(400, 2400)
                val h = (w * aspect).roundToInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmapCache.put(key, bmp)
                bmp
            }
        }
    }

    fun extractWords(pageIndex: Int): List<PdfWord> {
        if (pageIndex !in 0 until pageCount) return emptyList()
        wordsCache.get(pageIndex)?.let { return it }

        return synchronized(textLock) {
            wordsCache.get(pageIndex)?.let { return@synchronized it }
            val doc = pdDocument ?: PDDocument.load(pdfFile).also { pdDocument = it }
            val pdPage = doc.getPage(pageIndex)
            val box = pdPage.cropBox ?: pdPage.mediaBox
            val geometry = PdfTextGeometry(box.width.coerceAtLeast(1f), box.height.coerceAtLeast(1f), pdPage.rotation)
            val fontMetrics = mutableMapOf<PDFont, Pair<Float, Float>>()
            val extracted = mutableListOf<PdfWord>()
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    if (textPositions.isNullOrEmpty()) return
                    val word = StringBuilder()
                    var bounds: NormalizedRect? = null

                    fun flushWord() {
                        val rect = bounds
                        if (word.isNotEmpty() && rect != null) {
                            extracted.add(PdfWord(extracted.size, word.toString(), rect))
                        }
                        word.clear()
                        bounds = null
                    }

                    for (position in textPositions) {
                        val glyph = position.unicode
                        if (glyph.isNullOrBlank()) {
                            flushWord()
                            continue
                        }
                        val (ascent, descent) = fontMetrics.getOrPut(position.font) {
                            val descriptor = position.font.fontDescriptor
                            val top = (descriptor?.ascent ?: 0f) / 1000f
                            val bottom = (descriptor?.descent ?: 0f) / 1000f
                            (top.takeIf { it in 0.4f..1.25f } ?: 0.8f) to
                                (bottom.takeIf { it in -0.55f..-0.05f } ?: -0.22f)
                        }
                        val matrix = position.textMatrix
                        val rect = geometry.glyph(
                            matrix.translateX, matrix.translateY, position.endX, position.endY,
                            matrix.shearX, matrix.scaleY, ascent, descent
                        )
                        if (rect != null) bounds = bounds?.union(rect) ?: rect
                        word.append(glyph)
                    }
                    flushWord()
                }
            }
            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            stripper.writeText(doc, StringWriter())

            wordsCache.put(pageIndex, extracted)
            extracted
        }
    }

    override fun close() {
        bitmapCache.evictAll()
        synchronized(renderLock) {
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
        synchronized(textLock) {
            runCatching { pdDocument?.close() }
            pdDocument = null
        }
    }
}

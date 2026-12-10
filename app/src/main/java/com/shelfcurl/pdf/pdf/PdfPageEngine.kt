package com.shelfcurl.pdf.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.shelfcurl.pdf.model.NormalizedRect
import com.shelfcurl.pdf.model.PdfWord
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.StringWriter
import kotlin.math.max
import kotlin.math.min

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
                val h = (w * aspect).toInt().coerceAtLeast(400)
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
            val rotated = pdPage.rotation % 180 != 0
            val pageW = (if (rotated) box.height else box.width).coerceAtLeast(1f)
            val pageH = (if (rotated) box.width else box.height).coerceAtLeast(1f)

            val extracted = mutableListOf<PdfWord>()
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    if (textPositions.isNullOrEmpty()) return
                    val wordBuf = StringBuilder()
                    var minX = Float.MAX_VALUE
                    var minY = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE
                    var maxY = -Float.MAX_VALUE

                    fun flushWord() {
                        if (wordBuf.isNotEmpty() && minX < maxX && minY < maxY) {
                            extracted.add(
                                PdfWord(
                                    index = extracted.size,
                                    text = wordBuf.toString(),
                                    rect = NormalizedRect(
                                        left = (minX / pageW).coerceIn(0f, 1f),
                                        top = (minY / pageH).coerceIn(0f, 1f),
                                        right = (maxX / pageW).coerceIn(0f, 1f),
                                        bottom = (maxY / pageH).coerceIn(0f, 1f)
                                    )
                                )
                            )
                        }
                        wordBuf.clear()
                        minX = Float.MAX_VALUE
                        minY = Float.MAX_VALUE
                        maxX = -Float.MAX_VALUE
                        maxY = -Float.MAX_VALUE
                    }

                    for (tp in textPositions) {
                        val ch = tp.unicode
                        if (ch.isNullOrBlank()) {
                            flushWord()
                        } else {
                            wordBuf.append(ch)
                            val x1 = tp.x
                            val x2 = x1 + tp.width
                            val h = tp.heightDir.coerceAtLeast(6f)
                            val y1 = tp.y - h * 0.95f
                            val y2 = tp.y + h * 0.25f
                            minX = min(minX, x1)
                            minY = min(minY, y1)
                            maxX = max(maxX, x2)
                            maxY = max(maxY, y2)
                        }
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

package com.shelfcurl.pdf.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.shelfcurl.pdf.model.BookItem
import com.shelfcurl.pdf.model.BookmarkItem
import com.shelfcurl.pdf.model.HighlightItem
import com.shelfcurl.pdf.model.ReaderSettings
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Persists bookshelf books, reading progress, bookmarks, highlights, and settings
 * in app-private storage using lightweight JSON files.
 */
class LibraryRepository(private val context: Context) {

    private val gson = Gson()
    private val booksDir = File(context.filesDir, "books").apply { mkdirs() }
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val booksFile = File(context.filesDir, "books.json")
    private val highlightsFile = File(context.filesDir, "highlights.json")
    private val bookmarksFile = File(context.filesDir, "bookmarks.json")
    private val settingsFile = File(context.filesDir, "settings.json")

    fun getBooks(): MutableList<BookItem> = readList(booksFile, object : TypeToken<MutableList<BookItem>>() {}.type)

    fun saveBooks(books: List<BookItem>) = writeJson(booksFile, books)

    fun importPdf(uri: Uri): BookItem? {
        val displayName = resolveDisplayName(uri) ?: "Document_${System.currentTimeMillis()}.pdf"
        val cleanTitle = displayName.removeSuffix(".pdf").removeSuffix(".PDF")
        val id = UUID.randomUUID().toString()
        val destFile = File(booksDir, "$id.pdf")

        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        } ?: return null

        val (pageCount, coverPath) = generateMetadataAndCover(id, destFile)
        if (pageCount <= 0) {
            destFile.delete()
            return null
        }

        val book = BookItem(
            id = id,
            title = cleanTitle,
            filePath = destFile.absolutePath,
            coverPath = coverPath,
            pageCount = pageCount,
            lastPage = 0
        )
        val books = getBooks()
        books.add(0, book)
        saveBooks(books)
        return book
    }

    fun deleteBook(bookId: String) {
        val books = getBooks()
        val target = books.find { it.id == bookId } ?: return
        File(target.filePath).delete()
        target.coverPath?.let { File(it).delete() }
        books.removeAll { it.id == bookId }
        saveBooks(books)

        val highlights = getAllHighlights().filterNot { it.bookId == bookId }
        writeJson(highlightsFile, highlights)
        val bookmarks = getAllBookmarks().filterNot { it.bookId == bookId }
        writeJson(bookmarksFile, bookmarks)
    }

    fun updateLastPage(bookId: String, pageIndex: Int) {
        val books = getBooks()
        val book = books.find { it.id == bookId } ?: return
        book.lastPage = pageIndex
        saveBooks(books)
    }

    fun getHighlights(bookId: String): List<HighlightItem> =
        getAllHighlights().filter { it.bookId == bookId }

    fun getHighlightsForPage(bookId: String, pageIndex: Int): List<HighlightItem> =
        getAllHighlights().filter { it.bookId == bookId && it.pageIndex == pageIndex }

    fun addOrUpdateHighlight(item: HighlightItem) {
        val all = getAllHighlights()
        val idx = all.indexOfFirst { it.id == item.id }
        if (idx >= 0) all[idx] = item else all.add(item)
        writeJson(highlightsFile, all)
    }

    fun deleteHighlight(highlightId: String) {
        val all = getAllHighlights().filterNot { it.id == highlightId }
        writeJson(highlightsFile, all)
    }

    fun getBookmarks(bookId: String): List<BookmarkItem> =
        getAllBookmarks().filter { it.bookId == bookId }.sortedBy { it.pageIndex }

    fun getAllBookmarks(): MutableList<BookmarkItem> =
        readList(bookmarksFile, object : TypeToken<MutableList<BookmarkItem>>() {}.type)

    fun toggleBookmark(bookId: String, pageIndex: Int): Boolean {
        val all = getAllBookmarks()
        val existing = all.find { it.bookId == bookId && it.pageIndex == pageIndex }
        return if (existing != null) {
            all.remove(existing)
            writeJson(bookmarksFile, all)
            false
        } else {
            all.add(
                BookmarkItem(
                    id = UUID.randomUUID().toString(),
                    bookId = bookId,
                    pageIndex = pageIndex,
                    label = "Page ${pageIndex + 1}"
                )
            )
            writeJson(bookmarksFile, all)
            true
        }
    }

    fun getSettings(): ReaderSettings {
        if (!settingsFile.exists()) return ReaderSettings()
        return runCatching {
            gson.fromJson(settingsFile.readText(), ReaderSettings::class.java)
        }.getOrNull() ?: ReaderSettings()
    }

    fun saveSettings(settings: ReaderSettings) = writeJson(settingsFile, settings)

    private fun getAllHighlights(): MutableList<HighlightItem> =
        readList(highlightsFile, object : TypeToken<MutableList<HighlightItem>>() {}.type)

    private fun generateMetadataAndCover(id: String, pdfFile: File): Pair<Int, String?> {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = renderer.pageCount
                    if (count <= 0) return 0 to null
                    val coverFile = File(coversDir, "$id.jpg")
                    renderer.openPage(0).use { page ->
                        val width = 320
                        val height = (width * page.height.toFloat() / page.width.toFloat()).toInt().coerceAtLeast(320)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        FileOutputStream(coverFile).use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        }
                        bitmap.recycle()
                    }
                    count to coverFile.absolutePath
                }
            }
        }.getOrElse { 0 to null }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(nameIndex)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun <T> readList(file: File, type: java.lang.reflect.Type): MutableList<T> {
        if (!file.exists()) return mutableListOf()
        return runCatching {
            gson.fromJson<MutableList<T>>(file.readText(), type) ?: mutableListOf()
        }.getOrElse { mutableListOf() }
    }

    private fun writeJson(file: File, data: Any) {
        file.writeText(gson.toJson(data))
    }
}

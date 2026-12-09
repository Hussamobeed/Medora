package com.shelfcurl.pdf.model

/** Normalized rectangle in [0f..1f] page coordinates. */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/** A word/token extracted from a PDF page with normalized bounding box. */
data class PdfWord(
    val index: Int,
    val text: String,
    val rect: NormalizedRect
)

/** A book stored on the user's bookshelf. */
data class BookItem(
    val id: String,
    val title: String,
    val filePath: String,
    val coverPath: String?,
    val pageCount: Int,
    var lastPage: Int = 0,
    val addedAt: Long = System.currentTimeMillis()
)

/** A saved highlight with optional user note. */
data class HighlightItem(
    val id: String,
    val bookId: String,
    val pageIndex: Int,
    val text: String,
    val colorInt: Int,
    var note: String = "",
    val rects: List<NormalizedRect>,
    val createdAt: Long = System.currentTimeMillis()
)

/** A saved page bookmark. */
data class BookmarkItem(
    val id: String,
    val bookId: String,
    val pageIndex: Int,
    val label: String,
    val createdAt: Long = System.currentTimeMillis()
)

/** User reading and appearance preferences (backward-compatible JSON defaults). */
data class ReaderSettings(
    var usePageCurl: Boolean = true,
    var rtlReading: Boolean = false,
    var targetLanguage: String = "ar",
    var useWoodenBookshelf: Boolean = false,
    var themeMode: String = "system"
)

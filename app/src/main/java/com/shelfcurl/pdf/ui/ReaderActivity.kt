package com.shelfcurl.pdf.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shelfcurl.pdf.data.LibraryRepository
import com.shelfcurl.pdf.databinding.ActivityReaderBinding
import com.shelfcurl.pdf.model.BookItem
import com.shelfcurl.pdf.model.HighlightItem
import com.shelfcurl.pdf.model.NormalizedRect
import com.shelfcurl.pdf.model.ReaderSettings
import com.shelfcurl.pdf.pdf.PdfPageEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

/**
 * PDF Reader combining Sidebooks-style 3D page-curl & chrome with
 * App-2-style text selection, highlighting, notes, translation, TTS, and app-forwarding.
 */
class ReaderActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
        const val EXTRA_START_PAGE = "extra_start_page"
    }

    private lateinit var binding: ActivityReaderBinding
    private lateinit var repository: LibraryRepository
    private lateinit var settings: ReaderSettings

    private var book: BookItem? = null
    private var engine: PdfPageEngine? = null
    private var currentPage = 0
    private var chromeVisible = true

    private var selectedText = ""
    private var selectedRects: List<NormalizedRect> = emptyList()
    private var activeHighlightColor = Color.argb(102, 250, 204, 21) // Yellow

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pageLoadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        settings = repository.getSettings()
        tts = TextToSpeech(this, this)

        setupControls()
        loadBookFromIntent()
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts?.language = Locale.US
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        engine?.close()
        super.onDestroy()
    }

    private fun setupControls() {
        binding.pdfView.usePageCurl = settings.usePageCurl
        binding.pdfView.rtlReading = settings.rtlReading
        updateSettingButtons()

        binding.btnBack.setOnClickListener { finish() }

        binding.btnBookmark.setOnClickListener {
            val b = book ?: return@setOnClickListener
            val added = repository.toggleBookmark(b.id, currentPage)
            updateBookmarkIcon()
            Toast.makeText(this, if (added) "Bookmark added" else "Bookmark removed", Toast.LENGTH_SHORT).show()
        }

        binding.btnHighlightsList.setOnClickListener { showHighlightsDialog() }

        binding.btnPrevPage.setOnClickListener {
            binding.pdfView.animatePageTurn(if (settings.rtlReading) 1 else -1)
        }
        binding.btnNextPage.setOnClickListener {
            binding.pdfView.animatePageTurn(if (settings.rtlReading) -1 else 1)
        }

        binding.btnToggleCurl.setOnClickListener {
            settings.usePageCurl = !settings.usePageCurl
            repository.saveSettings(settings)
            binding.pdfView.usePageCurl = settings.usePageCurl
            updateSettingButtons()
        }

        binding.btnToggleRtl.setOnClickListener {
            settings.rtlReading = !settings.rtlReading
            repository.saveSettings(settings)
            binding.pdfView.rtlReading = settings.rtlReading
            updateSettingButtons()
        }

        binding.seekPage.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val total = engine?.pageCount ?: 1
                    binding.tvPageIndicator.text = "${progress + 1} / $total"
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val target = seekBar?.progress ?: return
                if (target != currentPage) showPage(target)
            }
        })

        binding.pdfView.listener = object : PageCurlPdfView.Listener {
            override fun onPageTurnRequested(delta: Int) {
                val target = currentPage + delta
                val total = engine?.pageCount ?: 0
                if (target in 0 until total) {
                    showPage(target)
                }
            }

            override fun onSingleTapCenter() {
                chromeVisible = !chromeVisible
                val vis = if (chromeVisible) View.VISIBLE else View.GONE
                binding.topBar.visibility = vis
                binding.bottomBar.visibility = vis
            }

            override fun onSelectionChanged(
                selectedText: String,
                rects: List<NormalizedRect>,
                anchorViewRect: RectF?
            ) {
                this@ReaderActivity.selectedText = selectedText
                this@ReaderActivity.selectedRects = rects
                positionSelectionToolbar(anchorViewRect)
            }

            override fun onHighlightTapped(highlight: HighlightItem) {
                showEditHighlightDialog(highlight)
            }
        }

        // Color swatches
        binding.swatchYellow.setOnClickListener { activeHighlightColor = Color.argb(102, 250, 204, 21) }
        binding.swatchGreen.setOnClickListener { activeHighlightColor = Color.argb(102, 74, 222, 128) }
        binding.swatchBlue.setOnClickListener { activeHighlightColor = Color.argb(102, 96, 165, 250) }
        binding.swatchPink.setOnClickListener { activeHighlightColor = Color.argb(102, 244, 114, 182) }

        // Selection toolbar actions
        binding.btnCopy.setOnClickListener {
            copyToClipboard(selectedText)
            binding.pdfView.clearSelection()
        }

        binding.btnHighlight.setOnClickListener {
            saveCurrentHighlight(note = "")
            binding.pdfView.clearSelection()
        }

        binding.btnNote.setOnClickListener {
            val text = selectedText
            val rects = selectedRects
            promptNoteDialog("") { note ->
                saveHighlight(text, rects, activeHighlightColor, note)
                binding.pdfView.clearSelection()
            }
        }

        binding.btnTranslate.setOnClickListener {
            translateText(selectedText)
        }

        binding.btnShare.setOnClickListener {
            shareText(selectedText)
        }

        binding.btnMore.setOnClickListener { anchor ->
            showMoreMenu(anchor)
        }
    }

    private fun loadBookFromIntent() {
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val externalUri: Uri? = if (intent.action == Intent.ACTION_VIEW) intent.data else null

        lifecycleScope.launch {
            val loadedBook = withContext(Dispatchers.IO) {
                when {
                    bookId != null -> repository.getBooks().find { it.id == bookId }
                    externalUri != null -> repository.importPdf(externalUri)
                    else -> null
                }
            }

            if (loadedBook == null) {
                Toast.makeText(this@ReaderActivity, "Could not open PDF", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }

            book = loadedBook
            binding.tvBookTitle.text = loadedBook.title
            engine = withContext(Dispatchers.IO) { PdfPageEngine(File(loadedBook.filePath)) }
            val total = engine?.pageCount ?: 1
            binding.seekPage.max = (total - 1).coerceAtLeast(0)

            val startPage = intent.getIntExtra(EXTRA_START_PAGE, loadedBook.lastPage)
                .coerceIn(0, (total - 1).coerceAtLeast(0))
            showPage(startPage)
        }
    }

    private fun showPage(pageIndex: Int) {
        val eng = engine ?: return
        val b = book ?: return
        if (pageIndex !in 0 until eng.pageCount) return

        currentPage = pageIndex
        repository.updateLastPage(b.id, pageIndex)
        binding.seekPage.progress = pageIndex
        binding.tvPageIndicator.text = "${pageIndex + 1} / ${eng.pageCount}"
        updateBookmarkIcon()

        val renderWidth = resources.displayMetrics.widthPixels.coerceIn(720, 1800)
        pageLoadJob?.cancel()
        pageLoadJob = lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val main = eng.renderPage(pageIndex, renderWidth)
                val prev = if (pageIndex > 0) eng.renderPage(pageIndex - 1, renderWidth) else null
                val next = if (pageIndex + 1 < eng.pageCount) eng.renderPage(pageIndex + 1, renderWidth) else null
                val w = eng.extractWords(pageIndex)
                PageBundle(main, prev, next, w)
            }
            val highlights = repository.getHighlightsForPage(b.id, pageIndex)
            binding.pdfView.setPageData(loaded.main, loaded.prev, loaded.next, loaded.words, highlights)
        }
    }

    private data class PageBundle(
        val main: android.graphics.Bitmap?,
        val prev: android.graphics.Bitmap?,
        val next: android.graphics.Bitmap?,
        val words: List<com.shelfcurl.pdf.model.PdfWord>
    )

    private fun positionSelectionToolbar(anchor: RectF?) {
        val bar = binding.selectionToolbar
        if (anchor == null || selectedText.isBlank()) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        bar.post {
            val maxX = (binding.root.width - bar.width - 16).coerceAtLeast(16)
            val x = (anchor.centerX() - bar.width / 2f).toInt().coerceIn(16, maxX)
            val aboveY = (anchor.top - bar.height - 24).toInt()
            val y = if (aboveY > 120) aboveY else (anchor.bottom + 44).toInt().coerceAtMost(binding.root.height - bar.height - 140)
            bar.x = x.toFloat()
            bar.y = y.toFloat()
        }
    }

    private fun saveCurrentHighlight(note: String) {
        saveHighlight(selectedText, selectedRects, activeHighlightColor, note)
    }

    private fun saveHighlight(text: String, rects: List<NormalizedRect>, colorInt: Int, note: String) {
        val b = book ?: return
        if (text.isBlank() || rects.isEmpty()) return
        val item = HighlightItem(
            id = UUID.randomUUID().toString(),
            bookId = b.id,
            pageIndex = currentPage,
            text = text,
            colorInt = colorInt,
            note = note,
            rects = rects
        )
        repository.addOrUpdateHighlight(item)
        binding.pdfView.updateHighlights(repository.getHighlightsForPage(b.id, currentPage))
        Toast.makeText(this, "Highlight saved", Toast.LENGTH_SHORT).show()
    }

    private fun showEditHighlightDialog(hl: HighlightItem) {
        val noteInfo = if (hl.note.isNotBlank()) "\n\nNote: ${hl.note}" else ""
        AlertDialog.Builder(this)
            .setTitle("Highlight")
            .setMessage("\"${hl.text}\"$noteInfo")
            .setPositiveButton("Edit Note") { _, _ ->
                promptNoteDialog(hl.note) { newNote ->
                    hl.note = newNote
                    repository.addOrUpdateHighlight(hl)
                    binding.pdfView.updateHighlights(repository.getHighlightsForPage(hl.bookId, currentPage))
                }
            }
            .setNeutralButton("Translate") { _, _ -> translateText(hl.text) }
            .setNegativeButton("Delete") { _, _ ->
                repository.deleteHighlight(hl.id)
                binding.pdfView.updateHighlights(repository.getHighlightsForPage(hl.bookId, currentPage))
            }
            .show()
    }

    private fun showHighlightsDialog() {
        val b = book ?: return
        val items = repository.getHighlights(b.id)
        if (items.isEmpty()) {
            Toast.makeText(this, "No highlights yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = items.map { hl ->
            val notePart = if (hl.note.isNotBlank()) " [${hl.note}]" else ""
            "P.${hl.pageIndex + 1}: ${hl.text.take(60)}$notePart"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Highlights & Notes")
            .setItems(labels) { _, idx ->
                showPage(items[idx].pageIndex)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun promptNoteDialog(initial: String, onSave: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            hint = "Enter your note…"
            setPadding(40, 28, 40, 28)
        }
        AlertDialog.Builder(this)
            .setTitle("Note")
            .setView(input)
            .setPositiveButton("Save") { _, _ -> onSave(input.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PDF Text", text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun translateText(text: String) {
        if (text.isBlank()) return
        // 1. Prefer Google Translate app directly via ACTION_PROCESS_TEXT (like in the video)
        val translatePkg = "com.google.android.apps.translate"
        val processIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT, text)
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
            setPackage(translatePkg)
        }
        if (processIntent.resolveActivity(packageManager) != null) {
            startActivity(processIntent)
            return
        }

        // 2. Fallback to Google Translate web URL in browser
        val encoded = URLEncoder.encode(text, "UTF-8")
        val webUri = Uri.parse("https://translate.google.com/?sl=auto&tl=${settings.targetLanguage}&text=$encoded&op=translate")
        startActivity(Intent(Intent.ACTION_VIEW, webUri))
    }

    private fun shareText(text: String) {
        if (text.isBlank()) return
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(sendIntent, "Share text via"))
    }

    private fun showMoreMenu(anchor: View) {
        val text = selectedText
        if (text.isBlank()) return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Speak (Read Aloud)")
        popup.menu.add(0, 2, 1, "Search Web")

        // Dynamically add installed ACTION_PROCESS_TEXT apps (Gemini, ChatGPT, Edge, Dictionaries, etc.)
        val probe = Intent(Intent.ACTION_PROCESS_TEXT).apply { type = "text/plain" }
        val handlers = packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
        handlers.forEachIndexed { idx, ri ->
            val label = ri.loadLabel(packageManager)
            popup.menu.add(1, 100 + idx, 10 + idx, label)
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    if (ttsReady) {
                        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pdf_tts")
                    } else {
                        Toast.makeText(this, "Text-to-Speech initializing…", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                2 -> {
                    val q = URLEncoder.encode(text, "UTF-8")
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
                    true
                }
                else -> {
                    val idx = item.itemId - 100
                    if (idx in handlers.indices) {
                        val ri = handlers[idx]
                        val launch = Intent(Intent.ACTION_PROCESS_TEXT).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                            setClassName(ri.activityInfo.packageName, ri.activityInfo.name)
                        }
                        startActivity(launch)
                    }
                    true
                }
            }
        }
        popup.show()
    }

    private fun updateBookmarkIcon() {
        val b = book ?: return
        val isBookmarked = repository.getBookmarks(b.id).any { it.pageIndex == currentPage }
        binding.btnBookmark.text = if (isBookmarked) "★" else "☆"
    }

    private fun updateSettingButtons() {
        binding.btnToggleCurl.text = if (settings.usePageCurl) "Curl: ON" else "Curl: OFF"
        binding.btnToggleRtl.text = if (settings.rtlReading) "R->L" else "L->R"
    }
}

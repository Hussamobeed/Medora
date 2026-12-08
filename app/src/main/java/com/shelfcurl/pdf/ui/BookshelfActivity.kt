package com.shelfcurl.pdf.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.shelfcurl.pdf.BuildConfig
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.data.LibraryRepository
import com.shelfcurl.pdf.databinding.ActivityBookshelfBinding
import com.shelfcurl.pdf.model.BookItem
import com.shelfcurl.pdf.update.GitHubUpdateManager
import com.shelfcurl.pdf.update.UpdateDialogHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sidebooks-inspired wooden bookshelf home screen.
 * Allows importing PDFs, opening books, managing bookmarks, and toggling reader preferences.
 */
class BookshelfActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBookshelfBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: BookshelfAdapter
    private lateinit var updateManager: GitHubUpdateManager

    private val pickPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) {
                    repository.importPdf(uri)
                }
                if (imported != null) {
                    loadBooks()
                    openBook(imported)
                } else {
                    Toast.makeText(this@BookshelfActivity, "Failed to import PDF", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBookshelfBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        updateManager = GitHubUpdateManager(this)
        UpdateDialogHelper.runSilentAutoCheck(this, updateManager)

        val spanCount = if (resources.configuration.screenWidthDp >= 600) 4 else 3
        adapter = BookshelfAdapter(
            onBookClick = { openBook(it) },
            onBookDelete = { confirmDeleteBook(it) }
        )
        binding.rvBookshelf.layoutManager = GridLayoutManager(this, spanCount)
        binding.rvBookshelf.adapter = adapter
        val rowHeightPx = (205 * resources.displayMetrics.density).toInt()
        binding.rvBookshelf.addItemDecoration(WoodenShelfDecoration(rowHeightPx))

        binding.btnEdit.setOnClickListener {
            adapter.editMode = !adapter.editMode
            binding.btnEdit.text = getString(if (adapter.editMode) R.string.done else R.string.edit)
        }

        binding.btnImportPdf.setOnClickListener {
            pickPdfLauncher.launch(arrayOf("application/pdf"))
        }

        binding.btnAllBookmarks.setOnClickListener { showAllBookmarksDialog() }
        binding.btnShelfSettings.setOnClickListener { showSettingsDialog() }
    }

    override fun onResume() {
        super.onResume()
        loadBooks()
    }

    private fun loadBooks() {
        val books = repository.getBooks()
        adapter.submitList(books)
        binding.tvEmptyHint.visibility = if (books.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openBook(book: BookItem) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
        }
        startActivity(intent)
    }

    private fun confirmDeleteBook(book: BookItem) {
        AlertDialog.Builder(this)
            .setTitle("Remove Book")
            .setMessage("Remove \"${book.title}\" from your bookshelf?")
            .setPositiveButton("Remove") { _, _ ->
                repository.deleteBook(book.id)
                loadBooks()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAllBookmarksDialog() {
        val booksById = repository.getBooks().associateBy { it.id }
        val bookmarks = repository.getAllBookmarks()
        if (bookmarks.isEmpty()) {
            Toast.makeText(this, "No bookmarks yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = bookmarks.map { bm ->
            val title = booksById[bm.bookId]?.title ?: "PDF"
            "$title — Page ${bm.pageIndex + 1}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Bookmarks")
            .setItems(labels) { _, which ->
                val bm = bookmarks[which]
                val intent = Intent(this, ReaderActivity::class.java).apply {
                    putExtra(ReaderActivity.EXTRA_BOOK_ID, bm.bookId)
                    putExtra(ReaderActivity.EXTRA_START_PAGE, bm.pageIndex)
                }
                startActivity(intent)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSettingsDialog() {
        val settings = repository.getSettings()
        val langLabels = arrayOf("Arabic (ar)", "English (en)", "French (fr)", "Spanish (es)", "German (de)")
        val langCodes = arrayOf("ar", "en", "fr", "es", "de")
        val currentLangIdx = langCodes.indexOf(settings.targetLanguage).coerceAtLeast(0)

        val options = arrayOf(
            "3D Page Curl Animation: ${if (settings.usePageCurl) "ON" else "OFF"}",
            "Reading Direction: ${if (settings.rtlReading) "Right-to-Left" else "Left-to-Right"}",
            "Default Translate Language: ${langLabels[currentLangIdx]}",
            "الإصدار الحالي: v${BuildConfig.VERSION_NAME}",
            "التحقق من التحديثات"
        )

        AlertDialog.Builder(this)
            .setTitle("Reader Settings (v${BuildConfig.VERSION_NAME})")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        settings.usePageCurl = !settings.usePageCurl
                        repository.saveSettings(settings)
                        showSettingsDialog()
                    }
                    1 -> {
                        settings.rtlReading = !settings.rtlReading
                        repository.saveSettings(settings)
                        showSettingsDialog()
                    }
                    2 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Target Translation Language")
                            .setSingleChoiceItems(langLabels, currentLangIdx) { d, idx ->
                                settings.targetLanguage = langCodes[idx]
                                repository.saveSettings(settings)
                                d.dismiss()
                            }
                            .show()
                    }
                    4 -> UpdateDialogHelper.runManualCheck(this, updateManager)
                }
            }
            .setNegativeButton("Done", null)
            .show()
    }
}

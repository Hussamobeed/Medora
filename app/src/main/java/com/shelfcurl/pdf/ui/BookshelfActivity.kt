package com.shelfcurl.pdf.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.shelfcurl.pdf.BuildConfig
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.data.LibraryRepository
import com.shelfcurl.pdf.databinding.ActivityBookshelfBinding
import com.shelfcurl.pdf.model.BookItem
import com.shelfcurl.pdf.ui.lookup.MedicalHistoryActivity
import com.shelfcurl.pdf.update.GitHubUpdateManager
import com.shelfcurl.pdf.update.UpdateDialogHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Medora – Smart Medical Reader home library screen.
 * Defaults to the Medora Navy/Clinical card grid with a settings toggle for the Classic Wooden Bookshelf.
 */
class BookshelfActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBookshelfBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: BookshelfAdapter
    private lateinit var updateManager: GitHubUpdateManager
    private var woodenDecoration: WoodenShelfDecoration? = null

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
        installSplashScreen()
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

        applyLibraryVisualStyle()

        binding.btnEdit.setOnClickListener {
            adapter.editMode = !adapter.editMode
            binding.btnEdit.text = getString(if (adapter.editMode) R.string.done else R.string.edit)
        }

        binding.btnAbout.setOnClickListener { showAboutDialog() }

        binding.btnImportPdf.setOnClickListener {
            pickPdfLauncher.launch(arrayOf("application/pdf"))
        }

        binding.btnAllBookmarks.setOnClickListener { showAllBookmarksDialog() }
        binding.btnMedicalHistory.setOnClickListener {
            startActivity(Intent(this, MedicalHistoryActivity::class.java))
        }
        binding.btnShelfSettings.setOnClickListener {
            startActivity(Intent(this, MedoraSettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        applyLibraryVisualStyle()
        loadBooks()
    }

    private fun applyLibraryVisualStyle() {
        val settings = repository.getSettings()
        val wooden = settings.useWoodenBookshelf
        adapter.useWoodenStyle = wooden

        woodenDecoration?.let { binding.rvBookshelf.removeItemDecoration(it) }
        woodenDecoration = null

        if (wooden) {
            val rowHeightPx = (205 * resources.displayMetrics.density).toInt()
            val deco = WoodenShelfDecoration(rowHeightPx)
            woodenDecoration = deco
            binding.rvBookshelf.addItemDecoration(deco)
            binding.rvBookshelf.setPadding(0, (4 * resources.displayMetrics.density).toInt(), 0, (12 * resources.displayMetrics.density).toInt())
            binding.bookshelfRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.shelf_wood_dark))
        } else {
            val padH = (8 * resources.displayMetrics.density).toInt()
            val padTop = (8 * resources.displayMetrics.density).toInt()
            val padBottom = (12 * resources.displayMetrics.density).toInt()
            binding.rvBookshelf.setPadding(padH, padTop, padH, padBottom)
            binding.bookshelfRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.medora_bg))
        }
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
            .setTitle("Remove Document")
            .setMessage("Remove \"${book.title}\" from your Medora library?")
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

    private fun showAboutDialog() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.app_full_name))
            .setMessage(
                "${getString(R.string.app_tagline)}\n\n" +
                    "Version: v${BuildConfig.VERSION_NAME}\n\n" +
                    "Medora combines uninterrupted PDF reading with integrated medical terminology, anatomical visuals, and scientific literature exploration.\n\n" +
                    "${getString(R.string.educational_disclaimer)}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showSettingsDialog() {
        val settings = repository.getSettings()
        val langLabels = arrayOf("Arabic (ar)", "English (en)", "French (fr)", "Spanish (es)", "German (de)")
        val langCodes = arrayOf("ar", "en", "fr", "es", "de")
        val currentLangIdx = langCodes.indexOf(settings.targetLanguage).coerceAtLeast(0)

        val themeLabels = arrayOf("System Default", "Light Mode", "Dark Mode")
        val themeCodes = arrayOf("system", "light", "dark")
        val currentThemeIdx = themeCodes.indexOf(settings.themeMode).coerceAtLeast(0)

        val libraryStyleLabel = if (settings.useWoodenBookshelf) "Classic Wooden Bookshelf" else "Medora Clinical Grid"

        val options = arrayOf(
            "Library Style: $libraryStyleLabel",
            "App Theme: ${themeLabels[currentThemeIdx]}",
            "3D Page Curl Animation: ${if (settings.usePageCurl) "ON" else "OFF"}",
            "Reading Direction: ${if (settings.rtlReading) "Right-to-Left" else "Left-to-Right"}",
            "Default Translate Language: ${langLabels[currentLangIdx]}",
            "Current Version: v${BuildConfig.VERSION_NAME}",
            "Check for Updates (التحقق من التحديثات)",
            "About Medora"
        )

        AlertDialog.Builder(this)
            .setTitle("Medora Settings (v${BuildConfig.VERSION_NAME})")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        settings.useWoodenBookshelf = !settings.useWoodenBookshelf
                        repository.saveSettings(settings)
                        applyLibraryVisualStyle()
                        showSettingsDialog()
                    }
                    1 -> {
                        AlertDialog.Builder(this)
                            .setTitle("App Theme")
                            .setSingleChoiceItems(themeLabels, currentThemeIdx) { d, idx ->
                                settings.themeMode = themeCodes[idx]
                                repository.saveSettings(settings)
                                ShelfApplication.applyThemeMode(settings.themeMode)
                                d.dismiss()
                            }
                            .show()
                    }
                    2 -> {
                        settings.usePageCurl = !settings.usePageCurl
                        repository.saveSettings(settings)
                        showSettingsDialog()
                    }
                    3 -> {
                        settings.rtlReading = !settings.rtlReading
                        repository.saveSettings(settings)
                        showSettingsDialog()
                    }
                    4 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Target Translation Language")
                            .setSingleChoiceItems(langLabels, currentLangIdx) { d, idx ->
                                settings.targetLanguage = langCodes[idx]
                                repository.saveSettings(settings)
                                d.dismiss()
                            }
                            .show()
                    }
                    6 -> UpdateDialogHelper.runManualCheck(this, updateManager)
                    7 -> showAboutDialog()
                }
            }
            .setNegativeButton("Done", null)
            .show()
    }
}

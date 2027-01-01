package com.shelfcurl.pdf.ui

import android.os.Bundle
import android.widget.Toast
import android.widget.EditText
import android.text.InputType
import com.shelfcurl.pdf.medical.provider.MedoraAiProvider
import com.shelfcurl.pdf.medical.network.GatewayCredentials
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shelfcurl.pdf.BuildConfig
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.ShelfApplication
import com.shelfcurl.pdf.data.LibraryRepository
import com.shelfcurl.pdf.databinding.ActivityMedoraSettingsBinding
import com.shelfcurl.pdf.medical.MedicalLookupRepository
import com.shelfcurl.pdf.medical.model.MedicalLookupTab
import com.shelfcurl.pdf.update.GitHubUpdateManager
import com.shelfcurl.pdf.update.UpdateDialogHelper
import kotlinx.coroutines.launch

/**
 * Comprehensive Medora Settings screen covering appearance, reading behavior,
 * Medical Lookup customization, regional provider switches, cache management, and updates.
 */
class MedoraSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMedoraSettingsBinding
    private lateinit var libraryRepo: LibraryRepository
    private lateinit var lookupRepo: MedicalLookupRepository
    private lateinit var updateManager: GitHubUpdateManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMedoraSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        libraryRepo = LibraryRepository(this)
        lookupRepo = MedicalLookupRepository(this)
        updateManager = GitHubUpdateManager(this)

        binding.btnSettingsBack.setOnClickListener { finish() }
        bindValues()
        bindListeners()
    }

    private fun bindValues() {
        val rs = libraryRepo.getSettings()
        val ms = lookupRepo.getSettings()

        val themeLabel = when (rs.themeMode) {
            "light" -> "Light Mode"
            "dark" -> "Dark Mode"
            else -> "System Default"
        }
        binding.rowAppTheme.text = "App Theme: $themeLabel"
        binding.rowLibraryStyle.text = "Library Style: ${if (rs.useWoodenBookshelf) "Classic Wooden Bookshelf" else "Medora Clinical Grid"}"
        binding.switchPageCurl.isChecked = rs.usePageCurl
        binding.switchRtlReading.isChecked = rs.rtlReading
        binding.rowTranslateLang.text = "Translation Language: ${rs.targetLanguage}"

        binding.switchLookupEnabled.isChecked = ms.enabled
        binding.rowDefaultTab.text = "Default Lookup Tab: ${ms.defaultTab.title}"
        binding.rowSearchLang.text = "Medical Search Language: ${ms.searchLanguage}"
        binding.rowMedoraAi.text = if (ms.aiEndpoint.isNullOrBlank()) "Medora AI · Off" else "Medora AI · Configured"
        binding.rowCacheLimit.text = "Offline Cache Limit: ${ms.cacheLimitMb} MB"

        binding.btnCheckUpdates.text = "Check for Updates (v${BuildConfig.VERSION_NAME})"
    }

    private fun bindListeners() {
        binding.rowMedoraAi.setOnClickListener { showMedoraAiSettings() }

        binding.rowAppTheme.setOnClickListener {
            val labels = arrayOf("System Default", "Light Mode", "Dark Mode")
            val codes = arrayOf("system", "light", "dark")
            val cur = libraryRepo.getSettings()
            val idx = codes.indexOf(cur.themeMode).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("App Theme")
                .setSingleChoiceItems(labels, idx) { d, which ->
                    cur.themeMode = codes[which]
                    libraryRepo.saveSettings(cur)
                    ShelfApplication.applyThemeMode(cur.themeMode)
                    bindValues()
                    d.dismiss()
                }
                .show()
        }

        binding.rowLibraryStyle.setOnClickListener {
            val rs = libraryRepo.getSettings()
            rs.useWoodenBookshelf = !rs.useWoodenBookshelf
            libraryRepo.saveSettings(rs)
            bindValues()
        }

        binding.switchPageCurl.setOnCheckedChangeListener { _, checked ->
            val rs = libraryRepo.getSettings()
            rs.usePageCurl = checked
            libraryRepo.saveSettings(rs)
        }

        binding.switchRtlReading.setOnCheckedChangeListener { _, checked ->
            val rs = libraryRepo.getSettings()
            rs.rtlReading = checked
            libraryRepo.saveSettings(rs)
        }

        binding.rowTranslateLang.setOnClickListener {
            val labels = arrayOf("Arabic (ar)", "English (en)", "Chinese (zh)", "French (fr)", "Spanish (es)", "German (de)")
            val codes = arrayOf("ar", "en", "zh", "fr", "es", "de")
            val rs = libraryRepo.getSettings()
            val idx = codes.indexOf(rs.targetLanguage).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("Translation Language")
                .setSingleChoiceItems(labels, idx) { d, which ->
                    rs.targetLanguage = codes[which]
                    libraryRepo.saveSettings(rs)
                    bindValues()
                    d.dismiss()
                }
                .show()
        }

        binding.switchLookupEnabled.setOnCheckedChangeListener { _, checked ->
            updateMedicalSettings { it.enabled = checked }
        }

        binding.rowDefaultTab.setOnClickListener {
            val tabs = MedicalLookupTab.values()
            val labels = tabs.map { it.title }.toTypedArray()
            val cur = lookupRepo.getSettings().defaultTab
            AlertDialog.Builder(this)
                .setTitle("Default Lookup Tab")
                .setSingleChoiceItems(labels, tabs.indexOf(cur).coerceAtLeast(0)) { d, which ->
                    updateMedicalSettings { it.defaultTab = tabs[which] }
                    bindValues()
                    d.dismiss()
                }
                .show()
        }

        binding.rowSearchLang.setOnClickListener {
            val labels = arrayOf("English (en)", "Arabic (ar)", "Chinese (zh)", "French (fr)", "German (de)", "Spanish (es)")
            val codes = arrayOf("en", "ar", "zh", "fr", "de", "es")
            val cur = lookupRepo.getSettings().searchLanguage
            AlertDialog.Builder(this)
                .setTitle("Medora AI Language")
                .setSingleChoiceItems(labels, codes.indexOf(cur).coerceAtLeast(0)) { d, which ->
                    updateMedicalSettings { it.searchLanguage = codes[which] }
                    bindValues()
                    d.dismiss()
                }
                .show()
        }

        binding.rowCacheLimit.setOnClickListener {
            val limits = arrayOf(25, 50, 100)
            val labels = limits.map { "$it MB" }.toTypedArray()
            val cur = lookupRepo.getSettings().cacheLimitMb
            AlertDialog.Builder(this)
                .setTitle("Offline Cache Limit")
                .setSingleChoiceItems(labels, limits.indexOf(cur).coerceAtLeast(1)) { d, which ->
                    updateMedicalSettings { it.cacheLimitMb = limits[which] }
                    bindValues()
                    d.dismiss()
                }
                .show()
        }

        binding.btnClearSearchHistory.setOnClickListener {
            lifecycleScope.launch {
                lookupRepo.clearHistory()
                Toast.makeText(this@MedoraSettingsActivity, "Search history cleared", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnClearLookupCache.setOnClickListener {
            lifecycleScope.launch {
                lookupRepo.clearCache()
                Toast.makeText(this@MedoraSettingsActivity, "Offline medical cache cleared", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnPrivacyInfo.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Privacy & Image Search")
                .setMessage(
                    "• Medora AI sends only your selected term (plus optional short excerpt when enabled) to your configured HTTPS gateway.\n" +
                        "• Medical image search runs on-device: the term is expanded with a medical modality and searched on NIH Open-i, Wikimedia Commons and Bing (or optional Serper/Google CSE/SerpApi keys stored locally), then filtered to medical results. The PDF sentence around the term is read locally only to infer modality/region and is not sent to image providers.\n" +
                        "• Complete PDF files or personal patient records are never uploaded.\n" +
                        "• The on-device image proxy enforces SSRF IP/DNS blocking and a 10 MB size cap.\n\n" +
                        "${getString(R.string.educational_disclaimer)}"
                )
                .setPositiveButton("OK", null)
                .show()
        }

        binding.btnCheckUpdates.setOnClickListener {
            UpdateDialogHelper.runManualCheck(this, updateManager)
        }

        binding.btnAboutMedora.setOnClickListener { showMedoraAbout() }
    }

    private fun showMedoraAiSettings() {
        val settings = lookupRepo.getSettings()
        val credentials = GatewayCredentials(this)
        val endpointInput = EditText(this).apply {
            hint = "https://your-worker.workers.dev"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(settings.aiEndpoint.orEmpty())
        }
        val keyInput = EditText(this).apply {
            hint = "Gateway key (leave blank to keep current key)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val shareContext = CheckBox(this).apply {
            text = "Include a short PDF excerpt"
            isChecked = settings.aiIncludePdfContext
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(endpointInput)
            addView(keyInput)
            addView(shareContext)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Medora AI gateway")
            .setMessage("The gateway may save lookup messages. Enable excerpts only for PDFs you can share. Clear the URL to turn Medora AI off.")
            .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val input = endpointInput.text.toString().trim()
                val endpoint = MedoraAiProvider.normalizeEndpoint(input)
                val token = keyInput.text.toString().trim()
                if (input.isNotEmpty() && endpoint == null) {
                    endpointInput.error = "Enter the HTTPS Worker URL or chat endpoint"
                    return@setOnClickListener
                }
                if (token.any { it !in '!'..'~' }) {
                    keyInput.error = "Enter a valid gateway key"
                    return@setOnClickListener
                }
                val saved = when {
                    endpoint == null -> credentials.clear()
                    token.isNotEmpty() -> credentials.save(endpoint, token)
                    else -> credentials.read(endpoint) != null
                }
                if (!saved) {
                    keyInput.error = if (token.isBlank()) "Enter the key for this Worker" else "Could not save the key"
                    return@setOnClickListener
                }
                updateMedicalSettings {
                    it.aiEndpoint = endpoint
                    it.aiIncludePdfContext = endpoint != null && shareContext.isChecked
                }
                bindValues()
                dialog.dismiss()
            }
        }
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun updateMedicalSettings(mutate: (com.shelfcurl.pdf.medical.model.MedicalLookupSettings) -> Unit) {
        val ms = lookupRepo.getSettings()
        mutate(ms)
        lookupRepo.saveSettings(ms)
    }
}

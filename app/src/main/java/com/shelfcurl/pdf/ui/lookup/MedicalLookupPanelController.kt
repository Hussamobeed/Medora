package com.shelfcurl.pdf.ui.lookup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.tabs.TabLayout
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.databinding.ViewMedicalLookupPanelBinding
import com.shelfcurl.pdf.imagesearch.ImageSearchWebViewHost
import com.shelfcurl.pdf.medical.MedicalLookupViewModel
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalLookupTab
import com.shelfcurl.pdf.medical.model.MedicalLookupUiState
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.search.MarkdownTextFormatter

/**
 * Shared controller rendering Medora AI explanations and the embedded Images-Only Search
 * inside either a phone BottomSheet or tablet Side Panel.
 */
class MedicalLookupPanelController private constructor(
    private val binding: ViewMedicalLookupPanelBinding,
    private val context: Context,
    private val onSearchRequested: (String, Boolean) -> Unit,
    private val onTabSelected: (MedicalLookupTab) -> Unit,
    private val onBookmarkTerm: () -> Unit,
    private val onSaveDefinitionToNote: (MedicalDefinition) -> Unit,
    private val onClose: () -> Unit
) {

    companion object {
        fun bind(
            binding: ViewMedicalLookupPanelBinding,
            viewModel: MedicalLookupViewModel,
            host: MedicalLookupBottomSheet.HostCallbacks?,
            dismiss: () -> Unit = {}
        ): MedicalLookupPanelController = MedicalLookupPanelController(
            binding = binding,
            context = binding.root.context,
            onSearchRequested = { query, refresh ->
                viewModel.lookup(
                    rawQuery = query,
                    bookId = host?.getActiveBookId(),
                    pageIndex = host?.getActivePageIndex(),
                    forceRefresh = refresh
                )
            },
            onTabSelected = viewModel::selectTab,
            onBookmarkTerm = {
                viewModel.toggleSaveCurrentTerm(host?.getActiveBookId(), host?.getActivePageIndex())
            },
            onSaveDefinitionToNote = { host?.onSaveDefinitionToCurrentNote(it) },
            onClose = {
                viewModel.closePanel()
                dismiss()
            }
        )
    }

    private var suppressTabCallback = false
    private var lastDispatchedLookupId: Long = -1L
    private val imageSearchHost = ImageSearchWebViewHost(
        context = context,
        webView = binding.webViewImageSearch,
        embeddedMode = true
    )

    init {
        setupTabs()
        setupActions()
    }

    private fun setupTabs() {
        MedicalLookupTab.values().forEach { tab ->
            binding.tabLayoutLookup.addTab(
                binding.tabLayoutLookup.newTab().setText(tab.title).setTag(tab)
            )
        }
        binding.tabLayoutLookup.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                if (suppressTabCallback) return
                val selected = tab?.tag as? MedicalLookupTab ?: return
                onTabSelected(selected)
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun setupActions() {
        binding.btnCloseLookup.setOnClickListener { onClose() }
        binding.btnBookmarkTerm.setOnClickListener { onBookmarkTerm() }
        binding.btnRefreshLookup.setOnClickListener {
            val q = binding.etLookupQuery.text.toString().trim()
            if (q.isNotEmpty()) onSearchRequested(q, true)
        }
        binding.btnLookupSearch.setOnClickListener {
            val q = binding.etLookupQuery.text.toString().trim()
            if (q.isNotEmpty()) onSearchRequested(q, false)
        }
        binding.etLookupQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = binding.etLookupQuery.text.toString().trim()
                if (q.isNotEmpty()) onSearchRequested(q, false)
                true
            } else {
                false
            }
        }
    }

    fun render(state: MedicalLookupUiState) {
        if (binding.etLookupQuery.text.toString() != state.rawQuery && !binding.etLookupQuery.hasFocus()) {
            binding.etLookupQuery.setText(state.rawQuery)
        }
        binding.tvLookupHeaderTitle.text = state.normalizedQuery.ifBlank {
            context.getString(R.string.medical_lookup)
        }
        binding.btnBookmarkTerm.text = if (state.isTermSaved) "★" else "☆"
        binding.progressLookup.visibility = if (state.isLoading) View.VISIBLE else View.GONE

        val targetIndex = MedicalLookupTab.values().indexOf(state.activeTab).coerceAtLeast(0)
        if (binding.tabLayoutLookup.selectedTabPosition != targetIndex) {
            suppressTabCallback = true
            binding.tabLayoutLookup.getTabAt(targetIndex)?.select()
            suppressTabCallback = false
        }

        binding.scrollOverview.visibility =
            if (state.activeTab == MedicalLookupTab.OVERVIEW) View.VISIBLE else View.GONE
        binding.panelImages.visibility =
            if (state.activeTab == MedicalLookupTab.IMAGES) View.VISIBLE else View.GONE

        if (state.normalizedQuery.isNotBlank() && state.lookupId != lastDispatchedLookupId) {
            lastDispatchedLookupId = state.lookupId
            imageSearchHost.setQuery(state.normalizedQuery, context = state.pdfContext)
        }

        val res = state.result
        when {
            state.isOffline -> {
                binding.tvStatusBanner.visibility = View.VISIBLE
                binding.tvStatusBanner.text = "No internet connection"
            }
            state.errorMessage != null -> {
                binding.tvStatusBanner.visibility = View.VISIBLE
                binding.tvStatusBanner.text = state.errorMessage
            }
            else -> binding.tvStatusBanner.visibility = View.GONE
        }

        if (res != null && res.providerStatuses.isNotEmpty()) {
            val statusSummary = res.providerStatuses.entries.joinToString("  •  ") { (p, st) ->
                val icon = when (st) {
                    ProviderStatus.SUCCESS -> "✓"
                    ProviderStatus.LOADING -> "…"
                    ProviderStatus.EMPTY -> "0"
                    ProviderStatus.CACHED -> "↺"
                    ProviderStatus.RATE_LIMITED -> "429"
                    ProviderStatus.UNAVAILABLE, ProviderStatus.ERROR -> "!"
                    ProviderStatus.IDLE -> "-"
                }
                "${p.displayName}: $icon"
            }
            val msg = res.providerMessages.values.firstOrNull { it.isNotBlank() }
            binding.tvProviderStatusLine.text = listOfNotNull(statusSummary, msg).joinToString("\n")
        } else {
            binding.tvProviderStatusLine.text = ""
        }

        renderDefinitions(res?.definitions.orEmpty(), state.isLoading)
    }

    fun handleBackPress(onUnhandled: () -> Unit) {
        if (binding.panelImages.visibility == View.VISIBLE) {
            imageSearchHost.handleBackPress(onUnhandled)
        } else {
            onUnhandled()
        }
    }

    fun destroy() {
        imageSearchHost.destroy()
    }

    private fun renderDefinitions(defs: List<MedicalDefinition>, isLoading: Boolean) {
        binding.containerDefinitions.removeAllViews()
        binding.tvOverviewEmpty.visibility = if (!isLoading && defs.isEmpty()) View.VISIBLE else View.GONE

        for (def in defs) {
            val card = MaterialCardView(context).apply {
                radius = 12f * context.resources.displayMetrics.density
                cardElevation = 2f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.medora_surface))
                strokeColor = ContextCompat.getColor(context, R.color.medora_border)
                strokeWidth = 1
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * context.resources.displayMetrics.density).toInt() }
            }

            val inner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = (12 * context.resources.displayMetrics.density).toInt()
                setPadding(p, p, p, p)
            }

            val titleTv = TextView(context).apply {
                text = if (def.isDisambiguation) "${def.title} (Disambiguation)" else def.title
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.medora_text_primary))
            }
            inner.addView(titleTv)

            if (def.classification.isNotBlank()) {
                val clsTv = TextView(context).apply {
                    text = def.classification
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(context, R.color.medora_teal_dark))
                    setPadding(0, 4, 0, 4)
                }
                inner.addView(clsTv)
            }

            val bodyTv = TextView(context).apply {
                text = MarkdownTextFormatter.toSpannable(def.summary)
                textSize = 13.5f
                setLineSpacing(4f, 1.18f)
                setTextIsSelectable(true)
                setTextColor(ContextCompat.getColor(context, R.color.medora_text_primary))
                setPadding(0, 8, 0, 8)
            }
            inner.addView(bodyTv)

            val srcTv = TextView(context).apply {
                text = if (def.generated) "Generated by Medora AI" else "Source: ${def.sourceName}"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.medora_text_secondary))
            }
            inner.addView(srcTv)

            for (reference in def.referenceLinks.orEmpty()) {
                inner.addView(TextView(context).apply {
                    text = reference.title
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.dialog_btn_neutral))
                    setPadding(0, 8, 0, 8)
                    setOnClickListener { openExternalUrl(reference.url) }
                })
            }

            val actionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 0)
            }

            val cleanCopy = MarkdownTextFormatter.toPlainText(def.summary)
            val btnNote = TextView(context).apply {
                text = "Save to Note"
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.medora_teal_dark))
                setPadding(0, 8, 24, 4)
                setOnClickListener { onSaveDefinitionToNote(def) }
            }
            val btnCopy = TextView(context).apply {
                text = "Copy w/ Source"
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.dialog_btn_positive))
                setPadding(0, 8, 24, 4)
                setOnClickListener {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val payload = buildString {
                        append(def.title).append('\n').append(cleanCopy)
                        if (def.sourceUrl.isNotBlank()) {
                            append("\n\nSource: ").append(def.sourceName).append(" (").append(def.sourceUrl).append(')')
                        }
                    }
                    cm.setPrimaryClip(ClipData.newPlainText("Medora AI Reference", payload))
                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            }
            actionsRow.addView(btnNote)
            actionsRow.addView(btnCopy)
            inner.addView(actionsRow)

            card.addView(inner)
            binding.containerDefinitions.addView(card)
        }
    }

    private fun openExternalUrl(url: String) {
        if (!url.startsWith("https://", ignoreCase = true) &&
            !url.startsWith("http://", ignoreCase = true)
        ) {
            return
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

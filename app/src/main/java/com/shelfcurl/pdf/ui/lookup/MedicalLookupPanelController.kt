package com.shelfcurl.pdf.ui.lookup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.shelfcurl.pdf.medical.model.ImageSearchMode
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import com.shelfcurl.pdf.medical.MedicalLookupViewModel
import coil.load
import com.shelfcurl.pdf.medical.MedicalLookupRepository
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.network.loadMedicalImage
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.tabs.TabLayout
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.databinding.ViewMedicalLookupPanelBinding
import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupTab
import com.shelfcurl.pdf.medical.model.MedicalLookupUiState
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.model.ResearchSortOrder
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import com.shelfcurl.pdf.medical.search.MedicalQueryExpander
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import java.net.URLEncoder

/**
 * Shared controller rendering Medical Lookup tabs, image galleries, research
 * articles, and study actions inside either a phone BottomSheet or tablet Side Panel.
 */
class MedicalLookupPanelController private constructor(
    private val binding: ViewMedicalLookupPanelBinding,
    private val context: Context,
    private val onSearchRequested: (String, Boolean) -> Unit,
    private val onModeSelected: (ImageSearchMode) -> Unit,
    private val onLoadMore: () -> Unit,
    private val onTabSelected: (MedicalLookupTab) -> Unit,
    private val onCategorySelected: (ImageCategory) -> Unit,
    private val onSortSelected: (ResearchSortOrder) -> Unit,
    private val onBookmarkTerm: () -> Unit,
    private val onSaveDefinitionToNote: (MedicalDefinition) -> Unit,
    private val onSaveArticle: (MedicalArticleItem) -> Unit,
    private val onImageClicked: (List<MedicalImageItem>, Int) -> Unit,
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
                viewModel.lookup(query, bookId = host?.getActiveBookId(),
                    pageIndex = host?.getActivePageIndex(), forceRefresh = refresh)
            },
            onModeSelected = viewModel::changeImageSearchMode,
            onLoadMore = viewModel::loadMoreImages,
            onTabSelected = viewModel::selectTab,
            onCategorySelected = viewModel::selectImageCategory,
            onSortSelected = viewModel::setResearchSortOrder,
            onBookmarkTerm = { viewModel.toggleSaveCurrentTerm(host?.getActiveBookId(), host?.getActivePageIndex()) },
            onSaveDefinitionToNote = { host?.onSaveDefinitionToCurrentNote(it) },
            onSaveArticle = { host?.onSaveArticleFromLookup(it) },
            onImageClicked = { items, position -> host?.onOpenImageGallery(items, position) },
            onClose = {
                viewModel.closePanel()
                dismiss()
            }
        )

        private fun <T : Any> itemDiff(id: (T) -> String, sameContent: (T, T) -> Boolean) = object : DiffUtil.ItemCallback<T>() {
            override fun areItemsTheSame(oldItem: T, newItem: T): Boolean = id(oldItem) == id(newItem)
            override fun areContentsTheSame(oldItem: T, newItem: T): Boolean = sameContent(oldItem, newItem)
        }
    }

    private var suppressTabCallback = false
    private val repository by lazy { MedicalLookupRepository(context.applicationContext) }
    private val imageAdapter = MedicalImageAdapter(
        allowOriginal = { !repository.getSettings().wifiOnlyHiRes || MedicalHttpClient.isWifiConnected(context) },
        onClick = onImageClicked,
        onSave = { view, item ->
            view.findViewTreeLifecycleOwner()?.lifecycleScope?.launch {
                repository.saveImage(item, latestQueryForImages)
                Toast.makeText(context, "Saved image reference", Toast.LENGTH_SHORT).show()
            }
        }
    )
    private val articleAdapter = MedicalArticleAdapter(
        onSave = onSaveArticle,
        onOpen = { openExternalUrl(it.sourceUrl) }
    )

    init {
        setupTabs()
        setupLists()
        setupActions()
    }

    private fun setupTabs() {
        MedicalLookupTab.values().forEach { tab ->
            binding.tabLayoutLookup.addTab(binding.tabLayoutLookup.newTab().setText(tab.title).setTag(tab))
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

    private fun setupLists() {
        binding.rvLookupImages.layoutManager = GridLayoutManager(context, 2)
        binding.rvLookupImages.adapter = imageAdapter

        binding.rvLookupArticles.layoutManager = LinearLayoutManager(context)
        binding.rvLookupArticles.adapter = articleAdapter

        ImageCategory.values().forEach { category ->
            val chip = Chip(context).apply {
                text = category.label
                tag = category
                isCheckable = true
                isChecked = category == ImageCategory.ALL
                setOnClickListener { onCategorySelected(category) }
            }
            binding.chipGroupImageCategories.addView(chip)
        }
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
        binding.btnSortRelevance.setOnClickListener { onSortSelected(ResearchSortOrder.RELEVANCE) }
        binding.btnSortNewest.setOnClickListener { onSortSelected(ResearchSortOrder.DATE_DESC) }
        binding.btnImageMode.setOnClickListener {
            val modes = ImageSearchMode.values()
            AlertDialog.Builder(context).setTitle("Image search mode")
                .setItems(modes.map { it.label }.toTypedArray()) { _, index -> onModeSelected(modes[index]) }
                .show()
        }
        binding.btnMoreImages.setOnClickListener { onLoadMore() }
        binding.btnWebImages.setOnClickListener {
            AlertDialog.Builder(context).setTitle(R.string.web_images)
                .setItems(arrayOf("Google Images", "Bing Images")) { _, choice ->
                    openExternalImageSearch(useGoogle = choice == 0)
                }.show()
        }
    }

    private var latestQueryForImages: String = ""
    private var latestMode = ImageSearchMode.SMART
    private var latestInterpretation: com.shelfcurl.pdf.medical.search.MedicalInterpretation? = null
    private var latestCategoryForImages: ImageCategory = ImageCategory.ALL

    private fun openExternalImageSearch(useGoogle: Boolean) {
        val q = binding.etLookupQuery.text.toString().trim().ifBlank { latestQueryForImages }
        if (q.isBlank()) return
        val term = QueryNormalizer.normalize(q)
        val interpretation = latestInterpretation?.takeIf { it.original == term }
        val evaluated = interpretation?.term ?: term
        val request = MedicalSearchRequest(
            evaluated, MedicalQueryExpander.expandQueries(evaluated), repository.getSettings(),
            categoryFilter = latestCategoryForImages, mode = latestMode, interpretation = interpretation
        )
        val fullQuery = MedicalImagePolicy.searchQueries(request).firstOrNull() ?: term
        val encoded = URLEncoder.encode(fullQuery.trim(), "UTF-8")
        val url = if (useGoogle) {
            "https://www.google.com/search?tbm=isch&q=$encoded"
        } else {
            "https://www.bing.com/images/search?q=$encoded"
        }
        openExternalUrl(url)
    }

    fun render(state: MedicalLookupUiState) {
        latestMode = state.mode
        latestInterpretation = state.interpretation
        binding.btnImageMode.text = state.mode.label
        binding.btnMoreImages.isEnabled = !state.isLoading && !state.isOffline
        binding.btnMoreImages.visibility = if (state.result?.images?.isNotEmpty() == true) View.VISIBLE else View.GONE
        val interpretation = state.interpretation
        binding.tvImageInterpretation.text = if (interpretation == null) "" else buildString {
            if (interpretation.original.isNotBlank() && interpretation.original != interpretation.term) {
                append(interpretation.original).append(" → ").append(interpretation.term)
            }
            listOfNotNull(interpretation.region, interpretation.specialty).forEach {
                if (isNotEmpty()) append(" · ")
                append(it)
            }
            if (interpretation.alternatives.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("Possible terms: ").append(interpretation.alternatives.joinToString())
            }
        }
        binding.tvImageInterpretation.visibility = if (binding.tvImageInterpretation.text.isBlank()) View.GONE else View.VISIBLE
        latestQueryForImages = state.normalizedQuery
        latestCategoryForImages = state.selectedCategory
        if (binding.etLookupQuery.text.toString() != state.rawQuery && !binding.etLookupQuery.hasFocus()) {
            binding.etLookupQuery.setText(state.rawQuery)
        }
        binding.tvLookupHeaderTitle.text = state.normalizedQuery.ifBlank { context.getString(R.string.medical_lookup) }
        binding.btnBookmarkTerm.text = if (state.isTermSaved) "★" else "☆"
        binding.progressLookup.visibility = if (state.isLoading) View.VISIBLE else View.GONE

        // Sync tab selection
        val targetIndex = MedicalLookupTab.values().indexOf(state.activeTab).coerceAtLeast(0)
        if (binding.tabLayoutLookup.selectedTabPosition != targetIndex) {
            suppressTabCallback = true
            binding.tabLayoutLookup.getTabAt(targetIndex)?.select()
            suppressTabCallback = false
        }

        // Toggle tab visibility
        binding.scrollOverview.visibility = if (state.activeTab == MedicalLookupTab.OVERVIEW) View.VISIBLE else View.GONE
        binding.panelImages.visibility = if (state.activeTab == MedicalLookupTab.IMAGES) View.VISIBLE else View.GONE
        binding.scrollClinical.visibility = if (state.activeTab == MedicalLookupTab.CLINICAL) View.VISIBLE else View.GONE
        binding.panelResearch.visibility = if (state.activeTab == MedicalLookupTab.RESEARCH) View.VISIBLE else View.GONE
        binding.scrollRelated.visibility = if (state.activeTab == MedicalLookupTab.RELATED) View.VISIBLE else View.GONE

        val res = state.result
        when {
            state.isOffline && res?.isFromCache == true -> {
                binding.tvStatusBanner.visibility = View.VISIBLE
                binding.tvStatusBanner.text = "Offline mode — showing cached medical reference"
            }
            state.isOffline -> {
                binding.tvStatusBanner.visibility = View.VISIBLE
                binding.tvStatusBanner.text = "No internet connection — connect to search online medical providers"
            }
            state.errorMessage != null -> {
                binding.tvStatusBanner.visibility = View.VISIBLE
                binding.tvStatusBanner.text = state.errorMessage
            }
            res?.isFromCache == true -> {
                binding.tvStatusBanner.visibility = View.VISIBLE
                binding.tvStatusBanner.text = "Loaded from local cache (tap ↻ to refresh)"
            }
            else -> binding.tvStatusBanner.visibility = View.GONE
        }

        // Provider status summary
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
            val gatewayMessage = res.providerMessages[com.shelfcurl.pdf.medical.model.ProviderId.MEDORA_AI]
            binding.tvProviderStatusLine.text = listOfNotNull(statusSummary, gatewayMessage?.let { "Medora AI · $it" })
                .joinToString("\n")
        } else {
            binding.tvProviderStatusLine.text = ""
        }

        // Abbreviations
        val alternatives = (interpretation?.alternatives.orEmpty() +
            res?.abbreviationCandidates.orEmpty().map { it.expansion }).distinct()
        binding.hsvAbbreviations.visibility = if (alternatives.isNotEmpty()) View.VISIBLE else View.GONE
        binding.chipGroupAbbreviations.removeAllViews()
        alternatives.forEach { option ->
            val chip = Chip(context).apply {
                text = option
                setOnClickListener { onSearchRequested(option, false) }
            }
            binding.chipGroupAbbreviations.addView(chip)
        }

        // Overview definitions
        renderDefinitions(res?.definitions.orEmpty(), state.isLoading)

        // Images tab
        val allImages = res?.images.orEmpty()
        for (idx in 0 until binding.chipGroupImageCategories.childCount) {
            val chip = binding.chipGroupImageCategories.getChildAt(idx) as? Chip ?: continue
            val cat = chip.tag as? ImageCategory ?: continue
            val count = if (cat == ImageCategory.ALL) allImages.size else allImages.count { cat in it.categories }
            chip.text = if (count > 0) "${cat.label} ($count)" else cat.label
            chip.isChecked = cat == state.selectedCategory
        }
        val filteredImages = if (state.selectedCategory == ImageCategory.ALL) {
            allImages
        } else {
            allImages.filter { state.selectedCategory in it.categories }
        }
        imageAdapter.submitList(filteredImages)
        binding.tvImagesEmpty.visibility = if (!state.isLoading && filteredImages.isEmpty()) View.VISIBLE else View.GONE

        // Clinical tab
        renderClinical(res?.definitions.orEmpty(), res?.articles.orEmpty())

        // Research tab
        val sortedArticles = when (state.researchSortOrder) {
            ResearchSortOrder.RELEVANCE -> res?.articles.orEmpty()
            ResearchSortOrder.DATE_DESC -> res?.articles.orEmpty().sortedByDescending { it.year }
        }
        articleAdapter.submitList(sortedArticles)
        binding.tvResearchEmpty.visibility = if (!state.isLoading && sortedArticles.isEmpty()) View.VISIBLE else View.GONE
        updateSortButtons(state.researchSortOrder)

        // Related terms tab
        val related = res?.relatedTerms.orEmpty()
        binding.chipGroupRelatedTerms.removeAllViews()
        related.forEach { item ->
            val chip = Chip(context).apply {
                text = "${item.term} (${item.relation})"
                setOnClickListener { onSearchRequested(item.term, false) }
            }
            binding.chipGroupRelatedTerms.addView(chip)
        }
        binding.tvRelatedEmpty.visibility = if (!state.isLoading && related.isEmpty()) View.VISIBLE else View.GONE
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

            if (def.alternativeTerms.isNotEmpty()) {
                val altTv = TextView(context).apply {
                    text = "Also known as: ${def.alternativeTerms.joinToString(", ")}"
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(context, R.color.medora_text_secondary))
                    setPadding(0, 2, 0, 4)
                }
                inner.addView(altTv)
            }

            if (!def.thumbnailUrl.isNullOrBlank()) {
                val iv = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (140 * context.resources.displayMetrics.density).toInt()
                    ).apply { topMargin = 8; bottomMargin = 8 }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    load(def.thumbnailUrl)
                }
                inner.addView(iv)
            }

            val bodyTv = TextView(context).apply {
                text = def.summary
                textSize = 13f
                setLineSpacing(4f, 1.15f)
                setTextColor(ContextCompat.getColor(context, R.color.medora_text_primary))
                setPadding(0, 6, 0, 6)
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
                    val payload = "${def.title}\n${def.summary}\n\nSource: ${def.sourceName} (${def.sourceUrl})"
                    cm.setPrimaryClip(ClipData.newPlainText("Medora Medical Reference", payload))
                    Toast.makeText(context, "Copied with attribution", Toast.LENGTH_SHORT).show()
                }
            }
            val btnSource = TextView(context).apply {
                text = "Open Source ↗"
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.dialog_btn_neutral))
                setPadding(0, 8, 8, 4)
                setOnClickListener { openExternalUrl(def.sourceUrl) }
            }
            actionsRow.addView(btnNote)
            actionsRow.addView(btnCopy)
            if (def.sourceUrl.isNotBlank() && !def.generated) actionsRow.addView(btnSource)
            inner.addView(actionsRow)

            card.addView(inner)
            binding.containerDefinitions.addView(card)
        }
    }

    private fun renderClinical(defs: List<MedicalDefinition>, articles: List<MedicalArticleItem>) {
        binding.containerClinical.removeAllViews()
        val hasContent = defs.isNotEmpty() || articles.isNotEmpty()
        if (!hasContent) {
            val empty = TextView(context).apply {
                text = "No sourced clinical notes available yet for this term."
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.medora_text_secondary))
                setPadding(12, 24, 12, 24)
            }
            binding.containerClinical.addView(empty)
            return
        }

        defs.forEach { def ->
            val block = TextView(context).apply {
                text = "• ${def.title}: ${def.clinicalNote.ifBlank { def.summary }}\n  (${def.sourceName})"
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.medora_text_primary))
                setPadding(0, 0, 0, 16)
            }
            binding.containerClinical.addView(block)
        }

        articles.take(3).forEach { art ->
            if (art.abstractText.isNotBlank()) {
                val block = TextView(context).apply {
                    text = "• ${art.title} (${art.journal}, ${art.year})\n${art.abstractText.take(320)}…"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.medora_text_primary))
                    setPadding(0, 0, 0, 14)
                }
                binding.containerClinical.addView(block)
            }
        }
    }

    private fun updateSortButtons(order: ResearchSortOrder) {
        val activeBg = ContextCompat.getColor(context, R.color.medora_chip_bg)
        val idleBg = ContextCompat.getColor(context, R.color.medora_surface_variant)
        val activeText = ContextCompat.getColor(context, R.color.medora_teal_dark)
        val idleText = ContextCompat.getColor(context, R.color.medora_text_secondary)

        if (order == ResearchSortOrder.RELEVANCE) {
            binding.btnSortRelevance.setBackgroundColor(activeBg)
            binding.btnSortRelevance.setTextColor(activeText)
            binding.btnSortNewest.setBackgroundColor(idleBg)
            binding.btnSortNewest.setTextColor(idleText)
        } else {
            binding.btnSortNewest.setBackgroundColor(activeBg)
            binding.btnSortNewest.setTextColor(activeText)
            binding.btnSortRelevance.setBackgroundColor(idleBg)
            binding.btnSortRelevance.setTextColor(idleText)
        }
    }

    private fun openExternalUrl(url: String) {
        if (!url.startsWith("https://", ignoreCase = true)) return
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private class MedicalImageAdapter(
        private val allowOriginal: () -> Boolean,
        private val onClick: (List<MedicalImageItem>, Int) -> Unit,
        private val onSave: (View, MedicalImageItem) -> Unit
    ) : ListAdapter<MedicalImageItem, MedicalImageAdapter.ImageVH>(itemDiff(MedicalImageItem::id) { first, second -> first == second }) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_medical_image, parent, false)
            return ImageVH(v)
        }

        override fun onBindViewHolder(holder: ImageVH, position: Int) {
            holder.bind(getItem(position))
        }

        inner class ImageVH(v: View) : RecyclerView.ViewHolder(v) {
            private val ivThumb: ImageView = v.findViewById(R.id.ivThumb)
            private val tvTitle: TextView = v.findViewById(R.id.tvImageTitle)
            private val tvMeta: TextView = v.findViewById(R.id.tvImageMeta)
            private val save: View = v.findViewById(R.id.btnSaveImageReference)

            fun bind(item: MedicalImageItem) {
                tvTitle.text = item.relatedAnatomy?.let { "Related anatomy · $it" } ?: item.title
                val attribution = listOfNotNull(
                    item.sourceName, item.categories.firstOrNull { it != ImageCategory.ALL }?.label,
                    "Labeled in source metadata".takeIf { ImageCategory.LABELED in item.categories },
                    "${item.width} × ${item.height}".takeIf { item.width > 0 && item.height > 0 },
                    item.author, item.license
                ).joinToString(" · ")
                tvMeta.text = attribution
                save.setOnClickListener { onSave(itemView, item) }
                ivThumb.contentDescription = item.title
                ivThumb.loadMedicalImage(item, allowOriginal = allowOriginal()) {
                    tvMeta.text = "$attribution\nImage unavailable. Tap to open details."
                }
                itemView.setOnClickListener {
                    val position = bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) onClick(currentList, position)
                }
            }
        }
    }

    private class MedicalArticleAdapter(
        private val onSave: (MedicalArticleItem) -> Unit,
        private val onOpen: (MedicalArticleItem) -> Unit
    ) : ListAdapter<MedicalArticleItem, MedicalArticleAdapter.ArticleVH>(itemDiff(MedicalArticleItem::id) { first, second -> first == second }) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ArticleVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_medical_article, parent, false)
            return ArticleVH(v)
        }

        override fun onBindViewHolder(holder: ArticleVH, position: Int) {
            holder.bind(getItem(position))
        }

        inner class ArticleVH(v: View) : RecyclerView.ViewHolder(v) {
            private val tvBadge: TextView = v.findViewById(R.id.tvArticleBadge)
            private val tvTitle: TextView = v.findViewById(R.id.tvArticleTitle)
            private val tvMeta: TextView = v.findViewById(R.id.tvArticleMeta)
            private val tvAbstract: TextView = v.findViewById(R.id.tvArticleAbstract)
            private val btnSave: TextView = v.findViewById(R.id.btnSaveArticle)
            private val btnOpen: TextView = v.findViewById(R.id.btnOpenArticle)

            fun bind(item: MedicalArticleItem) {
                val oaTag = if (item.isOpenAccess) " • Open Access" else ""
                val idTag = listOfNotNull(
                    item.pmid?.let { "PMID: $it" },
                    item.doi?.let { "DOI: $it" }
                ).joinToString(" • ")
                tvBadge.text = "${item.provider.displayName}$oaTag"
                tvTitle.text = item.title
                tvMeta.text = listOfNotNull(
                    item.authors.takeIf { it.isNotBlank() },
                    item.journal.takeIf { it.isNotBlank() },
                    item.year.takeIf { it > 0 }?.toString(),
                    idTag.takeIf { it.isNotBlank() }
                ).joinToString(" | ")
                tvAbstract.text = item.abstractText.ifBlank { "No abstract preview available." }
                btnSave.setOnClickListener { onSave(item) }
                btnOpen.setOnClickListener { onOpen(item) }
            }
        }
    }
}

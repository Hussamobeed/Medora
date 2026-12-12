package com.shelfcurl.pdf.medical

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupResult
import com.shelfcurl.pdf.medical.model.MedicalLookupTab
import com.shelfcurl.pdf.medical.model.MedicalLookupUiState
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.model.ResearchSortOrder
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.search.DuplicateDetector
import kotlinx.coroutines.Job
import com.shelfcurl.pdf.medical.model.ImageSearchMode
import com.shelfcurl.pdf.medical.search.MedicalQueryIntelligenceEngine
import com.shelfcurl.pdf.medical.search.RelevanceRanker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Lifecycle-aware ViewModel orchestrating Medical Lookup searches,
 * tab selection, category filtering, sorting, and term bookmarking.
 */
class MedicalLookupViewModel(application: Application) : AndroidViewModel(application) {

    val repository = MedicalLookupRepository(application)

    private val _uiState = MutableStateFlow(MedicalLookupUiState())
    val uiState: StateFlow<MedicalLookupUiState> = _uiState.asStateFlow()

    private var activeSearchJob: Job? = null
    private var categorySearchJob: Job? = null
    private var sourceBook: String? = null
    private var sourcePage: Int? = null
    private var readingSpecialty: String? = null
    private var imagePage = 0
    private var categoryImages = emptyList<MedicalImageItem>()

    fun lookup(
        rawQuery: String,
        initialTab: MedicalLookupTab? = null,
        bookId: String? = null,
        pageIndex: Int? = null,
        forceRefresh: Boolean = false,
        mode: ImageSearchMode = if (initialTab == null) _uiState.value.mode else ImageSearchMode.SMART,
        specialty: String? = if (initialTab == null) readingSpecialty else null,
        pdfContext: String? = null
    ) {
        val settings = repository.getSettings()
        val interpretation = MedicalQueryIntelligenceEngine.interpret(rawQuery, mode, specialty)
        val normalized = interpretation.term
        val tab = initialTab ?: if (_uiState.value.isOpen) _uiState.value.activeTab else settings.defaultTab
        val offline = !MedicalHttpClient.isNetworkAvailable(getApplication())

        if (!forceRefresh && activeSearchJob?.isActive == true && _uiState.value.rawQuery == rawQuery &&
            _uiState.value.mode == mode && initialTab == null) return
        sourceBook = bookId
        sourcePage = pageIndex
        readingSpecialty = specialty
        imagePage = 0
        activeSearchJob?.cancel()
        categorySearchJob?.cancel()
        categoryImages = emptyList()
        _uiState.update {
            it.copy(
                isOpen = true,
                isLoading = normalized.isNotBlank(),
                activeTab = tab,
                selectedCategory = ImageCategory.ALL,
                rawQuery = rawQuery,
                normalizedQuery = normalized,
                mode = mode,
                interpretation = interpretation,
                result = null,
                isOffline = offline,
                errorMessage = if (normalized.isBlank()) "Enter a medical term to search." else null
            )
        }

        if (normalized.isBlank()) return

        activeSearchJob = viewModelScope.launch {
            val saved = repository.isTermSaved(normalized)
            _uiState.update { it.copy(isTermSaved = saved) }

            repository.lookupStream(rawQuery, bookId, pageIndex, forceRefresh, mode, specialty, pdfContext).collect { result ->
                _uiState.update {
                    it.copy(
                        isLoading = hasPendingProviders(result) || categorySearchJob?.isActive == true,
                        result = withCategoryImages(result),
                        isOffline = !MedicalHttpClient.isNetworkAvailable(getApplication()),
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun selectTab(tab: MedicalLookupTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectImageCategory(category: ImageCategory) {
        categorySearchJob?.cancel()
        imagePage = 0
        val state = _uiState.value
        val term = state.normalizedQuery
        val existingCount = state.result?.images?.count { category in it.categories } ?: 0
        val fetchCategory = category != ImageCategory.ALL && term.isNotBlank() && existingCount < 2
        _uiState.update {
            it.copy(selectedCategory = category, isLoading = fetchCategory || hasPendingProviders(it.result))
        }
        if (!fetchCategory) return

        categorySearchJob = viewModelScope.launch {
            val extra = repository.fetchCategoryImages(term, category, state.mode)
            categoryImages = DuplicateDetector.deduplicateImages(categoryImages + extra)
            _uiState.update { current ->
                current.copy(
                    isLoading = hasPendingProviders(current.result),
                    result = current.result?.let(::withCategoryImages)
                )
            }
        }
    }

    fun changeImageSearchMode(mode: ImageSearchMode) {
        val state = _uiState.value
        lookup(state.rawQuery, MedicalLookupTab.IMAGES, sourceBook, sourcePage, mode = mode, specialty = readingSpecialty)
    }

    fun loadMoreImages() {
        val state = _uiState.value
        if (state.isLoading || state.normalizedQuery.isBlank()) return
        val page = ++imagePage
        categorySearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val extra = repository.fetchCategoryImages(state.normalizedQuery, state.selectedCategory, state.mode, page)
            categoryImages = DuplicateDetector.deduplicateImages(categoryImages + extra)
            _uiState.update { current ->
                current.copy(isLoading = false, result = current.result?.let(::withCategoryImages),
                    errorMessage = if (extra.isEmpty()) "No more images from the available providers." else null)
            }
        }
    }

    private fun hasPendingProviders(result: MedicalLookupResult?): Boolean =
        result?.providerStatuses?.containsValue(ProviderStatus.LOADING) == true

    private fun withCategoryImages(result: MedicalLookupResult): MedicalLookupResult =
        if (categoryImages.isEmpty()) result else result.copy(images = RelevanceRanker.rankImages(DuplicateDetector.deduplicateImages(result.images + categoryImages),
            listOf(result.normalizedQuery), _uiState.value.mode, repository.getSettings(), _uiState.value.interpretation?.region))

    fun setResearchSortOrder(order: ResearchSortOrder) {
        _uiState.update { it.copy(researchSortOrder = order) }
    }

    fun closePanel() {
        activeSearchJob?.cancel()
        categorySearchJob?.cancel()
        _uiState.update { it.copy(isOpen = false, isLoading = false) }
    }

    fun toggleSaveCurrentTerm(bookId: String?, pageIndex: Int?) {
        val state = _uiState.value
        val term = state.normalizedQuery.ifBlank { return }
        val firstDef = state.result?.definitions?.firstOrNull()
        viewModelScope.launch {
            val savedNow = repository.toggleSaveTerm(
                term = term,
                definition = firstDef?.summary.orEmpty(),
                sourceName = firstDef?.sourceName ?: "Medora",
                sourceUrl = firstDef?.sourceUrl.orEmpty(),
                bookId = bookId,
                pageIndex = pageIndex
            )
            _uiState.update { it.copy(isTermSaved = savedNow) }
        }
    }
}

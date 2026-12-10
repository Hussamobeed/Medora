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
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import kotlinx.coroutines.Job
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
    private var categoryImages = emptyList<MedicalImageItem>()

    fun lookup(
        rawQuery: String,
        initialTab: MedicalLookupTab? = null,
        bookId: String? = null,
        pageIndex: Int? = null,
        forceRefresh: Boolean = false
    ) {
        val settings = repository.getSettings()
        val normalized = QueryNormalizer.normalize(rawQuery)
        val tab = initialTab ?: settings.defaultTab
        val offline = !MedicalHttpClient.isNetworkAvailable(getApplication())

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
                result = null,
                isOffline = offline,
                errorMessage = if (normalized.isBlank()) "Enter a medical term to search." else null
            )
        }

        if (normalized.isBlank()) return

        activeSearchJob = viewModelScope.launch {
            val saved = repository.isTermSaved(normalized)
            _uiState.update { it.copy(isTermSaved = saved) }

            repository.lookupStream(rawQuery, bookId, pageIndex, forceRefresh).collect { result ->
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
        val state = _uiState.value
        val term = state.normalizedQuery
        val existingCount = state.result?.images?.count { category in it.categories } ?: 0
        val fetchCategory = category != ImageCategory.ALL && term.isNotBlank() && existingCount < 2
        _uiState.update {
            it.copy(selectedCategory = category, isLoading = fetchCategory || hasPendingProviders(it.result))
        }
        if (!fetchCategory) return

        categorySearchJob = viewModelScope.launch {
            val extra = repository.fetchCategoryImages(term, category)
            categoryImages = DuplicateDetector.deduplicateImages(categoryImages + extra)
            _uiState.update { current ->
                current.copy(
                    isLoading = hasPendingProviders(current.result),
                    result = current.result?.let(::withCategoryImages)
                )
            }
        }
    }

    private fun hasPendingProviders(result: MedicalLookupResult?): Boolean =
        result?.providerStatuses?.containsValue(ProviderStatus.LOADING) == true

    private fun withCategoryImages(result: MedicalLookupResult): MedicalLookupResult =
        result.copy(images = DuplicateDetector.deduplicateImages(result.images + categoryImages))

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

package com.shelfcurl.pdf.medical

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shelfcurl.pdf.medical.model.ImageCategory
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
        _uiState.update {
            it.copy(
                isOpen = true,
                isLoading = normalized.isNotBlank(),
                activeTab = tab,
                selectedCategory = ImageCategory.ALL,
                rawQuery = rawQuery,
                normalizedQuery = normalized,
                isOffline = offline,
                errorMessage = if (normalized.isBlank()) "Enter a medical term to search." else null
            )
        }

        if (normalized.isBlank()) return

        activeSearchJob = viewModelScope.launch {
            val saved = repository.isTermSaved(normalized)
            _uiState.update { it.copy(isTermSaved = saved) }

            repository.lookupStream(rawQuery, bookId, pageIndex, forceRefresh).collect { result ->
                val stillLoading = result.providerStatuses.values.any { it == ProviderStatus.LOADING }
                _uiState.update {
                    it.copy(
                        isLoading = stillLoading,
                        result = result,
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
        _uiState.update { it.copy(selectedCategory = category) }
        val state = _uiState.value
        val term = state.normalizedQuery
        if (category == ImageCategory.ALL || term.isBlank()) return
        val existingCount = state.result?.images?.count { category in it.categories } ?: 0
        if (existingCount >= 2) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val extra = repository.fetchCategoryImages(term, category)
            _uiState.update { cur ->
                val curRes = cur.result
                val mergedRes = if (curRes != null && extra.isNotEmpty()) {
                    val combined = DuplicateDetector.deduplicateImages(curRes.images + extra)
                    curRes.copy(images = combined)
                } else {
                    curRes
                }
                cur.copy(isLoading = false, result = mergedRes)
            }
        }
    }

    fun setResearchSortOrder(order: ResearchSortOrder) {
        _uiState.update { it.copy(researchSortOrder = order) }
    }

    fun closePanel() {
        activeSearchJob?.cancel()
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

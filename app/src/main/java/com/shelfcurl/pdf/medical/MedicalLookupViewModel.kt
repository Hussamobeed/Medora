package com.shelfcurl.pdf.medical

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shelfcurl.pdf.medical.model.MedicalLookupResult
import com.shelfcurl.pdf.medical.model.MedicalLookupTab
import com.shelfcurl.pdf.medical.model.MedicalLookupUiState
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.search.MarkdownTextFormatter
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Lifecycle-aware ViewModel orchestrating Medora AI lookup, tab switching,
 * and saved term bookmarking.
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
        forceRefresh: Boolean = false,
        pdfContext: String? = null
    ) {
        val settings = repository.getSettings()
        val normalized = QueryNormalizer.normalize(rawQuery)
        val tab = initialTab ?: if (_uiState.value.isOpen) _uiState.value.activeTab else settings.defaultTab
        val offline = !MedicalHttpClient.isNetworkAvailable(getApplication())

        if (!forceRefresh && activeSearchJob?.isActive == true &&
            _uiState.value.rawQuery == rawQuery && initialTab == null
        ) {
            return
        }

        activeSearchJob?.cancel()
        _uiState.update {
            it.copy(
                isOpen = true,
                isLoading = normalized.isNotBlank(),
                activeTab = tab,
                rawQuery = rawQuery,
                normalizedQuery = normalized,
                pdfContext = pdfContext.orEmpty(),
                result = null,
                isOffline = offline,
                errorMessage = if (normalized.isBlank()) "Enter a medical term to search." else null,
                lookupId = it.lookupId + 1L
            )
        }

        if (normalized.isBlank()) return

        activeSearchJob = viewModelScope.launch {
            val saved = repository.isTermSaved(normalized)
            _uiState.update { it.copy(isTermSaved = saved) }

            repository.lookupStream(rawQuery, bookId, pageIndex, forceRefresh, pdfContext).collect { result ->
                _uiState.update {
                    it.copy(
                        isLoading = hasPendingProviders(result),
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

    private fun hasPendingProviders(result: MedicalLookupResult?): Boolean =
        result?.providerStatuses?.containsValue(ProviderStatus.LOADING) == true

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
                definition = MarkdownTextFormatter.toPlainText(firstDef?.summary.orEmpty()),
                sourceName = firstDef?.sourceName ?: "Medora AI",
                sourceUrl = firstDef?.sourceUrl.orEmpty(),
                bookId = bookId,
                pageIndex = pageIndex
            )
            _uiState.update { it.copy(isTermSaved = savedNow) }
        }
    }
}

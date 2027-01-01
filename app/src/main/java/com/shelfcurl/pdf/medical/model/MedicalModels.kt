package com.shelfcurl.pdf.medical.model

enum class MedicalLookupTab(val title: String) {
    OVERVIEW("Medora AI"),
    IMAGES("Images")
}

enum class ProviderId(val displayName: String) {
    MEDORA_AI("Medora AI"),
    IMAGE_SEARCH("Image Search")
}

enum class ProviderStatus {
    IDLE,
    LOADING,
    SUCCESS,
    EMPTY,
    CACHED,
    UNAVAILABLE,
    RATE_LIMITED,
    ERROR
}

data class MedicalDefinition(
    val title: String,
    val summary: String,
    val clinicalNote: String = "",
    val alternativeTerms: List<String> = emptyList(),
    val classification: String = "",
    val thumbnailUrl: String? = null,
    val sourceName: String,
    val sourceUrl: String,
    val isDisambiguation: Boolean = false,
    val generated: Boolean = false,
    val referenceLinks: List<ReferenceLink>? = null
)

data class ReferenceLink(val title: String, val url: String)

data class MedicalImageItem(
    val id: String,
    val title: String,
    val caption: String,
    val thumbnailUrl: String,
    val fullUrl: String,
    val width: Int = 0,
    val height: Int = 0,
    val author: String = "",
    val license: String = "",
    val sourceName: String,
    val sourceUrl: String,
    val provider: ProviderId,
    val canSaveLocally: Boolean = true
)

data class ProviderSnapshot(
    val provider: ProviderId,
    val status: ProviderStatus = ProviderStatus.IDLE,
    val message: String = "",
    val definitions: List<MedicalDefinition> = emptyList()
)

data class MedicalLookupResult(
    val rawQuery: String,
    val normalizedQuery: String,
    val language: String = "en",
    val definitions: List<MedicalDefinition> = emptyList(),
    val providerStatuses: Map<ProviderId, ProviderStatus> = emptyMap(),
    val providerMessages: Map<ProviderId, String> = emptyMap(),
    val isFromCache: Boolean = false,
    val cachedAtMs: Long = 0L
)

data class MedicalLookupSettings(
    var enabled: Boolean = true,
    var defaultTab: MedicalLookupTab = MedicalLookupTab.OVERVIEW,
    var searchLanguage: String = "en",
    var cacheLimitMb: Int = 50,
    var aiEndpoint: String? = null,
    var aiIncludePdfContext: Boolean = false
) {
    fun isProviderEnabled(id: ProviderId): Boolean = when (id) {
        ProviderId.MEDORA_AI -> !aiEndpoint.isNullOrBlank()
        ProviderId.IMAGE_SEARCH -> true
    }
}

data class MedicalLookupUiState(
    val isOpen: Boolean = false,
    val isLoading: Boolean = false,
    val activeTab: MedicalLookupTab = MedicalLookupTab.OVERVIEW,
    val rawQuery: String = "",
    val normalizedQuery: String = "",
    val pdfContext: String = "",
    val result: MedicalLookupResult? = null,
    val isTermSaved: Boolean = false,
    val errorMessage: String? = null,
    val isOffline: Boolean = false,
    val lookupId: Long = 0L
)

package com.shelfcurl.pdf.medical.model

enum class MedicalLookupTab(val title: String) {
    OVERVIEW("Overview"),
    IMAGES("Images"),
    CLINICAL("Clinical"),
    RESEARCH("Research"),
    RELATED("Related")
}

enum class ImageSearchMode(val label: String) { SMART("Smart"), EXACT("Exact"), CLINICAL("Clinical") }

enum class ProviderId(val displayName: String) {
    MEDORA_AI("Medora AI"),
    WIKIPEDIA("Wikipedia"),
    OPEN_I_NLM("NIH Open-i"),
    WIKIMEDIA_COMMONS("Wikimedia Commons"),
    OPENVERSE("Openverse"),
    EUROPE_PMC("Europe PMC"),
    PUBMED("PubMed"),
    OLS_ONTOLOGY("Medical Ontologies")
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

enum class ImageCategory(val label: String) {
    ALL("All"),
    ANATOMY("Anatomy"),
    CADAVERIC("Cadaveric"),
    CT("CT"),
    MRI("MRI"),
    HISTOLOGY("Histology"),
    ENDOSCOPY("Endoscopy"),
    SURGICAL("Surgical"),
    EDUCATIONAL("Educational"), LABELED("Labeled anatomy"), DIAGRAM("Diagram"),
    CLINICAL_PHOTO("Clinical photo"), XRAY("X-ray"), ULTRASOUND("Ultrasound"),
    PATHOLOGY("Pathology"), SCIENTIFIC("Scientific figure")
}

enum class ResearchSortOrder {
    RELEVANCE,
    DATE_DESC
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
    val categories: Set<ImageCategory> = setOf(ImageCategory.ALL),
    val canSaveLocally: Boolean = true,
    val relevanceMetadata: String? = null,
    val relatedAnatomy: String? = null,
    val medicalRelevance: Double = 0.0,
    val educationalValue: Double = 0.0
)

data class MedicalArticleItem(
    val id: String,
    val title: String,
    val authors: String,
    val journal: String,
    val year: Int = 0,
    val publishedDate: String = "",
    val abstractText: String = "",
    val pmid: String? = null,
    val pmcid: String? = null,
    val doi: String? = null,
    val isOpenAccess: Boolean = false,
    val license: String = "",
    val sourceUrl: String,
    val provider: ProviderId,
    val relevanceScore: Double = 0.0
)

data class RelatedTermItem(
    val term: String,
    val relation: String,
    val sourceName: String,
    val ontologyId: String? = null
)

data class AbbreviationCandidate(
    val abbreviation: String,
    val expansion: String,
    val specialty: String = ""
)

data class ProviderSnapshot(
    val provider: ProviderId,
    val status: ProviderStatus = ProviderStatus.IDLE,
    val message: String = "",
    val definitions: List<MedicalDefinition> = emptyList(),
    val images: List<MedicalImageItem> = emptyList(),
    val articles: List<MedicalArticleItem> = emptyList(),
    val relatedTerms: List<RelatedTermItem> = emptyList()
)

data class MedicalLookupResult(
    val rawQuery: String,
    val normalizedQuery: String,
    val language: String = "en",
    val definitions: List<MedicalDefinition> = emptyList(),
    val images: List<MedicalImageItem> = emptyList(),
    val articles: List<MedicalArticleItem> = emptyList(),
    val relatedTerms: List<RelatedTermItem> = emptyList(),
    val abbreviationCandidates: List<AbbreviationCandidate> = emptyList(),
    val providerStatuses: Map<ProviderId, ProviderStatus> = emptyMap(),
    val providerMessages: Map<ProviderId, String> = emptyMap(),
    val isFromCache: Boolean = false,
    val cachedAtMs: Long = 0L
)

data class MedicalLookupSettings(
    var enabled: Boolean = true,
    var defaultTab: MedicalLookupTab = MedicalLookupTab.OVERVIEW,
    var searchLanguage: String = "en",
    var enableWikipedia: Boolean = true,
    var enableOpenI: Boolean = true,
    var enableWikimediaCommons: Boolean = true,
    var enableOpenverse: Boolean = true,
    var enableEuropePmc: Boolean = true,
    var enablePubMed: Boolean = true,
    var enableOntologies: Boolean = true,
    var highQualityImages: Boolean = true,
    var wifiOnlyHiRes: Boolean = false,
    var maxResultsPerProvider: Int = 10,
    var cacheLimitMb: Int = 50,
    var aiEndpoint: String? = null,
    var aiIncludePdfContext: Boolean = false,
    var imageCacheHours: Int = 168,
    var imageWeights: ImageRankingWeights? = null,
    var sourceCredibility: Map<String, Double>? = null
) {
    fun isProviderEnabled(id: ProviderId): Boolean = when (id) {
        ProviderId.MEDORA_AI -> !aiEndpoint.isNullOrBlank()
        ProviderId.WIKIPEDIA -> enableWikipedia
        ProviderId.OPEN_I_NLM -> enableOpenI
        ProviderId.WIKIMEDIA_COMMONS -> enableWikimediaCommons
        ProviderId.OPENVERSE -> enableOpenverse
        ProviderId.EUROPE_PMC -> enableEuropePmc
        ProviderId.PUBMED -> enablePubMed
        ProviderId.OLS_ONTOLOGY -> enableOntologies
    }
}

data class ImageRankingWeights(val relevance: Double = .35, val education: Double = .25, val source: Double = .15,
    val context: Double = .15, val quality: Double = .10)

data class MedicalLookupUiState(
    val isOpen: Boolean = false,
    val isLoading: Boolean = false,
    val activeTab: MedicalLookupTab = MedicalLookupTab.OVERVIEW,
    val selectedCategory: ImageCategory = ImageCategory.ALL,
    val researchSortOrder: ResearchSortOrder = ResearchSortOrder.RELEVANCE,
    val rawQuery: String = "",
    val normalizedQuery: String = "",
    val result: MedicalLookupResult? = null,
    val isTermSaved: Boolean = false,
    val errorMessage: String? = null,
    val isOffline: Boolean = false,
    val mode: ImageSearchMode = ImageSearchMode.SMART,
    val interpretation: com.shelfcurl.pdf.medical.search.MedicalInterpretation? = null
)

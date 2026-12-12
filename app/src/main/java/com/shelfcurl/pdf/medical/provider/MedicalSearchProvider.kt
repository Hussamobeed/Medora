package com.shelfcurl.pdf.medical.provider

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.ImageSearchMode
import com.shelfcurl.pdf.medical.search.MedicalInterpretation
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot

data class MedicalSearchRequest(
    val normalizedQuery: String,
    val expandedQueries: List<String>,
    val settings: MedicalLookupSettings,
    val pageOffset: Int = 0,
    val categoryFilter: ImageCategory = ImageCategory.ALL,
    val mode: ImageSearchMode = ImageSearchMode.SMART,
    val interpretation: MedicalInterpretation? = null,
    val pdfContext: String? = null
)

/** Common contract for all independent online medical knowledge providers. */
interface MedicalSearchProvider {
    val id: ProviderId
    suspend fun search(request: MedicalSearchRequest): ProviderSnapshot
}

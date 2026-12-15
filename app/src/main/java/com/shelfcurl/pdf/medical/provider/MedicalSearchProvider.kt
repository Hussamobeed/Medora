package com.shelfcurl.pdf.medical.provider

import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot

data class MedicalSearchRequest(
    val normalizedQuery: String,
    val settings: MedicalLookupSettings,
    val pdfContext: String? = null
)

/** Common contract for online lookup providers. */
interface MedicalSearchProvider {
    val id: ProviderId
    suspend fun search(request: MedicalSearchRequest): ProviderSnapshot
}

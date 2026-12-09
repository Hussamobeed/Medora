package com.shelfcurl.pdf.medical.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.model.RelatedTermItem
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.search.HumanMedicalFilter
import java.net.URLEncoder

/**
 * Queries EMBL-EBI OLS4 (Uberon & FMA anatomy ontologies) and NCBI MeSH
 * for standardized anatomical synonyms, IDs, and related terminology.
 */
class MedicalOntologyProvider(
    private val olsBaseUrl: String = "https://www.ebi.ac.uk/ols4/api",
    private val ncbiBaseUrl: String = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils"
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.OLS_ONTOLOGY

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val term = request.expandedQueries.firstOrNull() ?: request.normalizedQuery
        val encoded = URLEncoder.encode(term, "UTF-8")

        val related = mutableListOf<RelatedTermItem>()
        var anySuccess = false
        var lastError: ProviderSnapshot? = null

        val olsUrl = "$olsBaseUrl/search?q=$encoded&ontology=fma,uberon&rows=5"
        when (val olsRes = MedicalHttpClient.getString(olsUrl, timeoutSeconds = 10, maxRetries = 0)) {
            is HttpFetchResult.Success -> {
                anySuccess = true
                related.addAll(parseOls4Json(olsRes.body))
            }
            is HttpFetchResult.HttpError -> lastError = ProviderSnapshot(id, ProviderStatus.ERROR, "OLS4 HTTP ${olsRes.code}")
            is HttpFetchResult.NetworkFailure -> lastError = ProviderSnapshot(
                id,
                ProviderStatus.UNAVAILABLE,
                if (olsRes.isTimeout) "OLS4 timed out" else "OLS4 unreachable"
            )
        }

        val meshSearchUrl = "$ncbiBaseUrl/esearch.fcgi?db=mesh&term=$encoded&retmax=4&retmode=json&tool=MedoraSmartMedicalReader"
        when (val meshRes = MedicalHttpClient.getString(meshSearchUrl, timeoutSeconds = 10, maxRetries = 0)) {
            is HttpFetchResult.Success -> {
                val ids = PubMedProvider.parseEsearchPmids(meshRes.body)
                if (ids.isNotEmpty()) {
                    val sumUrl = "$ncbiBaseUrl/esummary.fcgi?db=mesh&id=${ids.joinToString(",")}&retmode=json&tool=MedoraSmartMedicalReader"
                    val sumRes = MedicalHttpClient.getString(sumUrl, timeoutSeconds = 10, maxRetries = 0)
                    if (sumRes is HttpFetchResult.Success) {
                        anySuccess = true
                        related.addAll(parseMeshSummaryJson(sumRes.body))
                    }
                } else {
                    anySuccess = true
                }
            }
            is HttpFetchResult.HttpError -> if (lastError == null) {
                lastError = ProviderSnapshot(id, ProviderStatus.ERROR, "MeSH HTTP ${meshRes.code}")
            }
            is HttpFetchResult.NetworkFailure -> if (lastError == null) {
                lastError = ProviderSnapshot(id, ProviderStatus.UNAVAILABLE, "MeSH unreachable")
            }
        }

        val uniqueRelated = related
            .filter {
                it.term.isNotBlank() &&
                    !it.term.equals(request.normalizedQuery, ignoreCase = true) &&
                    !HumanMedicalFilter.isNonHumanContent(it.term) &&
                    !it.term.equals("quadrate", ignoreCase = true) &&
                    !it.term.equals("columella", ignoreCase = true)
            }
            .distinctBy { it.term.lowercase() }

        return when {
            uniqueRelated.isNotEmpty() -> ProviderSnapshot(id, ProviderStatus.SUCCESS, relatedTerms = uniqueRelated)
            anySuccess -> ProviderSnapshot(id, ProviderStatus.EMPTY, "No ontology synonyms found")
            else -> lastError ?: ProviderSnapshot(id, ProviderStatus.UNAVAILABLE, "Ontology services unavailable")
        }
    }

    companion object {
        fun parseOls4Json(json: String): List<RelatedTermItem> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val docs = root.optObj("response")?.getAsJsonArray("docs") ?: return emptyList()
                val items = mutableListOf<RelatedTermItem>()

                for (el in docs) {
                    val doc = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val label = doc.optString("label").trim()
                    val ontoPrefix = doc.optString("ontology_prefix").ifBlank { doc.optString("ontology_name").uppercase() }
                    val shortForm = doc.optString("short_form").trim()
                    val sourceLabel = if (ontoPrefix.isNotBlank()) "EMBL-EBI OLS4 ($ontoPrefix)" else "EMBL-EBI OLS4"

                    if (label.isNotBlank()) {
                        items.add(
                            RelatedTermItem(
                                term = label,
                                relation = "Ontology match",
                                sourceName = sourceLabel,
                                ontologyId = shortForm.takeIf { it.isNotBlank() }
                            )
                        )
                    }

                    val synonymFields = listOf("exact_synonyms", "broad_synonyms", "narrow_synonyms", "synonym")
                    for (field in synonymFields) {
                        doc.get(field)?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { synEl ->
                            val syn = synEl.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                            if (syn.isNotBlank() && items.size < 14) {
                                items.add(
                                    RelatedTermItem(
                                        term = syn,
                                        relation = "Synonym",
                                        sourceName = sourceLabel,
                                        ontologyId = shortForm.takeIf { it.isNotBlank() }
                                    )
                                )
                            }
                        }
                    }
                }
                items
            }.getOrDefault(emptyList())
        }

        fun parseMeshSummaryJson(json: String): List<RelatedTermItem> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val result = root.optObj("result") ?: return emptyList()
                val uids = result.getAsJsonArray("uids") ?: return emptyList()
                val items = mutableListOf<RelatedTermItem>()

                for (uidEl in uids) {
                    val uid = uidEl.takeIf { it.isJsonPrimitive }?.asString ?: continue
                    val entry = result.optObj(uid) ?: continue
                    val terms = entry.getAsJsonArray("ds_meshterms") ?: continue
                    terms.forEachIndexed { idx, termEl ->
                        val term = termEl.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                        if (term.isNotBlank() && items.size < 12) {
                            items.add(
                                RelatedTermItem(
                                    term = term,
                                    relation = if (idx == 0) "MeSH Heading" else "MeSH Synonym",
                                    sourceName = "NCBI MeSH",
                                    ontologyId = "MeSH:$uid"
                                )
                            )
                        }
                    }
                }
                items
            }.getOrDefault(emptyList())
        }

        private fun JsonObject.optObj(member: String): JsonObject? =
            get(member)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.optString(member: String, default: String = ""): String =
            get(member)?.takeIf { it.isJsonPrimitive }?.asString ?: default
    }
}

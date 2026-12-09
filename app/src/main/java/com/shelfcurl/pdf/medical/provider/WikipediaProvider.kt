package com.shelfcurl.pdf.medical.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.model.RelatedTermItem
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import java.net.URLEncoder

/**
 * Retrieves encyclopedic medical definitions, introductory explanations,
 * disambiguation notes, and related topic keys from official MediaWiki REST v1 APIs.
 */
class WikipediaProvider(
    private val baseUrlProvider: (String) -> String = { lang -> "https://$lang.wikipedia.org" }
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.WIKIPEDIA

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val lang = request.settings.searchLanguage.ifBlank { "en" }
        val base = baseUrlProvider(lang)
        val queries = (listOf(request.normalizedQuery) + request.expandedQueries).distinct()

        for (q in queries) {
            val encodedQ = URLEncoder.encode(q, "UTF-8")
            val searchUrl = "$base/w/rest.php/v1/search/page?q=$encodedQ&limit=5"
            when (val searchRes = MedicalHttpClient.getString(searchUrl, timeoutSeconds = 10)) {
                is HttpFetchResult.Success -> {
                    val hits = parseSearchKeys(searchRes.body)
                    if (hits.isEmpty()) continue

                    val definitions = mutableListOf<MedicalDefinition>()
                    val related = mutableListOf<RelatedTermItem>()

                    for (hit in hits.take(2)) {
                        val encodedKey = URLEncoder.encode(hit.key, "UTF-8").replace("+", "%20")
                        val summaryUrl = "$base/api/rest_v1/page/summary/$encodedKey"
                        val sumRes = MedicalHttpClient.getString(summaryUrl, timeoutSeconds = 10)
                        if (sumRes is HttpFetchResult.Success) {
                            parseSummaryJson(sumRes.body)?.let { definitions.add(it) }
                        }
                    }

                    hits.drop(1).forEach { hit ->
                        related.add(
                            RelatedTermItem(
                                term = hit.title,
                                relation = "Wikipedia topic",
                                sourceName = "Wikipedia ($lang)"
                            )
                        )
                    }

                    if (definitions.isNotEmpty()) {
                        return ProviderSnapshot(
                            provider = id,
                            status = ProviderStatus.SUCCESS,
                            definitions = definitions,
                            relatedTerms = related
                        )
                    }
                }
                is HttpFetchResult.HttpError -> {
                    if (searchRes.code == 429) {
                        return ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "Wikipedia rate limit reached")
                    }
                    return ProviderSnapshot(id, ProviderStatus.ERROR, "HTTP ${searchRes.code}")
                }
                is HttpFetchResult.NetworkFailure -> {
                    return ProviderSnapshot(
                        id,
                        ProviderStatus.UNAVAILABLE,
                        if (searchRes.isTimeout) "Connection timed out" else "Unreachable"
                    )
                }
            }
        }

        return ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching Wikipedia article")
    }

    data class WikiSearchHit(val key: String, val title: String)

    companion object {
        fun parseSearchKeys(json: String): List<WikiSearchHit> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val pages = root.getAsJsonArray("pages") ?: return emptyList()
                val result = mutableListOf<WikiSearchHit>()
                for (el in pages) {
                    val obj = el.asJsonObject
                    val key = obj.optString("key").trim()
                    val title = obj.optString("title").trim()
                    if (key.isNotEmpty() && title.isNotEmpty()) {
                        result.add(WikiSearchHit(key, title))
                    }
                }
                result
            }.getOrDefault(emptyList())
        }

        fun parseSummaryJson(json: String): MedicalDefinition? {
            return runCatching {
                val obj = JsonParser.parseString(json).asJsonObject
                val title = obj.optString("title").trim()
                val extract = obj.optString("extract").trim()
                if (title.isEmpty() || extract.isEmpty()) return null

                val type = obj.optString("type", "standard")
                val description = obj.optString("description").trim()
                val thumbUrl = obj.optObj("thumbnail")?.optString("source")?.takeIf { it.startsWith("https://") }
                val pageUrl = obj.optObj("content_urls")
                    ?.optObj("mobile")
                    ?.optString("page")
                    ?.takeIf { it.startsWith("https://") }
                    ?: "https://en.wikipedia.org/wiki/${URLEncoder.encode(title.replace(' ', '_'), "UTF-8")}"

                MedicalDefinition(
                    title = title,
                    summary = extract,
                    classification = description,
                    thumbnailUrl = thumbUrl,
                    sourceName = "Wikipedia (Educational Reference)",
                    sourceUrl = pageUrl,
                    isDisambiguation = type == "disambiguation"
                )
            }.getOrNull()
        }

        private fun JsonObject.optObj(member: String): JsonObject? =
            get(member)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.optString(member: String, default: String = ""): String =
            get(member)?.takeIf { it.isJsonPrimitive }?.asString ?: default
    }
}

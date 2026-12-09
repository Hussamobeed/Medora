package com.shelfcurl.pdf.medical.provider

import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.w3c.dom.Element
import java.net.URLEncoder

/**
 * Searches PubMed via official NCBI E-utilities (ESearch + EFetch), enforcing
 * the <= 3 requests/sec unauthenticated rate limit and XXE-safe XML parsing.
 */
class PubMedProvider(
    private val baseUrl: String = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils"
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.PUBMED

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val retMax = request.settings.maxResultsPerProvider.coerceIn(5, 20)
        val term = request.expandedQueries.firstOrNull() ?: request.normalizedQuery
        val humanBiasedTerm = "($term) AND (humans[MeSH Terms] OR clinical[Title/Abstract] OR anatomy[Title/Abstract])"
        var searchRes = throttledGet(
            "$baseUrl/esearch.fcgi?db=pubmed&term=${URLEncoder.encode(humanBiasedTerm, "UTF-8")}&retmax=$retMax&retmode=json&tool=MedoraSmartMedicalReader",
            "application/json"
        )
        if (searchRes is HttpFetchResult.Success && parseEsearchPmids(searchRes.body).isEmpty()) {
            searchRes = throttledGet(
                "$baseUrl/esearch.fcgi?db=pubmed&term=${URLEncoder.encode(term, "UTF-8")}&retmax=$retMax&retmode=json&tool=MedoraSmartMedicalReader",
                "application/json"
            )
        }
        return when (searchRes) {
            is HttpFetchResult.Success -> {
                val pmids = parseEsearchPmids(searchRes.body)
                if (pmids.isEmpty()) {
                    return ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching PubMed articles")
                }

                val fetchUrl = "$baseUrl/efetch.fcgi?db=pubmed&id=${pmids.joinToString(",")}&retmode=xml&tool=MedoraSmartMedicalReader"
                when (val fetchRes = throttledGet(fetchUrl, "application/xml")) {
                    is HttpFetchResult.Success -> {
                        val articles = parseEfetchXml(fetchRes.body)
                        if (articles.isEmpty()) {
                            ProviderSnapshot(id, ProviderStatus.EMPTY, "No article metadata returned")
                        } else {
                            ProviderSnapshot(id, ProviderStatus.SUCCESS, articles = articles)
                        }
                    }
                    is HttpFetchResult.HttpError -> {
                        if (fetchRes.code == 429) {
                            ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "PubMed rate limit reached")
                        } else {
                            ProviderSnapshot(id, ProviderStatus.ERROR, "HTTP ${fetchRes.code}")
                        }
                    }
                    is HttpFetchResult.NetworkFailure -> {
                        ProviderSnapshot(
                            id,
                            ProviderStatus.UNAVAILABLE,
                            if (fetchRes.isTimeout) "Connection timed out" else "Unreachable"
                        )
                    }
                }
            }
            is HttpFetchResult.HttpError -> {
                if (searchRes.code == 429) {
                    ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "PubMed rate limit reached")
                } else {
                    ProviderSnapshot(id, ProviderStatus.ERROR, "HTTP ${searchRes.code}")
                }
            }
            is HttpFetchResult.NetworkFailure -> {
                ProviderSnapshot(
                    id,
                    ProviderStatus.UNAVAILABLE,
                    if (searchRes.isTimeout) "Connection timed out" else "Unreachable"
                )
            }
        }
    }

    private suspend fun throttledGet(url: String, accept: String): HttpFetchResult {
        rateMutex.withLock {
            val now = System.currentTimeMillis()
            val waitMs = 360L - (now - lastRequestMs)
            if (waitMs > 0) delay(waitMs)
            lastRequestMs = System.currentTimeMillis()
        }
        return MedicalHttpClient.getString(url, timeoutSeconds = 13, acceptHeader = accept)
    }

    companion object {
        private val rateMutex = Mutex()
        private var lastRequestMs = 0L

        fun parseEsearchPmids(json: String): List<String> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val ids = root.getAsJsonObject("esearchresult")?.getAsJsonArray("idlist") ?: return emptyList()
                ids.mapNotNull { it.takeIf { p -> p.isJsonPrimitive }?.asString?.trim() }
                    .filter { it.isNotEmpty() }
            }.getOrDefault(emptyList())
        }

        fun parseEfetchXml(xml: String): List<MedicalArticleItem> {
            return runCatching {
                val doc = MedicalHttpClient.parseXmlSafely(xml)
                val nodes = doc.getElementsByTagName("PubmedArticle")
                val list = mutableListOf<MedicalArticleItem>()

                for (i in 0 until nodes.length) {
                    val articleEl = nodes.item(i) as? Element ?: continue
                    val pmid = firstText(articleEl, "PMID")
                    val title = MedicalHttpClient.sanitizeHtmlText(firstText(articleEl, "ArticleTitle"))
                    if (pmid.isBlank() || title.isBlank()) continue

                    val journal = firstText(articleEl, "Title")
                    val year = firstText(articleEl, "Year").toIntOrNull() ?: 0

                    val abstractNodes = articleEl.getElementsByTagName("AbstractText")
                    val abstractBuf = StringBuilder()
                    for (j in 0 until abstractNodes.length) {
                        val absEl = abstractNodes.item(j) as? Element ?: continue
                        val label = absEl.getAttribute("Label").trim()
                        val txt = absEl.textContent?.trim().orEmpty()
                        if (txt.isNotBlank()) {
                            if (abstractBuf.isNotEmpty()) abstractBuf.append(' ')
                            if (label.isNotBlank()) abstractBuf.append(label).append(": ")
                            abstractBuf.append(txt)
                        }
                    }

                    val authorNodes = articleEl.getElementsByTagName("Author")
                    val authorNames = mutableListOf<String>()
                    for (a in 0 until minOf(authorNodes.length, 4)) {
                        val aEl = authorNodes.item(a) as? Element ?: continue
                        val last = firstText(aEl, "LastName")
                        val init = firstText(aEl, "Initials")
                        if (last.isNotBlank()) {
                            authorNames.add(if (init.isNotBlank()) "$last $init" else last)
                        }
                    }
                    val authorsStr = if (authorNodes.length > 4) {
                        authorNames.joinToString(", ") + " et al."
                    } else {
                        authorNames.joinToString(", ")
                    }

                    var doi: String? = null
                    var pmcid: String? = null
                    val idNodes = articleEl.getElementsByTagName("ArticleId")
                    for (k in 0 until idNodes.length) {
                        val idEl = idNodes.item(k) as? Element ?: continue
                        when (idEl.getAttribute("IdType")) {
                            "doi" -> if (doi == null) doi = idEl.textContent?.trim()
                            "pmc" -> if (pmcid == null) pmcid = idEl.textContent?.trim()
                        }
                    }

                    list.add(
                        MedicalArticleItem(
                            id = "pubmed_$pmid",
                            title = title,
                            authors = authorsStr,
                            journal = journal,
                            year = year,
                            publishedDate = if (year > 0) year.toString() else "",
                            abstractText = abstractBuf.toString().trim(),
                            pmid = pmid,
                            pmcid = pmcid,
                            doi = doi,
                            isOpenAccess = pmcid != null,
                            sourceUrl = "https://pubmed.ncbi.nlm.nih.gov/$pmid/",
                            provider = ProviderId.PUBMED
                        )
                    )
                }
                list
            }.getOrDefault(emptyList())
        }

        private fun firstText(parent: Element, tag: String): String {
            val list = parent.getElementsByTagName(tag)
            return if (list.length > 0) list.item(0)?.textContent?.trim().orEmpty() else ""
        }
    }
}

package com.shelfcurl.pdf.medical.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import org.w3c.dom.Element
import java.net.URLEncoder

/**
 * Searches biomedical literature on Europe PMC, retrieving abstracts, DOIs/PMIDs/PMCIDs,
 * and extracting figures only from open-access articles with explicit reusable licenses.
 */
class EuropePmcProvider(
    private val restBaseUrl: String = "https://www.ebi.ac.uk/europepmc/webservices/rest",
    private val fileEndpoint: String = "https://europepmc.org/api/fulltextRepo"
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.EUROPE_PMC

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val pageSize = request.settings.maxResultsPerProvider.coerceIn(5, 20)
        val term = request.expandedQueries.firstOrNull() ?: request.normalizedQuery
        val encoded = URLEncoder.encode(term, "UTF-8")

        val coreUrl = "$restBaseUrl/search?query=$encoded&format=json&resultType=core&pageSize=$pageSize&sort_cited=n"
        var res = MedicalHttpClient.getString(coreUrl, timeoutSeconds = 14, maxRetries = 0)
        if (res is HttpFetchResult.NetworkFailure && res.isTimeout) {
            // Fast fallback to lite metadata if core payload times out
            val liteUrl = "$restBaseUrl/search?query=$encoded&format=json&resultType=lite&pageSize=$pageSize"
            res = MedicalHttpClient.getString(liteUrl, timeoutSeconds = 10, maxRetries = 0)
        }

        return when (res) {
            is HttpFetchResult.Success -> {
                val articles = parseSearchJson(res.body)
                if (articles.isEmpty()) {
                    ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching Europe PMC articles")
                } else {
                    val figures = extractPermittedOpenAccessFigures(articles, request)
                    ProviderSnapshot(
                        provider = id,
                        status = ProviderStatus.SUCCESS,
                        images = figures,
                        articles = articles
                    )
                }
            }
            is HttpFetchResult.HttpError -> {
                if (res.code == 429) {
                    ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "Europe PMC rate limit reached")
                } else {
                    ProviderSnapshot(id, ProviderStatus.ERROR, "HTTP ${res.code}")
                }
            }
            is HttpFetchResult.NetworkFailure -> {
                ProviderSnapshot(
                    id,
                    ProviderStatus.UNAVAILABLE,
                    if (res.isTimeout) "Connection timed out" else "Unreachable"
                )
            }
        }
    }

    private suspend fun extractPermittedOpenAccessFigures(
        articles: List<MedicalArticleItem>,
        request: MedicalSearchRequest
    ): List<MedicalImageItem> {
        val eligible = articles.filter {
            it.isOpenAccess && !it.pmcid.isNullOrBlank() && isReusableLicense(it.license)
        }.take(2)

        val collected = mutableListOf<MedicalImageItem>()
        for (art in eligible) {
            val pmcid = art.pmcid ?: continue
            val xmlUrl = "$restBaseUrl/$pmcid/fullTextXML"
            val xmlRes = MedicalHttpClient.getString(xmlUrl, timeoutSeconds = 10, maxRetries = 0, acceptHeader = "application/xml")
            if (xmlRes is HttpFetchResult.Success) {
                collected.addAll(parseOpenAccessFiguresXml(xmlRes.body, pmcid, art, fileEndpoint)
                    .filter { MedicalImagePolicy.accepts(it, request) }
                    .take(4))
            }
        }
        return collected
    }

    companion object {
        fun isReusableLicense(license: String): Boolean = MedicalImagePolicy.isReusableLicense(license)

        fun parseSearchJson(json: String): List<MedicalArticleItem> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val results = root.optObj("resultList")?.getAsJsonArray("result") ?: return emptyList()
                val items = mutableListOf<MedicalArticleItem>()

                for (el in results) {
                    val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val title = MedicalHttpClient.sanitizeHtmlText(obj.optString("title"))
                    if (title.isBlank()) continue

                    val pmid = obj.optString("pmid").takeIf { it.isNotBlank() }
                    val pmcid = obj.optString("pmcid").takeIf { it.isNotBlank() }
                    val doi = obj.optString("doi").takeIf { it.isNotBlank() }
                    val id = pmcid ?: pmid ?: doi ?: obj.optString("id").ifBlank { title.hashCode().toString() }
                    val authors = obj.optString("authorString")
                    val journal = obj.optObj("journalInfo")?.optObj("journal")?.optString("title")
                        ?: obj.optString("journalTitle")
                    val year = obj.optString("pubYear").toIntOrNull() ?: 0
                    val abstractText = MedicalHttpClient.sanitizeHtmlText(obj.optString("abstractText"))
                    val isOa = obj.optString("isOpenAccess").equals("Y", ignoreCase = true)
                    val license = obj.optString("license")

                    val sourceUrl = when {
                        pmcid != null -> "https://europepmc.org/article/PMC/${pmcid.removePrefix("PMC")}"
                        pmid != null -> "https://europepmc.org/article/MED/$pmid"
                        doi != null -> "https://doi.org/$doi"
                        else -> "https://europepmc.org/"
                    }

                    items.add(
                        MedicalArticleItem(
                            id = "epmc_$id",
                            title = title,
                            authors = authors,
                            journal = journal,
                            year = year,
                            publishedDate = obj.optString("firstPublicationDate"),
                            abstractText = abstractText,
                            pmid = pmid,
                            pmcid = pmcid,
                            doi = doi,
                            isOpenAccess = isOa,
                            license = license,
                            sourceUrl = sourceUrl,
                            provider = ProviderId.EUROPE_PMC
                        )
                    )
                }
                items
            }.getOrDefault(emptyList())
        }

        fun parseOpenAccessFiguresXml(
            xml: String,
            pmcid: String,
            article: MedicalArticleItem,
            fileEndpoint: String = "https://europepmc.org/api/fulltextRepo"
        ): List<MedicalImageItem> {
            if (!article.isOpenAccess || !isReusableLicense(article.license)) return emptyList()
            return runCatching {
                val doc = MedicalHttpClient.parseXmlSafely(xml)
                val figs = doc.getElementsByTagName("fig")
                val list = mutableListOf<MedicalImageItem>()
                for (i in 0 until figs.length) {
                    val fig = figs.item(i) as? Element ?: continue
                    val label = fig.getElementsByTagName("label").item(0)?.textContent?.trim().orEmpty()
                    val caption = MedicalHttpClient.sanitizeHtmlText(
                        fig.getElementsByTagName("caption").item(0)?.textContent
                    )
                    val graphic = fig.getElementsByTagName("graphic").item(0) as? Element ?: continue
                    val href = graphic.getAttribute("xlink:href")
                        .ifBlank { graphic.getAttribute("href") }
                        .trim()
                    if (!href.matches(Regex("[A-Za-z0-9_-]+(?:[.][A-Za-z0-9_-]+)*"))) continue

                    val fileName = if (href.contains('.')) href else "$href.jpg"
                    val mime = when (fileName.substringAfterLast('.').lowercase()) {
                        "jpg", "jpeg" -> "image/jpeg"
                        "png" -> "image/png"
                        "gif" -> "image/gif"
                        "svg" -> "image/svg+xml"
                        "webp" -> "image/webp"
                        else -> continue
                    }
                    val encodedMime = URLEncoder.encode(mime, "UTF-8")
                    val imgUrl = "$fileEndpoint?pmcId=$pmcid&type=FILE&fileName=$fileName&mimeType=$encodedMime&version=1"
                    if (!MedicalImagePolicy.isHttpsUrl(imgUrl)) continue

                    val figTitle = listOf(label, article.title).filter { it.isNotBlank() }.joinToString(" — ")
                    val categories = WikimediaCommonsProvider.classifyFromVerifiedMetadata(label, caption, "")
                        .toMutableSet().apply { add(ImageCategory.ALL) }

                    list.add(
                        MedicalImageItem(
                            id = "epmc_fig_${pmcid}_$i",
                            title = figTitle,
                            caption = caption,
                            thumbnailUrl = imgUrl,
                            fullUrl = imgUrl,
                            author = article.authors.ifBlank { "Creator not listed" },
                            license = article.license,
                            sourceName = "Europe PMC ($pmcid)",
                            sourceUrl = article.sourceUrl,
                            provider = ProviderId.EUROPE_PMC,
                            categories = categories,
                            canSaveLocally = true
                        )
                    )
                }
                list
            }.getOrDefault(emptyList())
        }

        private fun JsonObject.optObj(member: String): JsonObject? =
            get(member)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.optString(member: String, default: String = ""): String =
            get(member)?.takeIf { it.isJsonPrimitive }?.asString ?: default
    }
}

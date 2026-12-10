package com.shelfcurl.pdf.medical.provider

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.search.HumanMedicalFilter
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import java.net.URI
import java.net.URLEncoder

/**
 * Searches labeled human biomedical figures (endoscopy, CT, MRI, histology,
 * surgery, and anatomical diagrams) from the official US NIH / NLM Open-i API.
 */
class OpenINlmProvider(
    private val baseUrl: String = "https://openi.nlm.nih.gov"
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.OPEN_I_NLM

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val count = request.settings.maxResultsPerProvider.coerceIn(5, 18)
        val start = request.pageOffset.coerceAtLeast(0) * count + 1
        val candidateUrls = MedicalImagePolicy.searchQueries(request).map { query ->
            val encoded = URLEncoder.encode(query, "UTF-8")
            "$baseUrl/api/search?query=$encoded&m=$start&n=${start + count - 1}&coll=pmc"
        }

        var lastError: ProviderSnapshot? = null
        for (url in candidateUrls) {
            when (val res = MedicalHttpClient.getString(url, timeoutSeconds = 12, maxRetries = 0)) {
                is HttpFetchResult.Success -> {
                    if (!res.body.trimStart().startsWith("{")) {
                        return ProviderSnapshot(id, ProviderStatus.UNAVAILABLE, "NIH Open-i did not return API data")
                    }
                    val images = parseOpenIJson(res.body, request.categoryFilter, baseUrl)
                        .filter { MedicalImagePolicy.accepts(it, request) }
                    if (images.isNotEmpty()) {
                        return ProviderSnapshot(id, ProviderStatus.SUCCESS, images = images)
                    }
                }
                is HttpFetchResult.HttpError -> {
                    if (res.code == 429) return ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "NIH Open-i rate limit reached")
                    if (res.code == 404 || res.code == 410) {
                        return ProviderSnapshot(id, ProviderStatus.UNAVAILABLE, "NIH Open-i endpoint unavailable")
                    }
                    lastError = ProviderSnapshot(id, ProviderStatus.ERROR, "HTTP ${res.code}")
                }
                is HttpFetchResult.NetworkFailure -> {
                    lastError = ProviderSnapshot(
                        id,
                        ProviderStatus.UNAVAILABLE,
                        if (res.isTimeout) "Connection timed out" else "Unreachable"
                    )
                }
            }
        }

        return lastError ?: ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching human clinical images")
    }

    companion object {
        private val ANIMAL_MESH_TERMS = setOf(
            "animals", "rats", "mice", "dogs", "cats", "swine", "rabbits",
            "horses", "cattle", "sheep", "zebrafish", "guinea pigs", "hamsters",
            "chickens", "frogs", "monkeys", "macaca", "chinchilla", "gerbils"
        )

        fun parseOpenIJson(
            json: String,
            requestedCategory: ImageCategory = ImageCategory.ALL,
            baseUrl: String = "https://openi.nlm.nih.gov"
        ): List<MedicalImageItem> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val list = root.getAsJsonArray("list") ?: return emptyList()
                val items = mutableListOf<MedicalImageItem>()

                for (el in list) {
                    val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val imgLargeRel = obj.optString("imgLarge")
                    if (imgLargeRel.isBlank()) continue
                    val fullUrl = toHttpsUrl(baseUrl, imgLargeRel) ?: continue
                    val thumbRel = obj.optString("imgThumbLarge").ifBlank { obj.optString("imgGrid150") }
                    val thumbUrl = toHttpsUrl(baseUrl, thumbRel) ?: fullUrl

                    val meshObj = obj.optObj("MeSH")
                    val meshTags = collectMeshStrings(meshObj)
                    val meshLower = meshTags.map { it.lowercase() }
                    val hasHumans = meshLower.any { it.contains("human") }
                    val hasAnimals = meshLower.any { tag -> ANIMAL_MESH_TERMS.any { tag.contains(it) } }
                    if (hasAnimals && !hasHumans) continue

                    val imageObj = obj.optObj("image")
                    val caption = MedicalHttpClient.sanitizeHtmlText(imageObj?.optString("caption"))
                    val articleTitle = MedicalHttpClient.sanitizeHtmlText(obj.optString("title"))
                    val modalityMajor = imageObj?.optString("modalityMajor").orEmpty().lowercase()

                    val combinedText = "$articleTitle $caption ${meshTags.joinToString(" ")}"
                    if (HumanMedicalFilter.isNonHumanContent(combinedText) && !hasHumans) continue

                    val categories = WikimediaCommonsProvider
                        .classifyFromVerifiedMetadata(articleTitle, caption, meshTags.joinToString(" "))
                        .toMutableSet()

                    when (modalityMajor) {
                        "c", "ct" -> categories.add(ImageCategory.CT)
                        "m", "mr" -> categories.add(ImageCategory.MRI)
                        "mc" -> categories.add(ImageCategory.HISTOLOGY)
                        "ph", "mp" -> {
                            val capLow = caption.lowercase()
                            if (capLow.contains("otoscop") || capLow.contains("endoscop") || capLow.contains("laryngoscop") || capLow.contains("rhinoscop")) {
                                categories.add(ImageCategory.ENDOSCOPY)
                            }
                            if (capLow.contains("surg") || capLow.contains("intraop") || capLow.contains("tympanoplasty") || capLow.contains("mastoidectomy")) {
                                categories.add(ImageCategory.SURGICAL)
                            }
                        }
                    }
                    if (requestedCategory != ImageCategory.ALL && requestedCategory !in categories) continue

                    val authors = MedicalHttpClient.sanitizeHtmlText(obj.optString("authors")).ifBlank { "Creator not listed" }
                    val journal = MedicalHttpClient.sanitizeHtmlText(obj.optString("journal_abbr")).ifBlank { "PMC" }
                    val cc = obj.optString("ccLicense").uppercase().let {
                        when {
                            it.isBlank() -> "License not verified"
                            it.startsWith("BY") -> "CC $it"
                            else -> it
                        }
                    }
                    val detailRel = obj.optString("detailedQueryURL")
                    val pmcidMatch = Regex("PMC\\d+").find(obj.optString("getArticleFigures") + " " + imgLargeRel)
                    val sourceUrl = if (pmcidMatch != null) {
                        "https://pmc.ncbi.nlm.nih.gov/articles/${pmcidMatch.value}/"
                    } else {
                        toHttpsUrl(baseUrl, detailRel) ?: continue
                    }

                    val title = articleTitle.ifBlank { caption.take(70) }.ifBlank { "Clinical Figure" }
                    items.add(
                        MedicalImageItem(
                            id = "openi_${fullUrl.hashCode()}",
                            title = title,
                            caption = caption,
                            thumbnailUrl = thumbUrl,
                            fullUrl = fullUrl,
                            author = authors,
                            relevanceMetadata = meshTags.joinToString(" "),
                            license = cc,
                            sourceName = "NIH Open-i ($journal)",
                            sourceUrl = sourceUrl,
                            provider = ProviderId.OPEN_I_NLM,
                            categories = categories,
                            canSaveLocally = MedicalImagePolicy.isReusableLicense(cc)
                        )
                    )
                }
                items
            }.getOrDefault(emptyList())
        }

        private fun collectMeshStrings(meshObj: JsonObject?): List<String> {
            if (meshObj == null) return emptyList()
            val out = mutableListOf<String>()
            fun addArr(arr: JsonArray?) {
                arr?.forEach { el ->
                    el.takeIf { it.isJsonPrimitive }?.asString?.trim()?.let { if (it.isNotEmpty()) out.add(it) }
                }
            }
            addArr(meshObj.getAsJsonArray("major"))
            addArr(meshObj.getAsJsonArray("minor"))
            return out
        }

        private fun toHttpsUrl(baseUrl: String, pathOrUrl: String): String? {
            if (pathOrUrl.isBlank()) return null
            return runCatching { URI(baseUrl).resolve(pathOrUrl).toString() }.getOrNull()
                ?.takeIf(MedicalImagePolicy::isHttpsUrl)
        }

        private fun JsonObject.optObj(member: String): JsonObject? =
            get(member)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.optString(member: String, default: String = ""): String =
            get(member)?.takeIf { it.isJsonPrimitive }?.asString ?: default
    }
}

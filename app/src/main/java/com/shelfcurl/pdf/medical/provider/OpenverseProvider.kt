package com.shelfcurl.pdf.medical.provider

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
import java.net.URLEncoder

/**
 * Searches openly licensed educational and anatomical images via the official
 * Openverse REST API (anonymous access, honoring 429 limits, zero secrets).
 */
class OpenverseProvider(
    private val endpointUrl: String = "https://api.openverse.org/v1/images/"
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.OPENVERSE

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val pageSize = request.settings.maxResultsPerProvider.coerceIn(4, 20)
        val page = (request.pageOffset + 1).coerceAtLeast(1)
        val candidates = MedicalImagePolicy.searchQueries(request)

        var lastError: ProviderSnapshot? = null
        for (q in candidates) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val url = "$endpointUrl?q=$encoded&page=$page&page_size=$pageSize"
            when (val res = MedicalHttpClient.getString(url, timeoutSeconds = 11, maxRetries = 0)) {
                is HttpFetchResult.Success -> {
                    val images = parseOpenverseJson(res.body, request.categoryFilter)
                        .filter { MedicalImagePolicy.accepts(it, request) }
                    if (images.isNotEmpty()) {
                        return ProviderSnapshot(id, ProviderStatus.SUCCESS, images = images)
                    }
                }
                is HttpFetchResult.HttpError -> {
                    lastError = if (res.code == 429) {
                        return ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "Openverse rate limit reached")
                    } else {
                        ProviderSnapshot(id, ProviderStatus.ERROR, "HTTP ${res.code}")
                    }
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
        return lastError ?: ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching Openverse images")
    }

    companion object {
        fun parseOpenverseJson(
            json: String,
            requestedCategory: ImageCategory = ImageCategory.ALL,
            queryHint: String = ""
        ): List<MedicalImageItem> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val results = root.getAsJsonArray("results") ?: return emptyList()
                val items = mutableListOf<MedicalImageItem>()

                for (el in results) {
                    val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val fullUrl = obj.optString("url")
                    if (!fullUrl.startsWith("https://")) continue

                    val thumbUrl = obj.optString("thumbnail").takeIf { it.startsWith("https://") } ?: fullUrl
                    val id = obj.optString("id").ifBlank { fullUrl.hashCode().toString() }
                    val title = MedicalHttpClient.sanitizeHtmlText(obj.optString("title")).ifBlank { "Openverse Image" }
                    val creator = MedicalHttpClient.sanitizeHtmlText(obj.optString("creator")).ifBlank { "Creator not listed" }
                    val license = obj.optString("license").uppercase()
                    val licenseVer = obj.optString("license_version")
                    val licenseLabel = if (licenseVer.isNotBlank()) "$license $licenseVer" else license.ifBlank { "License not verified" }
                    val source = obj.optString("source").ifBlank { "Openverse" }
                    val landingUrl = obj.optString("foreign_landing_url").takeIf(MedicalImagePolicy::isHttpsUrl) ?: continue

                    val tagNames = buildString {
                        obj.get("tags")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { tagEl ->
                            val t = tagEl.takeIf { it.isJsonObject }?.asJsonObject?.optString("name").orEmpty()
                            if (t.isNotBlank()) append(t).append(' ')
                        }
                    }
                    val combinedText = "$title $tagNames"
                    if (HumanMedicalFilter.isNonHumanContent(combinedText)) continue
                    val matchesQuery = queryHint.isNotBlank() && combinedText.contains(queryHint, ignoreCase = true)
                    if (!HumanMedicalFilter.hasHumanMedicalSignal(combinedText) && !matchesQuery) continue

                    val categories = WikimediaCommonsProvider.classifyFromVerifiedMetadata(title, "", tagNames).toMutableSet()
                    if (requestedCategory != ImageCategory.ALL && requestedCategory !in categories) continue

                    items.add(
                        MedicalImageItem(
                            id = "openverse_$id",
                            title = title,
                            caption = title,
                            relevanceMetadata = tagNames,
                            thumbnailUrl = thumbUrl,
                            fullUrl = fullUrl,
                            width = obj.optInt("width", 0),
                            height = obj.optInt("height", 0),
                            author = creator,
                            license = licenseLabel,
                            sourceName = "Openverse ($source)",
                            sourceUrl = landingUrl,
                            provider = ProviderId.OPENVERSE,
                            categories = categories,
                            canSaveLocally = MedicalImagePolicy.isReusableLicense(licenseLabel)
                        )
                    )
                }
                items
            }.getOrDefault(emptyList())
        }

        private fun JsonObject.optString(member: String, default: String = ""): String =
            get(member)?.takeIf { it.isJsonPrimitive }?.asString ?: default

        private fun JsonObject.optInt(member: String, default: Int = 0): Int =
            get(member)?.takeIf { it.isJsonPrimitive }?.asInt ?: default
    }
}

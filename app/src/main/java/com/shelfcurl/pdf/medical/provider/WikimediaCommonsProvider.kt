package com.shelfcurl.pdf.medical.provider

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Searches openly licensed anatomical, surgical, histological, and radiological
 * media on Wikimedia Commons via the official MediaWiki Action API.
 */
class WikimediaCommonsProvider(
    private val endpointUrl: String = "https://commons.wikimedia.org/w/api.php"
) : MedicalSearchProvider {

    override val id: ProviderId = ProviderId.WIKIMEDIA_COMMONS

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val limit = request.settings.maxResultsPerProvider.coerceIn(4, 20)
        val thumbWidth = if (request.settings.highQualityImages) 720 else 420
        val offset = (request.pageOffset * limit).coerceAtLeast(0)
        val queryTerm = request.expandedQueries.firstOrNull() ?: request.normalizedQuery
        val encoded = URLEncoder.encode(queryTerm, "UTF-8")

        val url = "$endpointUrl?action=query&generator=search&gsrnamespace=6" +
            "&gsrsearch=$encoded&gsrlimit=$limit&gsroffset=$offset" +
            "&prop=imageinfo&iiprop=url|size|mime|extmetadata&iiurlwidth=$thumbWidth&format=json"

        return when (val res = MedicalHttpClient.getString(url, timeoutSeconds = 12)) {
            is HttpFetchResult.Success -> {
                val images = parseCommonsJson(res.body)
                if (images.isEmpty()) {
                    ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching Wikimedia Commons images")
                } else {
                    ProviderSnapshot(id, ProviderStatus.SUCCESS, images = images)
                }
            }
            is HttpFetchResult.HttpError -> {
                if (res.code == 429) {
                    ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "Wikimedia rate limit reached")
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

    companion object {
        fun parseCommonsJson(json: String): List<MedicalImageItem> {
            return runCatching {
                val root = JSONObject(json)
                val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
                val items = mutableListOf<MedicalImageItem>()
                val keys = pages.keys()
                while (keys.hasNext()) {
                    val pageId = keys.next()
                    val page = pages.getJSONObject(pageId)
                    val rawTitle = page.optString("title", "").removePrefix("File:").trim()
                    val infoArr = page.optJSONArray("imageinfo") ?: continue
                    if (infoArr.length() == 0) continue
                    val info = infoArr.getJSONObject(0)

                    val mime = info.optString("mime", "").lowercase()
                    if (!mime.startsWith("image/")) continue

                    val fullUrl = info.optString("url", "")
                    if (!fullUrl.startsWith("https://")) continue
                    val thumbUrl = info.optString("thumburl", fullUrl).ifBlank { fullUrl }
                    val sourcePage = info.optString("descriptionurl", fullUrl)

                    val ext = info.optJSONObject("extmetadata")
                    val description = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optJSONObject("ImageDescription")?.optString("value")
                    )
                    val objectName = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optJSONObject("ObjectName")?.optString("value")
                    )
                    val artist = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optJSONObject("Artist")?.optString("value")
                    ).ifBlank { "Wikimedia Commons contributor" }
                    val license = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optJSONObject("LicenseShortName")?.optString("value")
                    ).ifBlank { "See source page" }
                    val categoriesRaw = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optJSONObject("Categories")?.optString("value")
                    )

                    val displayTitle = objectName.ifBlank { rawTitle.substringBeforeLast('.') }
                    val categories = classifyFromVerifiedMetadata(displayTitle, description, categoriesRaw)

                    items.add(
                        MedicalImageItem(
                            id = "commons_$pageId",
                            title = displayTitle,
                            caption = description.ifBlank { displayTitle },
                            thumbnailUrl = thumbUrl,
                            fullUrl = fullUrl,
                            width = info.optInt("width", 0),
                            height = info.optInt("height", 0),
                            author = artist,
                            license = license,
                            sourceName = "Wikimedia Commons",
                            sourceUrl = sourcePage,
                            provider = ProviderId.WIKIMEDIA_COMMONS,
                            categories = categories,
                            canSaveLocally = true
                        )
                    )
                }
                items
            }.getOrDefault(emptyList())
        }

        /** Assigns image filter categories strictly when explicit keywords appear in authoritative metadata. */
        fun classifyFromVerifiedMetadata(
            title: String,
            caption: String,
            metadataCategories: String
        ): Set<ImageCategory> {
            val combined = "$title $caption $metadataCategories".lowercase()
            val tags = mutableSetOf(ImageCategory.ALL)
            if (containsAny(combined, "anatomy", "anatomical", "gray's", "diagram", "illustration", "nerve", "artery", "muscle", "bone")) {
                tags.add(ImageCategory.ANATOMY)
            }
            if (containsAny(combined, "cadaver", "cadaveric", "dissection", "prosection")) {
                tags.add(ImageCategory.CADAVERIC)
            }
            if (containsAny(combined, "computed tomography", "ct scan", "hrct", "ct-scan")) {
                tags.add(ImageCategory.CT)
            }
            if (containsAny(combined, "magnetic resonance", "mri", "t1-weighted", "t2-weighted", "flair")) {
                tags.add(ImageCategory.MRI)
            }
            if (containsAny(combined, "histology", "histological", "h&e", "micrograph", "pathology slide", "stain")) {
                tags.add(ImageCategory.HISTOLOGY)
            }
            if (containsAny(combined, "endoscopy", "endoscopic", "otoscopy", "otoscopic", "laryngoscopy", "rhinoscopy")) {
                tags.add(ImageCategory.ENDOSCOPY)
            }
            if (containsAny(combined, "surgery", "surgical", "intraoperative", "operation", "tympanoplasty", "mastoidectomy")) {
                tags.add(ImageCategory.SURGICAL)
            }
            return tags
        }

        private fun containsAny(haystack: String, vararg needles: String): Boolean =
            needles.any { haystack.contains(it) }
    }
}

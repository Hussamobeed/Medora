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
        val candidates = MedicalImagePolicy.searchQueries(request)

        var lastError: ProviderSnapshot? = null
        for (q in candidates) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val url = "$endpointUrl?action=query&generator=search&gsrnamespace=6" +
                "&gsrsearch=$encoded&gsrlimit=$limit&gsroffset=$offset" +
                "&prop=imageinfo&iiprop=url|size|mime|extmetadata&iiurlwidth=$thumbWidth&format=json"

            when (val res = MedicalHttpClient.getString(url, timeoutSeconds = 12, maxRetries = 0)) {
                is HttpFetchResult.Success -> {
                    val images = parseCommonsJson(res.body, request.categoryFilter)
                        .filter { MedicalImagePolicy.accepts(it, request) }
                    if (images.isNotEmpty()) {
                        return ProviderSnapshot(id, ProviderStatus.SUCCESS, images = images)
                    }
                }
                is HttpFetchResult.HttpError -> {
                    lastError = if (res.code == 429) {
                        return ProviderSnapshot(id, ProviderStatus.RATE_LIMITED, "Wikimedia rate limit reached")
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
        if (request.pageOffset == 0 && request.categoryFilter in setOf(ImageCategory.ALL, ImageCategory.ANATOMY)) {
            val related = lookupRelatedFigure(request, thumbWidth)
            if (related.isNotEmpty()) return ProviderSnapshot(id, ProviderStatus.SUCCESS, images = related)
        }
        return lastError ?: ProviderSnapshot(id, ProviderStatus.EMPTY, "No matching Wikimedia Commons images")
    }

    private suspend fun lookupRelatedFigure(request: MedicalSearchRequest, thumbWidth: Int): List<MedicalImageItem> {
        val (file, region) = MedicalImagePolicy.relatedFigure(request.normalizedQuery) ?: return emptyList()
        val title = URLEncoder.encode("File:$file", "UTF-8")
        val url = "$endpointUrl?action=query&titles=$title" +
            "&prop=imageinfo&iiprop=url|size|mime|extmetadata&iiurlwidth=$thumbWidth&format=json"
        val result = MedicalHttpClient.getString(url, timeoutSeconds = 8, maxRetries = 0)
        if (result !is HttpFetchResult.Success) return emptyList()
        return parseCommonsJson(result.body)
            .map { it.copy(relatedAnatomy = region, categories = it.categories + ImageCategory.ANATOMY) }
            .filter { MedicalImagePolicy.accepts(it, request) }
    }

    companion object {
        private val displayMimeTypes = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/svg+xml", "image/avif")
        fun parseCommonsJson(
            json: String,
            requestedCategory: ImageCategory = ImageCategory.ALL
        ): List<MedicalImageItem> {
            return runCatching {
                val root = JsonParser.parseString(json).asJsonObject
                val pages = root.optObj("query")?.optObj("pages") ?: return emptyList()
                val items = mutableListOf<MedicalImageItem>()

                for ((pageId, el) in pages.entrySet()) {
                    val page = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val rawTitle = page.optString("title").removePrefix("File:").trim()
                    val infoArr = page.get("imageinfo")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                    if (infoArr.size() == 0) continue
                    val info = infoArr[0].takeIf { it.isJsonObject }?.asJsonObject ?: continue

                    val mime = info.optString("mime").lowercase()
                    if (mime !in displayMimeTypes) continue

                    val fullUrl = info.optString("url")
                    if (!fullUrl.startsWith("https://")) continue
                    val thumbUrl = info.optString("thumburl", fullUrl).ifBlank { fullUrl }
                    val sourcePage = info.optString("descriptionurl").ifBlank { "https://commons.wikimedia.org/?curid=$pageId" }

                    val ext = info.optObj("extmetadata")
                    val description = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optObj("ImageDescription")?.optString("value")
                    )
                    val objectName = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optObj("ObjectName")?.optString("value")
                    )
                    val artist = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optObj("Artist")?.optString("value")
                    ).ifBlank { "Creator not listed" }
                    val license = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optObj("LicenseShortName")?.optString("value")
                    ).ifBlank { "License not verified" }
                    val categoriesRaw = MedicalHttpClient.sanitizeHtmlText(
                        ext?.optObj("Categories")?.optString("value")
                    )

                    val fileTitle = rawTitle.substringBeforeLast('.')
                    val displayTitle = objectName.ifBlank { fileTitle }
                    val subjectTitle = if (displayTitle == fileTitle) displayTitle else "$displayTitle $fileTitle"
                    val combinedText = "$displayTitle $description $categoriesRaw"
                    if (HumanMedicalFilter.isNonHumanContent(combinedText)) continue

                    val categories = classifyFromVerifiedMetadata(subjectTitle, description, categoriesRaw).toMutableSet()
                    if (requestedCategory != ImageCategory.ALL && requestedCategory !in categories) continue

                    items.add(
                        MedicalImageItem(
                            id = "commons_$pageId",
                            title = displayTitle,
                            caption = listOf(fileTitle.takeIf { it != displayTitle }, description.takeIf { it.isNotBlank() }).filterNotNull().joinToString(". ").ifBlank { displayTitle },
                            relevanceMetadata = categoriesRaw,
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
                            canSaveLocally = MedicalImagePolicy.isReusableLicense(license)
                        )
                    )
                }
                items
            }.getOrDefault(emptyList())
        }

        /** Assigns image filter categories strictly when explicit human-medical keywords appear in authoritative metadata. */
        fun classifyFromVerifiedMetadata(
            title: String,
            caption: String,
            metadataCategories: String
        ): Set<ImageCategory> {
            val combined = "$title $caption $metadataCategories".lowercase()
            val tags = mutableSetOf(ImageCategory.ALL)
            if (HumanMedicalFilter.isNonHumanContent(combined)) return tags

            if (containsAny(
                    combined,
                    "human anatomy", "anatomical", "gray's", "sobotta", "netter",
                    "anatomical diagram", "medical illustration", "ossicle",
                    "cranial nerve", "artery", "vein", "plexus", "temporal bone",
                    "middle ear", "nasal cavity", "larynx", "heart valve", "glomerulus",
                    "tympanic", "cochlea", "eardrum", "ear canal", "eustachian tube", "anatomy"
                )
            ) {
                tags.add(ImageCategory.ANATOMY)
            }
            if (containsAny(
                    combined,
                    "cadaver", "cadaveric", "dissection", "prosection",
                    "anatomical specimen", "wet specimen", "plastinated",
                    "autopsy", "postmortem", "gross anatomy", "preserved specimen", "corpse"
                )
            ) {
                tags.add(ImageCategory.CADAVERIC)
            }
            if (Regex("""\b(?:ct|hrct)\b""").containsMatchIn(combined) || containsAny(combined, "computed tomography", "computertomografie")) {
                tags.add(ImageCategory.CT)
            }
            if (containsAny(combined, "magnetic resonance", "mri", "t1-weighted", "t2-weighted", "flair", "mr imaging")) {
                tags.add(ImageCategory.MRI)
            }
            if (containsAny(combined, "histology", "histological", "h&e", "micrograph", "histopathology", "hematoxylin", "eosin", "pathology slide", "microscopy")) {
                tags.add(ImageCategory.HISTOLOGY)
            }
            if (containsAny(combined, "endoscopy", "endoscopic", "otoscopy", "otoscopic", "laryngoscopy", "rhinoscopy", "bronchoscopy", "laparoscopy")) {
                tags.add(ImageCategory.ENDOSCOPY)
            }
            if (containsAny(combined, "surgery", "surgical", "intraoperative", "tympanoplasty", "mastoidectomy", "myringoplasty", "sinus surgery", "resection", "operative")) {
                tags.add(ImageCategory.SURGICAL)
            }
            if (containsAny(combined, "labelled", "labeled", "annotated", "annotation", "annotiert", "arrows indicate", "arrowheads indicate")) {
                tags += setOf(ImageCategory.EDUCATIONAL, ImageCategory.LABELED)
            }
            if (containsAny(combined, "diagram", "illustration", "schematic")) {
                tags += setOf(ImageCategory.DIAGRAM, ImageCategory.EDUCATIONAL)
            }
            if (containsAny(combined, "clinical photograph", "clinical photo")) tags += ImageCategory.CLINICAL_PHOTO
            if (containsAny(combined, "radiograph", "x-ray", "x ray")) tags += ImageCategory.XRAY
            if (containsAny(combined, "ultrasound", "sonograph")) tags += ImageCategory.ULTRASOUND
            if (containsAny(combined, "pathology", "pathologic", "histopathology")) tags += ImageCategory.PATHOLOGY
            if (Regex("""\bfig(?:ure)?\.?\s*\d+""").containsMatchIn(combined)) tags += ImageCategory.SCIENTIFIC
            return tags
        }

        private fun containsAny(haystack: String, vararg needles: String): Boolean =
            needles.any { haystack.contains(it) }

        private fun JsonObject.optObj(member: String): JsonObject? =
            get(member)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.optString(member: String, default: String = ""): String =
            get(member)?.takeIf { it.isJsonPrimitive }?.asString ?: default

        private fun JsonObject.optInt(member: String, default: Int = 0): Int =
            get(member)?.takeIf { it.isJsonPrimitive }?.asInt ?: default
    }
}

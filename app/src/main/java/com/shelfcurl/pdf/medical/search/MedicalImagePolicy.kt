package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import java.net.URI
import com.shelfcurl.pdf.medical.model.ImageSearchMode

/** Shared checks for initial searches, category searches and cached results. */
object MedicalImagePolicy {
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val contextWords = Regex("""\b(?:human|anatomy|diagram|illustration|dissection|cadaveric|ct|hrct|mri|scan|histology|endoscopy|otoscopy|surgery)\b""")
    private val nonMedicalMedia = Regex("""\b(?:logo|flag|portrait|flowchart|scatter plot|forest plot|western blot|bar chart|kaplan meier|study design)\b""")
    private val licenses = Regex("""^(?:public domain(?: mark)?|pdm|cc0|(?:cc )?by(?: sa| nc(?: sa| nd)?| nd)?)(?: \d+(?: \d+)?)?$""")

    private val regionFigures = mapOf(
        "cochleariform process" to ("Gray919.png" to "Middle ear and ossicles"),
        "prussak's space" to ("Gray919.png" to "Middle ear and ossicles"),
        "epitympanum" to ("Gray919.png" to "Middle ear and ossicles"),
        "ostiomeatal complex" to ("Gray153.png" to "Lateral wall of the nasal cavity")
    )

    fun relatedFigure(query: String): Pair<String, String>? =
        regionFigures.entries.firstOrNull { words(it.key) in subjectTerms(query) }?.value

    fun requestedModality(query: String): ImageCategory {
        val tokens = words(query).split(' ')
        return when {
            tokens.size < 2 -> ImageCategory.ALL
            "mri" in tokens -> ImageCategory.MRI
            "ct" in tokens || "hrct" in tokens -> ImageCategory.CT
            "otoscopy" in tokens || "endoscopy" in tokens -> ImageCategory.ENDOSCOPY
            "histology" in tokens -> ImageCategory.HISTOLOGY
            else -> ImageCategory.ALL
        }
    }

    fun searchQueries(request: MedicalSearchRequest): List<String> {
        if (request.mode == ImageSearchMode.EXACT) return listOf(request.normalizedQuery)
        val terms = subjectTerms(request.normalizedQuery)
        return terms.take(2).flatMap { term ->
            val region = request.interpretation?.region?.takeUnless { term.contains(it, true) }
            val targeted = when {
                request.categoryFilter != ImageCategory.ALL -> HumanMedicalFilter.buildCategoryQuery(term, request.categoryFilter)
                request.mode == ImageSearchMode.CLINICAL -> listOfNotNull(term, region, "clinical image").joinToString(" ")
                else -> listOfNotNull(term, region, "labeled human anatomy").joinToString(" ")
            }
            listOf(targeted, term)
        }.distinct()
    }

    fun isHttpsUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443)
    }.getOrDefault(false)

    fun mediaUrls(item: MedicalImageItem, preferOriginal: Boolean, allowOriginal: Boolean): List<String> {
        val candidates = when {
            !allowOriginal -> listOf(item.thumbnailUrl)
            preferOriginal -> listOf(item.fullUrl, item.thumbnailUrl)
            else -> listOf(item.thumbnailUrl, item.fullUrl)
        }
        return candidates.distinct().filter(::isHttpsUrl)
    }

    fun isReusableLicense(license: String): Boolean = licenses.matches(words(license))

    fun accepts(item: MedicalImageItem, request: MedicalSearchRequest): Boolean =
        accepts(item, request.normalizedQuery, request.categoryFilter, request.mode)

    fun accepts(
        item: MedicalImageItem,
        query: String,
        category: ImageCategory = ImageCategory.ALL,
        mode: ImageSearchMode = ImageSearchMode.SMART
    ): Boolean {
        if (!isSourcePage(item) || item.sourceUrl == item.fullUrl || item.sourceUrl == item.thumbnailUrl ||
            (!isHttpsUrl(item.fullUrl) && !isHttpsUrl(item.thumbnailUrl)) ||
            item.sourceName.isBlank() || item.author.isBlank() || item.license.isBlank()
        ) return false
        val required = if (category == ImageCategory.ALL) requestedModality(query) else category
        if (required != ImageCategory.ALL && required !in item.categories) return false

        // Article titles apply to the whole article, not to each of its figures.
        val clinicalFigure = item.provider == ProviderId.OPEN_I_NLM || item.provider == ProviderId.EUROPE_PMC
        val figureText = words(if (clinicalFigure) item.caption else item.title + " " + item.caption)
        val evidence = figureText + " " + words(item.relevanceMetadata.orEmpty())
        if (HumanMedicalFilter.isNonHumanContent(evidence) || nonMedicalMedia.containsMatchIn(figureText)) return false
        if (!HumanMedicalFilter.hasHumanMedicalSignal(evidence) && item.categories.none { it != ImageCategory.ALL }) return false
        val related = item.relatedAnatomy
        if (related != null) {
            if (mode == ImageSearchMode.EXACT || mode == ImageSearchMode.CLINICAL) return false
            val (file, region) = relatedFigure(query) ?: return false
            return required in setOf(ImageCategory.ALL, ImageCategory.ANATOMY) &&
                item.provider == ProviderId.WIKIMEDIA_COMMONS && related == region &&
                URI(item.sourceUrl).path == "/wiki/File:$file"
        }
        if (item.width in 1..95 || item.height in 1..95) return false
        if (mode == ImageSearchMode.EXACT) return " $figureText ".contains(" ${words(query)} ")
        val figureWords = figureText.split(' ').toSet()
        if ("normal" in words(query).split(' ') && "normal" !in figureWords) return false
        return subjectTerms(query).any { subject ->
            val significant = subject.split(' ').filter { it !in setOf("of", "the", "and", "normal") }
            " $figureText ".contains(" $subject ") ||
                (significant.size >= 2 && figureWords.containsAll(significant))
        }
    }

    private fun isSourcePage(item: MedicalImageItem): Boolean {
        if (!isHttpsUrl(item.sourceUrl)) return false
        val host = URI(item.sourceUrl).host.lowercase()
        return when (item.provider) {
            ProviderId.WIKIMEDIA_COMMONS -> host == "commons.wikimedia.org"
            ProviderId.OPEN_I_NLM -> host in setOf("openi.nlm.nih.gov", "pmc.ncbi.nlm.nih.gov")
            ProviderId.EUROPE_PMC -> host in setOf("europepmc.org", "pmc.ncbi.nlm.nih.gov")
            else -> true
        }
    }

    private fun subjectTerms(query: String): List<String> {
        val canonical = words(query)
        val abbreviations = MedicalQueryExpander.disambiguateAbbreviation(canonical)
        if (abbreviations.size > 1) return emptyList()
        val subject = if (abbreviations.size == 1) words(abbreviations.single().expansion)
            else stripContext(canonical)
        val synonyms = MedicalQueryExpander.exactImageSynonyms(subject)
        return (synonyms.take(1) + subject + synonyms.drop(1))
            .map(::stripContext)
            .filter { it.isNotBlank() && (abbreviations.isEmpty() || it != canonical) }
            .distinct()
    }

    private fun stripContext(text: String): String {
        val canonical = words(text)
        return words(contextWords.replace(canonical, " ")).ifBlank { canonical }
    }

    private fun words(text: String): String =
        separators.replace(text.lowercase().replace("'", "").replace("\u2019", ""), " ").trim()
}

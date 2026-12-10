package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import java.net.URI

/** Shared checks for initial searches, category searches and cached results. */
object MedicalImagePolicy {
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val contextWords = Regex("""\b(?:human|anatomy|diagram|illustration|dissection|cadaveric|ct|mri|scan|histology|endoscopy|otoscopy|surgery)\b""")
    private val nonMedicalMedia = Regex("""\b(?:logo|flag|portrait|flowchart|scatter plot|forest plot|western blot|bar chart|kaplan meier|study design)\b""")
    private val licenses = Regex("""^(?:public domain(?: mark)?|pdm|cc0|(?:cc )?by(?: sa| nc(?: sa| nd)?| nd)?)(?: \d+(?: \d+)?)?$""")

    fun searchQueries(request: MedicalSearchRequest): List<String> {
        val terms = subjectTerms(request.normalizedQuery)
        return terms.take(2).flatMap { term ->
            val targeted = if (request.categoryFilter == ImageCategory.ALL) "$term human anatomy"
                else HumanMedicalFilter.buildCategoryQuery(term, request.categoryFilter)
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
        accepts(item, request.normalizedQuery, request.categoryFilter)

    fun accepts(
        item: MedicalImageItem,
        query: String,
        category: ImageCategory = ImageCategory.ALL
    ): Boolean {
        if (!isSourcePage(item) || item.sourceUrl == item.fullUrl || item.sourceUrl == item.thumbnailUrl ||
            (!isHttpsUrl(item.fullUrl) && !isHttpsUrl(item.thumbnailUrl)) ||
            item.sourceName.isBlank() || item.author.isBlank() || item.license.isBlank()
        ) return false
        if (category != ImageCategory.ALL && category !in item.categories) return false

        // Article titles apply to the whole article, not to each of its figures.
        val clinicalFigure = item.provider == ProviderId.OPEN_I_NLM || item.provider == ProviderId.EUROPE_PMC
        val figureText = words(if (clinicalFigure) item.caption else item.title + " " + item.caption)
        val evidence = figureText + " " + words(item.relevanceMetadata.orEmpty())
        if (HumanMedicalFilter.isNonHumanContent(evidence) || nonMedicalMedia.containsMatchIn(figureText)) return false
        if (!HumanMedicalFilter.hasHumanMedicalSignal(evidence) && item.categories.none { it != ImageCategory.ALL }) return false
        return subjectTerms(query).any { " $figureText ".contains(" $it ") }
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

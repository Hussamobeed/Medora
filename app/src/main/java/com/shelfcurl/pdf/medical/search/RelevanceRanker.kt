package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.model.ImageSearchMode
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ImageRankingWeights
import java.net.URI

/** Ranks definitions, images, and literature by medical relevance and metadata quality. */
object RelevanceRanker {

    fun rankDefinitions(
        defs: List<MedicalDefinition>,
        expandedQueries: List<String>
    ): List<MedicalDefinition> {
        val terms = expandedQueries.map { it.lowercase() }
        return defs.sortedByDescending { def ->
            var score = if (def.generated) 200.0 else 0.0
            val titleLower = def.title.lowercase()
            if (terms.any { it == titleLower }) score += 100.0
            else if (terms.any { titleLower.contains(it) }) score += 50.0
            if (!def.isDisambiguation) score += 20.0
            if (!def.thumbnailUrl.isNullOrBlank()) score += 5.0
            score
        }
    }

    private val clinicalCategories = setOf(
        ImageCategory.CLINICAL_PHOTO, ImageCategory.CT, ImageCategory.MRI, ImageCategory.XRAY,
        ImageCategory.ULTRASOUND, ImageCategory.HISTOLOGY, ImageCategory.ENDOSCOPY,
        ImageCategory.PATHOLOGY, ImageCategory.SURGICAL
    )
    private val credibleDomains = setOf(
        "ncbi.nlm.nih.gov", "europepmc.org", "radiopaedia.org", "teachmeanatomy.info",
        "kenhub.com", "anatomyatlases.org", "medicine.uiowa.edu", "openstax.org", "commons.wikimedia.org"
    )

    fun rankImages(
        images: List<MedicalImageItem>,
        expandedQueries: List<String>,
        mode: ImageSearchMode = ImageSearchMode.SMART,
        settings: MedicalLookupSettings = MedicalLookupSettings(),
        region: String? = null
    ): List<MedicalImageItem> {
        val terms = expandedQueries.map { it.lowercase() }
        val weights = settings.imageWeights ?: ImageRankingWeights()
        return images.map { image ->
            val text = "${image.title} ${image.caption}".lowercase()
            val categories = image.categories + WikimediaCommonsProvider.classifyFromVerifiedMetadata(image.title, image.caption, "")
            val relevance = when {
                image.relatedAnatomy != null -> .25
                terms.any { text.contains(it) } -> 1.0
                else -> .75
            }
            val educational = when {
                ImageCategory.LABELED in categories -> 1.0
                ImageCategory.DIAGRAM in categories -> .85
                ImageCategory.SCIENTIFIC in categories -> .70
                image.caption.length > 75 -> .50
                else -> .20
            }
            val host = runCatching { URI(image.sourceUrl).host?.lowercase() }.getOrNull().orEmpty()
            val source = settings.sourceCredibility?.get(host)?.coerceIn(0.0, 1.0) ?: when {
                credibleDomains.any { host == it || host.endsWith(".$it") } -> 1.0
                host.endsWith(".edu") || host.endsWith(".ac.uk") -> .80
                else -> .35
            }
            val context = if (region != null && text.contains(region.lowercase())) 1.0 else .50
            val quality = minOf(image.width, image.height).coerceIn(0, 800) / 800.0
            val clinical = categories.any { it in clinicalCategories }
            val educationCriterion = if (mode == ImageSearchMode.CLINICAL) {
                if (clinical) 1.0 else .10
            } else educational
            val score = relevance * weights.relevance + educationCriterion * weights.education +
                source * weights.source + context * weights.context + quality * weights.quality
            image.copy(categories = categories, medicalRelevance = relevance, educationalValue = educational) to score
        }.sortedWith(compareBy<Pair<MedicalImageItem, Double>> { it.first.relatedAnatomy != null }
            .thenByDescending { it.second }).map { it.first }
    }

    fun rankArticles(
        articles: List<MedicalArticleItem>,
        expandedQueries: List<String>
    ): List<MedicalArticleItem> {
        val terms = expandedQueries.map { it.lowercase() }
        return articles.map { art ->
            var score = 0.0
            val titleLower = art.title.lowercase()
            val absLower = art.abstractText.lowercase()
            if (HumanMedicalFilter.isNonHumanContent("$titleLower $absLower")) score -= 100.0
            if (terms.any { titleLower.contains(it) }) score += 50.0
            if (terms.any { absLower.contains(it) }) score += 20.0
            if (art.abstractText.isNotBlank()) score += 15.0
            if (art.isOpenAccess) score += 10.0
            if (art.year >= 2018) score += 6.0
            art.copy(relevanceScore = score)
        }.sortedByDescending { it.relevanceScore }
    }
}

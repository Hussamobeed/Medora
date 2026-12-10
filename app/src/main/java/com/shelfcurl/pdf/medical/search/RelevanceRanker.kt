package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId

/** Ranks definitions, images, and literature by medical relevance and metadata quality. */
object RelevanceRanker {

    fun rankDefinitions(
        defs: List<MedicalDefinition>,
        expandedQueries: List<String>
    ): List<MedicalDefinition> {
        val terms = expandedQueries.map { it.lowercase() }
        return defs.sortedByDescending { def ->
            var score = 0.0
            val titleLower = def.title.lowercase()
            if (terms.any { it == titleLower }) score += 100.0
            else if (terms.any { titleLower.contains(it) }) score += 50.0
            if (!def.isDisambiguation) score += 20.0
            if (!def.thumbnailUrl.isNullOrBlank()) score += 5.0
            score
        }
    }

    fun rankImages(
        images: List<MedicalImageItem>,
        expandedQueries: List<String>
    ): List<MedicalImageItem> {
        val terms = expandedQueries.map { it.lowercase() }
        return images.sortedByDescending { img ->
            var score = if (img.relatedAnatomy == null) 0.0 else -200.0
            val hay = "${img.title} ${img.caption}".lowercase()
            if (HumanMedicalFilter.isNonHumanContent(hay)) score -= 100.0
            if (HumanMedicalFilter.hasHumanMedicalSignal(hay)) score += 15.0
            if (terms.any { hay.contains(it) }) score += 40.0
            if (ImageCategory.ANATOMY in img.categories) score += 26.0
            if (ImageCategory.ENDOSCOPY in img.categories ||
                ImageCategory.CT in img.categories ||
                ImageCategory.MRI in img.categories ||
                ImageCategory.SURGICAL in img.categories ||
                ImageCategory.CADAVERIC in img.categories
            ) {
                score += 20.0
            }
            if (img.provider == ProviderId.OPEN_I_NLM) score += 18.0
            if (img.provider == ProviderId.WIKIMEDIA_COMMONS) score += 12.0
            if (img.provider == ProviderId.EUROPE_PMC) score += 10.0
            if (img.width >= 600 && img.height >= 400) score += 8.0
            if (img.license.isNotBlank() && img.author.isNotBlank()) score += 4.0
            score
        }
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

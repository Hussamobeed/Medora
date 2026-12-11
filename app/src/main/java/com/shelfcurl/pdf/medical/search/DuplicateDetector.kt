package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.RelatedTermItem

/** Removes duplicate articles, images, and related terms across independent providers. */
object DuplicateDetector {

    fun deduplicateImages(images: List<MedicalImageItem>): List<MedicalImageItem> {
        val seenUrls = HashSet<String>()
        val seenNames = HashSet<String>()
        val result = mutableListOf<MedicalImageItem>()

        for (img in images) {
            val canonicalUrl = img.fullUrl.ifBlank { img.thumbnailUrl }.substringBefore('?')
            val normalizedName = img.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (!seenUrls.add(canonicalUrl)) continue
            if (normalizedName.length > 8 && !seenNames.add("${img.sourceUrl.substringBefore('#')}|$normalizedName")) continue
            result.add(img)
        }
        return result
    }

    fun deduplicateArticles(articles: List<MedicalArticleItem>): List<MedicalArticleItem> {
        val seenKeys = HashSet<String>()
        val bestByKey = LinkedHashMap<String, MedicalArticleItem>()

        for (art in articles) {
            val doiKey = art.doi?.trim()?.lowercase()?.let { "doi:$it" }
            val pmidKey = art.pmid?.trim()?.let { "pmid:$it" }
            val titleKey = "title:" + art.title.lowercase().replace(Regex("[^a-z0-9]"), "").take(80)

            val existingKey = listOfNotNull(doiKey, pmidKey, titleKey).firstOrNull { it in seenKeys }
            if (existingKey == null) {
                val primary = doiKey ?: pmidKey ?: titleKey
                doiKey?.let { seenKeys.add(it) }
                pmidKey?.let { seenKeys.add(it) }
                seenKeys.add(titleKey)
                bestByKey[primary] = art
            } else {
                // Keep whichever entry has richer abstract / open-access metadata
                val matchKey = bestByKey.keys.firstOrNull { k ->
                    val prev = bestByKey[k] ?: return@firstOrNull false
                    (doiKey != null && prev.doi?.equals(art.doi, true) == true) ||
                        (pmidKey != null && prev.pmid == art.pmid) ||
                        ("title:" + prev.title.lowercase().replace(Regex("[^a-z0-9]"), "").take(80)) == titleKey
                }
                if (matchKey != null) {
                    val prev = bestByKey[matchKey]!!
                    if (richness(art) > richness(prev)) {
                        bestByKey[matchKey] = art
                    }
                }
            }
        }
        return bestByKey.values.toList()
    }

    fun deduplicateRelated(terms: List<RelatedTermItem>): List<RelatedTermItem> =
        terms.distinctBy { it.term.trim().lowercase() }

    private fun richness(a: MedicalArticleItem): Int {
        var score = 0
        if (a.abstractText.isNotBlank()) score += 3
        if (a.isOpenAccess) score += 2
        if (!a.doi.isNullOrBlank()) score += 1
        if (!a.pmid.isNullOrBlank()) score += 1
        if (!a.pmcid.isNullOrBlank()) score += 1
        return score
    }
}

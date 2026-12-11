package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.AbbreviationCandidate
import com.shelfcurl.pdf.medical.model.ImageSearchMode
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupResult
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.model.RelatedTermItem

/**
 * Combines progressive provider results with local lexicon synonyms,
 * duplicate removal, and medical relevance ranking.
 */
object ResultAggregator {

    fun aggregate(
        rawQuery: String,
        normalizedQuery: String,
        language: String,
        expandedQueries: List<String>,
        abbreviations: List<AbbreviationCandidate>,
        snapshots: List<ProviderSnapshot>,
        statuses: Map<ProviderId, ProviderStatus>,
        messages: Map<ProviderId, String>,
        mode: ImageSearchMode = ImageSearchMode.SMART,
        settings: MedicalLookupSettings = MedicalLookupSettings(),
        region: String? = null
    ): MedicalLookupResult {
        val defs = mutableListOf<MedicalDefinition>()
        val imgs = mutableListOf<MedicalImageItem>()
        val arts = mutableListOf<MedicalArticleItem>()
        val rels = mutableListOf<RelatedTermItem>()
        rels.addAll(MedicalQueryExpander.localRelatedTerms(normalizedQuery))

        for (snap in snapshots) {
            defs.addAll(snap.definitions)
            imgs.addAll(snap.images)
            arts.addAll(snap.articles)
            rels.addAll(snap.relatedTerms)
        }

        val rankedDefs = RelevanceRanker.rankDefinitions(defs, expandedQueries)
        val dedupedRelated = DuplicateDetector.deduplicateRelated(rels)
            .filterNot { it.term.equals(normalizedQuery, ignoreCase = true) }

        val enrichedDefs = if (rankedDefs.isNotEmpty() && dedupedRelated.isNotEmpty()) {
            val top = rankedDefs[0].copy(
                alternativeTerms = dedupedRelated.take(5).map { it.term }
            )
            listOf(top) + rankedDefs.drop(1)
        } else {
            rankedDefs
        }

        val dedupedImages = RelevanceRanker.rankImages(
            DuplicateDetector.deduplicateImages(
                imgs.filter { MedicalImagePolicy.accepts(it, normalizedQuery, mode = mode) }
                    .sortedBy { it.relatedAnatomy != null }
            ),
            expandedQueries, mode, settings, region
        )
        val dedupedArticles = RelevanceRanker.rankArticles(
            DuplicateDetector.deduplicateArticles(arts),
            expandedQueries
        )

        return MedicalLookupResult(
            rawQuery = rawQuery,
            normalizedQuery = normalizedQuery,
            language = language,
            definitions = enrichedDefs,
            images = dedupedImages,
            articles = dedupedArticles,
            relatedTerms = dedupedRelated,
            abbreviationCandidates = abbreviations,
            providerStatuses = statuses.toMap(),
            providerMessages = messages.toMap(),
            isFromCache = false,
            cachedAtMs = System.currentTimeMillis()
        )
    }
}

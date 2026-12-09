package com.shelfcurl.pdf.medical

import android.content.Context
import com.google.gson.Gson
import com.shelfcurl.pdf.medical.cache.LookupCacheEntity
import com.shelfcurl.pdf.medical.cache.MedicalLookupDatabase
import com.shelfcurl.pdf.medical.cache.SavedArticleEntity
import com.shelfcurl.pdf.medical.cache.SavedImageEntity
import com.shelfcurl.pdf.medical.cache.SavedTermEntity
import com.shelfcurl.pdf.medical.cache.SearchHistoryEntity
import com.shelfcurl.pdf.medical.model.AbbreviationCandidate
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupResult
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.model.RelatedTermItem
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.provider.EuropePmcProvider
import com.shelfcurl.pdf.medical.provider.MedicalSearchProvider
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.provider.OpenverseProvider
import com.shelfcurl.pdf.medical.provider.PubMedProvider
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.provider.WikipediaProvider
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Coordinates medical query normalization, offline Room caching, parallel provider
 * requests, and saved reference persistence.
 */
class MedicalLookupRepository(
    private val context: Context,
    private val providers: List<MedicalSearchProvider> = listOf(
        WikipediaProvider(),
        WikimediaCommonsProvider(),
        OpenverseProvider(),
        EuropePmcProvider(),
        PubMedProvider()
    )
) {

    private val gson = Gson()
    private val db = MedicalLookupDatabase.getInstance(context)
    private val dao = db.dao()
    private val settingsFile = File(context.filesDir, "medora_lookup_settings.json")
    private val cacheTtlMs = TimeUnit.DAYS.toMillis(7)

    fun getSettings(): MedicalLookupSettings {
        if (!settingsFile.exists()) return MedicalLookupSettings()
        return runCatching {
            gson.fromJson(settingsFile.readText(), MedicalLookupSettings::class.java)
        }.getOrNull() ?: MedicalLookupSettings()
    }

    fun saveSettings(settings: MedicalLookupSettings) {
        settingsFile.writeText(gson.toJson(settings))
    }

    fun lookupStream(
        rawQuery: String,
        bookId: String?,
        pageIndex: Int?,
        forceRefresh: Boolean = false
    ): Flow<MedicalLookupResult> = channelFlow {
        val settings = getSettings()
        val normalized = QueryNormalizer.normalize(rawQuery)
        if (normalized.isBlank()) {
            send(MedicalLookupResult(rawQuery = rawQuery, normalizedQuery = ""))
            return@channelFlow
        }

        val lang = settings.searchLanguage.ifBlank { "en" }
        val cacheKey = "${lang}_${normalized.lowercase()}"
        dao.upsertHistory(
            SearchHistoryEntity(
                queryKey = normalized.lowercase(),
                displayQuery = normalized,
                bookId = bookId,
                pageIndex = pageIndex,
                searchedAtMs = System.currentTimeMillis()
            )
        )

        val cached = dao.getCache(cacheKey)?.let { entity ->
            runCatching { gson.fromJson(entity.payloadJson, MedicalLookupResult::class.java) }
                .getOrNull()?.copy(isFromCache = true, cachedAtMs = entity.updatedAtMs)
        }

        val online = MedicalHttpClient.isNetworkAvailable(context)
        if (!online) {
            if (cached != null) {
                send(cached)
            } else {
                val offlineStatuses = providers.filter { settings.isProviderEnabled(it.id) }
                    .associate { it.id to ProviderStatus.UNAVAILABLE }
                send(
                    MedicalLookupResult(
                        rawQuery = rawQuery,
                        normalizedQuery = normalized,
                        language = lang,
                        providerStatuses = offlineStatuses,
                        providerMessages = offlineStatuses.mapValues { "Offline — no cached entry" }
                    )
                )
            }
            return@channelFlow
        }

        val isCacheFresh = cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < cacheTtlMs
        if (cached != null && !forceRefresh) {
            send(cached)
            if (isCacheFresh) return@channelFlow
        }

        val enabledProviders = providers.filter { settings.isProviderEnabled(it.id) }
        val statusMap = enabledProviders.associate { it.id to ProviderStatus.LOADING }.toMutableMap()
        val messageMap = mutableMapOf<ProviderId, String>()
        val snapshots = mutableMapOf<ProviderId, ProviderSnapshot>()
        val mutex = Mutex()

        send(
            MedicalLookupResult(
                rawQuery = rawQuery,
                normalizedQuery = normalized,
                language = lang,
                providerStatuses = statusMap.toMap()
            )
        )

        val request = MedicalSearchRequest(
            normalizedQuery = normalized,
            expandedQueries = listOf(normalized),
            settings = settings
        )

        coroutineScope {
            enabledProviders.map { provider ->
                async {
                    val snap = runCatching { provider.search(request) }
                        .getOrElse { err ->
                            ProviderSnapshot(
                                provider = provider.id,
                                status = ProviderStatus.ERROR,
                                message = err.message ?: "Provider error"
                            )
                        }
                    val merged = mutex.withLock {
                        snapshots[provider.id] = snap
                        statusMap[provider.id] = snap.status
                        if (snap.message.isNotBlank()) messageMap[provider.id] = snap.message
                        buildAggregatedResult(rawQuery, normalized, lang, snapshots.values.toList(), statusMap, messageMap, emptyList())
                    }
                    send(merged)
                }
            }.awaitAll()
        }

        val finalResult = buildAggregatedResult(
            rawQuery,
            normalized,
            lang,
            snapshots.values.toList(),
            statusMap,
            messageMap,
            emptyList()
        )
        cacheResultIfUseful(cacheKey, normalized, lang, finalResult, settings.cacheLimitMb)
    }

    private fun buildAggregatedResult(
        rawQuery: String,
        normalized: String,
        language: String,
        snapshots: List<ProviderSnapshot>,
        statuses: Map<ProviderId, ProviderStatus>,
        messages: Map<ProviderId, String>,
        abbreviations: List<AbbreviationCandidate>
    ): MedicalLookupResult {
        val defs = mutableListOf<MedicalDefinition>()
        val imgs = mutableListOf<MedicalImageItem>()
        val arts = mutableListOf<MedicalArticleItem>()
        val rels = mutableListOf<RelatedTermItem>()

        for (snap in snapshots) {
            defs.addAll(snap.definitions)
            imgs.addAll(snap.images)
            arts.addAll(snap.articles)
            rels.addAll(snap.relatedTerms)
        }

        return MedicalLookupResult(
            rawQuery = rawQuery,
            normalizedQuery = normalized,
            language = language,
            definitions = defs,
            images = imgs.distinctBy { it.fullUrl },
            articles = arts.distinctBy { it.doi ?: it.pmid ?: it.title.lowercase() },
            relatedTerms = rels.distinctBy { it.term.lowercase() },
            abbreviationCandidates = abbreviations,
            providerStatuses = statuses.toMap(),
            providerMessages = messages.toMap(),
            isFromCache = false,
            cachedAtMs = System.currentTimeMillis()
        )
    }

    private suspend fun cacheResultIfUseful(
        cacheKey: String,
        normalized: String,
        language: String,
        result: MedicalLookupResult,
        limitMb: Int
    ) {
        if (result.definitions.isEmpty() && result.images.isEmpty() && result.articles.isEmpty()) return
        val json = gson.toJson(result)
        val bytes = json.toByteArray(Charsets.UTF_8).size
        dao.putCache(
            LookupCacheEntity(
                cacheKey = cacheKey,
                normalizedQuery = normalized,
                language = language,
                payloadJson = json,
                updatedAtMs = System.currentTimeMillis(),
                sizeBytes = bytes
            )
        )
        val maxBytes = limitMb.coerceAtLeast(10) * 1024L * 1024L
        if (dao.totalCacheBytes() > maxBytes) {
            val oldest = dao.oldestCacheKeys(15)
            if (oldest.isNotEmpty()) dao.deleteCacheKeys(oldest)
        }
    }

    suspend fun toggleSaveTerm(
        term: String,
        definition: String,
        sourceName: String,
        sourceUrl: String,
        bookId: String?,
        pageIndex: Int?
    ): Boolean {
        val key = term.trim().lowercase()
        return if (dao.isTermSaved(key)) {
            dao.deleteSavedTerm(key)
            false
        } else {
            dao.saveTerm(
                SavedTermEntity(
                    termKey = key,
                    term = term.trim(),
                    definition = definition,
                    sourceName = sourceName,
                    sourceUrl = sourceUrl,
                    bookId = bookId,
                    pageIndex = pageIndex,
                    savedAtMs = System.currentTimeMillis()
                )
            )
            true
        }
    }

    suspend fun isTermSaved(term: String): Boolean = dao.isTermSaved(term.trim().lowercase())
    suspend fun getRecentHistory() = dao.getRecentHistory()
    suspend fun getSavedTerms() = dao.getSavedTerms()
    suspend fun getSavedImages() = dao.getSavedImages()
    suspend fun getSavedArticles() = dao.getSavedArticles()
    suspend fun saveImage(item: MedicalImageItem, term: String) = dao.saveImage(
        SavedImageEntity(
            imageId = item.id,
            term = term,
            title = item.title,
            caption = item.caption,
            thumbnailUrl = item.thumbnailUrl,
            fullUrl = item.fullUrl,
            author = item.author,
            license = item.license,
            sourceName = item.sourceName,
            sourceUrl = item.sourceUrl,
            savedAtMs = System.currentTimeMillis()
        )
    )

    suspend fun saveArticle(item: MedicalArticleItem, term: String) = dao.saveArticle(
        SavedArticleEntity(
            articleId = item.id,
            term = term,
            title = item.title,
            authors = item.authors,
            journal = item.journal,
            year = item.year,
            abstractText = item.abstractText,
            pmid = item.pmid,
            pmcid = item.pmcid,
            doi = item.doi,
            sourceUrl = item.sourceUrl,
            sourceName = item.provider.displayName,
            savedAtMs = System.currentTimeMillis()
        )
    )

    suspend fun clearCache() = dao.clearCache()
    suspend fun clearHistory() = dao.clearHistory()
}

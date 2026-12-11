package com.shelfcurl.pdf.medical

import android.content.Context
import com.google.gson.Gson
import com.shelfcurl.pdf.medical.cache.LookupCacheEntity
import com.shelfcurl.pdf.medical.cache.MedicalLookupDatabase
import com.shelfcurl.pdf.medical.cache.SavedArticleEntity
import com.shelfcurl.pdf.medical.cache.SavedImageEntity
import com.shelfcurl.pdf.medical.cache.SavedTermEntity
import com.shelfcurl.pdf.medical.cache.SearchHistoryEntity
import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupResult
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.provider.EuropePmcProvider
import com.shelfcurl.pdf.medical.provider.MedicalOntologyProvider
import com.shelfcurl.pdf.medical.provider.MedicalSearchProvider
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.provider.OpenINlmProvider
import com.shelfcurl.pdf.medical.provider.OpenverseProvider
import com.shelfcurl.pdf.medical.provider.SerperImageProvider
import com.shelfcurl.pdf.medical.model.ImageSearchMode
import com.shelfcurl.pdf.medical.search.MedicalQueryIntelligenceEngine
import com.shelfcurl.pdf.medical.provider.PubMedProvider
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.provider.WikipediaProvider
import com.shelfcurl.pdf.medical.search.DuplicateDetector
import com.shelfcurl.pdf.medical.search.MedicalQueryExpander
import com.shelfcurl.pdf.medical.search.RelevanceRanker
import com.shelfcurl.pdf.medical.search.ResultAggregator
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import kotlinx.coroutines.CancellationException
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
        SerperImageProvider(),
        WikipediaProvider(),
        OpenINlmProvider(),
        WikimediaCommonsProvider(),
        OpenverseProvider(),
        EuropePmcProvider(),
        PubMedProvider(),
        MedicalOntologyProvider()
    )
) {

    private val gson = Gson()
    private val db = MedicalLookupDatabase.getInstance(context)
    private val dao = db.dao()
    private val settingsFile = File(context.filesDir, "medora_lookup_settings.json")
    private val fallbackImageProviders = setOf(ProviderId.WIKIMEDIA_COMMONS, ProviderId.OPENVERSE, ProviderId.OPEN_I_NLM)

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
        forceRefresh: Boolean = false,
        mode: ImageSearchMode = ImageSearchMode.SMART,
        specialty: String? = null
    ): Flow<MedicalLookupResult> = channelFlow {
        val settings = getSettings()
        val interpretation = MedicalQueryIntelligenceEngine.interpret(rawQuery, mode, specialty)
        val normalized = interpretation.term
        if (normalized.isBlank()) {
            send(MedicalLookupResult(rawQuery = rawQuery, normalizedQuery = ""))
            return@channelFlow
        }

        val lang = settings.searchLanguage.ifBlank { "en" }
        val legacyKey = "${lang}_${normalized.lowercase()}"
        val cacheKey = "image-v4_${mode.name}_${settings.hashCode()}_$legacyKey"
        dao.upsertHistory(
            SearchHistoryEntity(
                queryKey = normalized.lowercase(),
                displayQuery = normalized,
                bookId = bookId,
                pageIndex = pageIndex,
                searchedAtMs = System.currentTimeMillis()
            )
        )

        val online = MedicalHttpClient.isNetworkAvailable(context)
        val cached = (dao.getCache(cacheKey) ?: if (!online && mode == ImageSearchMode.SMART) dao.getCache("image-v3_$legacyKey") ?: dao.getCache(legacyKey) else null)?.let { entity ->
            runCatching { gson.fromJson(entity.payloadJson, MedicalLookupResult::class.java) }
                .getOrNull()?.let { result ->
                    result.copy(
                        images = result.images.filter { MedicalImagePolicy.accepts(it, normalized, mode = mode) },
                        rawQuery = rawQuery,
                        isFromCache = true,
                        cachedAtMs = entity.updatedAtMs
                    )
                }
        }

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

        val isCacheFresh = cached != null && cached.images.isNotEmpty() && (System.currentTimeMillis() - cached.cachedAtMs) < TimeUnit.HOURS.toMillis(settings.imageCacheHours.coerceIn(1, 720).toLong())
        if (cached != null && !forceRefresh) {
            send(cached)
            if (isCacheFresh) return@channelFlow
        }

        val enabledProviders = providers.filter { settings.isProviderEnabled(it.id) }
        val statusMap = enabledProviders.associate { it.id to ProviderStatus.LOADING }.toMutableMap()
        val messageMap = mutableMapOf<ProviderId, String>()
        val snapshots = mutableMapOf<ProviderId, ProviderSnapshot>()
        val mutex = Mutex()

        val abbreviations = MedicalQueryExpander.disambiguateAbbreviation(normalized)
        val expandedQueries = if (mode == ImageSearchMode.EXACT) listOf(normalized) else MedicalQueryExpander.expandQueries(normalized)

        send(
            MedicalLookupResult(
                rawQuery = rawQuery,
                normalizedQuery = normalized,
                language = lang,
                abbreviationCandidates = abbreviations,
                relatedTerms = MedicalQueryExpander.localRelatedTerms(normalized),
                providerStatuses = statusMap.toMap()
            )
        )

        val request = MedicalSearchRequest(
            normalizedQuery = normalized,
            expandedQueries = expandedQueries,
            settings = settings,
            categoryFilter = MedicalImagePolicy.requestedModality(normalized),
            mode = mode, interpretation = interpretation
        )

        coroutineScope {
            val primary = enabledProviders.firstOrNull { it.id == ProviderId.SERPER }
                ?.let { provider -> async {
                    try {
                        provider.search(request)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        ProviderSnapshot(provider.id, ProviderStatus.ERROR, "Image proxy response failed")
                    }
                } }
            enabledProviders.map { provider ->
                async {
                    val snap = runCatching {
                        when {
                            provider.id == ProviderId.SERPER -> checkNotNull(primary).await()
                            provider.id in fallbackImageProviders && (primary?.await()?.images?.size ?: 0) >= 4 ->
                                ProviderSnapshot(provider.id, ProviderStatus.IDLE)
                            else -> provider.search(request)
                        }
                    }
                        .getOrElse { err ->
                            if (err is CancellationException) throw err
                            ProviderSnapshot(
                                provider = provider.id,
                                status = ProviderStatus.ERROR,
                                message = err.message ?: "Provider error"
                            )
                        }
                    mutex.withLock {
                        snapshots[provider.id] = snap
                        statusMap[provider.id] = snap.status
                        if (snap.message.isNotBlank()) messageMap[provider.id] = snap.message
                        send(ResultAggregator.aggregate(
                            rawQuery = rawQuery,
                            normalizedQuery = normalized,
                            language = lang,
                            expandedQueries = expandedQueries,
                            abbreviations = abbreviations,
                            snapshots = snapshots.values.toList(),
                            statuses = statusMap,
                            messages = messageMap, mode = mode, settings = settings, region = interpretation.region
                        ))
                    }
                }
            }.awaitAll()
        }

        val finalResult = ResultAggregator.aggregate(
            rawQuery = rawQuery,
            normalizedQuery = normalized,
            language = lang,
            expandedQueries = expandedQueries,
            abbreviations = abbreviations,
            snapshots = snapshots.values.toList(),
            statuses = statusMap,
            messages = messageMap, mode = mode, settings = settings, region = interpretation.region
        )
        cacheResultIfUseful(cacheKey, normalized, lang, finalResult, settings.cacheLimitMb)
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

    suspend fun fetchCategoryImages(
        normalizedQuery: String,
        category: ImageCategory,
        mode: ImageSearchMode = ImageSearchMode.SMART,
        pageOffset: Int = 0
    ): List<MedicalImageItem> {
        if (normalizedQuery.isBlank()) return emptyList()
        if (!MedicalHttpClient.isNetworkAvailable(context)) return emptyList()
        val settings = getSettings()
        val imageProviders = providers.filter {
            (it.id == ProviderId.SERPER || it.id == ProviderId.OPEN_I_NLM ||
                it.id == ProviderId.WIKIMEDIA_COMMONS ||
                it.id == ProviderId.OPENVERSE) &&
                settings.isProviderEnabled(it.id)
        }
        if (imageProviders.isEmpty()) return emptyList()

        val req = MedicalSearchRequest(
            normalizedQuery = normalizedQuery,
            expandedQueries = MedicalQueryExpander.expandQueries(normalizedQuery),
            settings = settings,
            categoryFilter = category,
            mode = mode,
            pageOffset = pageOffset
        )
        val collected = mutableListOf<MedicalImageItem>()
        coroutineScope {
            imageProviders.map { p ->
                async {
                    runCatching { p.search(req).images.filter { MedicalImagePolicy.accepts(it, req) } }
                        .getOrElse { error ->
                            if (error is CancellationException) throw error
                            emptyList()
                        }
                }
            }.awaitAll().forEach { collected.addAll(it) }
        }
        return RelevanceRanker.rankImages(
            DuplicateDetector.deduplicateImages(collected),
            req.expandedQueries, mode, settings
        )
    }

    suspend fun clearCache() = dao.clearCache()
    suspend fun clearHistory() = dao.clearHistory()
}

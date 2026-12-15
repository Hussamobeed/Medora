package com.shelfcurl.pdf.medical

import android.content.Context
import com.google.gson.Gson
import com.shelfcurl.pdf.medical.cache.MedicalLookupDatabase
import com.shelfcurl.pdf.medical.cache.SavedImageEntity
import com.shelfcurl.pdf.medical.cache.SavedTermEntity
import com.shelfcurl.pdf.medical.cache.SearchHistoryEntity
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupResult
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.GatewayCredentials
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.provider.MedicalSearchProvider
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.provider.MedoraAiProvider
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import java.io.File

/**
 * Coordinates query normalization, Medora AI lookup execution, search history,
 * and saved reference persistence.
 */
class MedicalLookupRepository(
    private val context: Context,
    private val providers: List<MedicalSearchProvider> = listOf(
        MedoraAiProvider(GatewayCredentials(context)::read)
    )
) {

    private val gson = Gson()
    private val db = MedicalLookupDatabase.getInstance(context)
    private val dao = db.dao()
    private val settingsFile = File(context.filesDir, "medora_lookup_settings.json")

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
        pdfContext: String? = null
    ): Flow<MedicalLookupResult> = channelFlow {
        val settings = getSettings()
        val normalized = QueryNormalizer.normalize(rawQuery)
        if (normalized.isBlank()) {
            send(MedicalLookupResult(rawQuery = rawQuery, normalizedQuery = ""))
            return@channelFlow
        }

        val lang = settings.searchLanguage.ifBlank { "en" }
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
        val enabledProviders = providers.filter { settings.isProviderEnabled(it.id) }
        if (enabledProviders.isEmpty()) {
            send(
                MedicalLookupResult(
                    rawQuery = rawQuery,
                    normalizedQuery = normalized,
                    language = lang,
                    providerStatuses = mapOf(ProviderId.MEDORA_AI to ProviderStatus.UNAVAILABLE),
                    providerMessages = mapOf(
                        ProviderId.MEDORA_AI to "Configure Medora AI in Settings for text explanations."
                    )
                )
            )
            return@channelFlow
        }

        if (!online) {
            send(
                MedicalLookupResult(
                    rawQuery = rawQuery,
                    normalizedQuery = normalized,
                    language = lang,
                    providerStatuses = enabledProviders.associate { it.id to ProviderStatus.UNAVAILABLE },
                    providerMessages = enabledProviders.associate { it.id to "Offline" }
                )
            )
            return@channelFlow
        }

        val statusMap = enabledProviders.associate { it.id to ProviderStatus.LOADING }.toMutableMap()
        val messageMap = mutableMapOf<ProviderId, String>()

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
            settings = settings,
            pdfContext = if (settings.aiIncludePdfContext) pdfContext else null
        )

        val definitions = mutableListOf<MedicalDefinition>()
        for (provider in enabledProviders) {
            val snap = runCatching { provider.search(request) }.getOrElse { err ->
                if (err is CancellationException) throw err
                ProviderSnapshot(
                    provider = provider.id,
                    status = ProviderStatus.ERROR,
                    message = err.message ?: "Provider error"
                )
            }
            statusMap[provider.id] = snap.status
            if (snap.message.isNotBlank()) messageMap[provider.id] = snap.message
            definitions.addAll(snap.definitions)
        }

        send(
            MedicalLookupResult(
                rawQuery = rawQuery,
                normalizedQuery = normalized,
                language = lang,
                definitions = definitions,
                providerStatuses = statusMap.toMap(),
                providerMessages = messageMap.toMap()
            )
        )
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

    suspend fun clearCache() = dao.clearCache()
    suspend fun clearHistory() = dao.clearHistory()
}

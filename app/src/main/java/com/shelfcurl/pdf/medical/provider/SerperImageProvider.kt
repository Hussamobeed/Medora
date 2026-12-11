package com.shelfcurl.pdf.medical.provider

import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class SerperImageProvider : MedicalSearchProvider {
    override val id = ProviderId.SERPER

    override suspend fun search(request: MedicalSearchRequest): ProviderSnapshot {
        val base = request.settings.serperProxy?.trim()?.takeIf(MedicalImagePolicy::isHttpsUrl)?.toHttpUrlOrNull()
            ?: return ProviderSnapshot(id, ProviderStatus.UNAVAILABLE, "Configure an HTTPS image proxy")
        val term = MedicalImagePolicy.searchQueries(request).firstOrNull()
            ?: return ProviderSnapshot(id, ProviderStatus.EMPTY)
        val url = base.newBuilder().addQueryParameter("q", term)
            .addQueryParameter("page", (request.pageOffset + 1).toString()).build()
        return when (val reply = MedicalHttpClient.getString(url.toString(), timeoutSeconds = 8, maxRetries = 0)) {
            is HttpFetchResult.Success -> {
                val images = parse(reply.body).filter { MedicalImagePolicy.accepts(it, request) }
                    .take(request.settings.maxResultsPerProvider.coerceIn(4, 20))
                ProviderSnapshot(id, if (images.isEmpty()) ProviderStatus.EMPTY else ProviderStatus.SUCCESS, images = images)
            }
            is HttpFetchResult.HttpError -> ProviderSnapshot(id,
                if (reply.code == 429) ProviderStatus.RATE_LIMITED else ProviderStatus.ERROR, "Proxy HTTP ${reply.code}")
            is HttpFetchResult.NetworkFailure -> ProviderSnapshot(id, ProviderStatus.UNAVAILABLE, "Image proxy unavailable")
        }
    }

    companion object {
        fun parse(body: String): List<MedicalImageItem> {
            val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return emptyList()
            val rows = root.get("images")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
            return rows.take(40).mapNotNull { row ->
                val item = row.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                fun value(key: String) = item.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val page = value("link").takeIf(MedicalImagePolicy::isHttpsUrl) ?: return@mapNotNull null
                val origin = page.toHttpUrlOrNull()?.host ?: return@mapNotNull null
                if (origin == "google.com" || origin.endsWith(".google.com") ||
                    Regex("""\.(png|jpe?g|svg|gif|webp|avif)(?:[?#]|$)""", RegexOption.IGNORE_CASE).containsMatchIn(page)) return@mapNotNull null
                val full = value("imageUrl").takeIf(MedicalImagePolicy::isHttpsUrl).orEmpty()
                val thumb = value("thumbnailUrl").takeIf(MedicalImagePolicy::isHttpsUrl) ?: full
                if (thumb.isBlank()) return@mapNotNull null
                val title = MedicalHttpClient.sanitizeHtmlText(value("title"))
                val caption = MedicalHttpClient.sanitizeHtmlText(value("description"))
                MedicalImageItem(
                    id = "serper:${(full.ifBlank { thumb }).hashCode()}",
                    title = title, caption = caption, thumbnailUrl = thumb, fullUrl = full,
                    width = value("imageWidth").toIntOrNull() ?: 0,
                    height = value("imageHeight").toIntOrNull() ?: 0,
                    author = "Creator not listed", license = "License not verified",
                    sourceName = origin, sourceUrl = page, provider = ProviderId.SERPER,
                    categories = WikimediaCommonsProvider.classifyFromVerifiedMetadata(title, caption, ""),
                    canSaveLocally = false
                )
            }
        }
    }
}

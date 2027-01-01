package com.shelfcurl.pdf.imagesearch

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Native Android Kotlin backend for Medora's medical image search WebView.
 * Serves /api/config, /api/search, and /api/proxy in-process with OkHttp, 5-minute TTL
 * LRU caching, and SSRF protection.
 *
 * Every search is medical-only (see [MedicalImageRelevance]): the selected
 * term is expanded with a modality (anatomy/endoscopy/radiology/histology/
 * surgery), abbreviation/synonym and PDF-context region, then results from
 * the direct web search (Bing, or Google via a user key) are merged with the
 * inherently-medical NIH Open-i and Wikimedia Commons sources, filtered and
 * ranked. A bare term is never sent to a general image engine.
 */
object ImageSearchBackend {

    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val CACHE_MAX_ENTRIES = 100
    internal const val PROXY_MAX_BYTES = 10 * 1024 * 1024
    private const val UPSTREAM_TIMEOUT_SECONDS = 8L

    internal const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    data class ApiResponse(
        val statusCode: Int,
        val reasonPhrase: String,
        val mimeType: String,
        val encoding: String?,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    data class ImageResult(
        val id: String,
        val thumb: String,
        val full: String,
        val width: Int,
        val height: Int,
        val alt: String,
        val source: String,
        val sourceName: String = ""
    )

    internal data class Credentials(
        val serperKey: String = "",
        val googleKey: String = "",
        val googleCx: String = "",
        val serpapiKey: String = ""
    )

    private data class CacheEntry(val value: ByteArray, val expiresAt: Long)

    private val gson = Gson()
    private val cacheLock = Any()
    private val searchCache = object : LinkedHashMap<String, CacheEntry>(CACHE_MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > CACHE_MAX_ENTRIES
    }

    private val searchClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(UPSTREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(UPSTREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(UPSTREAM_TIMEOUT_SECONDS + 2, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val medicalSourceClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val proxyClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(UPSTREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(UPSTREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(UPSTREAM_TIMEOUT_SECONDS + 2, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /**
     * First outgoing medical query for a visible term/category. Kept for the
     * external Google Images link and tests; the backend itself runs the
     * full query set from [MedicalImageRelevance.buildWebQueries].
     */
    fun buildEffectiveQuery(visibleQuery: String, categoryKey: String): String =
        MedicalImageRelevance.buildWebQueries(visibleQuery, categoryKey).firstOrNull().orEmpty()

    fun configResponse(): ApiResponse {
        val payload = mapOf(
            "providers" to mapOf(
                "serper" to false,
                "googleCse" to false,
                "serpapi" to false,
                "bing" to true,
                "openverse" to true,
                "openi" to true,
                "wikimedia" to true,
                "wikipedia" to true,
                "baidu" to true,
                "medical" to true
            )
        )
        return jsonResponse(200, "OK", payload)
    }

    fun search(
        rawQuery: String?,
        rawPage: String?,
        rawProvider: String?,
        requestHeaders: Map<String, String>,
        rawCategory: String? = null,
        rawContext: String? = null
    ): ApiResponse {
        val query = rawQuery.orEmpty().trim()
        if (query.isEmpty()) {
            return jsonResponse(400, "Bad Request", mapOf("error" to "Query is required"))
        }
        if (query.length > 200) {
            return jsonResponse(400, "Bad Request", mapOf("error" to "Query is too long"))
        }

        val page = rawPage?.toIntOrNull()?.takeIf { it >= 1 }?.coerceAtMost(20) ?: 1
        val requestedProvider = rawProvider.orEmpty().trim().lowercase().ifEmpty { "auto" }
        // The PDF excerpt is only read locally to infer modality/region;
        // it is never forwarded to an image provider.
        val context = rawContext.orEmpty().take(1200)
        val hints = MedicalImageRelevance.contextHints(query, context)
        // No category parameter = let the PDF context choose the modality;
        // an explicit "all" from the category strip is respected as-is.
        val category = if (rawCategory.isNullOrBlank()) {
            hints.category ?: "all"
        } else {
            MedicalImageRelevance.normalizeCategory(rawCategory)
        }
        val creds = extractCredentials(requestHeaders)
        val resolvedProvider = resolveProvider(requestedProvider, creds)

        val hintKey = "$category:${hints.regions.joinToString(",")}"
        val cacheKey = "$resolvedProvider:${makeCredFingerprint(resolvedProvider, creds)}:" +
            "${query.lowercase()}:$hintKey:$page"
        getCached(cacheKey)?.let { cachedBytes ->
            return ApiResponse(
                statusCode = 200,
                reasonPhrase = "OK",
                mimeType = "application/json",
                encoding = "utf-8",
                headers = mapOf("Cache-Control" to "no-store"),
                body = cachedBytes
            )
        }

        return try {
            val (usedProvider, images, debug) = searchMedical(
                term = query,
                category = category,
                context = context,
                page = page,
                requestedProvider = requestedProvider,
                resolvedProvider = resolvedProvider,
                creds = creds
            )
            val payload = linkedMapOf<String, Any>(
                "query" to query,
                "page" to page,
                "provider" to usedProvider,
                "category" to category,
                "debug" to debug,
                "hasMore" to (images.isNotEmpty() && page < 20),
                "images" to images
            )
            val resp = jsonResponse(200, "OK", payload)
            if (images.isNotEmpty()) {
                setCached(cacheKey, resp.body)
            }
            resp
        } catch (err: Exception) {
            jsonResponse(
                502,
                "Bad Gateway",
                mapOf("error" to (err.message ?: "Image search failed"))
            )
        }
    }

    /**
     * Auto mode merges the direct web engines (Bing + Baidu, or Google via a
     * user key) with NIH Open-i, Wikimedia Commons and Wikipedia article
     * images, then filters and ranks everything as one medical result set.
     * Several engines run in parallel because any one of them can be
     * unreachable from the reader's network (e.g. Wikimedia/Bing from
     * mainland China without a VPN, where Baidu still answers). If the
     * strict queries leave too little, a broadening ladder retries with
     * operator-free phrasings before giving up. An explicitly chosen
     * provider still gets the medical query expansion and filtering.
     *
     * Returns provider label, images, and per-source raw counts for the
     * empty-state diagnostic line.
     */
    private fun searchMedical(
        term: String,
        category: String,
        context: String,
        page: Int,
        requestedProvider: String,
        resolvedProvider: String,
        creds: Credentials
    ): Triple<String, List<ImageResult>, String> {
        val webQueries = MedicalImageRelevance.buildWebQueries(term, category, context)
        val simpleQueries = MedicalImageRelevance.buildSimpleQueries(term, category, context)
        val sourceQuery = MedicalImageRelevance.buildSourceQuery(term, category, context)

        if (requestedProvider != "auto") {
            when {
                resolvedProvider == "serper" && creds.serperKey.isEmpty() ->
                    throw IllegalStateException("Serper API key is missing.")
                resolvedProvider == "google-cse" &&
                    (creds.googleKey.isEmpty() || creds.googleCx.isEmpty()) ->
                    throw IllegalStateException(
                        "Google Custom Search API key and CX ID are required."
                    )
                resolvedProvider == "serpapi" && creds.serpapiKey.isEmpty() ->
                    throw IllegalStateException("SerpApi key is missing.")
            }
            val raw = mutableListOf<ImageResult>()
            val queries = when (resolvedProvider) {
                "openverse" -> listOf(sourceQuery)
                "baidu" -> simpleQueries.take(3)
                else -> webQueries.take(2) + simpleQueries.take(1)
            }
            for (q in queries) {
                raw += runCatching { runProvider(resolvedProvider, q, page, creds) }
                    .getOrDefault(emptyList())
                val filtered = MedicalImageRelevance.filterAndRank(
                    deduplicateImages(raw), term, category, context
                )
                if (filtered.size >= 12) {
                    return Triple(resolvedProvider, filtered, "$resolvedProvider ${raw.size}")
                }
            }
            val filtered = MedicalImageRelevance.filterAndRank(
                deduplicateImages(raw), term, category, context
            )
            return Triple(resolvedProvider, filtered, "$resolvedProvider ${raw.size}")
        }

        val webProvider = resolvedProvider
        val namedTasks = mutableListOf<Pair<String, Callable<List<ImageResult>>>>()
        webQueries.take(3).forEach { q ->
            namedTasks += webProvider to Callable {
                runCatching { runProvider(webProvider, q, page, creds) }
                    .getOrDefault(emptyList())
            }
        }
        if (webProvider != "baidu") {
            simpleQueries.take(2).forEach { q ->
                namedTasks += "baidu" to Callable {
                    runCatching { searchBaidu(q, page) }.getOrDefault(emptyList())
                }
            }
        }
        namedTasks += "openi" to Callable {
            runCatching { searchOpenI(sourceQuery, page) }.getOrDefault(emptyList())
        }
        namedTasks += "wikimedia" to Callable {
            runCatching { searchWikimedia(sourceQuery, page) }.getOrDefault(emptyList())
        }
        if (page == 1) {
            namedTasks += "wikipedia" to Callable {
                runCatching {
                    searchWikipedia(
                        MedicalImageRelevance.coreTerm(term, context)
                    )
                }.getOrDefault(emptyList())
            }
        }

        val counts = linkedMapOf<String, Int>()
        val raw = runNamedTasks(namedTasks, counts)
        var filtered = MedicalImageRelevance.filterAndRank(
            deduplicateImages(raw), term, category, context
        )

        if (filtered.size < 6) {
            // Broadening ladder: operator-free phrasings on both web
            // engines, plus Openverse, before showing an empty grid.
            val ladder = mutableListOf<Pair<String, Callable<List<ImageResult>>>>()
            simpleQueries.forEach { q ->
                ladder += webProvider to Callable {
                    runCatching { runProvider(webProvider, q, page, creds) }
                        .getOrDefault(emptyList())
                }
                if (webProvider != "baidu") {
                    ladder += "baidu" to Callable {
                        runCatching { searchBaidu(q, page) }.getOrDefault(emptyList())
                    }
                }
            }
            ladder += "openverse" to Callable {
                runCatching { searchOpenverse(sourceQuery, page) }
                    .getOrDefault(emptyList())
            }
            val extra = runNamedTasks(ladder, counts)
            filtered = MedicalImageRelevance.filterAndRank(
                deduplicateImages(raw + extra), term, category, context
            )
        }

        val debug = counts.entries.joinToString(" · ") { (name, n) -> "$name $n" }
        return Triple("medical", filtered, debug)
    }

    private fun runNamedTasks(
        namedTasks: List<Pair<String, Callable<List<ImageResult>>>>,
        counts: MutableMap<String, Int>
    ): List<ImageResult> {
        if (namedTasks.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(namedTasks.size)
        try {
            val futures = pool.invokeAll(
                namedTasks.map { it.second },
                UPSTREAM_TIMEOUT_SECONDS + 1,
                TimeUnit.SECONDS
            )
            val out = mutableListOf<ImageResult>()
            futures.forEachIndexed { idx, future ->
                val items = runCatching {
                    if (future.isCancelled) emptyList() else future.get()
                }.getOrDefault(emptyList<ImageResult>())
                val name = namedTasks[idx].first
                counts[name] = (counts[name] ?: 0) + items.size
                out += items
            }
            return out
        } finally {
            pool.shutdownNow()
        }
    }

    fun proxyImage(targetUrl: String?, download: Boolean): ApiResponse {
        val target = targetUrl.orEmpty().trim()
        if (target.isEmpty()) {
            return jsonResponse(400, "Bad Request", mapOf("error" to "Missing url parameter"))
        }

        val upstream = try {
            fetchSafeImage(target, redirectsLeft = 3)
        } catch (err: ProxyException) {
            return jsonResponse(err.statusCode, reasonFor(err.statusCode), mapOf("error" to (err.message ?: "Proxy error")))
        } catch (err: Exception) {
            return jsonResponse(502, "Bad Gateway", mapOf("error" to (err.message ?: "Proxy error")))
        }

        return upstream.use { resp ->
            if (!resp.isSuccessful) {
                return@use jsonResponse(502, "Bad Gateway", mapOf("error" to "Upstream returned ${resp.code}"))
            }

            val contentType = (resp.header("Content-Type") ?: "").lowercase()
            if (!contentType.startsWith("image/")) {
                return@use jsonResponse(415, "Unsupported Media Type", mapOf("error" to "Target did not return an image"))
            }

            val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: 0L
            if (contentLength > PROXY_MAX_BYTES) {
                return@use jsonResponse(413, "Payload Too Large", mapOf("error" to "Image exceeds 10 MB limit"))
            }

            val bodyStream = resp.body?.byteStream()
                ?: return@use jsonResponse(502, "Bad Gateway", mapOf("error" to "Empty image body"))

            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            try {
                while (true) {
                    val read = bodyStream.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > PROXY_MAX_BYTES) {
                        return@use jsonResponse(413, "Payload Too Large", mapOf("error" to "Image exceeds 10 MB limit"))
                    }
                    out.write(buf, 0, read)
                }
            } catch (_: Exception) {
                return@use jsonResponse(502, "Bad Gateway", mapOf("error" to "Failed reading image stream"))
            }

            val bytes = out.toByteArray()
            val cleanMime = contentType.substringBefore(';').ifBlank { "image/jpeg" }
            val headers = linkedMapOf(
                "Cache-Control" to "public, max-age=3600",
                "X-Content-Type-Options" to "nosniff"
            )
            if (download) {
                headers["Content-Disposition"] = "attachment; filename=\"image\""
            }
            ApiResponse(
                statusCode = 200,
                reasonPhrase = "OK",
                mimeType = cleanMime,
                encoding = null,
                headers = headers,
                body = bytes
            )
        }
    }

    internal fun extractCredentials(headers: Map<String, String>): Credentials {
        fun hdr(name: String): String =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.trim().orEmpty()
        return Credentials(
            serperKey = hdr("x-serper-key"),
            googleKey = hdr("x-google-key"),
            googleCx = hdr("x-google-cx"),
            serpapiKey = hdr("x-serpapi-key")
        )
    }

    internal fun resolveProvider(requested: String, creds: Credentials): String {
        val valid = setOf("auto", "serper", "google-cse", "serpapi", "bing", "baidu", "openverse")
        val mode = if (requested in valid) requested else "auto"
        if (mode != "auto") return mode
        if (creds.serperKey.isNotEmpty()) return "serper"
        if (creds.googleKey.isNotEmpty() && creds.googleCx.isNotEmpty()) return "google-cse"
        if (creds.serpapiKey.isNotEmpty()) return "serpapi"
        return "bing"
    }

    private fun makeCredFingerprint(provider: String, creds: Credentials): String {
        val raw = when (provider) {
            "serper" -> creds.serperKey
            "google-cse" -> "${creds.googleKey}:${creds.googleCx}"
            "serpapi" -> creds.serpapiKey
            else -> ""
        }
        if (raw.isEmpty()) return "public"
        return sha1Hex(raw).take(10)
    }

    private fun runProvider(provider: String, query: String, page: Int, creds: Credentials): List<ImageResult> {
        return when (provider) {
            "serper" -> {
                if (creds.serperKey.isEmpty()) throw IllegalStateException("Serper API key is missing.")
                searchSerper(query, page, creds.serperKey)
            }
            "google-cse" -> {
                if (creds.googleKey.isEmpty() || creds.googleCx.isEmpty()) {
                    throw IllegalStateException("Google Custom Search API key and CX ID are required.")
                }
                searchGoogleCse(query, page, creds.googleKey, creds.googleCx)
            }
            "serpapi" -> {
                if (creds.serpapiKey.isEmpty()) throw IllegalStateException("SerpApi key is missing.")
                searchSerpApi(query, page, creds.serpapiKey)
            }
            "openverse" -> searchOpenverse(query, page)
            "baidu" -> searchBaidu(query, page)
            else -> searchBing(query, page)
        }
    }

    private fun searchSerper(query: String, page: Int, apiKey: String): List<ImageResult> {
        val bodyJson = gson.toJson(mapOf("q" to query, "num" to 30, "page" to page))
        val req = Request.Builder()
            .url("https://google.serper.dev/images")
            .header("X-API-KEY", apiKey)
            .header("Content-Type", "application/json")
            .post(bodyJson.toRequestBody("application/json".toMediaType()))
            .build()
        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Serper API error (${res.code})")
            return parseSerperJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseSerperJson(json: String, query: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return emptyList()
        val list = root.getAsJsonArray("images") ?: return emptyList()
        val out = mutableListOf<ImageResult>()
        list.forEachIndexed { idx, el ->
            val item = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEachIndexed
            val normalized = normalizeImageItem(
                thumbRaw = item.str("thumbnailUrl").ifBlank { item.str("imageUrl") },
                fullRaw = item.str("imageUrl").ifBlank { item.str("thumbnailUrl") },
                widthRaw = item.intOrZero("imageWidth").takeIf { it > 0 } ?: item.intOrZero("thumbnailWidth"),
                heightRaw = item.intOrZero("imageHeight").takeIf { it > 0 } ?: item.intOrZero("thumbnailHeight"),
                altRaw = item.str("title"),
                sourceRaw = item.str("link"),
                idRaw = null,
                fallbackAlt = query,
                index = idx
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    private fun searchGoogleCse(query: String, page: Int, apiKey: String, cx: String): List<ImageResult> {
        val start = (page - 1) * 10 + 1
        if (start > 91) return emptyList()
        val url = "https://www.googleapis.com/customsearch/v1?searchType=image&num=10" +
            "&start=$start" +
            "&q=${encode(query)}" +
            "&key=${encode(apiKey)}" +
            "&cx=${encode(cx)}"
        val req = Request.Builder().url(url).get().build()
        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Google Custom Search error (${res.code})")
            return parseGoogleCseJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseGoogleCseJson(json: String, query: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return emptyList()
        val items = root.getAsJsonArray("items") ?: return emptyList()
        val out = mutableListOf<ImageResult>()
        items.forEachIndexed { idx, el ->
            val item = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEachIndexed
            val imgObj = item.get("image")?.takeIf { it.isJsonObject }?.asJsonObject
            val link = item.str("link")
            val normalized = normalizeImageItem(
                thumbRaw = imgObj?.str("thumbnailLink")?.ifBlank { link } ?: link,
                fullRaw = link,
                widthRaw = imgObj?.intOrZero("width")?.takeIf { it > 0 } ?: (imgObj?.intOrZero("thumbnailWidth") ?: 0),
                heightRaw = imgObj?.intOrZero("height")?.takeIf { it > 0 } ?: (imgObj?.intOrZero("thumbnailHeight") ?: 0),
                altRaw = item.str("title"),
                sourceRaw = imgObj?.str("contextLink").orEmpty(),
                idRaw = null,
                fallbackAlt = query,
                index = idx
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    private fun searchSerpApi(query: String, page: Int, apiKey: String): List<ImageResult> {
        val url = "https://serpapi.com/search.json?engine=google_images" +
            "&q=${encode(query)}" +
            "&ijn=${page - 1}" +
            "&api_key=${encode(apiKey)}"
        val req = Request.Builder().url(url).get().build()
        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("SerpApi error (${res.code})")
            return parseSerpApiJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseSerpApiJson(json: String, query: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return emptyList()
        val list = root.getAsJsonArray("images_results") ?: return emptyList()
        val out = mutableListOf<ImageResult>()
        list.forEachIndexed { idx, el ->
            val item = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEachIndexed
            val normalized = normalizeImageItem(
                thumbRaw = item.str("thumbnail").ifBlank { item.str("original") },
                fullRaw = item.str("original").ifBlank { item.str("thumbnail") },
                widthRaw = item.intOrZero("original_width"),
                heightRaw = item.intOrZero("original_height"),
                altRaw = item.str("title"),
                sourceRaw = item.str("link"),
                idRaw = null,
                fallbackAlt = query,
                index = idx
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    private fun searchBing(query: String, page: Int): List<ImageResult> {
        val first = (page - 1) * 35 + 1
        // www.bing.com redirects mainland-China traffic to cn.bing.com,
        // whose async markup can differ; try both hosts.
        val urls = listOf(
            "https://www.bing.com/images/async?q=${encode(query)}&first=$first&count=35&mmasync=1",
            "https://cn.bing.com/images/async?q=${encode(query)}&first=$first&count=35&mmasync=1"
        )
        var lastError: Exception? = null
        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", DESKTOP_USER_AGENT)
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .get()
                    .build()
                val items = searchClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        throw IllegalStateException("Bing image search error (${res.code})")
                    }
                    parseBingHtml(res.body?.string().orEmpty(), query)
                }
                if (items.isNotEmpty()) return items
            } catch (err: Exception) {
                lastError = err
            }
        }
        if (lastError != null) throw lastError
        return emptyList()
    }

    internal fun parseBingHtml(html: String, query: String): List<ImageResult> {
        val tagRegex = Regex("""<a\b[^>]*class="[^"]*\biusc\b[^"]*"[^>]*>""", RegexOption.IGNORE_CASE)
        val mRegex = Regex("""\bm="([^"]+)"""", RegexOption.IGNORE_CASE)
        val styleRegex = Regex("""\bstyle="([^"]+)"""", RegexOption.IGNORE_CASE)
        val widthRegex = Regex("""width\s*:\s*(\d+)px""", RegexOption.IGNORE_CASE)
        val heightRegex = Regex("""height\s*:\s*(\d+)px""", RegexOption.IGNORE_CASE)

        val items = mutableListOf<ImageResult>()
        var idx = 0
        for (match in tagRegex.findAll(html)) {
            val tag = match.value
            val mAttr = mRegex.find(tag)?.groupValues?.getOrNull(1) ?: continue
            val meta = runCatching {
                JsonParser.parseString(decodeHtmlEntities(mAttr)).asJsonObject
            }.getOrNull() ?: continue

            var width = 400
            var height = 300
            val styleAttr = styleRegex.find(tag)?.groupValues?.getOrNull(1)
            if (styleAttr != null) {
                val wMatch = widthRegex.find(styleAttr)?.groupValues?.getOrNull(1)?.toIntOrNull()
                val hMatch = heightRegex.find(styleAttr)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (wMatch != null && hMatch != null) {
                    width = wMatch.coerceAtLeast(1)
                    height = hMatch.coerceAtLeast(1)
                }
            }

            val normalized = normalizeImageItem(
                thumbRaw = meta.str("turl").ifBlank { meta.str("murl") },
                fullRaw = meta.str("murl").ifBlank { meta.str("turl") },
                widthRaw = width,
                heightRaw = height,
                altRaw = meta.str("t").ifBlank { meta.str("desc") },
                sourceRaw = meta.str("purl"),
                idRaw = meta.str("cid").ifBlank { null },
                fallbackAlt = query,
                index = idx++
            )
            if (normalized != null) items += normalized
        }
        if (items.isEmpty()) {
            // Markup variant without iusc anchors (Bing CN): pull the
            // embedded murl/turl/title fields directly.
            fun fieldRegex(name: String) =
                Regex("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"")
            val murlRegex = fieldRegex("murl")
            val turlRegex = fieldRegex("turl")
            val titleRegex = fieldRegex("t")
            val purlRegex = fieldRegex("purl")
            val murls = murlRegex.findAll(html).map { it.groupValues[1] }.toList()
            val turls = turlRegex.findAll(html).map { it.groupValues[1] }.toList()
            val titles = titleRegex.findAll(html).map { it.groupValues[1] }.toList()
            val purls = purlRegex.findAll(html).map { it.groupValues[1] }.toList()
            murls.forEachIndexed { i, murl ->
                val normalized = normalizeImageItem(
                    thumbRaw = decodeHtmlEntities(turls.getOrNull(i).orEmpty())
                        .replace("\\/", "/"),
                    fullRaw = decodeHtmlEntities(murl).replace("\\/", "/"),
                    widthRaw = 400,
                    heightRaw = 300,
                    altRaw = decodeHtmlEntities(titles.getOrNull(i).orEmpty()),
                    sourceRaw = decodeHtmlEntities(purls.getOrNull(i).orEmpty())
                        .replace("\\/", "/"),
                    idRaw = null,
                    fallbackAlt = query,
                    index = i
                )
                if (normalized != null) items += normalized
            }
        }
        return deduplicateImages(items)
    }

    /**
     * Baidu Images: the direct engine that still answers from mainland
     * China without a VPN. Same medical query expansion and filtering as
     * every other engine; queries arrive operator-free via
     * [MedicalImageRelevance.buildSimpleQueries].
     */
    private fun searchBaidu(query: String, page: Int): List<ImageResult> {
        val rn = 30
        val pn = (page - 1) * rn
        val encoded = encode(query)
        val url = "https://image.baidu.com/search/acjson?tn=resultjson_com&ipn=rj" +
            "&ct=201326592&fp=result&queryWord=$encoded&cl=2&lm=-1&ie=utf-8&oe=utf-8" +
            "&st=-1&ic=0&word=$encoded&face=0&istype=2&nc=1&pn=$pn&rn=$rn"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Referer", "https://image.baidu.com/")
            .get()
            .build()
        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Baidu image search error (${res.code})")
            return parseBaiduJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseBaiduJson(json: String, query: String): List<ImageResult> {
        // Baidu's encoder emits invalid \' escapes; Gson rejects them.
        val cleaned = json.replace("\\'", "'")
        val root = runCatching { JsonParser.parseString(cleaned).asJsonObject }.getOrNull()
            ?: return emptyList()
        val list = root.getAsJsonArray("data") ?: return emptyList()
        val out = mutableListOf<ImageResult>()
        list.forEachIndexed { idx, el ->
            val item = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEachIndexed
            val replace = item.getAsJsonArray("replaceUrl")
                ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            val full = replace?.str("ObjURL").orEmpty()
                .ifBlank { item.str("objURL") }
                .replace("\\/", "/")
            val source = replace?.str("FromURL").orEmpty()
                .ifBlank { item.str("fromURL") }
                .replace("\\/", "/")
            val title = stripHtml(
                item.str("fromPageTitleEnc").ifBlank { item.str("fromPageTitle") }
            )
            val normalized = normalizeImageItem(
                thumbRaw = item.str("thumbURL").replace("\\/", "/"),
                fullRaw = full,
                widthRaw = item.intOrZero("width"),
                heightRaw = item.intOrZero("height"),
                altRaw = title,
                sourceRaw = source,
                idRaw = null,
                fallbackAlt = query,
                index = idx,
                sourceNameRaw = item.str("fromURLHost")
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    private fun searchOpenverse(query: String, page: Int): List<ImageResult> {
        val url = "https://api.openverse.org/v1/images/?q=${encode(query)}&page=$page&page_size=30"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .get()
            .build()
        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Openverse API error (${res.code})")
            return parseOpenverseJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseOpenverseJson(json: String, query: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return emptyList()
        val list = root.getAsJsonArray("results") ?: return emptyList()
        val out = mutableListOf<ImageResult>()
        list.forEachIndexed { idx, el ->
            val item = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEachIndexed
            val normalized = normalizeImageItem(
                thumbRaw = item.str("thumbnail").ifBlank { item.str("url") },
                fullRaw = item.str("url"),
                widthRaw = item.intOrZero("width"),
                heightRaw = item.intOrZero("height"),
                altRaw = item.str("title"),
                sourceRaw = item.str("foreign_landing_url"),
                idRaw = item.str("id").ifBlank { null },
                fallbackAlt = query,
                index = idx
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    // ------------------------------------------------- medical-only sources

    /** NIH/NLM Open-i: human biomedical figures (endoscopy, CT, MRI, histology, surgery) from PMC. */
    private fun searchOpenI(query: String, page: Int): List<ImageResult> {
        val count = 24
        val start = (page - 1) * count + 1
        val url = "https://openi.nlm.nih.gov/api/search?query=${encode(query)}" +
            "&m=$start&n=${start + count - 1}&coll=pmc"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        medicalSourceClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("NIH Open-i error (${res.code})")
            return parseOpenIJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseOpenIJson(json: String, query: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
            ?: return emptyList()
        val list = root.getAsJsonArray("list") ?: return emptyList()
        val animalMesh = setOf(
            "animals", "rats", "mice", "dogs", "cats", "swine", "rabbits",
            "horses", "cattle", "sheep", "zebrafish", "guinea pigs", "hamsters",
            "chickens", "frogs", "monkeys", "macaca", "chinchilla", "gerbils"
        )
        val out = mutableListOf<ImageResult>()
        list.forEachIndexed { idx, el ->
            val item = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEachIndexed
            val mesh = item.get("MeSH")?.takeIf { it.isJsonObject }?.asJsonObject
            val meshTags = listOf("major", "minor").flatMap { key ->
                mesh?.getAsJsonArray(key)?.mapNotNull {
                    it.takeIf { v -> v.isJsonPrimitive }?.asString
                }.orEmpty()
            }
            val meshLower = meshTags.map { it.lowercase() }
            val hasHumans = meshLower.any { it.contains("human") }
            val hasAnimals = meshLower.any { tag -> animalMesh.any { tag.contains(it) } }
            if (hasAnimals && !hasHumans) return@forEachIndexed

            val imageObj = item.get("image")?.takeIf { it.isJsonObject }?.asJsonObject
            val caption = stripHtml(imageObj?.str("caption").orEmpty())
            val title = stripHtml(item.str("title"))
            val alt = caption.ifBlank { title }.ifBlank { query }
            val pmcid = Regex("PMC\\d+").find(
                item.str("getArticleFigures") + " " + item.str("imgLarge")
            )?.value
            val source = if (pmcid != null) {
                "https://pmc.ncbi.nlm.nih.gov/articles/$pmcid/"
            } else {
                resolveOpenIUrl(item.str("detailedQueryURL"))
            }
            val normalized = normalizeImageItem(
                thumbRaw = resolveOpenIUrl(
                    item.str("imgThumbLarge").ifBlank { item.str("imgGrid150") }
                ),
                fullRaw = resolveOpenIUrl(item.str("imgLarge")),
                widthRaw = 640,
                heightRaw = 480,
                altRaw = alt,
                sourceRaw = source,
                idRaw = null,
                fallbackAlt = query,
                index = idx,
                sourceNameRaw = "NIH Open-i"
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    private fun resolveOpenIUrl(pathOrUrl: String): String {
        if (pathOrUrl.isBlank()) return ""
        return runCatching {
            URI("https://openi.nlm.nih.gov").resolve(pathOrUrl).toString()
        }.getOrDefault("")
    }

    /** Wikimedia Commons: openly licensed anatomy / radiology / histology media. */
    private fun searchWikimedia(query: String, page: Int): List<ImageResult> {
        val limit = 24
        val offset = (page - 1) * limit
        val url = "https://commons.wikimedia.org/w/api.php?action=query" +
            "&generator=search&gsrnamespace=6" +
            "&gsrsearch=${encode("$query filetype:bitmap")}&gsrlimit=$limit&gsroffset=$offset" +
            "&prop=imageinfo&iiprop=url|size|mime|extmetadata&iiurlwidth=720&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Medora/1.0 (personal medical PDF reader)")
            .header("Accept", "application/json")
            .get()
            .build()
        medicalSourceClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Wikimedia Commons error (${res.code})")
            return parseWikimediaJson(res.body?.string().orEmpty(), query)
        }
    }

    internal fun parseWikimediaJson(json: String, query: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
            ?: return emptyList()
        val pages = root.get("query")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("pages")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return emptyList()
        val displayMime = setOf(
            "image/jpeg", "image/png", "image/gif", "image/webp",
            "image/svg+xml", "image/avif"
        )
        val out = mutableListOf<ImageResult>()
        var idx = 0
        for ((pageId, el) in pages.entrySet()) {
            val pageObj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val info = pageObj.getAsJsonArray("imageinfo")
                ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            if (info.str("mime").lowercase() !in displayMime) continue
            val ext = info.get("extmetadata")?.takeIf { it.isJsonObject }?.asJsonObject
            fun meta(key: String): String = stripHtml(
                ext?.get(key)?.takeIf { it.isJsonObject }?.asJsonObject?.str("value").orEmpty()
            )
            val fileTitle = pageObj.str("title").removePrefix("File:")
                .substringBeforeLast('.').replace('_', ' ')
            val alt = listOf(meta("ObjectName"), fileTitle, meta("ImageDescription"))
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(". ")
                .ifBlank { query }
            val normalized = normalizeImageItem(
                thumbRaw = info.str("thumburl").ifBlank { info.str("url") },
                fullRaw = info.str("url"),
                widthRaw = info.intOrZero("width"),
                heightRaw = info.intOrZero("height"),
                altRaw = alt,
                sourceRaw = info.str("descriptionurl")
                    .ifBlank { "https://commons.wikimedia.org/?curid=$pageId" },
                idRaw = "commons_$pageId",
                fallbackAlt = query,
                index = idx++,
                sourceNameRaw = "Wikimedia Commons"
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    /** Wikipedia article lead images for the exact term. */
    private fun searchWikipedia(term: String): List<ImageResult> {
        if (term.isBlank()) return emptyList()
        val url = "https://en.wikipedia.org/w/api.php?action=query" +
            "&generator=search&gsrsearch=${encode(term)}&gsrlimit=4" +
            "&prop=pageimages&piprop=original|thumbnail&pithumbsize=720&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Medora/1.0 (personal medical PDF reader)")
            .header("Accept", "application/json")
            .get()
            .build()
        medicalSourceClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Wikipedia error (${res.code})")
            return parseWikipediaJson(res.body?.string().orEmpty(), term)
        }
    }

    internal fun parseWikipediaJson(json: String, term: String): List<ImageResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
            ?: return emptyList()
        val pages = root.get("query")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("pages")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return emptyList()
        val out = mutableListOf<ImageResult>()
        var idx = 0
        for ((pageId, el) in pages.entrySet()) {
            val pageObj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val original = pageObj.get("original")?.takeIf { it.isJsonObject }?.asJsonObject
            val thumbnail = pageObj.get("thumbnail")?.takeIf { it.isJsonObject }?.asJsonObject
            val full = original?.str("source").orEmpty()
            if (full.isBlank()) continue
            val title = pageObj.str("title")
            val normalized = normalizeImageItem(
                thumbRaw = thumbnail?.str("source").orEmpty().ifBlank { full },
                fullRaw = full,
                widthRaw = original?.intOrZero("width") ?: 0,
                heightRaw = original?.intOrZero("height") ?: 0,
                altRaw = title,
                sourceRaw = "https://en.wikipedia.org/?curid=$pageId",
                idRaw = "wikipedia_$pageId",
                fallbackAlt = term,
                index = idx++,
                sourceNameRaw = "Wikipedia"
            )
            if (normalized != null) out += normalized
        }
        return deduplicateImages(out)
    }

    internal fun stripHtml(text: String): String =
        decodeHtmlEntities(text.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ")
            .trim()

    internal fun decodeHtmlEntities(str: String): String {
        if (str.isEmpty()) return ""
        return str
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&#x27;", "'", ignoreCase = true)
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    internal fun isValidHttpUrl(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val parsed = value.trim().toHttpUrlOrNull() ?: return false
        return parsed.scheme == "http" || parsed.scheme == "https"
    }

    private fun normalizeImageItem(
        thumbRaw: String,
        fullRaw: String,
        widthRaw: Int,
        heightRaw: Int,
        altRaw: String,
        sourceRaw: String,
        idRaw: String?,
        fallbackAlt: String,
        index: Int,
        sourceNameRaw: String = ""
    ): ImageResult? {
        val thumb = when {
            isValidHttpUrl(thumbRaw) -> thumbRaw.trim()
            isValidHttpUrl(fullRaw) -> fullRaw.trim()
            else -> return null
        }
        val full = if (isValidHttpUrl(fullRaw)) fullRaw.trim() else thumb
        val width = if (widthRaw > 0) widthRaw else 400
        val height = if (heightRaw > 0) heightRaw else 300
        val alt = altRaw.trim().ifEmpty { fallbackAlt }
        val source = if (isValidHttpUrl(sourceRaw)) sourceRaw.trim() else ""
        val id = idRaw?.takeIf { it.isNotBlank() } ?: "${sha1Hex(full).take(12)}-$index"
        val sourceName = sourceNameRaw.trim().ifBlank {
            MedicalImageRelevance.hostOf(source).ifBlank { MedicalImageRelevance.hostOf(full) }
        }
        return ImageResult(
            id = id, thumb = thumb, full = full, width = width, height = height,
            alt = alt, source = source, sourceName = sourceName
        )
    }

    private fun deduplicateImages(items: List<ImageResult>): List<ImageResult> {
        val seen = HashSet<String>(items.size)
        val out = mutableListOf<ImageResult>()
        for (item in items) {
            if (seen.add(item.full)) out += item
        }
        return out
    }

    internal fun isBlockedIPv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return true
        val nums = parts.map { it.toIntOrNull() ?: return true }
        if (nums.any { it !in 0..255 }) return true
        val a = nums[0]
        val b = nums[1]
        if (a == 0) return true
        if (a == 10) return true
        if (a == 127) return true
        if (a == 169 && b == 254) return true
        if (a == 172 && b in 16..31) return true
        if (a == 192 && b == 168) return true
        if (a == 100 && b in 64..127) return true
        if (a >= 224) return true
        return false
    }

    internal fun isBlockedIp(ip: String): Boolean {
        val clean = ip.trim().substringBefore('%').lowercase()
        if (clean.isEmpty()) return true
        if (':' !in clean) {
            return isBlockedIPv4(clean)
        }
        if (clean == "::" || clean == "::1" || clean == "0:0:0:0:0:0:0:1" || clean == "0:0:0:0:0:0:0:0") {
            return true
        }
        if (clean.startsWith("::ffff:")) {
            val v4 = clean.removePrefix("::ffff:")
            return isBlockedIPv4(v4)
        }
        if (clean.startsWith("fc") || clean.startsWith("fd")) return true
        if (clean.startsWith("fe8") || clean.startsWith("fe9") || clean.startsWith("fea") || clean.startsWith("feb")) {
            return true
        }
        if (clean.startsWith("ff")) return true
        return false
    }

    internal fun isBlockedInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        if (addr is Inet4Address) {
            return isBlockedIPv4(addr.hostAddress.orEmpty())
        }
        if (addr is Inet6Address) {
            return isBlockedIp(addr.hostAddress.orEmpty())
        }
        return true
    }

    internal fun assertSafeUrl(
        targetUrl: String,
        dnsResolver: (String) -> Array<InetAddress> = { host -> InetAddress.getAllByName(host) }
    ): URI {
        val parsed = runCatching { URI(targetUrl) }.getOrNull()
            ?: throw ProxyException(400, "Invalid URL")
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            throw ProxyException(400, "Unsupported URL protocol")
        }
        val hostname = (parsed.host ?: "").removePrefix("[").removeSuffix("]").lowercase()
        if (hostname.isEmpty() || hostname == "localhost" || hostname.endsWith(".localhost") || hostname.endsWith(".local")) {
            throw ProxyException(403, "Blocked target host")
        }
        if (isLiteralIp(hostname)) {
            if (isBlockedIp(hostname)) {
                throw ProxyException(403, "Blocked IP address")
            }
            return parsed
        }
        val addresses = runCatching { dnsResolver(hostname) }.getOrNull()
            ?: throw ProxyException(502, "Could not resolve host")
        if (addresses.isEmpty() || addresses.any { isBlockedInetAddress(it) }) {
            throw ProxyException(403, "Blocked resolved IP address")
        }
        return parsed
    }

    private fun isLiteralIp(host: String): Boolean {
        if (':' in host) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    private fun fetchSafeImage(targetUrl: String, redirectsLeft: Int): okhttp3.Response {
        val currentUri = assertSafeUrl(targetUrl)
        val req = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .get()
            .build()
        val response = proxyClient.newCall(req).execute()
        if (response.code in 300..399) {
            val location = response.header("Location")
            response.close()
            if (!location.isNullOrBlank() && redirectsLeft > 0) {
                val resolved = currentUri.resolve(location).toString()
                return fetchSafeImage(resolved, redirectsLeft - 1)
            }
            throw ProxyException(502, "Too many redirects")
        }
        return response
    }

    private fun getCached(key: String): ByteArray? = synchronized(cacheLock) {
        val entry = searchCache[key] ?: return@synchronized null
        if (System.currentTimeMillis() > entry.expiresAt) {
            searchCache.remove(key)
            return@synchronized null
        }
        entry.value
    }

    private fun setCached(key: String, bytes: ByteArray) = synchronized(cacheLock) {
        searchCache[key] = CacheEntry(bytes, System.currentTimeMillis() + CACHE_TTL_MS)
    }

    private fun jsonResponse(code: Int, reason: String, payload: Any): ApiResponse {
        val bytes = gson.toJson(payload).toByteArray(Charsets.UTF_8)
        return ApiResponse(
            statusCode = code,
            reasonPhrase = reason,
            mimeType = "application/json",
            encoding = "utf-8",
            headers = mapOf("Cache-Control" to "no-store"),
            body = bytes
        )
    }

    private fun reasonFor(code: Int): String = when (code) {
        400 -> "Bad Request"
        403 -> "Forbidden"
        413 -> "Payload Too Large"
        415 -> "Unsupported Media Type"
        else -> "Bad Gateway"
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun sha1Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()

    private fun JsonObject.intOrZero(key: String): Int =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0

    internal class ProxyException(val statusCode: Int, message: String) : RuntimeException(message)
}

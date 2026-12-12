package com.shelfcurl.pdf.medical.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.shelfcurl.pdf.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Document
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.TimeUnit
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

sealed class HttpFetchResult {
    data class Success(val body: String) : HttpFetchResult()
    data class HttpError(val code: Int, val message: String) : HttpFetchResult()
    data class NetworkFailure(val message: String, val isTimeout: Boolean = false) : HttpFetchResult()
}

/**
 * Secure HTTPS-only HTTP client and XXE-safe XML/HTML utilities for medical API providers.
 */
object MedicalHttpClient {

    val userAgent: String by lazy {
        "MedoraSmartMedicalReader/${BuildConfig.VERSION_NAME} (Android; https://github.com/Hussamobeed/Medora)"
    }

    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }

    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    suspend fun getString(
        url: String,
        timeoutSeconds: Long = 12L,
        maxRetries: Int = 1,
        acceptHeader: String = "application/json"
    ): HttpFetchResult = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://", ignoreCase = true)) {
            return@withContext HttpFetchResult.NetworkFailure("Only HTTPS endpoints are permitted")
        }

        val client = sharedClient.newBuilder()
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .build()

        var backoffMs = 450L
        for (attempt in 0..maxRetries) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", userAgent)
                    .header("Accept", acceptHeader)
                    .get()
                    .build()

                when (val result = fetch(client.newCall(request))) {
                    is HttpFetchResult.Success -> return@withContext result
                    is HttpFetchResult.HttpError -> {
                        if (result.code !in 500..599 || attempt >= maxRetries) return@withContext result
                    }
                    is HttpFetchResult.NetworkFailure -> return@withContext result
                }
            } catch (e: IOException) {
                val isTimeout = e is java.net.SocketTimeoutException
                if (attempt >= maxRetries) {
                    return@withContext HttpFetchResult.NetworkFailure(
                        e.message ?: "Network error",
                        isTimeout = isTimeout
                    )
                }
            }
            delay(backoffMs)
            backoffMs *= 2
        }
        HttpFetchResult.NetworkFailure("Request exhausted retries")
    }

    suspend fun postGateway(url: String, token: String, json: String): HttpFetchResult {
        val client = sharedClient.newBuilder()
            .followRedirects(false)
            .readTimeout(40, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            fetch(client.newCall(request))
        } catch (e: IOException) {
            HttpFetchResult.NetworkFailure("Unable to reach Medora AI", e is java.net.SocketTimeoutException)
        }
    }

    private suspend fun fetch(call: Call): HttpFetchResult = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (it.isSuccessful) HttpFetchResult.Success(it.body?.string().orEmpty())
                        else HttpFetchResult.HttpError(it.code, it.message)
                    }
                    continuation.resume(result)
                } catch (error: IOException) {
                    continuation.resumeWithException(error)
                }
            }
        })
    }

    /** Parses external XML strictly with DOCTYPE and XXE disabled. */
    fun parseXmlSafely(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val builder = factory.newDocumentBuilder()
        return builder.parse(InputSource(StringReader(xml)))
    }

    /** Strips HTML tags and decodes common entities safely without Android Html/WebView dependencies. */
    fun sanitizeHtmlText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}

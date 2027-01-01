package com.shelfcurl.pdf.imagesearch

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.webkit.WebViewAssetLoader
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Hosts the Images-Only Search HTML UI inside an Android WebView using WebViewAssetLoader
 * and intercepts /api/config, /api/search, and /api/proxy in-process via ImageSearchBackend.
 */
@SuppressLint("SetJavaScriptEnabled")
class ImageSearchWebViewHost(
    private val context: Context,
    private val webView: WebView,
    private val embeddedMode: Boolean
) {

    companion object {
        private const val APP_HOST = "appassets.androidplatform.net"
        private const val ENTRY_URL = "https://$APP_HOST/assets/image-search/index.html"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val assetLoader = WebViewAssetLoader.Builder()
        .setDomain(APP_HOST)
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .build()

    private var pageReady = false
    private var pendingQuery: Triple<String, String, String>? = null

    init {
        webView.setBackgroundColor(Color.parseColor("#0b0c0e"))
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
        }
        webView.addJavascriptInterface(AndroidImageBridge(), "AndroidImageBridge")
        webView.setDownloadListener { url, _, _, _, _ ->
            if (!url.isNullOrBlank()) saveImageToDevice(url)
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                if (!url.host.equals(APP_HOST, ignoreCase = true)) {
                    return null
                }
                val path = url.path.orEmpty()
                return when (path) {
                    "/api/config" -> toWebResourceResponse(ImageSearchBackend.configResponse())
                    "/api/search" -> {
                        val apiResp = ImageSearchBackend.search(
                            rawQuery = url.getQueryParameter("q"),
                            rawPage = url.getQueryParameter("page"),
                            rawProvider = url.getQueryParameter("provider"),
                            requestHeaders = request.requestHeaders ?: emptyMap(),
                            rawCategory = url.getQueryParameter("cat"),
                            rawContext = url.getQueryParameter("ctx")
                        )
                        toWebResourceResponse(apiResp)
                    }
                    "/api/proxy" -> {
                        val apiResp = ImageSearchBackend.proxyImage(
                            targetUrl = url.getQueryParameter("url"),
                            download = url.getQueryParameter("download") == "1"
                        )
                        toWebResourceResponse(apiResp)
                    }
                    else -> assetLoader.shouldInterceptRequest(url)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                if (uri.host.equals(APP_HOST, ignoreCase = true)) return false
                val scheme = uri.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    openExternalUri(uri)
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                if (embeddedMode) {
                    webView.evaluateJavascript("window.medoraSetEmbedded && window.medoraSetEmbedded(true);", null)
                }
                pendingQuery?.let { (term, cat, ctx) ->
                    pendingQuery = null
                    dispatchSetQuery(term, cat, ctx)
                }
            }
        }
        webView.loadUrl(ENTRY_URL)
    }

    fun setQuery(term: String, category: String = "all", context: String = "") {
        val clean = term.trim()
        if (clean.isEmpty()) return
        if (!pageReady) {
            pendingQuery = Triple(clean, category, context)
            return
        }
        dispatchSetQuery(clean, category, context)
    }

    fun handleBackPress(onUnhandled: () -> Unit) {
        if (!pageReady) {
            onUnhandled()
            return
        }
        webView.evaluateJavascript("window.medoraHandleBack ? window.medoraHandleBack() : false;") { value ->
            if (value?.trim() != "true") {
                onUnhandled()
            }
        }
    }

    fun destroy() {
        ioScope.cancel()
        webView.removeJavascriptInterface("AndroidImageBridge")
        webView.stopLoading()
        webView.destroy()
    }

    private fun dispatchSetQuery(term: String, category: String, context: String) {
        val js = "window.medoraSetQuery && window.medoraSetQuery(" +
            "${gson.toJson(term)}, ${gson.toJson(category)}, $embeddedMode, " +
            "${gson.toJson(context.take(1200))});"
        webView.evaluateJavascript(js, null)
    }

    private fun toWebResourceResponse(resp: ImageSearchBackend.ApiResponse): WebResourceResponse {
        return WebResourceResponse(
            resp.mimeType,
            resp.encoding,
            resp.statusCode,
            resp.reasonPhrase.ifBlank { "OK" },
            resp.headers,
            ByteArrayInputStream(resp.body)
        )
    }

    private fun openExternalUri(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun saveImageToDevice(imageUrl: String) {
        ioScope.launch {
            val resp = ImageSearchBackend.proxyImage(imageUrl, download = true)
            if (resp.statusCode != 200 || resp.body.isEmpty()) {
                val msg = runCatching {
                    com.google.gson.JsonParser.parseString(resp.body.toString(Charsets.UTF_8))
                        .asJsonObject.get("error")?.asString
                }.getOrNull() ?: "Download failed (${resp.statusCode})"
                showToast(msg)
                return@launch
            }
            val ext = extensionForMime(resp.mimeType)
            val fileName = "medora_${System.currentTimeMillis()}.$ext"
            val saved = saveBytesToPictures(resp.body, fileName, resp.mimeType)
            showToast(if (saved) "Saved image to Pictures/Medora" else "Could not save image")
        }
    }

    private fun saveBytesToPictures(bytes: ByteArray, fileName: String, mimeType: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Medora")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                true
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Medora")
                dir.mkdirs()
                File(dir, fileName).writeBytes(bytes)
                true
            }
        }.getOrDefault(false)
    }

    private fun extensionForMime(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/svg+xml" -> "svg"
        else -> "jpg"
    }

    private suspend fun showToast(text: String) {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }

    inner class AndroidImageBridge {
        @JavascriptInterface
        fun copyUrl(url: String?): Boolean {
            val clean = url?.trim().orEmpty()
            if (!ImageSearchBackend.isValidHttpUrl(clean)) return false
            mainHandler.post {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Image URL", clean))
            }
            return true
        }

        @JavascriptInterface
        fun downloadImage(url: String?) {
            val clean = url?.trim().orEmpty()
            if (!ImageSearchBackend.isValidHttpUrl(clean)) return
            saveImageToDevice(clean)
        }

        @JavascriptInterface
        fun openExternal(url: String?) {
            val clean = url?.trim().orEmpty()
            if (!ImageSearchBackend.isValidHttpUrl(clean)) return
            mainHandler.post { openExternalUri(Uri.parse(clean)) }
        }
    }
}

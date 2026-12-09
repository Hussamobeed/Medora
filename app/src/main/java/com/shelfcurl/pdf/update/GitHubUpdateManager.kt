package com.shelfcurl.pdf.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.shelfcurl.pdf.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseUpdateInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long
)

sealed class UpdateCheckResult {
    data class Available(val info: ReleaseUpdateInfo) : UpdateCheckResult()
    object UpToDate : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * Checks GitHub Releases for newer APK builds, downloads with manual redirect
 * handling, and launches the Android package installer via FileProvider.
 */
class GitHubUpdateManager(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "github_update_prefs"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val TWELVE_HOURS_MS = 12L * 60L * 60L * 1000L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun normalizeVersion(raw: String): String {
            return raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
        }

        /**
         * Numeric segment-by-segment comparison (e.g. "3.10" > "3.3").
         * Returns > 0 if [a] > [b], < 0 if [a] < [b], 0 if equal.
         */
        fun compareVersions(a: String, b: String): Int {
            val partsA = normalizeVersion(a).split('.').map { it.toIntOrNull() ?: 0 }
            val partsB = normalizeVersion(b).split('.').map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(partsA.size, partsB.size)
            for (i in 0 until maxLen) {
                val va = partsA.getOrElse(i) { 0 }
                val vb = partsB.getOrElse(i) { 0 }
                if (va != vb) return va.compareTo(vb)
            }
            return 0
        }

        fun formatFileSize(bytes: Long): String {
            if (bytes <= 0L) return "Unknown size"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1.0) {
                String.format("%.2f MB", mb)
            } else {
                String.format("%.0f KB", bytes / 1024.0)
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun shouldRunAutoCheck(): Boolean {
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - last >= TWELVE_HOURS_MS
    }

    fun markCheckedNow() {
        prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
    }

    suspend fun checkForUpdate(
        owner: String = BuildConfig.GITHUB_OWNER,
        repo: String = BuildConfig.GITHUB_REPO,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (owner.isBlank() || owner == "OWNER" || repo.isBlank()) {
            return@withContext UpdateCheckResult.Error("GitHub repository is not configured")
        }

        val apiUrl = "https://api.github.com/repos/$owner/$repo/releases"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "MedoraSmartMedicalReader/$currentVersion (Android)")
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext UpdateCheckResult.Error("HTTP $code")
            }

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val releases = JSONArray(body)
            var bestCandidate: ReleaseUpdateInfo? = null

            for (i in 0 until releases.length()) {
                val rel = releases.getJSONObject(i)
                if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) {
                    continue
                }

                val tagName = rel.optString("tag_name", "").trim()
                if (tagName.isEmpty()) continue

                val assets = rel.optJSONArray("assets") ?: continue
                var apkUrl: String? = null
                var apkSize = 0L
                for (j in 0 until assets.length()) {
                    val asset = assets.getJSONObject(j)
                    val assetName = asset.optString("name", "")
                    if (assetName.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "")
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
                if (apkUrl.isNullOrBlank()) continue

                val candidateVersion = normalizeVersion(tagName)
                if (compareVersions(candidateVersion, currentVersion) > 0) {
                    val existingBest = bestCandidate
                    if (existingBest == null || compareVersions(candidateVersion, existingBest.versionName) > 0) {
                        bestCandidate = ReleaseUpdateInfo(
                            versionName = candidateVersion,
                            tagName = tagName,
                            releaseNotes = rel.optString("body", "").trim(),
                            apkDownloadUrl = apkUrl,
                            apkSizeBytes = apkSize
                        )
                    }
                }
            }

            if (bestCandidate != null) {
                UpdateCheckResult.Available(bestCandidate)
            } else {
                UpdateCheckResult.UpToDate
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadApk(
        downloadUrl: String,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val destFile = File(updatesDir, "app-update.apk")
            if (destFile.exists()) destFile.delete()

            val conn = openWithRedirects(downloadUrl)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return@withContext Result.failure(IllegalStateException("Download failed: HTTP $code"))
                }

                val totalBytes = conn.contentLengthLong
                var downloaded = 0L
                var lastReported = -1

                conn.inputStream.use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastReported) {
                                    lastReported = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                        output.flush()
                    }
                }
                withContext(Dispatchers.Main) { onProgress(100) }
                Result.success(destFile)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun openWithRedirects(initialUrl: String, maxRedirects: Int = 8): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(maxRedirects) {
            if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                throw SecurityException("Only HTTPS update URLs are allowed")
            }
            val parsed = URL(currentUrl)
            val host = parsed.host.lowercase()
            val isAllowedHost = host == "github.com" ||
                host.endsWith(".github.com") ||
                host == "githubusercontent.com" ||
                host.endsWith(".githubusercontent.com")
            if (!isAllowedHost) {
                throw SecurityException("Untrusted update host: $host")
            }
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "MedoraSmartMedicalReader/${BuildConfig.VERSION_NAME} (Android)")
            }
            val code = conn.responseCode
            if (code in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect $code without Location header")
                }
                currentUrl = URL(parsed, location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun installApk(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}

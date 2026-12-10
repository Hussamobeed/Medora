package com.shelfcurl.pdf

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.shelfcurl.pdf.data.LibraryRepository
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Application entry point initializing PdfBox resources, saved Light/Dark/System
 * theme preference, and Coil SVG-capable image loader for Medora.
 */
class ShelfApplication : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        val settings = LibraryRepository(this).getSettings()
        applyThemeMode(settings.themeMode)
    }

    override fun newImageLoader(): ImageLoader {
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", MedicalHttpClient.userAgent)
                    .header("Accept", "image/*")
                    .build()
                val response = chain.proceed(req)
                val contentType = response.body?.contentType()
                val genericBinary = contentType?.type == "application" && contentType.subtype == "octet-stream"
                if (response.isSuccessful && contentType != null && contentType.type != "image" && !genericBinary) {
                    response.close()
                    throw IOException("Image server returned an unsupported content type")
                }
                response
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(httpClient)
            .components {
                add(SvgDecoder.Factory())
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(32L * 1024L * 1024L)
                    .build()
            }
            .crossfade(true)
            .build()
    }

    companion object {
        fun applyThemeMode(mode: String) {
            val nightMode = when (mode) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }
}

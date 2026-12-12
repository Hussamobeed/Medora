package com.shelfcurl.pdf.medical.network

import android.widget.ImageView
import coil.dispose
import coil.load
import coil.request.CachePolicy
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy

/** Falls through on both transport and decode failures. Coil owns the request for the bound view. */
fun ImageView.loadMedicalImage(
    item: MedicalImageItem,
    preferOriginal: Boolean = false,
    allowOriginal: Boolean = true,
    onUnavailable: () -> Unit
) {
    val candidates = MedicalImagePolicy.mediaUrls(item, preferOriginal, allowOriginal)

    dispose()
    setImageDrawable(null)

    fun attempt(index: Int) {
        val url = candidates.getOrNull(index)
        if (url == null) {
            onUnavailable()
            return
        }
        load(url) {
            crossfade(true)
            if (item.provider == ProviderId.MEDORA_AI) diskCachePolicy(CachePolicy.DISABLED)
            listener(onError = { _, _ -> attempt(index + 1) })
        }
    }

    attempt(0)
}

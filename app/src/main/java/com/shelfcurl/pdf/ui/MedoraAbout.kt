package com.shelfcurl.pdf.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.shelfcurl.pdf.BuildConfig
import com.shelfcurl.pdf.R

internal fun Context.showMedoraAbout() {
    AlertDialog.Builder(this)
        .setTitle(R.string.app_full_name)
        .setMessage(listOf(
            getString(R.string.app_tagline),
            "v${BuildConfig.VERSION_NAME}",
            getString(R.string.educational_disclaimer)
        ).joinToString("\n\n"))
        .setPositiveButton(android.R.string.ok, null)
        .show()
}

package com.shelfcurl.pdf.imagesearch

import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.shelfcurl.pdf.databinding.ActivityImageSearchBinding

/**
 * Standalone dark-mode Images-Only Search activity accessible from the Medora home dock.
 */
class ImageSearchActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_QUERY = "extra_initial_query"
    }

    private lateinit var binding: ActivityImageSearchBinding
    private lateinit var host: ImageSearchWebViewHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityImageSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        host = ImageSearchWebViewHost(
            context = this,
            webView = binding.webViewStandaloneImages,
            embeddedMode = false
        )

        val initial = intent.getStringExtra(EXTRA_INITIAL_QUERY).orEmpty()
        if (initial.isNotBlank()) {
            host.setQuery(initial)
        }

        binding.btnImageSearchBack.setOnClickListener {
            handleBack()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })
    }

    private fun handleBack() {
        host.handleBackPress {
            finish()
        }
    }

    override fun onDestroy() {
        host.destroy()
        super.onDestroy()
    }
}

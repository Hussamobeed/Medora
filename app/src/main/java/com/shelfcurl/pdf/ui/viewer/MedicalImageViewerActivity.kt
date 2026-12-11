package com.shelfcurl.pdf.ui.viewer

import android.content.ContentValues
import android.content.ClipboardManager
import android.content.ClipData
import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.widget.FrameLayout
import android.widget.TextView
import android.view.Gravity
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.imageLoader
import coil.dispose
import com.shelfcurl.pdf.medical.network.loadMedicalImage
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import coil.request.ImageRequest
import com.shelfcurl.pdf.databinding.ActivityMedicalImageViewerBinding
import com.shelfcurl.pdf.medical.MedicalLookupRepository
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen medical image viewer supporting swipe, pinch-to-zoom, pan,
 * 90-degree rotation, progressive HD loading, attribution display, and licensed saving.
 */
class MedicalImageViewerActivity : AppCompatActivity() {

    companion object {
        private var pendingImages: List<MedicalImageItem> = emptyList()
        private var pendingTerm: String = ""
        private const val EXTRA_START_INDEX = "extra_start_index"

        fun launch(context: Context, images: List<MedicalImageItem>, startIndex: Int, term: String) {
            pendingImages = images
            pendingTerm = term
            val intent = Intent(context, MedicalImageViewerActivity::class.java).apply {
                putExtra(EXTRA_START_INDEX, startIndex)
            }
            context.startActivity(intent)
        }
    }

    private lateinit var binding: ActivityMedicalImageViewerBinding
    private lateinit var repository: MedicalLookupRepository
    private var images: List<MedicalImageItem> = emptyList()
    private val activeViews = mutableMapOf<Int, ZoomableImageView>()
    private var forceHdPositions = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMedicalImageViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = MedicalLookupRepository(this)
        images = pendingImages
        if (images.isEmpty()) {
            finish()
            return
        }

        val startIndex = intent.getIntExtra(EXTRA_START_INDEX, 0).coerceIn(0, images.lastIndex)
        val adapter = PagerAdapter()
        binding.vpMedicalImages.adapter = adapter
        binding.vpMedicalImages.setCurrentItem(startIndex, false)
        updateMetadata(startIndex)

        binding.vpMedicalImages.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateMetadata(position)
            }
        })

        binding.btnViewerClose.setOnClickListener { finish() }
        binding.btnViewerRotate.setOnClickListener {
            activeViews[binding.vpMedicalImages.currentItem]?.rotate90()
        }
        binding.tvViewerAttribution.setOnClickListener {
            val item = images.getOrNull(binding.vpMedicalImages.currentItem) ?: return@setOnClickListener
            val metadata = listOfNotNull(
                item.relatedAnatomy?.let { "Related anatomy · $it" },
                item.categories.filter { it != com.shelfcurl.pdf.medical.model.ImageCategory.ALL }
                    .joinToString { it.label }.takeIf { it.isNotBlank() }?.let { "Metadata categories · $it" },
                item.caption.takeIf { it.isNotBlank() }?.let { "Source description\n$it" },
                "${item.sourceName} · ${item.author} · ${item.license}", item.sourceUrl
            ).joinToString("\n\n")
            AlertDialog.Builder(this).setTitle(item.title).setMessage(metadata)
                .setPositiveButton("Copy source URL") { _, _ ->
                    getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Image source", item.sourceUrl))
                }.setNegativeButton("Close", null).show()
        }
        binding.btnViewerShare.setOnClickListener {
            val item = images.getOrNull(binding.vpMedicalImages.currentItem) ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "${item.title}\n${item.sourceUrl}\n(${item.sourceName} • ${item.author} • ${item.license})")
            }
            startActivity(Intent.createChooser(shareIntent, "Share medical image"))
        }
        binding.btnViewerSource.setOnClickListener {
            val item = images.getOrNull(binding.vpMedicalImages.currentItem) ?: return@setOnClickListener
            if (MedicalImagePolicy.isHttpsUrl(item.sourceUrl)) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.sourceUrl)))
            }
        }
        binding.btnViewerLoadHd.setOnClickListener {
            val pos = binding.vpMedicalImages.currentItem
            forceHdPositions.add(pos)
            adapter.notifyItemChanged(pos)
            binding.btnViewerLoadHd.visibility = View.GONE
        }
        binding.btnViewerSave.setOnClickListener {
            saveCurrentImage()
        }
    }

    private fun updateMetadata(position: Int) {
        val item = images.getOrNull(position) ?: return
        binding.tvViewerCounter.text = "${position + 1} / ${images.size}"
        binding.tvViewerTitle.text = item.relatedAnatomy?.let { "Related anatomy · $it" } ?: item.title
        binding.tvViewerCaption.text = item.caption
        binding.tvViewerAttribution.text = "${item.sourceName} • ${item.author} • ${item.license}  ·  Details"

        val settings = repository.getSettings()
        val deferHd = settings.wifiOnlyHiRes && !MedicalHttpClient.isWifiConnected(this) && position !in forceHdPositions
        binding.btnViewerLoadHd.visibility = if (deferHd && item.fullUrl != item.thumbnailUrl) View.VISIBLE else View.GONE
    }

    private fun saveCurrentImage() {
        val pos = binding.vpMedicalImages.currentItem
        val item = images.getOrNull(pos) ?: return
        lifecycleScope.launch {
            repository.saveImage(item, pendingTerm)
            if (!item.canSaveLocally || !MedicalImagePolicy.isReusableLicense(item.license)) {
                Toast.makeText(this@MedicalImageViewerActivity, "Saved source reference", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val drawable = withContext(Dispatchers.IO) {
                val req = ImageRequest.Builder(this@MedicalImageViewerActivity)
                    .data(item.fullUrl)
                    .allowHardware(false)
                    .build()
                imageLoader.execute(req).drawable
            }
            val bmp = (drawable as? BitmapDrawable)?.bitmap
            if (bmp != null) {
                val ok = withContext(Dispatchers.IO) { saveBitmapToGallery(bmp, item.title) }
                Toast.makeText(
                    this@MedicalImageViewerActivity,
                    if (ok) "Image saved to Gallery & Medora Saved Images" else "Saved reference to Medora",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(this@MedicalImageViewerActivity, "Saved image reference to Medora", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap, title: String): Boolean {
        return runCatching {
            val safeName = title.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40).ifBlank { "medora_image" }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${safeName}_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Medora")
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            true
        }.getOrDefault(false)
    }

    private inner class PagerAdapter : RecyclerView.Adapter<PagerAdapter.Holder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val iv = ZoomableImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val page = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                addView(iv)
            }
            val error = TextView(parent.context).apply {
                text = "Image unavailable. Tap to retry or open Source."
                gravity = Gravity.CENTER
                visibility = View.GONE
            }
            page.addView(error, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
            return Holder(page, iv, error)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = images[position]
            activeViews.entries.removeAll { it.value === holder.imageView }
            activeViews[position] = holder.imageView
            val settings = repository.getSettings()
            val allowHd = !settings.wifiOnlyHiRes || MedicalHttpClient.isWifiConnected(this@MedicalImageViewerActivity) || position in forceHdPositions
            holder.error.visibility = View.GONE
            holder.imageView.contentDescription = item.title
            holder.imageView.loadMedicalImage(item, preferOriginal = allowHd, allowOriginal = allowHd) {
                holder.error.visibility = View.VISIBLE
            }
            holder.error.setOnClickListener {
                val current = holder.bindingAdapterPosition
                if (current != RecyclerView.NO_POSITION) notifyItemChanged(current)
            }
        }

        override fun getItemCount(): Int = images.size

        override fun onViewRecycled(holder: Holder) {
            activeViews.entries.removeAll { it.value === holder.imageView }
            holder.imageView.dispose()
            super.onViewRecycled(holder)
        }

        inner class Holder(page: View, val imageView: ZoomableImageView, val error: TextView) :
            RecyclerView.ViewHolder(page)
    }
}

package com.shelfcurl.pdf.ui.lookup

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.databinding.ActivityMedicalHistoryBinding
import com.shelfcurl.pdf.medical.MedicalLookupRepository
import com.shelfcurl.pdf.medical.cache.MedicalLookupDatabase
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.ui.viewer.MedicalImageViewerActivity
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Displays Recent Medical Searches, Saved Terms, Saved Images, and Saved Articles,
 * with Markdown export via Android's Share sheet.
 */
class MedicalHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMedicalHistoryBinding
    private lateinit var repository: MedicalLookupRepository
    private lateinit var dao: com.shelfcurl.pdf.medical.cache.MedicalLookupDao
    private val adapter = HistoryListAdapter()
    private var currentTab = 0

    data class HistoryRow(
        val id: String,
        val title: String,
        val subtitle: String,
        val url: String? = null,
        val imageItem: MedicalImageItem? = null,
        val canDelete: Boolean = false
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMedicalHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = MedicalLookupRepository(this)
        dao = MedicalLookupDatabase.getInstance(this).dao()

        binding.btnHistoryBack.setOnClickListener { finish() }
        binding.btnExportReferences.setOnClickListener { exportAllReferences() }

        binding.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.rvHistory.adapter = adapter

        listOf("Recent", "Saved Terms", "Saved Images", "Saved Articles").forEach { label ->
            binding.tabLayoutHistory.addTab(binding.tabLayoutHistory.newTab().setText(label))
        }
        binding.tabLayoutHistory.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentTab = tab?.position ?: 0
                loadCurrentTab()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        loadCurrentTab()
    }

    private fun loadCurrentTab() {
        lifecycleScope.launch {
            val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
            val rows: List<HistoryRow> = when (currentTab) {
                0 -> repository.getRecentHistory().map {
                    val pageTag = it.pageIndex?.let { p -> " • Page ${p + 1}" }.orEmpty()
                    HistoryRow(
                        id = it.queryKey,
                        title = it.displayQuery,
                        subtitle = "Searched ${fmt.format(Date(it.searchedAtMs))}$pageTag"
                    )
                }
                1 -> repository.getSavedTerms().map {
                    HistoryRow(
                        id = it.termKey,
                        title = it.term,
                        subtitle = "${it.definition.take(140)}\nSource: ${it.sourceName}",
                        url = it.sourceUrl.takeIf { u -> u.startsWith("https://") },
                        canDelete = true
                    )
                }
                2 -> repository.getSavedImages().map {
                    val item = MedicalImageItem(
                        id = it.imageId,
                        title = it.title,
                        caption = it.caption,
                        thumbnailUrl = it.thumbnailUrl,
                        fullUrl = it.fullUrl,
                        author = it.author,
                        license = it.license,
                        sourceName = it.sourceName,
                        sourceUrl = it.sourceUrl,
                        provider = ProviderId.WIKIMEDIA_COMMONS
                    )
                    HistoryRow(
                        id = it.imageId,
                        title = it.title,
                        subtitle = "${it.sourceName} • ${it.author} • ${it.license}",
                        url = it.sourceUrl,
                        imageItem = item,
                        canDelete = true
                    )
                }
                else -> repository.getSavedArticles().map {
                    val idStr = listOfNotNull(it.pmid?.let { p -> "PMID: $p" }, it.doi?.let { d -> "DOI: $d" }).joinToString(" • ")
                    HistoryRow(
                        id = it.articleId,
                        title = it.title,
                        subtitle = listOfNotNull(it.authors.takeIf { a -> a.isNotBlank() }, it.journal.takeIf { j -> j.isNotBlank() }, idStr.takeIf { s -> s.isNotBlank() }).joinToString(" | "),
                        url = it.sourceUrl,
                        canDelete = true
                    )
                }
            }
            adapter.submit(rows)
            binding.tvHistoryEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun exportAllReferences() {
        lifecycleScope.launch {
            val terms = repository.getSavedTerms()
            val articles = repository.getSavedArticles()
            val images = repository.getSavedImages()
            if (terms.isEmpty() && articles.isEmpty() && images.isEmpty()) {
                Toast.makeText(this@MedicalHistoryActivity, "No saved medical references to export", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val md = buildString {
                appendLine("# Medora Saved Medical References")
                appendLine()
                if (terms.isNotEmpty()) {
                    appendLine("## Saved Terms")
                    terms.forEach { appendLine("- **${it.term}**: ${it.definition.take(240)} (${it.sourceName}: ${it.sourceUrl})") }
                    appendLine()
                }
                if (articles.isNotEmpty()) {
                    appendLine("## Saved Research Articles")
                    articles.forEach { appendLine("- **${it.title}** — ${it.authors} (${it.journal}, ${it.year}) ${it.sourceUrl}") }
                    appendLine()
                }
                if (images.isNotEmpty()) {
                    appendLine("## Saved Medical Images")
                    images.forEach { appendLine("- **${it.title}** — ${it.author} (${it.license}, ${it.sourceName}) ${it.sourceUrl}") }
                }
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Medora Saved Medical References")
                putExtra(Intent.EXTRA_TEXT, md)
            }
            startActivity(Intent.createChooser(send, "Export medical references"))
        }
    }

    private inner class HistoryListAdapter : RecyclerView.Adapter<HistoryListAdapter.VH>() {
        private var rows: List<HistoryRow> = emptyList()

        fun submit(newRows: List<HistoryRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_medical_article, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(rows[position])
        override fun getItemCount(): Int = rows.size

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            private val tvBadge: TextView = v.findViewById(R.id.tvArticleBadge)
            private val tvTitle: TextView = v.findViewById(R.id.tvArticleTitle)
            private val tvMeta: TextView = v.findViewById(R.id.tvArticleMeta)
            private val tvAbstract: TextView = v.findViewById(R.id.tvArticleAbstract)
            private val btnSave: TextView = v.findViewById(R.id.btnSaveArticle)
            private val btnOpen: TextView = v.findViewById(R.id.btnOpenArticle)

            fun bind(row: HistoryRow) {
                tvBadge.visibility = View.GONE
                tvTitle.text = row.title
                tvMeta.text = row.subtitle
                tvAbstract.visibility = View.GONE

                btnSave.visibility = if (row.canDelete) View.VISIBLE else View.GONE
                btnSave.text = "Remove"
                btnSave.setOnClickListener {
                    lifecycleScope.launch {
                        when (currentTab) {
                            1 -> dao.deleteSavedTerm(row.id)
                            2 -> dao.deleteSavedImage(row.id)
                            3 -> dao.deleteSavedArticle(row.id)
                        }
                        loadCurrentTab()
                    }
                }

                if (row.imageItem != null) {
                    btnOpen.visibility = View.VISIBLE
                    btnOpen.text = "View Image"
                    btnOpen.setOnClickListener {
                        MedicalImageViewerActivity.launch(this@MedicalHistoryActivity, listOf(row.imageItem), 0, row.title)
                    }
                } else if (!row.url.isNullOrBlank()) {
                    btnOpen.visibility = View.VISIBLE
                    btnOpen.text = "Open Source ↗"
                    btnOpen.setOnClickListener {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(row.url)))
                    }
                } else {
                    btnOpen.visibility = View.GONE
                }
            }
        }
    }
}

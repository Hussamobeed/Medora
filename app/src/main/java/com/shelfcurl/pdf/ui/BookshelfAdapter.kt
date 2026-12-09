package com.shelfcurl.pdf.ui

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.shelfcurl.pdf.R
import com.shelfcurl.pdf.model.BookItem
import java.io.File

/**
 * Displays PDF books in either the modern Medora Clinical Grid or the
 * classic Sidebooks-style Wooden Bookshelf layout.
 */
class BookshelfAdapter(
    private val onBookClick: (BookItem) -> Unit,
    private val onBookDelete: (BookItem) -> Unit
) : RecyclerView.Adapter<BookshelfAdapter.BookViewHolder>() {

    companion object {
        private const val TYPE_MEDORA_CARD = 0
        private const val TYPE_WOODEN_SHELF = 1
    }

    private var books: List<BookItem> = emptyList()

    var useWoodenStyle: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    var editMode: Boolean = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    fun submitList(items: List<BookItem>) {
        books = items
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int =
        if (useWoodenStyle) TYPE_WOODEN_SHELF else TYPE_MEDORA_CARD

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookViewHolder {
        val layoutRes = if (viewType == TYPE_WOODEN_SHELF) {
            R.layout.item_book_shelf
        } else {
            R.layout.item_book_medora
        }
        val view = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return BookViewHolder(view)
    }

    override fun onBindViewHolder(holder: BookViewHolder, position: Int) {
        holder.bind(books[position], editMode)
    }

    override fun getItemCount(): Int = books.size

    inner class BookViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivCover: ImageView = itemView.findViewById(R.id.ivCover)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvBookTitle)
        private val tvDeleteBadge: TextView = itemView.findViewById(R.id.tvDeleteBadge)
        private val tvPageBadge: TextView? = itemView.findViewById(R.id.tvPageBadge)

        fun bind(book: BookItem, isEdit: Boolean) {
            tvTitle.text = book.title
            tvDeleteBadge.visibility = if (isEdit) View.VISIBLE else View.GONE
            tvPageBadge?.text = "P.${book.lastPage + 1}/${book.pageCount}"

            val coverFile = book.coverPath?.let { File(it) }
            if (coverFile != null && coverFile.exists()) {
                ivCover.setImageBitmap(BitmapFactory.decodeFile(coverFile.absolutePath))
            } else {
                ivCover.setImageResource(R.drawable.ic_app_logo)
            }

            itemView.setOnClickListener {
                if (isEdit) onBookDelete(book) else onBookClick(book)
            }
            tvDeleteBadge.setOnClickListener { onBookDelete(book) }
        }
    }
}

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

/** Displays PDF books sitting on wooden bookshelf rows. */
class BookshelfAdapter(
    private val onBookClick: (BookItem) -> Unit,
    private val onBookDelete: (BookItem) -> Unit
) : RecyclerView.Adapter<BookshelfAdapter.BookViewHolder>() {

    private var books: List<BookItem> = emptyList()
    var editMode: Boolean = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    fun submitList(items: List<BookItem>) {
        books = items
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_book_shelf, parent, false)
        return BookViewHolder(view)
    }

    override fun onBindViewHolder(holder: BookViewHolder, position: Int) {
        val book = books[position]
        holder.bind(book, editMode)
    }

    override fun getItemCount(): Int = books.size

    inner class BookViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivCover: ImageView = itemView.findViewById(R.id.ivCover)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvBookTitle)
        private val tvDeleteBadge: TextView = itemView.findViewById(R.id.tvDeleteBadge)

        fun bind(book: BookItem, isEdit: Boolean) {
            tvTitle.text = book.title
            tvDeleteBadge.visibility = if (isEdit) View.VISIBLE else View.GONE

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

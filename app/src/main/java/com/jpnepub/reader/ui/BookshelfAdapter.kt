package com.jpnepub.reader.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.jpnepub.reader.databinding.ItemBookBinding

internal class BookshelfAdapter(
    private val books: List<MainActivity.BookEntry>,
    private var palette: BookshelfPalette,
    private val onClick: (MainActivity.BookEntry) -> Unit,
    private val onLongClick: (MainActivity.BookEntry) -> Unit
) : RecyclerView.Adapter<BookshelfAdapter.ViewHolder>() {

    inner class ViewHolder(private val binding: ItemBookBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: MainActivity.BookEntry) {
            binding.root.setCardBackgroundColor(palette.card)
            binding.tvBookTitle.setTextColor(palette.title)
            binding.tvBookAuthor.setTextColor(palette.secondary)
            binding.tvBookPath.setTextColor(palette.tertiary)
            binding.tvBookTitle.text = entry.title
            binding.tvBookAuthor.text = entry.author.ifEmpty { "不明" }
            binding.tvBookPath.text = entry.uri.lastPathSegment ?: ""
            binding.root.setOnClickListener { onClick(entry) }
            binding.root.setOnLongClickListener {
                onLongClick(entry)
                true
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemBookBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(books[position])
    }

    fun updatePalette(palette: BookshelfPalette) {
        if (this.palette == palette) return
        this.palette = palette
        notifyItemRangeChanged(0, itemCount)
    }

    override fun getItemCount() = books.size
}

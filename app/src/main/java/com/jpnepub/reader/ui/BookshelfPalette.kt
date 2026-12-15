package com.jpnepub.reader.ui

import android.content.Context
import androidx.core.content.ContextCompat
import com.jpnepub.reader.R

internal data class BookshelfPalette(
    val isDark: Boolean,
    val background: Int,
    val header: Int,
    val onHeader: Int,
    val card: Int,
    val title: Int,
    val secondary: Int,
    val tertiary: Int,
    val add: Int,
) {
    companion object {
        fun resolve(context: Context, dark: Boolean): BookshelfPalette {
            fun color(light: Int, night: Int = light) = ContextCompat.getColor(context, if (dark) night else light)
            return BookshelfPalette(
                isDark = dark,
                background = color(R.color.primary_container, R.color.reader_bg_dark),
                header = color(R.color.primary, R.color.bookshelf_header_dark),
                onHeader = color(R.color.white),
                card = color(R.color.white, R.color.bookshelf_card_dark),
                title = color(R.color.reader_text, R.color.reader_text_dark),
                secondary = color(R.color.bookshelf_secondary, R.color.bookshelf_secondary_dark),
                tertiary = color(R.color.bookshelf_tertiary, R.color.bookshelf_tertiary_dark),
                add = color(R.color.primary, R.color.bookshelf_add_dark),
            )
        }
    }
}

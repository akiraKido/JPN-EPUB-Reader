package com.jpnepub.reader.ui

import android.content.Intent
import android.net.Uri
import android.icu.text.BreakIterator
import java.util.Locale

/** Select the Japanese word under the finger, not the adjacent punctuation. */
internal fun lookupWord(text: String, offset: Int): String? {
    if (offset !in text.indices || !Character.isLetterOrDigit(text.codePointAt(offset))) return null
    val words = BreakIterator.getWordInstance(Locale.JAPANESE)
    words.setText(text)
    val end = words.following(offset)
    if (end == BreakIterator.DONE) return null
    val start = words.previous()
    if (start == BreakIterator.DONE || end - start > 80) return null
    return text.substring(start, end)
}

internal fun googleMeaningIntent(word: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("https").authority("www.google.com")
        .path("/search").appendQueryParameter("q", "$word 意味").build())
        .addCategory(Intent.CATEGORY_BROWSABLE)

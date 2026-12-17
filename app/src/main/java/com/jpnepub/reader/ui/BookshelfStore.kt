package com.jpnepub.reader.ui

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** App-private book metadata. File access is retained via a document grant or an app-private copy. */
internal class BookshelfStore(private val prefs: SharedPreferences) {
    fun read(): List<MainActivity.BookEntry> {
        val array = try {
            JSONArray(prefs.getString(KEY, "[]") ?: "[]")
        } catch (_: org.json.JSONException) {
            return emptyList()
        }
        return buildList {
            for (i in 0 until array.length()) {
                val record = array.optJSONObject(i) ?: continue
                val uri = record.optString("uri").takeIf { it.isNotBlank() } ?: continue
                add(MainActivity.BookEntry(record.optString("title"), record.optString("author"), Uri.parse(uri)))
            }
        }.distinctBy { it.uri }
    }

    fun write(books: List<MainActivity.BookEntry>) {
        val array = JSONArray()
        for (book in books.distinctBy { it.uri }) {
            array.put(JSONObject().put("title", book.title).put("author", book.author).put("uri", book.uri.toString()))
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object { const val KEY = "entries" }
}

package com.jpnepub.reader.ui

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONException
import org.json.JSONObject

internal data class SavedReadingPosition(
    val href: String, val chapter: Int, val page: Int, val pages: Int, val offset: Int, val mode: String,
    val textOffset: Int = -1, val textBreak: Int = -1,
) {
    val fraction: Float get() = (page.toFloat() / (pages - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
}

internal class ReadingPositionStore(private val prefs: SharedPreferences) {
    fun read(uri: Uri): SavedReadingPosition? = try {
        prefs.getString(uri.toString(), null)?.let { value ->
            val o = JSONObject(value)
            SavedReadingPosition(o.getString("href"), o.getInt("chapter"), o.getInt("page"),
                o.getInt("pages"), o.optInt("offset", -1), o.getString("mode"), o.optInt("textOffset", -1), o.optInt("textBreak", -1))
        }
    } catch (_: JSONException) { null }

    fun write(uri: Uri, position: SavedReadingPosition) {
        val value = JSONObject().put("href", position.href).put("chapter", position.chapter)
            .put("page", position.page).put("pages", position.pages).put("offset", position.offset)
            .put("mode", position.mode).put("textOffset", position.textOffset).put("textBreak", position.textBreak)
        prefs.edit().putString(uri.toString(), value.toString()).apply()
    }
}

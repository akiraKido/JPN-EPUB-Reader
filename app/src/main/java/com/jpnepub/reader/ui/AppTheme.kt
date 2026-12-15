package com.jpnepub.reader.ui

import android.content.Context
import android.content.res.Configuration

internal enum class ThemeMode { LIGHT, DARK, SYSTEM }

internal object AppTheme {
    private const val PREFS = "app_theme"
    private const val MODE = "mode"

    fun mode(context: Context): ThemeMode {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(MODE, null)
        ThemeMode.entries.firstOrNull { it.name == saved }?.let { return it }
        // Keep the theme already chosen in previous builds, rather than resetting
        // an existing dark reader when this setting moves to the bookshelf.
        val legacy = context.getSharedPreferences("jpnepub_reader_prefs", Context.MODE_PRIVATE)
        return if (legacy.contains("dark_mode")) {
            if (legacy.getBoolean("dark_mode", false)) ThemeMode.DARK else ThemeMode.LIGHT
        } else ThemeMode.SYSTEM
    }

    fun save(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(MODE, mode.name).apply()
    }

    fun isDark(context: Context): Boolean = resolve(mode(context), context.resources.configuration.uiMode)

    internal fun resolve(mode: ThemeMode, uiMode: Int): Boolean = when (mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

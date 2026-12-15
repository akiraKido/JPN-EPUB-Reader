package com.jpnepub.reader.ui

import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Keep all child views (including the reader's overlays) within the usable window. */
internal fun AppCompatActivity.setSafeContentView(root: View) {
    enableEdgeToEdge()
    val left = root.paddingLeft
    val top = root.paddingTop
    val right = root.paddingRight
    val bottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val safe = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        // Re-measure the page, rather than just clipping text under the navigation bar.
        // Always use the original padding: insets can change repeatedly on rotation or fold.
        view.setPadding(left + safe.left, top + safe.top, right + safe.right, bottom + safe.bottom)
        insets
    }
    setContentView(root)
    setLightBarBackground(true)
}

/** The reader's own dark mode is independent of the device theme. */
internal fun AppCompatActivity.setLightBarBackground(light: Boolean) {
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
}

package com.jpnepub.reader.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookshelfAppearanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun bothPalettesKeepHeaderIconsAndBookshelfLabelsLegible() {
        for (dark in listOf(false, true)) {
            val colors = BookshelfPalette.resolve(instrumentation.targetContext, dark)
            assertTrue(ColorUtils.calculateContrast(colors.onHeader, colors.header) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(colors.onHeader, colors.add) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(colors.title, colors.card) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(colors.secondary, colors.card) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(colors.tertiary, colors.card) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(colors.secondary, colors.background) >= 4.5)
        }
    }

    @Test fun statusInsetPaintsHeaderColorWithoutMovingSafeContent() {
        val colors = BookshelfPalette.resolve(instrumentation.targetContext, false)
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        var topOfChild = 0
        instrumentation.runOnMainSync {
            val layout = BookshelfLayout(instrumentation.targetContext).apply {
                setBackgroundColor(colors.background)
                setHeaderColor(colors.header)
                setPadding(3, 8, 3, 5)
            }
            val child = View(instrumentation.targetContext)
            layout.addView(child)
            val exact = View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY)
            layout.measure(exact, exact)
            layout.layout(0, 0, 40, 40)
            layout.draw(Canvas(bitmap))
            topOfChild = child.top
        }
        assertEquals(8, topOfChild)
        assertEquals(colors.header, bitmap.getPixel(0, 3))
        assertEquals(colors.background, bitmap.getPixel(20, 20))
    }
}

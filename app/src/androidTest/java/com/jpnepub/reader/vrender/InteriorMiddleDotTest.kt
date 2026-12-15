package com.jpnepub.reader.vrender

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InteriorMiddleDotTest {
    @Test fun middleDotInkIsCenteredOnTheSameTrackAsTheKatakana() {
        val i = InstrumentationRegistry.getInstrumentation()
        i.runOnMainSync {
            val size = 64f
            val pad = 20
            val bitmap = Bitmap.createBitmap(260, 440, Bitmap.Config.ARGB_8888)
            val view = VerticalEpubView(i.targetContext)
            view.setStyle(size, darkMode = false, lineHeightRatio = 1f, paddingH = pad, paddingV = pad)
            view.layout(0, 0, bitmap.width, bitmap.height)
            view.setChapter(listOf(ContentNode.LineBreak, ContentNode.TextRun("リ・テ")), { null })
            view.draw(Canvas(bitmap))

            val paint = Paint().apply { textSize = size; typeface = Typeface.SERIF }
            val expectedY = pad + size + (paint.descent() - paint.ascent()) / 2
            val dot = ArrayList<Pair<Int, Int>>()
            for (y in (expectedY.toInt() - 22)..(expectedY.toInt() + 22)) {
                for (x in 0 until bitmap.width) {
                    if ((bitmap.getPixel(x, y) and 255) < 80) dot.add(x to y)
                }
            }
            assertTrue(dot.size > 5)
            val actualY = (dot.minOf { it.second } + dot.maxOf { it.second }) / 2f
            assertEquals(expectedY, actualY, 3f)
        }
    }
}

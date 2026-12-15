package com.jpnepub.reader.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.withSave
import com.jpnepub.reader.R
import com.jpnepub.reader.vrender.VerticalEpubView

/** Continue the book crease through the clock and page-count strips, not the system bars. */
class ReaderSurfaceLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private var pager: View? = null
    private var verticalReader: VerticalEpubView? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        pager = findViewById(R.id.pager)
        verticalReader = findViewById(R.id.verticalView)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val area = pager
        val reader = verticalReader
        if (area != null && reader?.visibility == View.VISIBLE && reader.width > 0) {
            canvas.withSave {
                translate((area.left + reader.left).toFloat(), 0f)
                reader.drawBookSpineExtension(this, paddingTop.toFloat(), area.top.toFloat())
                reader.drawBookSpineExtension(this, area.bottom.toFloat(), (height - paddingBottom).toFloat())
            }
        }
        super.dispatchDraw(canvas)
    }
}

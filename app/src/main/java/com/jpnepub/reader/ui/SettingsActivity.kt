package com.jpnepub.reader.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.jpnepub.reader.R
import kotlin.math.roundToInt

class SettingsActivity : AppCompatActivity() {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val insetPaint = Paint()
        val surface = object : LinearLayout(this) {
            override fun dispatchDraw(canvas: Canvas) {
                canvas.drawRect(0f, 0f, width.toFloat(), paddingTop.toFloat(), insetPaint)
                super.dispatchDraw(canvas)
            }
        }.apply { orientation = LinearLayout.VERTICAL }

        val fullWidth = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val bar = Toolbar(this).apply {
            setTitle(R.string.settings)
            setTitleTextColor(Color.WHITE)
            navigationIcon = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_settings_back)
            navigationContentDescription = "戻る"
            setNavigationOnClickListener { finish() }
        }
        surface.addView(bar, LinearLayout.LayoutParams(fullWidth, dp(56)))
        val section = TextView(this).apply {
            setText(R.string.appearance)
            textSize = 17f
            setPadding(dp(24), dp(22), dp(24), dp(8))
        }
        surface.addView(section, LinearLayout.LayoutParams(fullWidth, wrap))
        val choices = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(dp(19), 0, dp(19), 0)
        }
        val radios = listOf(ThemeMode.LIGHT to R.string.theme_light, ThemeMode.DARK to R.string.theme_dark,
            ThemeMode.SYSTEM to R.string.theme_system).associate { (mode, label) ->
            mode to RadioButton(this).apply {
                id = View.generateViewId()
                setText(label)
                textSize = 16f
                minHeight = dp(52)
                setPadding(dp(5), 0, dp(8), 0)
                choices.addView(this, RadioGroup.LayoutParams(fullWidth, wrap))
            }
        }
        surface.addView(choices, LinearLayout.LayoutParams(fullWidth, wrap))
        choices.check(radios.getValue(AppTheme.mode(this)).id)
        setSafeContentView(surface)

        fun applyPalette() {
            val dark = AppTheme.isDark(this)
            val fg = Color.parseColor(if (dark) "#EDE7E3" else "#241A17")
            val header = if (dark) Color.parseColor("#302521") else getColor(R.color.primary)
            val accent = Color.parseColor(if (dark) "#EAC0AA" else "#6B493E")
            surface.setBackgroundColor(Color.parseColor(if (dark) "#1E1E1E" else "#F5F0EC"))
            insetPaint.color = header
            bar.setBackgroundColor(header)
            section.setTextColor(fg)
            radios.values.forEach {
                it.setTextColor(fg)
                it.buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(accent, fg),
                )
            }
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = !dark
            }
            surface.invalidate()
        }
        applyPalette()
        choices.setOnCheckedChangeListener { _, checkedId ->
            val mode = radios.entries.firstOrNull { it.value.id == checkedId }?.key
                ?: return@setOnCheckedChangeListener
            AppTheme.save(this, mode)
            applyPalette()
        }
    }
}

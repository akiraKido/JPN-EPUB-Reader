package com.jpnepub.reader.ui

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.webkit.WebView
import android.widget.RadioButton
import android.net.Uri
import android.os.SystemClock
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.jpnepub.reader.R
import com.jpnepub.reader.renderer.ReaderConfig
import com.jpnepub.reader.vrender.VerticalEpubView
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ReadingProgressHudTest {
    @Test fun percentAndTimeAppearAndQuickBrowsingDoesNotChangeTime() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val temp = makeBook(context.cacheDir)
        val pacePrefs = context.getSharedPreferences("reader_pace", 0)
        val previousMode = pacePrefs.getBoolean("show_time", false)
        val original = ReaderConfig.load(context)
        ReaderConfig.save(context, original.copy(verticalWriting = true, animateTurns = false))
        pacePrefs.edit().putBoolean("show_time", false).commit()
        val activity = runner.startActivitySync(Intent(context, ReaderActivity::class.java)
            .setData(Uri.fromFile(temp)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ReaderActivity
        try {
            fun left() = activity.findViewById<TextView>(R.id.bookProgress)
            fun right() = activity.findViewById<TextView>(R.id.bookPercent)
            fun await(condition: () -> Boolean) {
                repeat(120) {
                    var ready = false
                    runner.runOnMainSync { ready = condition() }
                    if (ready) return
                    SystemClock.sleep(80)
                }
                fail("Reader HUD did not become ready")
            }
            await { left().text.toString().matches(Regex("1/[0-9]+")) &&
                right().text.toString() == "0%" }
            runner.runOnMainSync { left().performClick() }
            var eta = ""
            await {
                eta = left().text.toString()
                eta.startsWith("残り 約")
            }
            runner.runOnMainSync {
                val pager = activity.findViewById<PageTurnLayout>(R.id.pager)
                repeat(4) { pager.onPageTap?.invoke(.1f) }
                assertNotEquals("0%", right().text.toString())
                assertEquals(eta, left().text.toString())
                repeat(4) { pager.onPageTap?.invoke(.9f) }
                assertEquals("0%", right().text.toString())
                assertEquals(eta, left().text.toString())
                left().performClick()
                assertTrue(left().text.toString().matches(Regex("1/[0-9]+")))
            }
        } finally {
            runner.runOnMainSync { activity.finish() }
            runner.waitForIdleSync()
            pacePrefs.edit().putBoolean("show_time", previousMode).apply()
            ReaderConfig.save(context, original)
            temp.delete()
        }
    }

    @Test fun readerThemeUpdatesBothRenderersWithoutMovingThePage() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val original = ReaderConfig.load(context)
        val themePrefs = context.getSharedPreferences("app_theme", 0)
        val originalTheme = themePrefs.getString("mode", null)
        try {
            for (vertical in listOf(true, false)) {
                val temp = makeBook(context.cacheDir)
                ReaderConfig.save(context, original.copy(verticalWriting = vertical, animateTurns = false))
                AppTheme.save(context, ThemeMode.LIGHT)
                val activity = runner.startActivitySync(Intent(context, ReaderActivity::class.java)
                    .setData(Uri.fromFile(temp)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ReaderActivity
                try {
                    val meter = activity.findViewById<TextView>(R.id.bookPercent)
                    val root = activity.findViewById<PageTurnLayout>(R.id.pager).parent
                    val pager = activity.findViewById<PageTurnLayout>(R.id.pager)
                    val web = activity.findViewById<WebView>(R.id.webView)
                    val native = activity.findViewById<VerticalEpubView>(R.id.verticalView)
                    fun waitUntil(condition: () -> Boolean) {
                        repeat(120) {
                            var ok = false
                            runner.runOnMainSync { ok = condition() }
                            if (ok) return
                            SystemClock.sleep(80)
                        }
                        fail("Reader was not ready")
                    }
                    fun webState(): String {
                        val result = java.util.concurrent.CompletableFuture<String>()
                        runner.runOnMainSync {
                            web.evaluateJavascript(
                                "[getComputedStyle(document.body).backgroundColor, document.scrollingElement.scrollLeft]",
                            ) { result.complete(it) }
                        }
                        return result.get(5, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    waitUntil { meter.text.toString() == "0%" &&
                        (if (vertical) native else web).visibility == View.VISIBLE }
                    runner.runOnMainSync { pager.onPageTap?.invoke(if (vertical) .1f else .9f) }
                    waitUntil { meter.text.isNotEmpty() && meter.text.toString() != "0%" }
                    val webBefore = if (vertical) "" else webState()
                    var priorPosition = -1
                    var before = ""
                    runner.runOnMainSync {
                        before = meter.text.toString()
                        if (vertical) priorPosition = native.captureReadingPosition()!!.glyphOffset
                        pager.onPageTap?.invoke(.5f)
                        activity.findViewById<View>(R.id.btnSettings).performClick()
                        assertTrue(activity.findViewById<RadioButton>(R.id.readerThemeLight).isChecked)
                        activity.findViewById<RadioButton>(R.id.readerThemeDark).performClick()
                        assertEquals(ThemeMode.DARK, AppTheme.mode(activity))
                        assertEquals(activity.getColor(R.color.reader_bg_dark), ((root as View).background as ColorDrawable).color)
                        assertEquals(before, meter.text.toString())
                        if (vertical) assertEquals(priorPosition, native.captureReadingPosition()!!.glyphOffset)
                    }
                    if (!vertical) {
                        val webAfter = webState()
                        assertTrue(webAfter, webAfter.contains("rgb(30, 30, 30)"))
                        assertEquals(webBefore.substringAfterLast(','), webAfter.substringAfterLast(','))
                    }
                    runner.runOnMainSync {
                        activity.findViewById<RadioButton>(R.id.readerThemeSystem).performClick()
                        assertEquals(ThemeMode.SYSTEM, AppTheme.mode(activity))
                        activity.onBackPressedDispatcher.onBackPressed()
                        assertEquals(before, meter.text.toString())
                    }
                } finally {
                    runner.runOnMainSync { activity.finish() }
                    runner.waitForIdleSync()
                    temp.delete()
                }
            }
        } finally {
            themePrefs.edit().putString("mode", originalTheme).commit()
            ReaderConfig.save(context, original)
        }
    }

    @Test fun textSizeKeepsTheSameFirstCharacterUntilTheBookIsReopened() {
        checkFontAnchor(vertical = true)
    }

    @Test fun horizontalTextSizeKeepsTheSameFirstCharacterUntilTheBookIsReopened() {
        checkFontAnchor(vertical = false)
    }

    private fun checkFontAnchor(vertical: Boolean) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val original = ReaderConfig.load(context)
        val book = makeBook(context.cacheDir)
        val uri = Uri.fromFile(book)
        val positions = ReadingPositionStore(context.getSharedPreferences("reading_positions", 0))
        fun waitForDrawnPosition(offset: Int) {
            repeat(120) {
                if (positions.read(uri)?.textOffset == offset) return
                SystemClock.sleep(50)
            }
            throw AssertionError("Reader did not commit drawn position $offset: ${positions.read(uri)}")
        }
        fun open() = runner.startActivitySync(Intent(context, ReaderActivity::class.java)
            .setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ReaderActivity
        fun waitForOffset(activity: ReaderActivity, check: (Int) -> Boolean): Int {
            var offset = -1
            repeat(120) {
                if (vertical) {
                    runner.runOnMainSync {
                        offset = activity.findViewById<VerticalEpubView>(R.id.verticalView).firstTextOffset() ?: -1
                    }
                } else {
                    val result = java.util.concurrent.CompletableFuture<String>()
                    runner.runOnMainSync {
                        activity.findViewById<WebView>(R.id.webView).evaluateJavascript(
                            "window.JpnEpubPager ? window.JpnEpubPager.first : -1",
                        ) { result.complete(it) }
                    }
                    offset = result.get(5, java.util.concurrent.TimeUnit.SECONDS).toIntOrNull() ?: -1
                }
                if (check(offset)) return offset
                SystemClock.sleep(50)
            }
            throw AssertionError("Unexpected first character: $offset (vertical=$vertical)")
        }
        fun forward(activity: ReaderActivity) = runner.runOnMainSync {
            activity.findViewById<PageTurnLayout>(R.id.pager).onPageTap?.invoke(if (vertical) .1f else .9f)
        }
        var activity: ReaderActivity? = null
        try {
            ReaderConfig.save(context, original.copy(fontSizePx = 20, verticalWriting = vertical, animateTurns = false))
            val reader = open().also { activity = it }
            waitForOffset(reader) { it == 0 }
            SystemClock.sleep(300)
            forward(reader)
            val start = waitForOffset(reader) { it > 0 }
            waitForDrawnPosition(start)
            runner.runOnMainSync { reader.findViewById<View>(R.id.btnSettings).performClick() }
            fun resize(key: Int, increment: Int, expected: Int) {
                runner.runOnMainSync {
                    val seek = reader.findViewById<android.widget.SeekBar>(R.id.seekFontSize)
                    seek.keyProgressIncrement = increment
                    seek.onKeyDown(key, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key))
                    assertEquals(expected, seek.progress)
                }
                SystemClock.sleep(800)
                assertEquals(expected, ReaderConfig.load(context).fontSizePx)
                waitForOffset(reader) { it == start }
            }
            resize(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 9, 29)
            resize(android.view.KeyEvent.KEYCODE_DPAD_LEFT, 2, 27)
            runner.runOnMainSync { reader.onBackPressedDispatcher.onBackPressed(); reader.finish() }
            runner.waitForIdleSync()
            val reopened = open().also { activity = it }
            val natural = waitForOffset(reopened) { it >= 0 }
            assertTrue("Reopened start $natural must precede the temporary anchor $start", natural < start)
            waitForDrawnPosition(natural)
            forward(reopened)
            val next = waitForOffset(reopened) { it > natural }
            assertTrue("Reopened page [$natural, $next) must contain $start", next > start)
        } finally {
            runner.runOnMainSync { activity?.finish() }
            runner.waitForIdleSync()
            ReaderConfig.save(context, original)
            book.delete()
        }
    }

    private fun makeBook(directory: File): File {
        val temp = File.createTempFile("progress-hud", ".epub", directory)
        val prose = "雨が静かに降る夜、窓を開けると遠くに街の明かりが見えた。".repeat(27)
        ZipOutputStream(temp.outputStream()).use { zip ->
            fun add(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            add("mimetype", "application/epub+zip")
            add("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="EPUB/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            add("EPUB/book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>進捗テスト</dc:title><dc:language>ja</dc:language></metadata><manifest><item id="ch" href="one.xhtml" media-type="application/xhtml+xml"/></manifest><spine page-progression-direction="rtl"><itemref idref="ch"/></spine></package>""")
            add("EPUB/one.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>進捗テスト</title></head><body style="writing-mode:vertical-rl">${(1..20).joinToString("") { "<p>$prose</p>" }}</body></html>""")
        }
        return temp
    }

}

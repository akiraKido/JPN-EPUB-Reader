package com.jpnepub.reader.ui

import android.content.Intent
import android.content.IntentFilter
import android.app.Instrumentation
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import com.jpnepub.reader.R
import com.jpnepub.reader.renderer.ReaderConfig
import com.jpnepub.reader.vrender.VerticalEpubView
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookTocLinkTest {
    @Test fun verticalTocTapOpensTheFragmentPage() = tapTocLink(vertical = true)

    @Test fun horizontalTocTapOpensTheFragmentPage() = tapTocLink(vertical = false)

    @Test fun verticalLongPressSearchesInBrowser() = tapTocLink(vertical = true, lookup = true)

    @Test fun horizontalLongPressSearchesInBrowser() = tapTocLink(vertical = false, lookup = true)

    @Test fun emptyXhtmlAnchorDoesNotCaptureProse() = tapTocLink(vertical = false, checkEmptyAnchor = true)

    @Test fun targetsResolveOnlyAgainstReadingOrder() {
        val spine = listOf("OPS/nav/nav.xhtml", "OPS/text/one.xhtml")
        assertEquals(BookLinkTarget(1, "節"), resolveBookLink(spine[0], "../text/one.xhtml#%E7%AF%80", spine))
        assertEquals(BookLinkTarget(1, "節"), resolveBookLink(null, "OPS/text/one.xhtml#節", spine))
        assertEquals(BookLinkTarget(0, "sect"), resolveBookLink(spine[0], "#sect", spine))
        assertNull(resolveBookLink(spine[0], "https://example.test/OPS/text/one.xhtml", spine))
        assertNull(resolveBookLink(spine[0], "../../../OPS/text/one.xhtml", spine))
    }

    @Test fun ncxTargetsResolveFromNcxDirectory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = makeBook(context.cacheDir, useNcx = true)
        try {
            val book = com.jpnepub.reader.epub.EpubParser(context).parse(file)
            val tocEntry = book.toc.first()
            assertEquals("OPS/text/one.xhtml#target", tocEntry.href)
            assertEquals(BookLinkTarget(1, "target"), resolveBookLink(null, tocEntry.href, book.spine.map { it.href }))
        } finally {
            file.delete()
        }
    }

    private fun tapTocLink(vertical: Boolean, lookup: Boolean = false, checkEmptyAnchor: Boolean = false) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val original = ReaderConfig.load(context)
        val file = makeBook(context.cacheDir, lookup = lookup, emptyAnchor = checkEmptyAnchor)
        val uri = Uri.fromFile(file)
        val positions = ReadingPositionStore(context.getSharedPreferences("reading_positions", 0))
        ReaderConfig.save(context, original.copy(verticalWriting = vertical, animateTurns = false))
        val activity = runner.startActivitySync(Intent(context, ReaderActivity::class.java)
            .setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ReaderActivity
        try {
            val pager = activity.findViewById<PageTurnLayout>(R.id.pager)
            val native = activity.findViewById<VerticalEpubView>(R.id.verticalView)
            val web = activity.findViewById<WebView>(R.id.webView)
            fun waitUntil(message: String, ready: () -> Boolean) {
                repeat(160) {
                    if (ready()) return
                    SystemClock.sleep(50)
                }
                throw AssertionError("$message: ${positions.read(uri)}")
            }
            waitUntil("Contents page did not open") { positions.read(uri)?.href == "OPS/nav/nav.xhtml" }
            if (checkEmptyAnchor) {
                val result = CompletableFuture<String>()
                runner.runOnMainSync {
                    web.evaluateJavascript("""
                        (function() {
                            const p = document.querySelector('#prose');
                            const a = document.querySelector('#empty-link');
                            return [a.textContent, !!p.closest('a'), getComputedStyle(p).textDecorationLine];
                        })()
                    """.trimIndent()) { result.complete(it) }
                }
                val state = JSONArray(result.get(5, TimeUnit.SECONDS))
                assertEquals("", state.getString(0))
                assertEquals(false, state.getBoolean(1))
                assertEquals("none", state.getString(2))
                return
            }
            var x = -1f
            var y = -1f
            if (vertical) {
                runner.runOnMainSync {
                    search@ for (px in 0 until pager.width step 3) for (py in 0 until pager.height step 3) {
                        if (native.linkAt(px.toFloat(), py.toFloat())?.let {
                            it.source == "OPS/nav/nav.xhtml" && it.href == "../text/one.xhtml#target"
                        } == true) {
                            x = px.toFloat()
                            y = py.toFloat()
                            break@search
                        }
                    }
                }
            } else {
                val result = CompletableFuture<String>()
                runner.runOnMainSync {
                    web.evaluateJavascript("""
                        (function() {
                            var a = document.querySelector('nav a');
                            var r = a.getClientRects()[0];
                            return [(r.left+r.width/2)/innerWidth, (r.top+r.height/2)/innerHeight];
                        })()
                    """.trimIndent()) { result.complete(it) }
                }
                val coords = JSONArray(result.get(5, TimeUnit.SECONDS))
                runner.runOnMainSync {
                    x = coords.getDouble(0).toFloat() * pager.width
                    y = coords.getDouble(1).toFloat() * pager.height
                }
            }
            assertTrue("Contents link hit area [$x,$y]", x >= 0f && y >= 0f)
            if (lookup) {
                val search = CompletableFuture<Intent>()
                val monitor = object : Instrumentation.ActivityMonitor() {
                    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                        if (intent.action != Intent.ACTION_VIEW || intent.data?.host != "www.google.com") return null
                        search.complete(intent)
                        return Instrumentation.ActivityResult(0, null)
                    }
                }
                runner.addMonitor(monitor)
                try {
                    val down = SystemClock.uptimeMillis()
                    fun event(action: Int) = runner.runOnMainSync {
                        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also {
                            pager.dispatchTouchEvent(it)
                            it.recycle()
                        }
                    }
                    event(MotionEvent.ACTION_DOWN)
                    SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
                    event(MotionEvent.ACTION_UP)
                    var button: AccessibilityNodeInfo? = null
                    waitUntil("Long press did not show the search action") {
                        val root = runner.uiAutomation.rootInActiveWindow
                        button = root?.findAccessibilityNodeInfosByText("意味を検索")
                            ?.firstOrNull { it.isClickable }
                        button != null
                    }
                    assertEquals(null, search.getNow(null))
                    assertTrue(button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    val launch = search.get(5, TimeUnit.SECONDS)
                    assertEquals("https", launch.data?.scheme)
                    assertEquals("/search", launch.data?.path)
                    assertEquals("望遠鏡 意味", launch.data?.getQueryParameter("q"))
                    assertEquals("OPS/nav/nav.xhtml", positions.read(uri)?.href)
                    return
                } finally {
                    runner.removeMonitor(monitor)
                }
            }
            runner.runOnMainSync {
                val time = SystemClock.uptimeMillis()
                for ((action, offset) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L)) {
                    MotionEvent.obtain(time, time + offset, action, x, y, 0).also {
                        pager.dispatchTouchEvent(it)
                        it.recycle()
                    }
                }
            }
            waitUntil("Tapped link did not reach the later fragment page") {
                positions.read(uri)?.let { it.href == "OPS/text/one.xhtml" && it.page > 0 } == true
            }
        } finally {
            runner.runOnMainSync { activity.finish() }
            runner.waitForIdleSync()
            ReaderConfig.save(context, original)
            file.delete()
        }
    }

    private fun makeBook(directory: File, useNcx: Boolean = false, lookup: Boolean = false, emptyAnchor: Boolean = false): File =
        File.createTempFile("toc-link-test", ".epub", directory).apply {
            ZipOutputStream(outputStream()).use { zip ->
                fun add(path: String, content: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
                add("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""")
                add("OPS/book.opf", """
                    <package xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <metadata><dc:title>Synthetic Contents</dc:title></metadata>
                    <manifest>
                    <item id="nav" href="nav/nav.xhtml" media-type="application/xhtml+xml" ${if (useNcx) "" else "properties=\"nav\""} />
                    ${if (useNcx) """<item id="toc" href="nav/toc.ncx" media-type="application/x-dtbncx+xml"/>""" else ""}
                    <item id="body" href="text/one.xhtml" media-type="application/xhtml+xml"/>
                    </manifest><spine page-progression-direction="rtl"><itemref idref="nav"/><itemref idref="body"/></spine></package>
                """.trimIndent())
                add("OPS/nav/nav.xhtml", """
                    <html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc">
                    <ol><li><a href="../text/one.xhtml#target">${if (lookup) "望遠鏡" else "節へ"}</a></li></ol>
                    </nav>${if (emptyAnchor) """<a id="empty-link" href="#line" aria-hidden="true"/><p id="prose">通常の本文。</p>""" else ""}</body></html>
                """.trimIndent())
                if (useNcx) add("OPS/nav/toc.ncx", """
                    <ncx><navMap><navPoint id="ch"><navLabel><text>Section</text></navLabel>
                    <content src="../text/one.xhtml#target"/></navPoint></navMap></ncx>
                """.trimIndent())
                val before = "<p>前の文章です。春夏秋冬をたっぷり過ごします。</p>".repeat(170)
                add("OPS/text/one.xhtml", """<html><body>$before<h2 id="target">目標の節</h2><p>続きです。</p></body></html>""")
            }
        }
}

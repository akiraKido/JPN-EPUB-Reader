package com.jpnepub.reader.ui

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import com.jpnepub.reader.R
import com.jpnepub.reader.renderer.ReaderConfig
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HorizontalPageAdvanceTest {
    @Test fun longContentsKeepsAdvancingToItsLastPage() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val config = ReaderConfig.load(context)
        val file = File.createTempFile("long-contents", ".epub", context.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun add(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
                add("META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""")
                add("book.opf", """
                    <package xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <metadata><dc:title>Long contents</dc:title></metadata>
                    <manifest><item id="contents" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest>
                    <spine><itemref idref="contents"/></spine></package>
                """.trimIndent())
                val entries = (1..550).joinToString("") { i ->
                    """<li><a href="#toc">項目 $i (example_long_distribution_identifier_name&lt;ResultType&gt;)</a></li>"""
                }
                add("nav.xhtml", """<!DOCTYPE html><html xmlns:epub="http://www.idpf.org/2007/ops"><head><meta charset="UTF-8"/></head><body><nav id="toc" epub:type="toc"><ol>$entries</ol></nav></body></html>""")
            }
            ReaderConfig.save(context, config.copy(verticalWriting = false, animateTurns = false))
            val activity = runner.startActivitySync(Intent(context, ReaderActivity::class.java)
                .setData(Uri.fromFile(file)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ReaderActivity
            try {
                val web = activity.findViewById<WebView>(R.id.webView)
                fun evaluate(script: String): String {
                    val result = CompletableFuture<String>()
                    runner.runOnMainSync { web.evaluateJavascript(script) { result.complete(it) } }
                    return result.get(10, TimeUnit.SECONDS)
                }
                val deadline = SystemClock.uptimeMillis() + 25000
                while (evaluate("Boolean(window.JpnEpubPager && JpnEpubPager.n > 8)") != "true") {
                    assertTrue("Long TOC did not paginate", SystemClock.uptimeMillis() < deadline)
                    SystemClock.sleep(100)
                }
                val step = JSONArray(evaluate("""
                    (function(){
                        const p = JpnEpubPager;
                        p.next();
                        return [p.p, document.documentElement.clientWidth, document.documentElement.clientHeight];
                    })()
                """.trimIndent()))
                val w = step.getInt(1)
                val h = step.getInt(2)
                val landscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val wide = w >= 600 && ((h >= 460 && w >= h * .82) || w >= h * 1.2)
                assertEquals("Pages advanced per turn at ${w}x$h",
                    if (landscape && wide) 2 else 1, step.getInt(0))
                val values = JSONArray(evaluate("""
                    (function(){
                        const pager = JpnEpubPager, out=[];
                        function record() {
                            out.push([pager.p, document.scrollingElement.scrollLeft, pager.first]);
                        }
                        pager.p=pager.n-9;
                        pager.go();
                        record();
                        while(pager.p < pager.n-1 && out.length < 10) {
                            pager.next();
                            record();
                        }
                        return out;
                    })()
                """.trimIndent()))
                assertTrue(values.length() >= 5)
                for (i in 1 until values.length()) {
                    val previous = values.getJSONArray(i - 1)
                    val current = values.getJSONArray(i)
                    assertTrue("Page turned without scrolling: $values", current.getDouble(1) > previous.getDouble(1))
                    assertTrue("Page turned without advancing text: $values", current.getInt(2) > previous.getInt(2))
                }
            } finally {
                runner.runOnMainSync { activity.finish() }
                runner.waitForIdleSync()
            }
        } finally {
            ReaderConfig.save(context, config)
            file.delete()
        }
    }
}

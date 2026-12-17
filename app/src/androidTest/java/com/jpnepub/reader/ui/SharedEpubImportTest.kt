package com.jpnepub.reader.ui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@SdkSuppress(minSdkVersion = 29)
class SharedEpubImportTest {
    @Test fun sharedBookSurvivesSourceRemovalAndOpeningIdenticalBytesAgain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val shelf = BookshelfStore(context.getSharedPreferences("bookshelf", 0))
        val before = shelf.read()
        val title = "Shared test " + UUID.randomUUID()
        val first = File.createTempFile("shared-original", ".epub", context.cacheDir)
        val second = File.createTempFile("shared-copy", ".epub", context.cacheDir)
        val resolver = context.contentResolver
        fun publish(file: File): Uri {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "${UUID.randomUUID()}.epub")
                put(MediaStore.Downloads.MIME_TYPE, "application/epub+zip")
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            requireNotNull(resolver.openOutputStream(uri)).use { output ->
                file.inputStream().use { it.copyTo(output) }
            }
            return uri
        }
        var sharedUri: Uri? = null
        var openedUri: Uri? = null
        var saved: MainActivity.BookEntry? = null
        try {
            ZipOutputStream(first.outputStream()).use { zip ->
                mapOf(
                    "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
                    "content.opf" to """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>$title</dc:title></metadata><manifest><item id="p" href="p.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="p"/></spine></package>""",
                    "p.xhtml" to """<html><body><p>Synthetic EPUB body.</p></body></html>""",
                ).forEach { (name, text) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            first.copyTo(second, overwrite = true)
            val source = publish(first).also { sharedUri = it }
            val duplicate = publish(second).also { openedUri = it }
            val mime = "application/epub+zip"
            val monitor = instrumentation.addMonitor(ReaderActivity::class.java.name, null, false)
            try {
                instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, source)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }).let { activity ->
                    val reader = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000))
                    instrumentation.runOnMainSync { reader.finish(); activity.finish() }
                }
            } finally { instrumentation.removeMonitor(monitor) }
            val entry = shelf.read().single { it.title == title }.also { saved = it }
            assertTrue(resolver.delete(source, null, null) == 1)
            sharedUri = null
            assertEquals(title, com.jpnepub.reader.epub.EpubParser(context).parse(entry.uri).title)
            val viewMonitor = instrumentation.addMonitor(ReaderActivity::class.java.name, null, false)
            try {
                instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    setDataAndType(duplicate, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }).let { activity ->
                    val reader = requireNotNull(instrumentation.waitForMonitorWithTimeout(viewMonitor, 10_000))
                    assertEquals(entry.uri, reader.intent.data)
                    instrumentation.runOnMainSync { reader.finish(); activity.finish() }
                }
            } finally { instrumentation.removeMonitor(viewMonitor) }
            assertEquals(listOf(entry), shelf.read().filter { it.title == title })
        } finally {
            sharedUri?.let { resolver.delete(it, null, null) }
            openedUri?.let { resolver.delete(it, null, null) }
            first.delete()
            second.delete()
            saved?.uri?.path?.let { File(it).delete() }
            shelf.write(before)
        }
    }
}

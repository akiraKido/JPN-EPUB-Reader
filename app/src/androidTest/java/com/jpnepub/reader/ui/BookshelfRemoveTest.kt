package com.jpnepub.reader.ui

import android.content.Intent
import android.net.Uri
import android.view.inspector.WindowInspector
import android.widget.Button
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.jpnepub.reader.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class BookshelfRemoveTest {
    @Test fun longPressAndConfirmKeepsAnExternalFile() = removeFromShelf(privateCopy = false)

    @Test fun longPressAndConfirmDeletesOnlyTheAppOwnedShareCopy() =
        removeFromShelf(privateCopy = true)

    private fun removeFromShelf(privateCopy: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val shelf = BookshelfStore(context.getSharedPreferences("bookshelf", 0))
        val previous = shelf.read()
        val source = File.createTempFile("shelf-original", ".epub", context.cacheDir)
        source.writeText(UUID.randomUUID().toString())
        val hash = MessageDigest.getInstance("SHA-256").digest(source.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val managed = if (privateCopy) {
            val directory = File(context.noBackupFilesDir, "shared-epubs").apply { mkdirs() }
            source.copyTo(File(directory, "$hash.epub"))
        } else null
        val entry = MainActivity.BookEntry("Synthetic test book", "Test author", Uri.fromFile(managed ?: source))
        fun withBookshelf(block: (MainActivity) -> Unit) {
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            try {
                instrumentation.waitForIdleSync()
                block(activity)
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
                instrumentation.waitForIdleSync()
            }
        }
        try {
            shelf.write(listOf(entry))
            withBookshelf { activity ->
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    val recycler = activity.findViewById<RecyclerView>(R.id.bookshelfRecycler)
                    assertEquals(1, recycler.adapter?.itemCount)
                    assertTrue(requireNotNull(recycler.findViewHolderForAdapterPosition(0)).itemView.performLongClick())
                }
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    val confirm = WindowInspector.getGlobalWindowViews().asReversed()
                        .firstNotNullOf { it.findViewById<Button>(android.R.id.button1) }
                    assertEquals(context.getString(R.string.remove_book), confirm.text.toString())
                    assertTrue(confirm.performClick())
                }
                instrumentation.waitForIdleSync()
                assertTrue(shelf.read().isEmpty())
                assertTrue(source.isFile)
                if (managed != null) assertFalse(managed.exists())
            }
            withBookshelf { activity ->
                instrumentation.runOnMainSync {
                    assertEquals(0, activity.findViewById<RecyclerView>(R.id.bookshelfRecycler).adapter?.itemCount)
                }
            }
        } finally {
            shelf.write(previous)
            managed?.delete()
            source.delete()
        }
    }
}

package com.jpnepub.reader.ui

import android.content.Context
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class BookshelfStoreTest {
    @Test fun reopeningStoreRestoresBooksWithoutDuplicateUris() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "bookshelf-test-" + UUID.randomUUID().toString()
        try {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val a = MainActivity.BookEntry("読書", "著者", Uri.parse("content://example.test/a"))
            val b = MainActivity.BookEntry("第二巻", "", Uri.parse("content://example.test/b"))
            BookshelfStore(prefs).write(listOf(a, a, b))
            assertEquals(listOf(a, b), BookshelfStore(context.getSharedPreferences(name, Context.MODE_PRIVATE)).read())
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}

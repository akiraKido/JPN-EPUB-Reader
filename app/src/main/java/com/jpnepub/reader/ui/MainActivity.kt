package com.jpnepub.reader.ui

import android.content.Intent
import android.net.Uri
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowCompat
import androidx.core.content.IntentCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.jpnepub.reader.databinding.ActivityMainBinding
import com.jpnepub.reader.R
import com.jpnepub.reader.epub.EpubParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val bookList = mutableListOf<BookEntry>()
    private lateinit var adapter: BookshelfAdapter
    private lateinit var bookshelf: BookshelfStore
    private lateinit var palette: BookshelfPalette

    data class BookEntry(
        val title: String,
        val author: String,
        val uri: Uri
    )

    private val openFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { openEpub(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setSafeContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        bookshelf = BookshelfStore(getSharedPreferences("bookshelf", MODE_PRIVATE))
        bookList.addAll(bookshelf.read())
        palette = BookshelfPalette.resolve(this, AppTheme.isDark(this))
        adapter = BookshelfAdapter(bookList, palette, { entry -> launchReader(entry.uri) }, ::confirmRemoveBook)
        binding.bookshelfRecycler.layoutManager = LinearLayoutManager(this)
        binding.bookshelfRecycler.adapter = adapter

        binding.fabOpen.setOnClickListener {
            openFileLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
        }

        applyBookshelfPalette()
        updateEmptyState()

        // Handle intent (e.g., "Open with")
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val dark = AppTheme.isDark(this)
        if (palette.isDark != dark) {
            palette = BookshelfPalette.resolve(this, dark)
            adapter.updatePalette(palette)
        }
        applyBookshelfPalette()
        refreshBookshelf()
    }

    private fun applyBookshelfPalette() = with(binding) {
        root.setBackgroundColor(palette.background)
        root.setHeaderColor(palette.header)
        bookshelfAppBar.setBackgroundColor(palette.header)
        toolbar.setBackgroundColor(palette.header)
        toolbar.setTitleTextColor(palette.onHeader)
        emptyText.setTextColor(palette.secondary)
        fabOpen.backgroundTintList = ColorStateList.valueOf(palette.add)
        fabOpen.imageTintList = ColorStateList.valueOf(palette.onHeader)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = false // light icons on either dark-brown header
            isAppearanceLightNavigationBars = !palette.isDark
        }
        Unit
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.bookshelf_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_bookshelf_settings) {
            startActivity(Intent(this, SettingsActivity::class.java))
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
            else -> null
        }
        uri?.let { openEpub(it, shared = true) }
    }

    private fun openEpub(uri: Uri, shared: Boolean = false) {
        val existing = bookList.firstOrNull { it.uri == uri }
        if (existing != null) {
            launchReader(existing.uri)
            return
        }

        lifecycleScope.launch {
            try {
                val entry = withContext(Dispatchers.IO) {
                    if (shared) {
                        importSharedEpub(uri)
                    } else {
                        // ACTION_OPEN_DOCUMENT grants a URI that can survive app restarts.
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        val book = EpubParser(this@MainActivity).parse(uri)
                        BookEntry(book.title, book.author, uri)
                    }
                }

                // Intent dispatch can create a second bookshelf activity. Merge the latest list
                // instead of replacing it with the snapshot from onCreate.
                val latest = bookshelf.read()
                if (latest.none { it.uri == entry.uri }) bookshelf.write(latest + entry)
                refreshBookshelf()
                launchReader(entry.uri)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(
                    this@MainActivity,
                    "${getString(com.jpnepub.reader.R.string.error_open_file)}: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private val sharedEpubDirectory get() = File(noBackupFilesDir, "shared-epubs")

    private fun importSharedEpub(source: Uri): BookEntry {
        // Shared content URIs often lose permission once the sending activity is gone.
        val directory = sharedEpubDirectory
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create EPUB library")
        val temporary = File.createTempFile("import-", ".epub", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = contentResolver.openInputStream(source) ?: throw IOException("Cannot open EPUB file")
            DigestInputStream(input, digest).use { stream ->
                temporary.outputStream().use { stream.copyTo(it) }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val stored = File(directory, "$hash.epub")
            val storedUri = Uri.fromFile(stored)
            if (stored.isFile) bookshelf.read().firstOrNull { it.uri == storedUri }?.let { return it }
            val book = EpubParser(this).parse(temporary)
            if (!stored.isFile && !temporary.renameTo(stored)) throw IOException("Cannot save EPUB")
            return BookEntry(book.title, book.author, storedUri)
        } finally {
            temporary.delete()
        }
    }

    private fun confirmRemoveBook(entry: BookEntry) {
        AlertDialog.Builder(this)
            .setTitle(R.string.remove_book_from_shelf)
            .setMessage(getString(R.string.remove_book_confirmation, entry.title))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.remove_book) { _, _ ->
                bookshelf.write(bookshelf.read().filterNot { it.uri == entry.uri })
                deleteSharedCopy(entry.uri)
                refreshBookshelf()
            }
            .show()
    }

    private fun deleteSharedCopy(uri: Uri) {
        if (uri.scheme != "file" || !uri.authority.isNullOrEmpty()) return
        val file = uri.path?.let(::File) ?: return
        if (!Regex("[0-9a-f]{64}[.]epub").matches(file.name)) return
        // A document provider or a user-selected file is never app-owned.
        try {
            val directory = sharedEpubDirectory.canonicalFile
            if (directory.parentFile == noBackupFilesDir.canonicalFile &&
                directory.name == "shared-epubs" &&
                file.canonicalFile == File(directory, file.name) && file.isFile
            ) {
                file.delete()
            }
        } catch (_: IOException) {
            // The shelf entry is removed even if its private file has already gone.
        }
    }

    private fun refreshBookshelf() {
        val latest = bookshelf.read()
        if (bookList != latest) {
            bookList.clear()
            bookList.addAll(latest)
            adapter.notifyDataSetChanged()
        }
        updateEmptyState()
    }

    private fun launchReader(uri: Uri) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            data = uri
            if (uri.scheme == "content") addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }

    private fun updateEmptyState() {
        binding.emptyText.visibility = if (bookList.isEmpty()) View.VISIBLE else View.GONE
        binding.bookshelfRecycler.visibility = if (bookList.isEmpty()) View.GONE else View.VISIBLE
    }
}

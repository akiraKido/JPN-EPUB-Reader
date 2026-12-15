package com.jpnepub.reader.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.jpnepub.reader.databinding.ActivityMainBinding
import com.jpnepub.reader.epub.EpubBook
import com.jpnepub.reader.epub.EpubParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val bookList = mutableListOf<BookEntry>()
    private lateinit var adapter: BookshelfAdapter
    private lateinit var bookshelf: BookshelfStore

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
        adapter = BookshelfAdapter(bookList) { entry ->
            launchReader(entry.uri)
        }
        binding.bookshelfRecycler.layoutManager = LinearLayoutManager(this)
        binding.bookshelfRecycler.adapter = adapter

        binding.fabOpen.setOnClickListener {
            openFileLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
        }

        updateEmptyState()

        // Handle intent (e.g., "Open with")
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                launchReader(uri)
            }
        }
    }

    private fun openEpub(uri: Uri) {
        val existing = bookList.firstOrNull { it.uri == uri }
        if (existing != null) {
            launchReader(existing.uri)
            return
        }

        lifecycleScope.launch {
            try {
                // ACTION_OPEN_DOCUMENT grants a URI that can survive app restarts.
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val book = withContext(Dispatchers.IO) {
                    EpubParser(this@MainActivity).parse(uri)
                }

                val entry = BookEntry(book.title, book.author, uri)
                if (bookList.none { it.uri == uri }) {
                    bookList.add(entry)
                    bookshelf.write(bookList)
                    adapter.notifyItemInserted(bookList.lastIndex)
                }
                updateEmptyState()
                launchReader(uri)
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

    private fun launchReader(uri: Uri) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            data = uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }

    private fun updateEmptyState() {
        binding.emptyText.visibility = if (bookList.isEmpty()) View.VISIBLE else View.GONE
        binding.bookshelfRecycler.visibility = if (bookList.isEmpty()) View.GONE else View.VISIBLE
    }
}

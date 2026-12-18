package com.jpnepub.reader.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.res.Configuration
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ReplacementSpan
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jpnepub.reader.R
import com.jpnepub.reader.databinding.ActivityReaderBinding
import com.jpnepub.reader.databinding.DialogSettingsBinding
import com.jpnepub.reader.epub.EpubBook
import com.jpnepub.reader.epub.EpubParser
import com.jpnepub.reader.epub.TitlePart
import com.jpnepub.reader.renderer.EpubRenderer
import com.jpnepub.reader.renderer.ReaderConfig
import com.jpnepub.reader.renderer.TurnAnimation
import com.jpnepub.reader.vrender.ContentExtractor
import com.jpnepub.reader.vrender.ContentNode
import com.jpnepub.reader.vrender.Page
import com.jpnepub.reader.vrender.OuterPageViewport
import com.jpnepub.reader.vrender.VerticalReadingPosition
import com.jpnepub.reader.vrender.TEXT_PAGE_ANCHOR
import com.jpnepub.reader.vrender.readingCharCount
import com.jpnepub.reader.manga.MangaView
import com.jpnepub.reader.vrender.VerticalEpubView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

class ReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReaderBinding
    private var book: EpubBook? = null
    private var renderer: EpubRenderer? = null
    private var currentChapter = 0
    private var config = ReaderConfig()
    private var barsVisible = false

    private val pacePrefs by lazy { getSharedPreferences("reader_pace", MODE_PRIVATE) }
    private val readingPace by lazy { ReadingPace(pacePrefs.getFloat("chars_per_minute", ReadingPace.DEFAULT_RATE)) }
    private var showReadingTime = false
    private var readerResumed = false
    private var textIndex: BookTextIndex? = null
    private data class PaceTurn(val chapter: Int, val page: Int, val offset: Int, val at: Long)
    private var paceTurn: PaceTurn? = null
    private var paceReposition = false

    private var pageIndex = 0
    private var pageCount = 0
    private var webStartFromEnd = false
    private var webFragment: String? = null
    private var webHasBookLinks = false
    private val webLinkTag = Regex("""<a\b[^>]*\bhref\s*=""", RegexOption.IGNORE_CASE)
    private var webResume: SavedReadingPosition? = null
    private var webFirstTextOffset = -1
    private var webVisibleLeaves = 1
    private val webCoverViewport by lazy {
        getSharedPreferences("horizontal_cover_viewport", MODE_PRIVATE)
    }
    private var webVisualRequest = 0L
    private var currentTextBreak = -1
    private var fontPinIsTemporary = false
    private var webFontReflowRequest = 0
    private val textAnchorScript by lazy {
        listOf("text-page-anchor.js", "horizontal-pager.js", "word-lookup.js").joinToString("\n") { name ->
            assets.open(name).bufferedReader().use { it.readText() }
        }
    }
    private var nativeLoadedChapter: Int? = null
    private var chapterLoadGeneration = 0
    private var positionPreviewActive = false
    private var closeReaderOptions: (() -> Unit)? = null
    private var repaintReaderOptions: (() -> Unit)? = null
    private var lastSavedPosition: SavedReadingPosition? = null
    private val readingPositions by lazy {
        ReadingPositionStore(getSharedPreferences("reading_positions", MODE_PRIVATE))
    }
    private data class SpreadChapter(val nodes: List<ContentNode>, val pages: List<Page>)

    private var companionJob: Job? = null
    private var companionRequest: Pair<VerticalEpubView.PaginationKey, Int>? = null
    private var spreadTurnJob: Job? = null
    private var spreadCacheKey: VerticalEpubView.PaginationKey? = null
    private val spreadChapters = LinkedHashMap<Int, SpreadChapter>(3, 0.75f, true)

    private var indexJob: Job? = null
    private var requestedKey: VerticalEpubView.PaginationKey? = null
    private val bookPageIndexes = LinkedHashMap<VerticalEpubView.PaginationKey, IntArray>(4, 0.75f, true)

    /** 縦書きEPUBは Canvas ベースのネイティブ描画を使う */
    private var useNativeVertical = false
    /** 漫画EPUB (画像のみ) は MangaView を使う */
    private var isMangaMode = false
    /** チャプター切替時、次チャプターを末尾から表示する指示 (前ページ操作で境界を越えた場合) */
    private var pendingStartFromEnd = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setSafeContentView(binding.root)

        config = ReaderConfig.load(this).copy(darkMode = AppTheme.isDark(this)).withDarkMode()
        setupWebView()
        setupNativeView()
        showReadingTime = pacePrefs.getBoolean("show_time", false)
        setupControls()
        updateHudColors()

        intent.data?.let { uri ->
            binding.progressBar.visibility = View.VISIBLE
            lifecycleScope.launch {
                try {
                    val parsed = withContext(Dispatchers.IO) {
                        EpubParser(this@ReaderActivity).parse(uri)
                    }
                    book = parsed
                    renderer = EpubRenderer(parsed, config)
                    binding.tvTitle.text = parsed.title
                    isMangaMode = parsed.isManga
                    binding.bookProgress.isClickable = !isMangaMode
                    if (!isMangaMode) indexBookText(parsed)
                    useNativeVertical = !isMangaMode && parsed.isVertical && config.verticalWriting
                    showActiveRenderer(waitForPage = !isMangaMode)
                    val saved = readingPositions.read(uri)
                    lastSavedPosition = saved
                    if (isMangaMode) {
                        setupMangaView()
                        loadMangaPages(parsed, saved?.page?.takeIf { saved.mode == "manga" } ?: 0)
                    } else {
                        val chapter = saved?.let {
                            parsed.spine.indexOfFirst { spine -> spine.href == it.href }
                                .takeIf { index -> index >= 0 }
                                ?: it.chapter.coerceIn(0, parsed.spine.lastIndex.coerceAtLeast(0))
                        } ?: 0
                        loadChapter(chapter, resume = saved)
                    }
                } catch (e: CancellationException) {
                    throw e // A fold/resize can recreate the Activity during EPUB loading.
                } catch (e: Exception) {
                    Toast.makeText(
                        this@ReaderActivity,
                        "${getString(R.string.error_open_file)}: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                } finally {
                    binding.progressBar.visibility = View.GONE
                }
            }
        }
    }

    private fun updateReaderPalette() {
        // Paint the newly exposed inset area in the same color as the page.
        binding.root.setBackgroundResource(when {
            isMangaMode -> android.R.color.black
            config.darkMode -> R.color.reader_bg_dark
            else -> R.color.reader_bg
        })
        setLightBarBackground(!isMangaMode && !config.darkMode)
        updateHudColors()
        binding.webView.setBackgroundColor(Color.parseColor(config.backgroundColor))
    }

    private fun syncReaderTheme() {
        val dark = AppTheme.isDark(this)
        if (config.darkMode == dark) return
        config = config.copy(darkMode = dark).withDarkMode()
        renderer = book?.let { EpubRenderer(it, config) }
        binding.verticalView.setDarkMode(dark)
        updateReaderPalette()
        binding.root.invalidate() // redraw the portion of the book crease outside the pager
        if (!useNativeVertical && !isMangaMode) updateWebTheme()
        repaintReaderOptions?.invoke()
    }

    private fun updateWebTheme() {
        val css = org.json.JSONObject.quote(EpubRenderer.themeCss(config))
        binding.webView.evaluateJavascript(
            "(function(){ var s=document.getElementById('jpnepub-reader-theme'); if(s) s.textContent=$css; })();",
            null,
        )
    }

    private fun showActiveRenderer(waitForPage: Boolean = false) {
        updateReaderPalette()
        if (!useNativeVertical) {
            indexJob?.cancel()
            requestedKey = null
        }

        if (isMangaMode) {
            binding.webView.visibility = View.GONE
            binding.verticalView.visibility = View.GONE
            binding.mangaView.visibility = View.VISIBLE
        } else {
            binding.mangaView.visibility = View.GONE
            val target = if (useNativeVertical) binding.verticalView else binding.webView
            val previous = if (useNativeVertical) binding.webView else binding.verticalView
            if (waitForPage) {
                // Keep the previous leaf in place while the new renderer is
                // measured, but don't expose its initial (wrong) position.
                if (target.visibility != View.VISIBLE) target.visibility = View.INVISIBLE
            } else {
                target.visibility = View.VISIBLE
                previous.visibility = View.GONE
            }
        }
    }

    private fun canTurnPage(next: Boolean): Boolean {
        val b = book ?: return false
        if (pageCount <= 0 || spreadTurnJob?.isActive == true) return false
        if (useNativeVertical && binding.verticalView.usesBookSpread()) {
            return when (val target = spreadTurnTarget(b, next)) {
                SpreadDestination.End -> false
                is SpreadDestination.Page -> true
                is SpreadDestination.NeedsCount -> {
                    // The last page may already be visible on the left. Wait
                    // for the companion to tell how many unseen pages remain.
                    !(next && target.chapter == b.spine.lastIndex &&
                        currentChapter == target.chapter - 1 && pageIndex == pageCount - 1)
                }
            }
        }
        val atEdge = if (next) pageIndex >= pageCount - 1 else pageIndex == 0
        return !atEdge || (!isMangaMode &&
            (if (next) currentChapter < b.spine.lastIndex else currentChapter > 0))
    }

    // Right-bound text advances by dragging to the right or tapping the left edge.
    private val forwardMovesRight: Boolean
        get() = if (isMangaMode) config.rtlPageTurn else useNativeVertical

    private fun turnPage(
        next: Boolean, carryPaperDrag: Boolean = false, slideRight: Boolean = next == forwardMovesRight,
    ): Boolean {
        if (!canTurnPage(next)) return false
        paceTurn = if (next && canTimeReading()) activeTextOffset()?.let {
            PaceTurn(currentChapter, pageIndex, it, SystemClock.elapsedRealtime())
        } else null
        if (!carryPaperDrag) {
            binding.pager.prepareTurn(
                if (config.animateTurns) config.pageTurnStyle else TurnAnimation.NONE,
                right = slideRight,
                darkPage = config.darkMode || isMangaMode,
            )
        }
        when {
            isMangaMode -> with(binding.mangaView) { if (next) nextPage() else prevPage() }
            useNativeVertical -> if (binding.verticalView.usesBookSpread()) {
                turnSpread(next)
            } else {
                with(binding.verticalView) { if (next) nextPage() else prevPage() }
            }
            else -> binding.webView.evaluateJavascript(
                if (next) "JpnEpubPager.next();" else "JpnEpubPager.prev();", null
            )
        }
        return true
    }

    // ================================================================
    //   ネイティブ縦書き View のセットアップ
    // ================================================================
    private fun setupNativeView() {
        val pageViewport = getSharedPreferences("outer_page_viewport", MODE_PRIVATE)
        val storedWidth = pageViewport.getFloat("width_dp", 0f)
        val storedHeight = pageViewport.getFloat("height_dp", 0f)
        val storedDensity = pageViewport.getFloat("density", 0f)
        val storedTop = pageViewport.getFloat("top_dp", Float.NaN).takeIf { it in 0f..240f }
        var stored = if (storedWidth in 160f..1600f && storedHeight in 200f..2400f &&
            storedDensity in .5f..8f) {
            OuterPageViewport(storedWidth, storedHeight, storedDensity, storedTop)
        } else null
        binding.verticalView.setOuterPageViewport(stored)
        binding.verticalView.onOuterPageViewportChanged = { measured ->
            if (measured != stored) {
                stored = measured
                pageViewport.edit()
                    .putFloat("width_dp", measured.widthDp)
                    .putFloat("height_dp", measured.heightDp)
                    .putFloat("density", measured.density)
                    .putFloat("top_dp", measured.topDp ?: Float.NaN)
                    .apply()
            }
        }
        val fontSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            config.fontSizePx.toFloat(),
            resources.displayMetrics
        )
        binding.verticalView.setStyle(
            fontSizePx = fontSizePx,
            darkMode = config.darkMode,
            bold = config.bold,
        )
        binding.verticalView.onPageChanged = { page, total ->
            if (useNativeVertical && nativeLoadedChapter == currentChapter) updateProgress(page, total)
        }
        binding.verticalView.onChapterBoundary = { direction ->
            if (direction > 0) navigateNext()
            else {
                pendingStartFromEnd = true
                navigatePrev()
            }
        }
    }

    // ================================================================
    //   漫画ビューのセットアップ
    // ================================================================
    private fun setupMangaView() {
        binding.mangaView.onPageChanged = { page, total ->
            updateProgress(page, total)
        }
        // Manga is a flat list — no chapter boundaries to cross
        binding.mangaView.onChapterBoundary = null
    }

    /**
     * Load all manga pages at once into MangaView.
     * Unlike text EPUBs which load one spine item at a time,
     * manga treats the entire book as a flat page list.
     */
    private fun loadMangaPages(b: EpubBook, startPage: Int = 0) {
        binding.mangaView.setPages(
            pages = b.mangaPages,
            imageResolver = { path -> b.resources[path] },
            startPage = startPage,
        )
        binding.progressBar.visibility = View.GONE
    }

    // ================================================================
    //   WebView のセットアップ (横書き用にのみ使用)
    // ================================================================
    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = true
            defaultTextEncodingName = "UTF-8"
            defaultFontSize = 18
            textZoom = Math.round(100f * config.fontSizePx / 18)
            standardFontFamily = "serif"
            serifFontFamily = "Noto Serif CJK JP"
            sansSerifFontFamily = "Noto Sans CJK JP"
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            loadWithOverviewMode = false
            useWideViewPort = true
        }

        binding.webView.isVerticalScrollBarEnabled = false
        binding.webView.isHorizontalScrollBarEnabled = false
        binding.webView.setOnTouchListener { _, _ -> true }

        binding.webView.addJavascriptInterface(JsBridge(), "JpnEpubBridge")

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!useNativeVertical && !isMangaMode && book != null) {
                    updateWebTheme()
                    view?.evaluateJavascript(pagerJs(), null)
                }
            }
        }
    }

    /**
     * 横書き用ページネーション JS (FolioReader 方式: CSS columns + scrollLeft)。
     * 縦書きは Canvas ネイティブレンダリングを使うので WebView 経路は横書き専用。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::binding.isInitialized || useNativeVertical || isMangaMode) return
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        binding.webView.evaluateJavascript("""
            window.JpnEpubLandscape = $landscape;
            if (window.JpnEpubPager && window.JpnEpubPager.onViewportChange) {
                window.JpnEpubPager.onViewportChange();
            }
        """.trimIndent(), null)
    }

    private fun pagerJs(): String {
        val generation = chapterLoadGeneration
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val resumeText = if (webStartFromEnd) -1 else webResume?.textOffset ?: -1
        val breakAt = webResume?.textBreak ?: -1
        val fraction = webResume?.fraction ?: 0f
        val coverW = webCoverViewport.getInt("width", 0)
        val coverH = webCoverViewport.getInt("height", 0)
        return """
(function() {
    if (window.JpnEpubPagerGeneration === $generation) return;
    window.JpnEpubPagerGeneration = $generation;
    window.JpnEpubLandscape = $landscape;
    $textAnchorScript
    function setup() {
        setupHorizontalPager({
            generation: $generation, resumeText: $resumeText, breakAt: $breakAt, fraction: $fraction,
            fromEnd: $webStartFromEnd, coverW: $coverW, coverH: $coverH, fragment: ${JSONObject.quote(webFragment.orEmpty())}
        });
    }
    if (document.readyState === 'loading') window.addEventListener('DOMContentLoaded', setup);
    else setup();
})();
"""
    }

    private fun setupControls() {
        binding.bookProgress.setOnClickListener {
            showReadingTime = !showReadingTime
            pacePrefs.edit().putBoolean("show_time", showReadingTime).apply()
            refreshBookProgress()
        }
        binding.btnBack.setOnClickListener { finish() }
        binding.btnPrev.setOnClickListener { turnPage(next = false) }
        binding.btnNext.setOnClickListener { turnPage(next = true) }
        binding.pager.onSwipe = { right -> if (closeReaderOptions == null) turnPage(next = right == forwardMovesRight) }
        binding.pager.paperDragEnabled = { closeReaderOptions == null && config.animateTurns && config.pageTurnStyle == TurnAnimation.PAPER }
        binding.pager.paperPreviewFor = { right ->
            val next = right == forwardMovesRight
            if (!canTurnPage(next)) {
                null
            } else {
                PageTurnLayout.PaperPreview(
                    background = if (isMangaMode) Color.BLACK else Color.parseColor(config.backgroundColor),
                    darkPage = config.darkMode || isMangaMode,
                    drawAdjacent = when {
                        isMangaMode -> { canvas -> binding.mangaView.drawAdjacentPreview(canvas, next) }
                        useNativeVertical -> { canvas -> drawNativeTurnPreview(canvas, next) }
                        else -> null
                    },
                )
            }
        }
        binding.pager.onPaperCommit = { right ->
            turnPage(next = right == forwardMovesRight, carryPaperDrag = true)
        }
        binding.pager.onContentLongPress = ::lookupAt
        binding.pager.onContentTap = contentTap@{ x, y ->
            if (closeReaderOptions != null || barsVisible || isMangaMode || pageCount == 0) return@contentTap false
            if (useNativeVertical) {
                val link = binding.verticalView.linkAt(x, y) ?: return@contentTap false
                followBookLink(link.source, link.href)
            } else {
                if (!webHasBookLinks) return@contentTap false
                val source = book?.spine?.getOrNull(currentChapter)?.href ?: return@contentTap false
                val webView = binding.webView
                if (webView.width <= 0 || webView.height <= 0) return@contentTap false
                val generation = chapterLoadGeneration
                val fx = x / webView.width
                val fy = y / webView.height
                webView.evaluateJavascript("""
                    (function() {
                        var el = document.elementFromPoint($fx * window.innerWidth, $fy * window.innerHeight);
                        var a = el && el.closest('a[href]');
                        return a ? a.getAttribute('href') : null;
                    })()
                """.trimIndent()) { json ->
                    if (generation != chapterLoadGeneration || useNativeVertical || isFinishing) return@evaluateJavascript
                    val href = runCatching { JSONTokener(json).nextValue() as? String }.getOrNull()
                    if (href == null || !followBookLink(source, href)) binding.pager.onPageTap?.invoke(fx)
                }
                true
            }
        }
        binding.pager.onPageTap = { x ->
            when {
                closeReaderOptions != null -> closeReaderOptions?.invoke()
                barsVisible -> toggleBars()
                else -> {
                    val tap = pageEdgeTap(x, forwardMovesRight)
                    if (tap == null) toggleBars() else turnPage(next = tap.next, slideRight = tap.left)
                }
            }
        }
        binding.btnToc.setOnClickListener { showTocDialog() }
        binding.btnSettings.setOnClickListener { showReaderOptions() }
    }

    private fun lookupAt(x: Float, y: Float): Boolean {
        if (closeReaderOptions != null || barsVisible || isMangaMode || pageCount == 0 ||
            binding.progressBar.visibility == View.VISIBLE) return false
        if (useNativeVertical) {
            val (text, offset) = binding.verticalView.textForLookup(x, y) ?: return false
            val word = lookupWord(text, offset) ?: return false
            showWordLookup(word)
        } else {
            val web = binding.webView
            if (web.width <= 0 || web.height <= 0) return false
            val generation = chapterLoadGeneration
            val page = pageIndex
            val fx = x / web.width
            val fy = y / web.height
            web.evaluateJavascript("""
                typeof window.JpnEpubWordLookup === 'function' ?
                    window.JpnEpubWordLookup($fx * innerWidth, $fy * innerHeight) : null
            """.trimIndent()) { json ->
                if (generation != chapterLoadGeneration || page != pageIndex || useNativeVertical ||
                    barsVisible || closeReaderOptions != null || isFinishing || isDestroyed || !hasWindowFocus()) {
                    return@evaluateJavascript
                }
                val pair = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return@evaluateJavascript
                lookupWord(pair.optString(0), pair.optInt(1, -1))?.let(::showWordLookup)
            }
        }
        return true
    }

    private fun showWordLookup(word: String) {
        val term = EditText(this).apply {
            setSingleLine()
            setText(word)
            setSelection(length())
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
            contentDescription = getString(R.string.lookup_word)
        }
        val container = FrameLayout(this).apply {
            val inset = (24 * resources.displayMetrics.density).toInt()
            setPadding(inset, 0, inset, 0)
            addView(term, FrameLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.lookup_word)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.lookup_search) { _, _ ->
                val query = term.text.toString().trim()
                if (query.isNotEmpty()) {
                    saveCurrentReadingPosition()
                    try {
                        startActivity(googleMeaningIntent(query))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(this, R.string.lookup_no_browser, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .create().apply {
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                show()
            }
    }

    private fun extractChapter(b: EpubBook, index: Int): List<ContentNode> {
        val href = b.spine[index].href
        val data = b.resources[href] ?: return emptyList()
        return ContentExtractor.extractFromBytes(data, href.substringBeforeLast('/', ""), href)
    }

    private fun spreadTurnTarget(b: EpubBook, next: Boolean): SpreadDestination {
        val key = binding.verticalView.paginationKey()
        val offsets = bookPageIndexes[key]
        return spreadDestination(currentChapter, pageIndex, next, b.spine.lastIndex) { chapter ->
            when {
                chapter == currentChapter -> pageCount
                spreadCacheKey == key && spreadChapters.containsKey(chapter) -> spreadChapters[chapter]?.pages?.size
                else -> offsets?.let { it[chapter + 1] - it[chapter] }
            }
        }
    }

    private suspend fun loadSpreadChapter(
        b: EpubBook, index: Int, key: VerticalEpubView.PaginationKey,
    ): SpreadChapter {
        if (spreadCacheKey != key) {
            spreadChapters.clear()
            spreadCacheKey = key
        }
        spreadChapters[index]?.let { return it }
        val layout = binding.verticalView.snapshotSpreadCompanion({ b.resources[it] }, b.textOrientationClasses)
        val content = withContext(Dispatchers.Default) {
            val nodes = extractChapter(b, index)
            SpreadChapter(nodes, layout(nodes))
        }
        if (spreadCacheKey == key) {
            spreadChapters[index] = content
            while (spreadChapters.size > 3) spreadChapters.remove(spreadChapters.keys.first())
        }
        return content
    }

    private fun turnSpread(next: Boolean) {
        val b = book ?: return
        fun finish(target: SpreadDestination.Page) {
            if (target.chapter == currentChapter) binding.verticalView.jumpToPage(target.index)
            else loadChapter(target.chapter, spreadStartPage = target.index)
        }
        when (val target = spreadTurnTarget(b, next)) {
            SpreadDestination.End -> binding.pager.rejectPendingTurn()
            is SpreadDestination.Page -> finish(target)
            is SpreadDestination.NeedsCount -> {
                val generation = chapterLoadGeneration
                val key = binding.verticalView.paginationKey()
                val start = pageIndex
                spreadTurnJob = lifecycleScope.launch {
                    try {
                        var destination: SpreadDestination = target
                        while (destination is SpreadDestination.NeedsCount) {
                            if (companionRequest == (key to destination.chapter)) companionJob?.join()
                            loadSpreadChapter(b, destination.chapter, key)
                            if (generation != chapterLoadGeneration || !useNativeVertical ||
                                binding.verticalView.paginationKey() != key || pageIndex != start ||
                                !binding.verticalView.usesBookSpread()) {
                                binding.pager.rejectPendingTurn()
                                return@launch
                            }
                            destination = spreadTurnTarget(b, next)
                        }
                        if (destination is SpreadDestination.Page) finish(destination)
                        else binding.pager.rejectPendingTurn()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("JpnEpubPager", "Unable to load adjacent chapter", e)
                        binding.pager.rejectPendingTurn()
                    }
                }
            }
        }
    }

    // Prefetch just before the chapter boundary. Only the left sheet changes:
    // no synthetic position, jump, or reading-store update for a companion.
    private fun updateSpreadCompanion(b: EpubBook): Boolean {
        val view = binding.verticalView
        val companion = currentChapter + 1
        if (!useNativeVertical || !view.usesBookSpread() || pageCount <= 0 ||
            companion > b.spine.lastIndex || pageIndex < pageCount - 2) {
            companionJob?.cancel()
            companionRequest = null
            view.setSpreadCompanion(null)
            return false
        }
        val key = view.paginationKey()
        val needsLeft = pageIndex == pageCount - 1
        val ready = spreadChapters[companion]?.takeIf { spreadCacheKey == key }
        view.setSpreadCompanion(if (needsLeft) ready?.pages?.firstOrNull() else null)
        if (ready != null) return false

        val request = key to companion
        if (companionRequest != request || companionJob?.isActive != true) {
            companionJob?.cancel()
            companionRequest = request
            val generation = chapterLoadGeneration
            companionJob = lifecycleScope.launch {
                try {
                    val content = loadSpreadChapter(b, companion, key)
                    if (generation == chapterLoadGeneration && useNativeVertical &&
                        view.usesBookSpread() && view.paginationKey() == key && pageIndex == pageCount - 1) {
                        view.setSpreadCompanion(content.pages.firstOrNull())
                        binding.root.invalidate()
                        // A turn waiting for this count is still on the old spread.
                        // Let its destination's page callback finish the animation.
                        if (spreadTurnJob?.isActive != true) binding.pager.pageReady()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("JpnEpubPager", "Unable to preview next chapter", e)
                    if (generation == chapterLoadGeneration && spreadTurnJob?.isActive != true) {
                        binding.pager.pageReady()
                    }
                }
            }
        }
        return needsLeft
    }

    private fun drawNativeTurnPreview(canvas: Canvas, next: Boolean) {
        val b = book ?: return
        val view = binding.verticalView
        if (!view.usesBookSpread()) {
            view.drawAdjacentPreview(canvas, next)
            return
        }
        val target = spreadTurnTarget(b, next) as? SpreadDestination.Page ?: return
        val key = view.paginationKey()
        fun cachedPages(chapter: Int) =
            if (spreadCacheKey == key) spreadChapters[chapter]?.pages else null
        val following = cachedPages(target.chapter + 1)?.firstOrNull()
        if (target.chapter == currentChapter) {
            view.drawPageIndexPreview(canvas, target.index, following)
        } else {
            val pages = cachedPages(target.chapter) ?: return
            view.drawSpreadPreview(canvas, pages.getOrNull(target.index),
                pages.getOrNull(target.index + 1) ?: following)
        }
    }

    private fun loadChapter(
        index: Int, anchorId: String? = null, resume: SavedReadingPosition? = null,
        spreadStartPage: Int? = null, alignTextStart: Boolean = false,
    ) {
        val b = book ?: return
        if (index < 0 || index >= b.spine.size) return

        spreadTurnJob?.cancel()
        companionJob?.cancel()
        companionRequest = null
        binding.verticalView.setSpreadCompanion(null)
        pageCount = 0
        nativeLoadedChapter = null
        chapterLoadGeneration++
        currentChapter = index
        webFirstTextOffset = -1
        webVisibleLeaves = 1
        currentTextBreak = resume?.textBreak ?: -1
        refreshBookProgress()
        binding.progressBar.visibility = View.VISIBLE

        if (useNativeVertical) {
            loadChapterNative(index, b, anchorId, resume, spreadStartPage, alignTextStart)
        } else {
            loadChapterWebView(index, resume, anchorId)
        }
    }

    private fun loadChapterNative(
        index: Int, b: EpubBook, anchorId: String?, resume: SavedReadingPosition?, spreadStartPage: Int?,
        alignTextStart: Boolean,
    ) {
        val generation = chapterLoadGeneration
        val prefetched = spreadChapters[index]?.takeIf { spreadCacheKey == binding.verticalView.paginationKey() }
        val startFromEnd = pendingStartFromEnd
        pendingStartFromEnd = false

        lifecycleScope.launch {
            val nodes = prefetched?.nodes ?: withContext(Dispatchers.Default) { extractChapter(b, index) }
            if (generation != chapterLoadGeneration || !useNativeVertical) return@launch
            nativeLoadedChapter = index
            val verticalPosition = resume?.offset?.takeIf { resume.mode == "vertical" && it >= 0 }
                ?.let { VerticalReadingPosition(it, resume.page) }
            val target = if (alignTextStart && currentTextBreak >= 0) TEXT_PAGE_ANCHOR else anchorId
            binding.verticalView.setChapter(
                content = nodes,
                imageResolver = { path -> b.resources[path] },
                startFromEnd = startFromEnd,
                targetAnchorId = target,
                textOrientationClasses = b.textOrientationClasses,
                readingPosition = verticalPosition,
                initialPage = spreadStartPage,
                textBreak = resume?.textBreak ?: -1,
            )
            if (!alignTextStart && resume != null && verticalPosition == null && resume.fraction > 0f) {
                binding.verticalView.jumpToPage(Math.round(resume.fraction * (binding.verticalView.pageCount() - 1)))
            }
            showActiveRenderer()
            binding.progressBar.visibility = View.GONE
        }
    }

    private fun loadChapterWebView(index: Int, resume: SavedReadingPosition?, anchorId: String? = null) {
        val r = renderer ?: return
        val generation = chapterLoadGeneration
        webResume = resume
        webFragment = anchorId
        webHasBookLinks = false
        webStartFromEnd = pendingStartFromEnd
        pendingStartFromEnd = false
        lifecycleScope.launch {
            val html = withContext(Dispatchers.Default) {
                r.renderChapter(index)
            }
            if (generation != chapterLoadGeneration || useNativeVertical) return@launch
            webHasBookLinks = webLinkTag.containsMatchIn(html)
            binding.webView.loadDataWithBaseURL(
                null, html, "text/html", "UTF-8", null
            )
        }
    }

    private fun navigateNext() {
        val b = book ?: return
        if (currentChapter < b.spine.size - 1) loadChapter(currentChapter + 1)
    }

    private fun navigatePrev() {
        if (currentChapter > 0) loadChapter(currentChapter - 1)
    }

    private fun updateProgress(page: Int, totalPages: Int) {
        val b = book ?: return
        pageIndex = page
        pageCount = totalPages
        if (!updateSpreadCompanion(b)) binding.pager.pageReady()
        binding.root.invalidate() // The HUD strips share the current page's crease.
        recordVisibleReadingPage()
        binding.tvProgress.text = "${page + 1}/$totalPages (${currentChapter + 1}/${b.spine.size}章)"
        if (useNativeVertical) indexBookPages(b)
        refreshBookProgress()
        saveCurrentReadingPosition()
    }

    private fun currentReadingPosition(): SavedReadingPosition? {
        val b = book ?: return null
        if (pageCount <= 0) return null
        val mode = if (isMangaMode) "manga" else if (useNativeVertical) "vertical" else "web"
        val offset = if (useNativeVertical) binding.verticalView.captureReadingPosition()?.glyphOffset else null
        return SavedReadingPosition(
            href = if (isMangaMode) "" else b.spine.getOrNull(currentChapter)?.href.orEmpty(),
            chapter = currentChapter,
            page = pageIndex,
            pages = pageCount,
            offset = offset ?: -1,
            mode = mode,
            textOffset = if (useNativeVertical) binding.verticalView.firstTextOffset() ?: -1 else webFirstTextOffset,
            textBreak = currentTextBreak,
        )
    }

    private fun saveCurrentReadingPosition() {
        if (positionPreviewActive) return
        val uri = intent.data ?: return
        val position = currentReadingPosition() ?: return
        persistReadingPosition(uri, position)
    }

    private fun persistReadingPosition(uri: Uri, visible: SavedReadingPosition) {
        // A font adjustment can introduce a forced leaf in this session.
        // Restore the reading location, not that artificial boundary.
        val position = if (fontPinIsTemporary) visible.copy(textBreak = -1) else visible
        if (position != lastSavedPosition) {
            readingPositions.write(uri, position)
            lastSavedPosition = position
        }
    }

    private fun updateHudColors() {
        val color = if (isMangaMode || config.darkMode) Color.LTGRAY else Color.DKGRAY
        binding.readerClock.setTextColor(color)
        binding.bookProgress.setTextColor(color)
        binding.bookPercent.setTextColor(color)
    }

    private fun indexBookPages(b: EpubBook) {
        val view = binding.verticalView
        val key = view.paginationKey()
        if (key.width <= 0 || key.height <= 0 || key == requestedKey) return
        indexJob?.cancel()
        requestedKey = key
        if (bookPageIndexes.containsKey(key)) return
        val count = view.snapshotPageCounter({ b.resources[it] }, b.textOrientationClasses)
        indexJob = lifecycleScope.launch {
            delay(150)
            try {
                val offsets = withContext(Dispatchers.Default) {
                    val offsets = IntArray(b.spine.size + 1)
                    b.spine.forEachIndexed { i, item ->
                        coroutineContext.ensureActive()
                        val nodes = b.resources[item.href]?.let {
                            ContentExtractor.extractFromBytes(it, item.href.substringBeforeLast('/', ""), item.href)
                        }.orEmpty()
                        offsets[i + 1] = offsets[i] + count(nodes)
                    }
                    offsets
                }
                if (requestedKey == key && useNativeVertical) {
                    bookPageIndexes[key] = offsets
                    while (bookPageIndexes.size > 4) {
                        bookPageIndexes.remove(bookPageIndexes.keys.first())
                    }
                    refreshBookProgress()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("JpnEpubPager", "Book pagination failed", e)
                if (requestedKey == key) binding.bookProgress.text = ""
            }
        }
    }

    private fun indexBookText(b: EpubBook) {
        lifecycleScope.launch {
            val offsets = withContext(Dispatchers.Default) {
                IntArray(b.spine.size + 1).also { sums ->
                    b.spine.indices.forEach { i ->
                        coroutineContext.ensureActive()
                        sums[i + 1] = sums[i] + extractChapter(b, i).sumOf { it.readingCharCount() }
                    }
                }
            }
            textIndex = BookTextIndex(offsets)
            if (pageCount > 0) recordVisibleReadingPage()
            refreshBookProgress()
        }
    }

    private fun activeTextOffset(): Int? {
        if (isMangaMode || pageCount == 0) return null
        val index = textIndex?.takeIf { it.total > 0 } ?: return null
        val first = if (useNativeVertical) binding.verticalView.firstTextOffset() ?: 0 else webFirstTextOffset
        return index.at(currentChapter, first)
    }

    private fun canTimeReading() = readerResumed && hasWindowFocus() && !barsVisible &&
        !positionPreviewActive && !isMangaMode

    private fun interruptReadingPace() {
        paceTurn = null
        readingPace.interrupt()
    }

    private fun recordVisibleReadingPage() {
        val offset = activeTextOffset() ?: return
        if (positionPreviewActive) return
        val reposition = paceReposition
        paceReposition = false
        val turn = paceTurn
        if (!reposition && turn != null && (turn.chapter != currentChapter || turn.page != pageIndex)) {
            val before = readingPace.rate
            if (canTimeReading()) readingPace.advance(turn.offset, offset, turn.at)
            if (before != readingPace.rate) pacePrefs.edit().putFloat("chars_per_minute", readingPace.rate).apply()
            paceTurn = null
        }
        readingPace.show(offset, SystemClock.elapsedRealtime(), reposition)
        if (!canTimeReading()) readingPace.interrupt()
    }

    private fun webPageLabel(): String = if (webVisibleLeaves == 2 && pageIndex > 0) {
        "$pageIndex–${pageIndex + 1}"
    } else (pageIndex + 1).toString()

    private fun refreshBookProgress() {
        val b = book ?: return
        if (pageCount == 0) return // Keep the last HUD visible during a chapter load.
        val index = textIndex?.takeIf { it.total > 0 }
        val fraction = when {
            isMangaMode -> (pageIndex + 1).toDouble() / pageCount
            index != null -> (activeTextOffset() ?: 0).toDouble() / index.total
            else -> (currentChapter + pageIndex.toDouble() / pageCount) / b.spine.size.coerceAtLeast(1)
        }
        val visibleEnd = if (isMangaMode) pageIndex == pageCount - 1
            else currentChapter == b.spine.lastIndex &&
                pageIndex + (if (useNativeVertical && binding.verticalView.usesBookSpread()) 2 else 1) >= pageCount
        binding.bookPercent.text = getString(R.string.reading_percent, readingPercent(fraction, visibleEnd))

        binding.bookProgress.text = if (showReadingTime && !isMangaMode) {
            val minutes = readingPace.minutesLeft(textIndex?.total ?: 0)
            when {
                minutes == null -> getString(R.string.reading_time_unavailable)
                minutes < 60 -> getString(R.string.reading_time_minutes, minutes)
                minutes % 60 == 0 -> getString(R.string.reading_time_hours, minutes / 60)
                else -> getString(R.string.reading_time_hours_minutes, minutes / 60, minutes % 60)
            }
        } else when {
            isMangaMode -> "${pageIndex + 1}/$pageCount"
            useNativeVertical -> {
                val offsets = requestedKey?.let { bookPageIndexes[it] }
                if (offsets == null) getString(R.string.indexing_book_pages)
                else {
                    val natural = offsets[currentChapter + 1] - offsets[currentChapter]
                    "${offsets[currentChapter] + pageIndex + 1}/${offsets.last() - natural + pageCount}"
                }
            }
            b.spine.size == 1 -> "${webPageLabel()}/$pageCount"
            // The WebView only measures the loaded chapter. Do not present its count as book-wide.
            else -> getString(R.string.horizontal_page_progress, webPageLabel(), pageCount)
        }
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        val v = if (barsVisible) View.VISIBLE else View.GONE
        binding.topBar.visibility = v
        binding.bottomBar.visibility = v
        if (barsVisible) interruptReadingPace() else recordVisibleReadingPage()
    }

    private fun showTocDialog() {
        val b = book ?: return
        if (b.toc.isEmpty()) {
            Toast.makeText(this, "目次がありません", Toast.LENGTH_SHORT).show()
            return
        }
        // 行内に外字画像 (gaiji) を表示できるよう SpannableStringBuilder を使う。
        // 行高に合わせて画像を等倍縮小する ImageSpan を組み立てる。
        // リストアイテムの実フォントサイズ (px) を一度測ってから本文と同じ大きさで
        // 外字画像を生成する。simple_list_item_1 のテキストサイズは端末・テーマで
        // 変わるため、一度 dummy TextView を作って実測する。
        val measureTv = TextView(this).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Subhead)
        }
        val itemTextPx = measureTv.textSize.toInt().coerceAtLeast(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics
            ).toInt()
        )
        // 親 → 子の木構造を深さ優先で平坦化。
        // 子は 1 段全角スペースでインデントする。
        val flat = flattenToc(b.toc)
        val titles: List<CharSequence> = flat.map { (entry, depth) ->
            buildTocTitleSpannable(b, entry, itemTextPx, depth)
        }
        val adapter = object : ArrayAdapter<CharSequence>(
            this,
            android.R.layout.simple_list_item_1,
            android.R.id.text1,
            titles
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                (v.findViewById<TextView>(android.R.id.text1))?.apply {
                    setLineSpacing(0f, 1.15f)
                    text = titles[position]
                }
                return v
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.toc)
            .setAdapter(adapter) { _, which ->
                followBookLink(null, flat[which].first.href)
            }
            .setOnDismissListener {
                if (barsVisible) toggleBars()
            }
            .show()
    }

    private fun followBookLink(source: String?, href: String): Boolean {
        val b = book ?: return false
        val target = resolveBookLink(source, href, b.spine.map { it.href }) ?: return false
        interruptReadingPace()
        paceReposition = true
        loadChapter(target.chapter, anchorId = target.fragment)
        return true
    }

    /**
     * TOC の木を深さ優先で平坦化し、(エントリ, 深さ) の列にする。
     * 深さはダイアログ表示時のインデント段数として使う。
     */
    private fun flattenToc(
        entries: List<com.jpnepub.reader.epub.TocEntry>,
        depth: Int = 0,
        out: MutableList<Pair<com.jpnepub.reader.epub.TocEntry, Int>> =
            mutableListOf(),
    ): List<Pair<com.jpnepub.reader.epub.TocEntry, Int>> {
        for (e in entries) {
            out.add(e to depth)
            if (e.children.isNotEmpty()) flattenToc(e.children, depth + 1, out)
        }
        return out
    }

    /**
     * TOC エントリの「テキスト＋外字画像」断片列を、CenteredImageSpan を埋め込んだ
     * SpannableStringBuilder に組み立てる。titleParts が無いエントリは
     * 単純なテキストにフォールバックする。
     *
     * 画像は実テキストサイズ (px) を 1em として、em-box に内接する正方形に縮小する。
     * 描画は CenteredImageSpan によりテキストの x-height 中心に画像中心が来るよう
     * 調整され、和文 1 文字とほぼ同じ大きさ・位置に並ぶ。
     */
    private fun buildTocTitleSpannable(
        book: EpubBook,
        entry: com.jpnepub.reader.epub.TocEntry,
        emPx: Int,
        depth: Int = 0,
    ): CharSequence {
        val indent = if (depth > 0) "\u3000".repeat(depth) else ""
        val parts = entry.titleParts
        if (parts == null) {
            return if (indent.isEmpty()) entry.title else indent + entry.title
        }
        val sb = SpannableStringBuilder()
        if (indent.isNotEmpty()) sb.append(indent)

        for (part in parts) {
            when (part) {
                is TitlePart.Text -> sb.append(part.text)
                is TitlePart.Image -> {
                    val drawable = loadGaijiDrawable(book, part.src, emPx)
                    if (drawable != null) {
                        val placeholderStart = sb.length
                        sb.append("\uFFFC")
                        sb.setSpan(
                            CenteredImageSpan(drawable),
                            placeholderStart,
                            sb.length,
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            }
        }
        return if (sb.isNotEmpty()) sb else (indent + entry.title)
    }

    /**
     * 外字画像を 1 文字分 (em × em) に縮小した Drawable を返す。
     * resources マップに無い場合は null。
     */
    private fun loadGaijiDrawable(book: EpubBook, src: String, emPx: Int): Drawable? {
        val bytes = book.resources[src] ?: return null
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } ?: return null
        val w = bmp.width.coerceAtLeast(1)
        val h = bmp.height.coerceAtLeast(1)
        val scale = minOf(emPx.toFloat() / w, emPx.toFloat() / h)
        val drawW = (w * scale).toInt().coerceAtLeast(1)
        val drawH = (h * scale).toInt().coerceAtLeast(1)
        return BitmapDrawable(resources, bmp).apply {
            setBounds(0, 0, drawW, drawH)
        }
    }

    /**
     * 画像をテキスト行の垂直中心 (ascent と descent の中間) に揃える ReplacementSpan。
     * 標準の ImageSpan(ALIGN_BASELINE/BOTTOM) は和文中心で見ると
     * 画像が上にはみ出したり下に詰まったりして並びが崩れるので、
     * 行ボックスの中央に置くことで「1 文字相当」として違和感なく並ぶ。
     */
    private class CenteredImageSpan(private val drawable: Drawable) : ReplacementSpan() {
        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            val rect = drawable.bounds
            if (fm != null) {
                val metrics = paint.fontMetricsInt
                val textTop = metrics.ascent
                val textBottom = metrics.descent
                val textCenter = (textTop + textBottom) / 2
                val half = rect.height() / 2
                fm.ascent = minOf(textTop, textCenter - half)
                fm.descent = maxOf(textBottom, textCenter + half)
                fm.top = fm.ascent
                fm.bottom = fm.descent
            }
            return rect.width()
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            // y はテキストベースライン
            val metrics = paint.fontMetricsInt
            val textCenter = y + (metrics.ascent + metrics.descent) / 2
            val half = drawable.bounds.height() / 2
            val transY = textCenter - half
            canvas.save()
            canvas.translate(x, transY.toFloat())
            drawable.draw(canvas)
            canvas.restore()
        }
    }

    private fun previewNativeFont(sizeSp: Int, pinTextStart: Int? = null) {
        val pixels = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, sizeSp.toFloat(), resources.displayMetrics
        )
        binding.verticalView.setStyle(
            fontSizePx = pixels, darkMode = config.darkMode, bold = config.bold,
            pinTextStart = pinTextStart,
        )
    }

    private fun showReaderOptions() {
        if (closeReaderOptions != null) return
        if (barsVisible) toggleBars()
        binding.pager.cancelTurn()
        val prefs = DialogSettingsBinding.inflate(layoutInflater)
        prefs.seekFontSize.progress = config.fontSizePx
        prefs.tvFontSizeValue.text = config.fontSizePx.toString()
        prefs.switchVertical.isChecked = config.verticalWriting
        prefs.switchRtlPage.isChecked = config.rtlPageTurn
        prefs.switchRtlPage.visibility = if (isMangaMode) View.VISIBLE else View.GONE
        prefs.switchBold.isChecked = config.bold
        prefs.switchAnimateTurns.isChecked = config.animateTurns
        prefs.turnStyles.check(if (config.pageTurnStyle == TurnAnimation.PAPER) R.id.stylePaper else R.id.styleSlide)
        fun updateTurnControls() {
            prefs.styleSlide.isEnabled = prefs.switchAnimateTurns.isChecked
            prefs.stylePaper.isEnabled = prefs.switchAnimateTurns.isChecked
        }
        updateTurnControls()
        val originalPosition = currentReadingPosition()
        val originalVerticalPosition = binding.verticalView.captureReadingPosition()
        positionPreviewActive = true
        interruptReadingPace()

        fun px(dp: Int) = Math.round(dp * resources.displayMetrics.density)
        val panel = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            elevation = px(12).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = "読書設定"
        }
        val themeButtons = mapOf(
            R.id.readerThemeLight to ThemeMode.LIGHT,
            R.id.readerThemeDark to ThemeMode.DARK,
            R.id.readerThemeSystem to ThemeMode.SYSTEM,
        )
        fun tintChildren(v: View, dark: Boolean, text: Int, accent: Int) {
            if (v is TextView) v.setTextColor(text)
            if (v is android.widget.CompoundButton) {
                v.buttonTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(accent, text),
                )
            }
            if (v is com.google.android.material.switchmaterial.SwitchMaterial) {
                v.setUseMaterialThemeColors(false)
                v.thumbTintList = android.content.res.ColorStateList.valueOf(accent)
                v.trackTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(
                        Color.parseColor(if (dark) "#775E50" else "#CEAB99"),
                        Color.parseColor(if (dark) "#574943" else "#CBB8AC"),
                    ),
                )
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) tintChildren(v.getChildAt(i), dark, text, accent)
        }
        prefs.root.isScrollbarFadingEnabled = false
        prefs.root.isVerticalScrollBarEnabled = true
        val header = android.widget.LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(20), 0, px(8), 0)
        }
        val title = TextView(this).apply {
            this.text = "読書設定"
            textSize = 19f
        }
        header.addView(title, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        val close = android.widget.Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            this.text = "閉じる"
            setOnClickListener { closeReaderOptions?.invoke() }
        }
        header.addView(close, android.widget.LinearLayout.LayoutParams(-2, px(48)))
        panel.addView(header, android.widget.LinearLayout.LayoutParams(-1, px(52)))
        panel.addView(prefs.root, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))

        fun paintOptions() {
            val dark = config.darkMode
            val text = Color.parseColor(if (dark) "#EDE7E3" else "#241A17")
            val accent = Color.parseColor(if (dark) "#EAC0AA" else "#6B493E")
            panel.setBackgroundColor(Color.parseColor(if (dark) "#292625" else "#FFF8F3"))
            title.setTextColor(text)
            close.setTextColor(accent)
            tintChildren(prefs.root, dark, text, accent)
            prefs.seekFontSize.thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            prefs.seekFontSize.progressTintList = android.content.res.ColorStateList.valueOf(accent)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                prefs.root.verticalScrollbarThumbDrawable = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor(if (dark) "#ACA19C" else "#7F7068"))
                    setSize(px(4), px(24))
                    cornerRadius = px(2).toFloat()
                }
            }
        }
        repaintReaderOptions = { paintOptions() }
        paintOptions()
        prefs.readerTheme.check(themeButtons.entries.first { it.value == AppTheme.mode(this) }.key)
        prefs.readerTheme.setOnCheckedChangeListener { _, id ->
            themeButtons[id]?.let {
                AppTheme.save(this, it)
                syncReaderTheme()
            }
        }

        fun reloadWeb(position: SavedReadingPosition?) {
            renderer = book?.let { EpubRenderer(it, config) }
            loadChapter(currentChapter, resume = position)
        }

        fun reflowWebFont(aligned: SavedReadingPosition) {
            val request = ++webFontReflowRequest
            val generation = chapterLoadGeneration
            currentTextBreak = aligned.textOffset
            binding.webView.evaluateJavascript(
                "Boolean(window.JpnEpubPager && window.JpnEpubPager.reflowFontAt && " +
                    "window.JpnEpubPager.reflowFontAt(${aligned.textOffset}))",
            ) { handled ->
                // An older document may already have a pin at a different
                // location. Reload clean markup instead of stacking splits.
                if (handled != "true" && request == webFontReflowRequest &&
                    generation == chapterLoadGeneration && !useNativeVertical && !isFinishing && !isDestroyed) {
                    reloadWeb(aligned)
                }
            }
        }

        var changedFontInPanel = false
        fun applyChoices() {
            val previous = config
            config = config.copy(
                fontSizePx = prefs.seekFontSize.progress,
                verticalWriting = prefs.switchVertical.isChecked,
                rtlPageTurn = prefs.switchRtlPage.isChecked,
                animateTurns = prefs.switchAnimateTurns.isChecked,
                pageTurnStyle = if (prefs.stylePaper.isChecked) TurnAnimation.PAPER else TurnAnimation.SLIDE,
                bold = prefs.switchBold.isChecked,
            )
            if (config == previous) return
            ReaderConfig.save(this, config)
            updateTurnControls()
            if (isMangaMode || book == null) return
            val sameTextLayout = previous.verticalWriting == config.verticalWriting &&
                previous.fontSizePx == config.fontSizePx && previous.bold == config.bold
            if (sameTextLayout) return

            val wasVertical = useNativeVertical
            useNativeVertical = book?.isVertical == true && config.verticalWriting
            val sizeChanged = previous.fontSizePx != config.fontSizePx
            val aligned = originalPosition?.takeIf { it.textOffset >= 0 }?.let {
                it.copy(textBreak = it.textOffset)
            }
            if (sizeChanged && aligned != null && !changedFontInPanel) {
                changedFontInPanel = true
                fontPinIsTemporary = true
                // Also cover leaving the app before the WebView reports its
                // first reflow, while preview saves are still suppressed.
                intent.data?.let { persistReadingPosition(it, aligned) }
            }
            val nativePin = if (wasVertical && useNativeVertical && changedFontInPanel)
                aligned?.textOffset else null
            if (nativePin != null) currentTextBreak = nativePin
            previewNativeFont(config.fontSizePx, nativePin)
            if (nativePin != null) {
                val uri = intent.data
                val position = currentReadingPosition()
                if (uri != null && position?.textOffset == nativePin) persistReadingPosition(uri, position)
            }
            binding.webView.settings.textZoom = Math.round(100f * config.fontSizePx / 18)
            if (wasVertical != useNativeVertical) {
                renderer = book?.let { EpubRenderer(it, config) }
                showActiveRenderer(waitForPage = true)
                loadChapter(currentChapter, resume = aligned ?: originalPosition, alignTextStart = aligned != null)
            } else if (useNativeVertical) {
                if (nativePin == null) originalVerticalPosition?.let { binding.verticalView.restoreReadingPosition(it) }
            } else if (previous.bold != config.bold || previous.verticalWriting != config.verticalWriting) {
                reloadWeb(if (changedFontInPanel) aligned ?: originalPosition else originalPosition)
            } else if (sizeChanged && aligned != null) {
                reflowWebFont(aligned)
            } else {
                reloadWeb(originalPosition)
            }
        }

        val apply = Runnable { applyChoices() }
        prefs.seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.tvFontSizeValue.text = progress.toString()
                if (fromUser) {
                    binding.root.removeCallbacks(apply)
                    binding.root.postOnAnimation(apply)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                binding.root.removeCallbacks(apply)
                applyChoices()
            }
        })
        listOf(prefs.switchVertical, prefs.switchRtlPage, prefs.switchBold, prefs.switchAnimateTurns)
            .forEach { it.setOnCheckedChangeListener { _, _ -> applyChoices() } }
        prefs.turnStyles.setOnCheckedChangeListener { _, _ -> applyChoices() }

        val params = android.widget.FrameLayout.LayoutParams(-1, px(300), android.view.Gravity.BOTTOM)
        fun resizePanel() {
            val available = binding.root.height - binding.root.paddingTop - binding.root.paddingBottom
            if (available > 0) {
                val h = Math.round(available * .57f).coerceAtLeast(px(218)).coerceAtMost(available)
                if (params.height != h) {
                    params.height = h
                    panel.layoutParams = params
                }
            }
        }
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resizePanel() }
        val back = object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { closeReaderOptions?.invoke() }
        }
        closeReaderOptions = {
            binding.root.removeCallbacks(apply)
            applyChoices()
            binding.root.removeOnLayoutChangeListener(layoutListener)
            binding.root.removeView(panel)
            repaintReaderOptions = null
            back.remove()
            closeReaderOptions = null
            positionPreviewActive = false
            recordVisibleReadingPage()
            refreshBookProgress()
            saveCurrentReadingPosition()
        }
        binding.root.addView(panel, params)
        binding.root.addOnLayoutChangeListener(layoutListener)
        resizePanel()
        onBackPressedDispatcher.addCallback(this, back)
        close.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) recordVisibleReadingPage() else interruptReadingPace()
    }

    override fun onResume() {
        super.onResume()
        readerResumed = true
        syncReaderTheme()
        recordVisibleReadingPage()
    }

    override fun onPause() {
        readerResumed = false
        interruptReadingPace()
        saveCurrentReadingPosition()
        binding.pager.cancelTurn()
        super.onPause()
        ReaderConfig.save(this, config)
    }

    inner class JsBridge {
        @JavascriptInterface
        fun nextChapter() { runOnUiThread { navigateNext() } }

        @JavascriptInterface
        fun prevChapter() { runOnUiThread {
            pendingStartFromEnd = currentChapter > 0
            navigatePrev()
        } }

        @JavascriptInterface
        fun onCoverViewport(generation: Int, width: Int, height: Int) { runOnUiThread {
            if (generation == chapterLoadGeneration && !useNativeVertical && !isMangaMode &&
                width in 240..560 && height in 400..1400 && width < height * .8f) {
                webCoverViewport.edit().putInt("width", width).putInt("height", height).apply()
            }
        } }

        @JavascriptInterface
        fun onPage(generation: Int, page: Int, total: Int, firstTextOffset: Int, visibleLeaves: Int) { runOnUiThread {
            if (generation != chapterLoadGeneration || useNativeVertical || isMangaMode) return@runOnUiThread
            fun ready() {
                webFirstTextOffset = firstTextOffset
                webVisibleLeaves = visibleLeaves.coerceIn(1, 2)
                updateProgress(page, total)
                binding.progressBar.visibility = View.GONE
            }
            val request = ++webVisualRequest
            // A WebView scroll, or a reflow at a pinned page boundary, isn't
            // ready when JS returns. Keep the old sheet until the target is
            // committed to the compositor, including on normal in-mode turns.
            binding.webView.postVisualStateCallback(request, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (requestId != webVisualRequest || generation != chapterLoadGeneration ||
                        useNativeVertical || isMangaMode || isFinishing || isDestroyed) return
                    if (binding.webView.visibility != View.VISIBLE) showActiveRenderer()
                    ready()
                }
            })
        } }

        @JavascriptInterface
        fun log(msg: String) { Log.d("JpnEpubPager", msg) }
    }
}

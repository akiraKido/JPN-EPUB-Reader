package com.jpnepub.reader.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ReplacementSpan
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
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
import com.jpnepub.reader.vrender.VerticalReadingPosition
import com.jpnepub.reader.manga.MangaView
import com.jpnepub.reader.vrender.VerticalEpubView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReaderBinding
    private var book: EpubBook? = null
    private var renderer: EpubRenderer? = null
    private var currentChapter = 0
    private var config = ReaderConfig()
    private var barsVisible = false

    private var pageIndex = 0
    private var pageCount = 0
    private var webStartFromEnd = false
    private var webResume: SavedReadingPosition? = null
    private var nativeLoadedChapter: Int? = null
    private var chapterLoadGeneration = 0
    private var positionPreviewActive = false
    private var lastSavedPosition: SavedReadingPosition? = null
    private val readingPositions by lazy {
        ReadingPositionStore(getSharedPreferences("reading_positions", MODE_PRIVATE))
    }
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

        config = ReaderConfig.load(this)
        setupWebView()
        setupNativeView()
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
                    useNativeVertical = !isMangaMode && parsed.isVertical && config.verticalWriting
                    showActiveRenderer()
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

    private fun showActiveRenderer() {
        // Paint the newly exposed inset area in the same color as the page.
        binding.root.setBackgroundResource(when {
            isMangaMode -> android.R.color.black
            config.darkMode -> R.color.reader_bg_dark
            else -> R.color.reader_bg
        })
        setLightBarBackground(!isMangaMode && !config.darkMode)
        updateHudColors()
        if (!useNativeVertical) {
            indexJob?.cancel()
            requestedKey = null
        }

        if (isMangaMode) {
            binding.webView.visibility = View.GONE
            binding.verticalView.visibility = View.GONE
            binding.mangaView.visibility = View.VISIBLE
        } else if (useNativeVertical) {
            binding.webView.visibility = View.GONE
            binding.verticalView.visibility = View.VISIBLE
            binding.mangaView.visibility = View.GONE
        } else {
            binding.webView.visibility = View.VISIBLE
            binding.verticalView.visibility = View.GONE
            binding.mangaView.visibility = View.GONE
        }
    }

    private fun canTurnPage(next: Boolean): Boolean {
        val b = book ?: return false
        if (pageCount <= 0) return false // waiting for the current chapter
        val atEdge = if (next) pageIndex >= pageCount - 1 else pageIndex == 0
        return !atEdge || (!isMangaMode &&
            (if (next) currentChapter < b.spine.lastIndex else currentChapter > 0))
    }

    private fun turnPage(next: Boolean, carryPaperDrag: Boolean = false): Boolean {
        if (!canTurnPage(next)) return false
        if (!carryPaperDrag) {
            binding.pager.prepareTurn(
                if (config.animateTurns) config.pageTurnStyle else TurnAnimation.NONE,
                right = next == config.rtlPageTurn,
                darkPage = config.darkMode || isMangaMode,
            )
        }
        when {
            isMangaMode -> with(binding.mangaView) { if (next) nextPage() else prevPage() }
            useNativeVertical -> with(binding.verticalView) { if (next) nextPage() else prevPage() }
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
            useWideViewPort = false
        }

        binding.webView.isVerticalScrollBarEnabled = false
        binding.webView.isHorizontalScrollBarEnabled = false
        binding.webView.setOnTouchListener { _, _ -> true }

        binding.webView.addJavascriptInterface(JsBridge(), "JpnEpubBridge")

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.progressBar.visibility = View.GONE
                view?.evaluateJavascript(pagerJs(), null)
            }
        }
    }

    /**
     * 横書き用ページネーション JS (FolioReader 方式: CSS columns + scrollLeft)。
     * 縦書きは Canvas ネイティブレンダリングを使うので WebView 経路は横書き専用。
     */
    private fun pagerJs(): String {
        val initialPage = if (webStartFromEnd) "total - 1" else webResume?.let {
            "Math.min(total - 1, Math.max(0, Math.round((total - 1) * ${it.fraction})))"
        } ?: "0"
        return """
(function() {
    function L(m){ try { JpnEpubBridge.log(String(m)); } catch(e){} }
    function setup() {
        var html = document.documentElement;
        var body = document.body;
        if (!body) { setTimeout(setup, 100); return; }
        var clientW = html.clientWidth;
        var clientH = html.clientHeight;
        var bs = getComputedStyle(body);
        var pT = parseInt(bs.paddingTop, 10) || 0;
        var pR = parseInt(bs.paddingRight, 10) || 0;
        var pB = parseInt(bs.paddingBottom, 10) || 0;
        var pL = parseInt(bs.paddingLeft, 10) || 0;
        var pageW = clientW - (pL + pR);
        var pageH = clientH - (pT + pB);
        body.style.webkitColumnGap = (pL + pR) + 'px';
        body.style.webkitColumnWidth = pageW + 'px';
        body.style.columnFill = 'auto';
        html.style.height = clientH + 'px';
        body.style.height = pageH + 'px';
        setTimeout(function() {
            var sw = html.scrollWidth;
            if (sw > clientW && sw > html.offsetWidth) sw += pR;
            html.style.width = sw + 'px';
            body.style.width = (sw - pL - pR) + 'px';
            var total = Math.max(1, Math.round(sw / clientW));
            L('H total='+total+' sw='+sw);
            window.JpnEpubPager = {
                p: $initialPage, n: total,
                next: function() {
                    if (this.p < this.n - 1) { this.p++; this.go(); }
                    else { JpnEpubBridge.nextChapter(); }
                },
                prev: function() {
                    if (this.p > 0) { this.p--; this.go(); }
                    else { JpnEpubBridge.prevChapter(); }
                },
                go: function() {
                    var se = document.scrollingElement || body;
                    se.scrollLeft = this.p * clientW;
                    JpnEpubBridge.onPage(this.p, this.n);
                }
            };
            window.JpnEpubPager.go();
        }, 300);
    }
    if (document.readyState === 'complete' || document.readyState === 'interactive') {
        setTimeout(setup, 50);
    } else {
        window.addEventListener('DOMContentLoaded', setup);
    }
})();
"""
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnPrev.setOnClickListener { turnPage(next = false) }
        binding.btnNext.setOnClickListener { turnPage(next = true) }
        binding.pager.onSwipe = { right -> turnPage(next = right == config.rtlPageTurn) }
        binding.pager.paperDragEnabled = { config.animateTurns && config.pageTurnStyle == TurnAnimation.PAPER }
        binding.pager.paperPreviewFor = { right ->
            val next = right == config.rtlPageTurn
            if (!canTurnPage(next)) {
                null
            } else {
                PageTurnLayout.PaperPreview(
                    background = if (isMangaMode) Color.BLACK else Color.parseColor(config.backgroundColor),
                    darkPage = config.darkMode || isMangaMode,
                    drawAdjacent = when {
                        isMangaMode -> { canvas -> binding.mangaView.drawAdjacentPreview(canvas, next) }
                        useNativeVertical -> { canvas -> binding.verticalView.drawAdjacentPreview(canvas, next) }
                        else -> null
                    },
                )
            }
        }
        binding.pager.onPaperCommit = { right ->
            turnPage(next = right == config.rtlPageTurn, carryPaperDrag = true)
        }
        binding.pager.onPageTap = { x ->
            when {
                barsVisible -> toggleBars()
                x < 1f / 3f -> turnPage(next = config.rtlPageTurn)
                x > 2f / 3f -> turnPage(next = !config.rtlPageTurn)
                else -> toggleBars()
            }
        }
        binding.btnToc.setOnClickListener { showTocDialog() }
        binding.btnSettings.setOnClickListener { showSettingsDialog() }
    }

    private fun loadChapter(
        index: Int, anchorId: String? = null, resume: SavedReadingPosition? = null,
    ) {
        val b = book ?: return
        if (index < 0 || index >= b.spine.size) return

        pageCount = 0
        nativeLoadedChapter = null
        chapterLoadGeneration++
        currentChapter = index
        refreshBookProgress()
        binding.progressBar.visibility = View.VISIBLE

        if (useNativeVertical) {
            loadChapterNative(index, b, anchorId, resume)
        } else {
            loadChapterWebView(index, resume)
        }
    }

    private fun loadChapterNative(
        index: Int, b: EpubBook, anchorId: String?, resume: SavedReadingPosition?,
    ) {
        val generation = chapterLoadGeneration
        val spineItem = b.spine[index]
        val chapterDir = spineItem.href.substringBeforeLast('/', "")
        val startFromEnd = pendingStartFromEnd
        pendingStartFromEnd = false

        lifecycleScope.launch {
            val nodes = withContext(Dispatchers.Default) {
                val data = b.resources[spineItem.href] ?: return@withContext emptyList()
                ContentExtractor.extractFromBytes(data, chapterDir, spineItem.href)
            }
            if (generation != chapterLoadGeneration || !useNativeVertical) return@launch
            nativeLoadedChapter = index
            val verticalPosition = resume?.offset?.takeIf { resume.mode == "vertical" && it >= 0 }
                ?.let { VerticalReadingPosition(it, resume.page) }
            binding.verticalView.setChapter(
                content = nodes,
                imageResolver = { path -> b.resources[path] },
                startFromEnd = startFromEnd,
                targetAnchorId = anchorId,
                textOrientationClasses = b.textOrientationClasses,
                readingPosition = verticalPosition,
            )
            if (resume != null && verticalPosition == null && resume.fraction > 0f) {
                binding.verticalView.jumpToPage(Math.round(resume.fraction * (binding.verticalView.pageCount() - 1)))
            }
            binding.progressBar.visibility = View.GONE
        }
    }

    private fun loadChapterWebView(index: Int, resume: SavedReadingPosition?) {
        val r = renderer ?: return
        val generation = chapterLoadGeneration
        webResume = resume
        webStartFromEnd = pendingStartFromEnd
        pendingStartFromEnd = false
        lifecycleScope.launch {
            val html = withContext(Dispatchers.Default) {
                r.renderChapter(index)
            }
            if (generation != chapterLoadGeneration || useNativeVertical) return@launch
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
        binding.pager.pageReady()
        binding.root.invalidate() // The HUD strips share the current page's crease.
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
        )
    }

    private fun saveCurrentReadingPosition() {
        if (positionPreviewActive) return
        val uri = intent.data ?: return
        val position = currentReadingPosition() ?: return
        if (position != lastSavedPosition) {
            readingPositions.write(uri, position)
            lastSavedPosition = position
        }
    }

    private fun updateHudColors() {
        val color = if (isMangaMode || config.darkMode) Color.LTGRAY else Color.DKGRAY
        binding.readerClock.setTextColor(color)
        binding.bookProgress.setTextColor(color)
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

    private fun refreshBookProgress() {
        val b = book ?: return
        binding.bookProgress.text = when {
            pageCount == 0 -> ""
            isMangaMode -> "${pageIndex + 1}/$pageCount"
            useNativeVertical -> {
                val offsets = requestedKey?.let { bookPageIndexes[it] }
                if (offsets == null) getString(R.string.indexing_book_pages)
                else "${offsets[currentChapter] + pageIndex + 1}/${offsets.last()}"
            }
            b.spine.size == 1 -> "${pageIndex + 1}/$pageCount"
            // The WebView only measures the loaded chapter. Do not present its count as book-wide.
            else -> getString(R.string.horizontal_page_progress, pageIndex + 1, pageCount)
        }
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        val v = if (barsVisible) View.VISIBLE else View.GONE
        binding.topBar.visibility = v
        binding.bottomBar.visibility = v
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
                val fullHref = flat[which].first.href
                val href = fullHref.substringBefore('#')
                val fragment = if (fullHref.contains('#')) {
                    fullHref.substringAfter('#').takeIf { it.isNotEmpty() }?.let { raw ->
                        Uri.decode(raw).trim().takeIf { it.isNotEmpty() }
                    }
                } else null
                val idx = b.spine.indexOfFirst {
                    it.href == href || it.href.endsWith(href)
                }
                if (idx >= 0) loadChapter(idx, anchorId = fragment)
            }
            .setOnDismissListener {
                if (barsVisible) toggleBars()
            }
            .show()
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

    private fun previewNativeFont(sizeSp: Int) {
        val pixels = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, sizeSp.toFloat(), resources.displayMetrics
        )
        binding.verticalView.setStyle(
            fontSizePx = pixels, darkMode = config.darkMode, bold = config.bold,
        )
    }

    private fun showSettingsDialog() {
        val dialogBinding = DialogSettingsBinding.inflate(layoutInflater)
        dialogBinding.seekFontSize.progress = config.fontSizePx
        dialogBinding.tvFontSizeValue.text = config.fontSizePx.toString()
        dialogBinding.switchVertical.isChecked = config.verticalWriting
        dialogBinding.switchRtlPage.isChecked = config.rtlPageTurn
        dialogBinding.switchDarkMode.isChecked = config.darkMode
        dialogBinding.switchBold.isChecked = config.bold
        dialogBinding.switchAnimateTurns.isChecked = config.animateTurns
        dialogBinding.turnStyles.check(
            if (config.pageTurnStyle == TurnAnimation.PAPER) R.id.stylePaper else R.id.styleSlide
        )
        fun showTurnStyles(enabled: Boolean) {
            dialogBinding.styleSlide.isEnabled = enabled
            dialogBinding.stylePaper.isEnabled = enabled
        }
        showTurnStyles(config.animateTurns)
        dialogBinding.switchAnimateTurns.setOnCheckedChangeListener { _, checked ->
            showTurnStyles(checked)
        }

        val originalFont = config.fontSizePx
        val originalPosition = currentReadingPosition()
        val originalVerticalPosition = binding.verticalView.captureReadingPosition()
        val originalPage = binding.verticalView.currentPageIndex()
        positionPreviewActive = true
        val originalWebZoom = binding.webView.settings.textZoom
        var applied = false
        var previewed = originalFont
        var pendingSize = originalFont
        val preview = Runnable {
            if (pendingSize != previewed && !isMangaMode) {
                previewed = pendingSize
                if (useNativeVertical) {
                    previewNativeFont(previewed)
                    originalVerticalPosition?.let { binding.verticalView.restoreReadingPosition(it) }
                } else {
                    binding.webView.settings.textZoom = Math.round(100f * previewed / 18)
                }
            }
        }
        dialogBinding.seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                dialogBinding.tvFontSizeValue.text = progress.toString()
                if (fromUser) {
                    pendingSize = progress
                    binding.root.removeCallbacks(preview)
                    binding.root.postOnAnimation(preview)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                binding.root.removeCallbacks(preview)
                preview.run()
            }
        })

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setPositiveButton("適用") { _, _ ->
                binding.root.removeCallbacks(preview)
                preview.run()
                applied = true
                val previous = config
                config = config.copy(
                    fontSizePx = dialogBinding.seekFontSize.progress,
                    verticalWriting = dialogBinding.switchVertical.isChecked,
                    rtlPageTurn = dialogBinding.switchRtlPage.isChecked,
                    animateTurns = dialogBinding.switchAnimateTurns.isChecked,
                    pageTurnStyle = if (dialogBinding.stylePaper.isChecked)
                        TurnAnimation.PAPER else TurnAnimation.SLIDE,
                    darkMode = dialogBinding.switchDarkMode.isChecked,
                    bold = dialogBinding.switchBold.isChecked
                ).withDarkMode()
                ReaderConfig.save(this, config)
                binding.pager.cancelTurn()
                // Changing only page-turn preferences must not reset the chapter.
                if (isMangaMode || (previous.fontSizePx == config.fontSizePx &&
                        previous.verticalWriting == config.verticalWriting &&
                        previous.darkMode == config.darkMode && previous.bold == config.bold)) {
                    return@setPositiveButton
                }
                renderer = book?.let { EpubRenderer(it, config) }
                val wasVertical = useNativeVertical
                useNativeVertical = (book?.isVertical == true) && config.verticalWriting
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
                showActiveRenderer()
                if (!wasVertical || !useNativeVertical) {
                    loadChapter(currentChapter, resume = originalPosition)
                } else {
                    originalVerticalPosition?.let { binding.verticalView.restoreReadingPosition(it) }
                }
            }
            .setNegativeButton("キャンセル", null)
            .setOnDismissListener {
                binding.root.removeCallbacks(preview)
                if (!applied && previewed != originalFont) {
                    if (useNativeVertical) {
                        previewNativeFont(originalFont)
                        binding.verticalView.jumpToPage(originalPage)
                    } else {
                        binding.webView.settings.textZoom = originalWebZoom
                    }
                }
                // 設定を開くには barsVisible=true の状態から入るため、
                // ダイアログ終了時にもそのままだと左右タップで頁送りが効かない
                // (barsVisible 中は super に委譲されるだけでページ操作が走らない)。
                // ここで自動的に bars を閉じて通常の閲覧モードへ戻す。
                if (barsVisible) toggleBars()
                positionPreviewActive = false
                saveCurrentReadingPosition()
            }
            .show()
        // Keep the upper part of the actual page visible while dragging the font slider.
        dialog.window?.apply {
            setGravity(android.view.Gravity.BOTTOM)
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val maxHeight = (binding.root.height * 0.58f).toInt()
            val measured = decorView.height
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            decorView.post {
                if (dialog.isShowing && maxHeight > 0 && maxOf(measured, decorView.height) > maxHeight) {
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, maxHeight)
                }
            }
        }
    }

    override fun onPause() {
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
        fun onPage(page: Int, total: Int) { runOnUiThread { if (!useNativeVertical && !isMangaMode) updateProgress(page, total) } }

        @JavascriptInterface
        fun log(msg: String) { Log.d("JpnEpubPager", msg) }
    }
}

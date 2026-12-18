package com.jpnepub.reader.vrender

import android.content.Context
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.LocaleList
import android.net.Uri
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.withSave
import java.util.Locale

/**
 * EPUBチャプターを Canvas で直接描画する独自 View。
 *
 * WebView ベースで起きていた問題 (ページ飛ばし、scrollLeft の不定値、
 * writing-mode 非対応、layout ゆらぎ) を根本から回避するため、
 * テキスト位置を事前に物理ピクセルで確定させ、描画は Canvas.drawText だけで行う。
 *
 * 使い方:
 *   val v = VerticalEpubView(ctx)
 *   v.onPageChanged = { page, total -> /* UI update */ }
 *   v.onChapterBoundary = { direction -> /* load next/prev chapter */ }
 *   v.setStyle(fontSizePx, darkMode)
 *   v.setChapter(contentNodes, imageResolver)
 *   v.nextPage() / v.prevPage() / v.jumpToPage(n)
 */
class VerticalEpubView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /**
     * 縦書き日本語用の OpenType フィーチャ設定。
     *  vert : 縦書き用グリフ置換 (「」『』（）、。ー 等を縦書き字形に)
     *  vkrn : 縦書き用カーニング
     *  vpal : 縦書きプロポーショナル幅 (縦書きでの欧文詰め)
     *  vhal : 縦書き用半角字形 (句読点の半角化)
     *  palt : 横書きプロポーショナル幅 (回転Latinで使われる)
     *
     * これを設定しないと 「」『』 括弧や ー 長音が横書き字形のまま描画され、
     * 日本語縦書きとして全く体裁が成立しない。W3C JLReq §2.1/§2.3 要件。
     */
    private val verticalFontFeatures = "'vert' 1, 'vkrn' 1, 'vpal' 1, 'vhal' 1"

    private var boldEnabled: Boolean = false

    private fun applyJpStyle(p: Paint) {
        p.textAlign = Paint.Align.CENTER
        p.isSubpixelText = true
        p.isAntiAlias = true
        try {
            val style = if (boldEnabled) Typeface.BOLD else Typeface.NORMAL
            p.typeface = Typeface.create(Typeface.SERIF, style)
            // フォントに真の太字グリフが入っていない場合、システムが自動で
            // フェイクボールドを当てるがサイズによっては効きが弱いので、
            // isFakeBoldText で追加の太らせを明示的に当てる。Noto Serif CJK JP
            // は Bold 字形を持っているがメトリクスが揃っている方が挙動が安定。
            p.isFakeBoldText = boldEnabled
        } catch (_: Throwable) { }
        // 中国語字形に化けるのを防ぐため日本語ロケールを明示
        try {
            p.textLocales = LocaleList(Locale.JAPAN)
        } catch (_: Throwable) {
            try {
                @Suppress("DEPRECATION")
                p.textLocale = Locale.JAPAN
            } catch (_: Throwable) { }
        }
        // 縦書き OpenType フィーチャを有効化
        try { p.fontFeatureSettings = verticalFontFeatures } catch (_: Throwable) { }
    }

    private val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 40f
    }.also { applyJpStyle(it) }

    private val rubyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 20f
    }.also { applyJpStyle(it) }

    private val spinePaint = Paint()
    private var laidOutSpine: BookSpine? = null
    private var spreadGeometry: SpreadPageGeometry? = null
    private var spreadCompanion: Page? = null
    private var outerPageViewport: OuterPageViewport? = null
    private var laidOutKey: PaginationKey? = null
    private var requestedSpine: BookSpine? = null
    private var laidOutWindowTop = -1
    private val spineLocation = IntArray(2)
    private val windowLocation = IntArray(2)

    private val bgPaint = Paint().apply { color = Color.parseColor("#F5F0E8") }
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    // --- 状態 ---
    private var content: List<ContentNode> = emptyList()
    private var rawChapterContent: List<ContentNode> = emptyList()
    private var activeTextBreak = -1
    private var naturalContent: List<ContentNode>? = null
    private var pages: List<Page> = emptyList()
    private var anchorPages: Map<String, Int> = emptyMap()
    private var currentPage: Int = 0
    private var positionIndex = VerticalPositionIndex(emptyList())
    private var positionOverride: VerticalReadingPosition? = null
    private var hasChapter = false
    private var imageResolver: (String) -> ByteArray? = { null }
    // setChapter で指定された `#fragment`。relayout 直後に該当ページへ飛ぶために保持。
    private var pendingAnchorId: String? = null
    // 画像ピクセル寸法キャッシュ。外字(gaiji)判定でレイアウト時に頻繁に問い合わせが入るため。
    private val imageSizeCache = HashMap<String, Pair<Int, Int>?>()
    // CSS から抽出した class -> text-orientation マップ。
    // EpubBook.textOrientationClasses を ReaderActivity から受け取る。
    // 空 (= text-orientation 指定なしの書籍) のときは、needsRotation は
    // コードポイント単位の静的ルールにフォールバックする。
    private var textOrientationClasses: Map<String, com.jpnepub.reader.epub.TextOrientation> = emptyMap()

    private fun resolveImageSize(src: String): Pair<Int, Int>? {
        imageSizeCache[src]?.let { return it }
        if (imageSizeCache.containsKey(src)) return null
        val bytes = imageResolver(src)
        val size: Pair<Int, Int>? = if (bytes != null) {
            try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        imageSizeCache[src] = size
        return size
    }

    // スタイル設定
    private var fontSizePx: Float = 40f
    private var lineHeightRatio: Float = 1.1f
    private var paddingH: Int = 48  // 左右パディング (px)
    private var paddingV: Int = 48  // 上余白 (px)
    // The parent already reserves a dedicated bottom HUD strip and system insets.
    // Keep just a small edge between the last row and that strip.
    private fun bottomPagePadding(verticalPadding: Int): Int = verticalPadding / 3
    private var darkMode: Boolean = false

    // --- コールバック ---
    /** ページ変更時: (currentPageIndex, totalPagesInChapter) */
    var onPageChanged: ((Int, Int) -> Unit)? = null
    /** チャプター境界を越えようとしたとき: +1 = 次, -1 = 前 */
    var onChapterBoundary: ((Int) -> Unit)? = null
    var onOuterPageViewportChanged: ((OuterPageViewport) -> Unit)? = null

    fun setOuterPageViewport(viewport: OuterPageViewport?) {
        val valid = viewport?.takeIf { it.isValid() }
        if (valid == outerPageViewport) return
        outerPageViewport = valid
        if (viewportBookSpine() != null) {
            relayout()
            invalidate()
        }
    }

    init {
        isClickable = true
        isFocusable = true
    }

    fun setStyle(
        fontSizePx: Float,
        darkMode: Boolean,
        lineHeightRatio: Float = 1.1f,
        paddingH: Int = 48,
        paddingV: Int = 48,
        bold: Boolean = false,
        pinTextStart: Int? = null,
    ) {
        this.fontSizePx = fontSizePx
        this.lineHeightRatio = lineHeightRatio
        this.paddingH = paddingH
        this.paddingV = paddingV
        this.boldEnabled = bold

        // typeface / fakeBold を新しい bold 状態で再設定
        applyJpStyle(mainPaint)
        applyJpStyle(rubyPaint)
        mainPaint.textSize = fontSizePx
        rubyPaint.textSize = fontSizePx * 0.5f

        setDarkMode(darkMode)
        if (hasChapter && pinTextStart != null) pinFirstText(pinTextStart)
        relayout()
        invalidate()
    }

    internal fun setDarkMode(darkMode: Boolean) {
        this.darkMode = darkMode
        if (darkMode) {
            mainPaint.color = Color.parseColor("#E0E0E0")
            rubyPaint.color = Color.parseColor("#B0B0B0")
            bgPaint.color = Color.parseColor("#1E1E1E")
        } else {
            mainPaint.color = Color.parseColor("#1A1A1A")
            rubyPaint.color = Color.parseColor("#4A4A4A")
            bgPaint.color = Color.parseColor("#F5F0E8")
        }
        updateSpinePalette()
        invalidate()
    }

    /** Replaces the chapter and optionally restores a saved logical position after pagination. */
    private var pendingStartFromEndInternal: Boolean = false
    private var pendingInitialPage: Int? = null

    fun setChapter(
        content: List<ContentNode>,
        imageResolver: (String) -> ByteArray?,
        startFromEnd: Boolean = false,
        targetAnchorId: String? = null,
        textOrientationClasses: Map<String, com.jpnepub.reader.epub.TextOrientation> = emptyMap(),
        readingPosition: VerticalReadingPosition? = null,
        initialPage: Int? = null,
        textBreak: Int = -1,
    ) {
        rawChapterContent = content
        composeChapterContent(textBreak)
        hasChapter = true
        pages = emptyList()
        spreadCompanion = null
        positionIndex = VerticalPositionIndex(emptyList())
        positionOverride = readingPosition.takeUnless {
            startFromEnd || initialPage != null || !targetAnchorId.isNullOrEmpty()
        }
        this.imageResolver = imageResolver
        this.textOrientationClasses = textOrientationClasses
        this.pendingAnchorId = targetAnchorId?.takeIf { it.isNotEmpty() }
        this.pendingStartFromEndInternal = startFromEnd && pendingAnchorId == null
        this.pendingInitialPage = initialPage.takeUnless { pendingAnchorId != null || startFromEnd }
        imageSizeCache.clear()
        // 一旦 0 に戻す (relayout がページを組み終えた時点で pending が消化されて上書きされる)
        currentPage = 0
        relayout()
        invalidate()
    }

    private fun pinFirstText(offset: Int) {
        if (activeTextBreak != offset) composeChapterContent(offset)
        if (naturalContent != null) pendingAnchorId = TEXT_PAGE_ANCHOR
    }

    private fun composeChapterContent(textBreak: Int) {
        activeTextBreak = textBreak
        val raw = rawChapterContent
        val forced = withTextPageAnchor(raw, textBreak)
        content = withNovelParagraphIndents(forced)
        naturalContent = if (forced === raw) null else withNovelParagraphIndents(raw)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        relayout()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // A rotation can change the window orientation without changing a
        // near-square viewport's measured size.
        requestLayout()
    }

    private var laidOutLandscape: Boolean? = null

    private fun viewportIsLandscape(): Boolean = if (isAttachedToWindow) {
        when (resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> true
            Configuration.ORIENTATION_PORTRAIT -> false
            else -> width > height
        }
    } else width > height

    private fun viewportBookSpine(): BookSpine? {
        val root = rootView
        val center = if (isAttachedToWindow && root.width > 0) {
            root.getLocationInWindow(windowLocation)
            getLocationInWindow(spineLocation)
            windowLocation[0] + root.width / 2f - spineLocation[0]
        } else {
            width / 2f
        }
        return BookSpine.forViewport(
            width, height, center, resources.displayMetrics.density, viewportIsLandscape(),
        )
    }

    private fun viewportWindowTop(): Int {
        if (!isAttachedToWindow) return top.coerceAtLeast(0)
        rootView.getLocationInWindow(windowLocation)
        getLocationInWindow(spineLocation)
        return (spineLocation[1] - windowLocation[1]).coerceAtLeast(0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Insets can move the viewport without changing its size.
        if (laidOutLandscape != viewportIsLandscape() ||
            requestedSpine != viewportBookSpine() || laidOutWindowTop != viewportWindowTop()
        ) {
            relayout()
        }
    }

    internal data class PaginationKey(
        val width: Int, val height: Int, val fontSizePx: Float, val lineHeightRatio: Float,
        val paddingH: Int, val paddingV: Int, val bold: Boolean,
    )

    internal fun paginationKey(): PaginationKey {
        val density = resources.displayMetrics.density
        val outer = if (viewportBookSpine() != null) {
            outerPageViewport ?: OuterPageViewport.fallback(density)
        } else null
        val measuredFont = if (outer != null && outer.density != density) {
            (fontSizePx.toDouble() / density * outer.density).toFloat()
        } else fontSizePx
        // Quantize subpixel rounding noise so an unchanged SP size gives the
        // same wrap threshold even between two displays of different densities.
        val canonicalFont = kotlin.math.round(measuredFont * 1000f) / 1000f
        return PaginationKey(
            outer?.pixelWidth ?: width, outer?.pixelHeight ?: height,
            canonicalFont, lineHeightRatio, paddingH, paddingV, boldEnabled,
        )
    }

    // Copy renderer state on the UI thread; only the copies are used by the background layout.
    internal fun snapshotPageCounter(
        resolve: (String) -> ByteArray?,
        orientation: Map<String, com.jpnepub.reader.epub.TextOrientation>,
    ): (List<ContentNode>) -> Int {
        val layout = snapshotPageLayout(resolve, orientation, justifyColumns = false)
        return { nodes -> layout(nodes).size.coerceAtLeast(1) }
    }

    internal fun snapshotSpreadCompanion(
        resolve: (String) -> ByteArray?,
        orientation: Map<String, com.jpnepub.reader.epub.TextOrientation>,
    ): (List<ContentNode>) -> List<Page> =
        snapshotPageLayout(resolve, orientation, justifyColumns = true)

    internal fun setSpreadCompanion(page: Page?) {
        if (spreadCompanion === page) return
        spreadCompanion = page
        invalidate()
    }

    private fun snapshotPageLayout(
        resolve: (String) -> ByteArray?,
        orientation: Map<String, com.jpnepub.reader.epub.TextOrientation>,
        justifyColumns: Boolean,
    ): (List<ContentNode>) -> List<Page> {
        val key = paginationKey()
        val main = Paint(mainPaint).apply { textSize = key.fontSizePx }
        val ruby = Paint(rubyPaint).apply { textSize = key.fontSizePx * .5f }
        val sizes = HashMap<String, Pair<Int, Int>?>()
        return { nodes ->
            VerticalLayoutEngine(
                pageW = key.width,
                pageH = key.height,
                paint = main,
                rubyPaint = ruby,
                paddingLeft = key.paddingH,
                paddingTop = key.paddingV,
                paddingRight = key.paddingH,
                paddingBottom = bottomPagePadding(key.paddingV),
                lineHeightRatio = key.lineHeightRatio,
                imageSizeResolver = { src ->
                    if (!sizes.containsKey(src)) {
                        sizes[src] = resolve(src)?.let { bytes ->
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                            if (opts.outWidth > 0 && opts.outHeight > 0)
                                opts.outWidth to opts.outHeight else null
                        }
                    }
                    sizes[src]
                },
                textOrientationClasses = orientation,
            ).layout(withNovelParagraphIndents(nodes), justifyColumns = justifyColumns).pages
        }
    }

    private fun relayout() {
        val savedPosition = captureReadingPosition()
        val w = width
        val h = height
        if (w <= 0 || h <= 0) {
            positionOverride = savedPosition
            pages = emptyList()
            laidOutSpine = null
            spreadGeometry = null
            spreadCompanion = null
            requestedSpine = null
            laidOutWindowTop = -1
            // 直前の章の anchor マップが残ると、次の onSizeChanged で
            // 誤ったページへ飛ぶ原因になる。
            anchorPages = emptyMap()
            return
        }
        requestedSpine = viewportBookSpine()
        laidOutWindowTop = viewportWindowTop()
        if (requestedSpine == null) {
            OuterPageViewport.fromViewport(w, h, resources.displayMetrics.density, laidOutWindowTop)?.let { measured ->
                if (measured != outerPageViewport) {
                    outerPageViewport = measured
                    onOuterPageViewportChanged?.invoke(measured)
                }
            }
        }
        val key = paginationKey()
        val landscape = viewportIsLandscape()
        if (laidOutKey != key) spreadCompanion = null
        if (laidOutLandscape != landscape && pendingAnchorId == null &&
            pages.getOrNull(currentPage)?.glyphs?.any {
                !it.isRuby && it.text.readingCharCount() > 0
            } == true
        ) {
            // Preserve the actual first glyph, not merely the page containing it.
            // A second viewport/inset update will then see the same first glyph.
            firstTextOffset()?.let(::pinFirstText)
        }
        laidOutLandscape = landscape
        laidOutKey = key
        spreadGeometry = requestedSpine?.let { spine ->
            SpreadPageGeometry.fit(
                w, h, spine, key.width, key.height, outerPageViewport?.pixelTop, laidOutWindowTop,
            )
        }
        mainPaint.textSize = key.fontSizePx
        rubyPaint.textSize = key.fontSizePx * .5f
        val engine = VerticalLayoutEngine(
            pageW = key.width,
            pageH = key.height,
            paint = mainPaint,
            rubyPaint = rubyPaint,
            paddingLeft = paddingH,
            paddingTop = paddingV,
            paddingRight = paddingH,
            paddingBottom = bottomPagePadding(paddingV),
            lineHeightRatio = lineHeightRatio,
            imageSizeResolver = { src -> resolveImageSize(src) },
            textOrientationClasses = textOrientationClasses,
        )
        val result = engine.layout(content)
        // Render a naturally composed previous leaf if pinning the next leaf
        // would otherwise leave a tiny fragment. Keep the original logical
        // index so the pin and saved progress never drift with the overlap.
        val beforePin = result.anchors[TEXT_PAGE_ANCHOR]?.minus(1)
        val unpinned = naturalContent
        pages = if (beforePin != null && unpinned != null) {
            fillSparseAnchorPredecessor(result.pages, beforePin) { engine.layout(unpinned).pages }
        } else result.pages
        laidOutSpine = requestedSpine.takeIf { spreadGeometry != null }
        updateSpinePalette()
        positionIndex = VerticalPositionIndex(result.pages)
        anchorPages = result.anchors
        // 保留中の初期ジャンプを消化する (setChapter 経由で受け渡された anchorId or startFromEnd)
        val anchorIdSnapshot = pendingAnchorId
        if (anchorIdSnapshot != null && pages.isNotEmpty()) {
            val p = lookupAnchorPage(anchorIdSnapshot)
            if (p != null) {
                currentPage = p.coerceIn(0, pages.size - 1)
                positionOverride = null
                pendingAnchorId = null
                pendingStartFromEndInternal = false
            } else {
                // 見つからなかった。無限に保留し続けるのは危険なので 1 回きりで諦める。
                pendingAnchorId = null
                currentPage = 0
            }
        } else if (pendingStartFromEndInternal && pages.isNotEmpty()) {
            currentPage = pages.size - 1
            pendingStartFromEndInternal = false
        } else if (pendingInitialPage != null && pages.isNotEmpty()) {
            currentPage = requireNotNull(pendingInitialPage).coerceIn(0, pages.lastIndex)
            pendingInitialPage = null
        } else if (savedPosition != null && pages.isNotEmpty()) {
            currentPage = positionIndex.pageContaining(savedPosition)
            // Keep the original logical character even when reflow moved it to mid-page.
            // A second configuration change should not keep drifting toward the start.
            positionOverride = savedPosition.copy(pageIndex = currentPage)
        } else if (currentPage >= pages.size) {
            currentPage = (pages.size - 1).coerceAtLeast(0)
        }
        onPageChanged?.invoke(currentPage, pages.size.coerceAtLeast(1))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val right = pages.getOrNull(currentPage) ?: return
        val left = pages.getOrNull(currentPage + 1) ?: spreadCompanion
        drawSpread(canvas, right, left, preview = false)
    }

    internal fun drawAdjacentPreview(canvas: Canvas, next: Boolean, crossChapterLeft: Page? = null) {
        drawPageIndexPreview(canvas, currentPage + if (next) pageTurnStep() else -pageTurnStep(), crossChapterLeft)
    }

    internal fun drawPageIndexPreview(canvas: Canvas, index: Int, leftOverride: Page? = null) {
        val right = pages.getOrNull(index) ?: return
        drawSpreadPreview(canvas, right, pages.getOrNull(index + 1) ?: leftOverride)
    }

    internal fun drawSpreadPreview(canvas: Canvas, right: Page?, left: Page?) {
        drawSpread(canvas, right, left, preview = true)
    }

    private fun drawSpread(canvas: Canvas, right: Page?, left: Page?, preview: Boolean) {
        val geometry = spreadGeometry
        if (geometry == null) {
            if (right != null && (!preview || right.images.isEmpty())) drawPage(canvas, right)
            return
        }
        drawBookSpine(canvas)
        for ((page, target) in listOf(right to geometry.right, left to geometry.left)) {
            // Avoid decoding book images repeatedly on every drag frame.
            if (page == null || (preview && page.images.isNotEmpty())) continue
            canvas.withSave {
                translate(target.x, target.y)
                scale(target.scale, target.scale)
                // Match the physical cover viewport's clipping exactly; leaves
                // and the gutter can never be overdrawn by a tall/large glyph.
                val key = requireNotNull(laidOutKey)
                clipRect(0f, 0f, key.width.toFloat(), key.height.toFloat())
                drawPage(this, page)
            }
        }
    }

    /** Hit test in the same leaf coordinate system used to draw the glyphs. */
    private fun <T> visibleLeafAt(x: Float, y: Float, hit: (Page, Float, Float) -> T?): T? {
        val right = pages.getOrNull(currentPage) ?: return null
        val geometry = spreadGeometry ?: return hit(right, x, y)
        val key = laidOutKey ?: return null
        val left = pages.getOrNull(currentPage + 1) ?: spreadCompanion
        for ((page, target) in listOf(right to geometry.right, left to geometry.left)) {
            if (page == null) continue
            val px = (x - target.x) / target.scale
            val py = (y - target.y) / target.scale
            if (px >= 0f && px < key.width && py >= 0f && py < key.height) {
                return hit(page, px, py)
            }
        }
        return null
    }

    private fun glyphHitDistance(glyph: PositionedGlyph, x: Float, y: Float): Float? {
        val paint = if (glyph.isRuby) rubyPaint else mainPaint
        val size = paint.textSize * glyph.sizeScale
        val top = if (glyph.sidewaysAdvance != null) glyph.y else glyph.y - size * .9f
        val bottom = if (glyph.sidewaysAdvance != null) top + glyph.sidewaysAdvance else glyph.y + size * .25f
        return if (kotlin.math.abs(x - glyph.x) <= size * .5f && y in top..bottom) {
            kotlin.math.abs(y - (top + bottom) / 2f)
        } else null
    }

    internal fun linkAt(x: Float, y: Float): EpubLink? = visibleLeafAt(x, y) { page, px, py ->
        page.glyphs.firstOrNull { it.link != null && glyphHitDistance(it, px, py) != null }?.link
    }

    internal fun textForLookup(x: Float, y: Float): Pair<String, Int>? = visibleLeafAt(x, y) { page, px, py ->
        val index = page.glyphs.indices.asSequence().mapNotNull { i ->
            val glyph = page.glyphs[i]
            if (glyph.isRuby) null else glyphHitDistance(glyph, px, py)?.let { i to it }
        }.minByOrNull { it.second }?.first ?: return@visibleLeafAt null
        val glyph = page.glyphs[index]
        val glyphOffset = glyph.sidewaysAdvance?.takeIf { it > 0 }?.let { advance ->
            val count = glyph.text.codePointCount(0, glyph.text.length)
            val offset = ((py - glyph.y) / advance * count).toInt().coerceIn(0, count - 1)
            glyph.text.offsetByCodePoints(0, offset)
        } ?: 0
        // Include text across automatic column wraps, not across paragraphs or images.
        val before = page.glyphs.subList((index - 96).coerceAtLeast(0), index).asReversed()
            .takeWhile { it.isRuby || it.textGroup == glyph.textGroup }.asReversed()
            .filterNot { it.isRuby }.joinToString("") { it.text }.takeLast(96)
        val after = page.glyphs.subList(index + 1, (index + 97).coerceAtMost(page.glyphs.size))
            .takeWhile { it.isRuby || it.textGroup == glyph.textGroup }
            .filterNot { it.isRuby }.joinToString("") { it.text }.take(96)
        (before + glyph.text + after) to (before.length + glyphOffset)
    }

    private fun drawPage(canvas: Canvas, page: Page) {
        for (img in page.images) drawImage(canvas, img)
        for (g in page.glyphs) drawGlyph(canvas, g)
    }

    internal fun drawBookSpineExtension(canvas: Canvas, top: Float, bottom: Float) {
        if (top < bottom && pages.isNotEmpty()) drawBookSpine(canvas, top, bottom)
    }

    private fun updateSpinePalette() {
        spinePaint.shader = laidOutSpine?.let { spine ->
            val colors = if (darkMode) {
                intArrayOf(0x00000000, 0x0CFFFFFF, 0x62000000, 0x0CFFFFFF, 0x00000000)
            } else {
                intArrayOf(0x0038291D, 0x0C38291D, 0x3038291D, 0x0C38291D, 0x0038291D)
            }
            LinearGradient(spine.left, 0f, spine.right, 0f, colors,
                floatArrayOf(0f, .33f, .5f, .67f, 1f), Shader.TileMode.CLAMP)
        }
    }

    private fun drawBookSpine(canvas: Canvas, top: Float = 0f, bottom: Float = height.toFloat()) {
        val spine = laidOutSpine ?: return
        canvas.drawRect(spine.left, top, spine.right, bottom, spinePaint)
    }

    private val tmpInkBounds = Rect()

    /**
     * 縦書き日本語の始め括弧・終わり括弧の em-box 内配置補正。
     *
     * JLReq / JIS X 4051 では始め括弧 (「『（【〔〈《〖) は em-box の下半分寄せ
     * (上に半角アキ)、終わり括弧 (」』）】〕〉》〗) は上半分寄せ (下に半角アキ)
     * となる。Noto CJK JP 等では vert フィーチャでグリフ形状は縦書き用に
     * 置換されるものの、Android の Paint では vpal/vhal の垂直位置補正が
     * 完全には効かず em-box 中央に鎮座してしまい、先行文字と密着する。
     *
     * ここでインクの実バウンディングボックスを測定し、望ましい縦位置に
     * インク中心が来るよう描画ベースラインをシフトする。
     *
     *   開き括弧: ink center を em-box の 3/4 位置 (下寄せ)
     *   閉じ括弧: ink center を em-box の 1/4 位置 (上寄せ)
     */
    private fun bracketYShift(text: String, paint: Paint): Float {
        if (text.length != 1) return 0f
        val code = text[0].code
        val targetFraction = when {
            isOpenBracket(code)  -> 0.75f
            isCloseBracket(code) -> 0.25f
            else                 -> return 0f
        }
        val fm = paint.fontMetrics
        val emTop = fm.ascent         // 基線からの相対 (負値)
        val emBottom = fm.descent     // 基線からの相対 (正値)
        val emHeight = emBottom - emTop
        val desiredInkCenterOffset = emTop + emHeight * targetFraction
        paint.getTextBounds(text, 0, text.length, tmpInkBounds)
        val currentInkCenterOffset = (tmpInkBounds.top + tmpInkBounds.bottom) / 2f
        return desiredInkCenterOffset - currentInkCenterOffset
    }

    private fun isOpenBracket(code: Int): Boolean = when (code) {
        0xFF08, // （
        0x300C, // 「
        0x300E, // 『
        0x3010, // 【
        0x3014, // 〔
        0x3008, // 〈
        0x300A, // 《
        0x3016, // 〖
        0xFF3B, // ［
        0xFF5B, // ｛
        0xFE35, // ︵ (presentation form)
        0xFE37, // ︷
        0xFE39, // ︹
        0xFE3B, // ︻
        0xFE3D, // ︽
        0xFE3F, // ︿
        0xFE41, // ﹁
        0xFE43  // ﹃
        -> true
        else -> false
    }

    private fun isCloseBracket(code: Int): Boolean = when (code) {
        0xFF09, // ）
        0x300D, // 」
        0x300F, // 』
        0x3011, // 】
        0x3015, // 〕
        0x3009, // 〉
        0x300B, // 》
        0x3017, // 〗
        0xFF3D, // ］
        0xFF5D, // ｝
        0xFE36, // ︶
        0xFE38, // ︸
        0xFE3A, // ︺
        0xFE3C, // ︼
        0xFE3E, // ︾
        0xFE40, // ﹀
        0xFE42, // ﹂
        0xFE44  // ﹄
        -> true
        else -> false
    }

    private fun drawGlyph(canvas: Canvas, g: PositionedGlyph) {
        val paint = if (g.isRuby) rubyPaint else mainPaint
        // 見出し用の一時的サイズ・太字切替。復元を忘れるとページ全体に波及するので
        // try/finally で必ず戻す。
        val savedSize = paint.textSize
        val savedColor = paint.color
        if (g.link != null) paint.color = if (darkMode) 0xFFA8C7FA.toInt() else 0xFF1C50A5.toInt()
        val savedFakeBold = paint.isFakeBoldText
        var paintMutated = false
        if (g.sizeScale != 1.0f) {
            paint.textSize = savedSize * g.sizeScale
            paintMutated = true
        }
        if (g.bold && !savedFakeBold) {
            paint.isFakeBoldText = true
            paintMutated = true
        }
        try {
            drawGlyphCore(canvas, g, paint)
        } finally {
            if (g.link != null) paint.color = savedColor
            if (paintMutated) {
                paint.textSize = savedSize
                paint.isFakeBoldText = savedFakeBold
            }
        }
    }

    private fun drawGlyphCore(canvas: Canvas, g: PositionedGlyph, paint: Paint) {
        if (g.text == "・" || g.text == "･") {
            // Half-width/vertical shaping can shift the ink even when the
            // glyph advance is centered. Align the ink in both axes.
            paint.getTextBounds(g.text, 0, g.text.length, tmpInkBounds)
            val fm = paint.fontMetrics
            val inkX = (tmpInkBounds.left + tmpInkBounds.right - paint.measureText(g.text)) / 2f
            val inkY = (tmpInkBounds.top + tmpInkBounds.bottom) / 2f
            canvas.drawText(g.text, g.x - inkX, g.y + (fm.ascent + fm.descent) / 2f - inkY, paint)
        } else if (g.sidewaysAdvance != null) {
            val savedFeatures = paint.fontFeatureSettings
            val savedAlign = paint.textAlign
            val checkpoint = canvas.save()
            try {
                // 比例幅を計ったときと同じ横組みでシェーピングし、ランごと回転する。
                paint.fontFeatureSettings = null
                paint.textAlign = Paint.Align.LEFT
                val fm = paint.fontMetrics
                canvas.translate(g.x, g.y)
                canvas.rotate(90f)
                canvas.drawText(g.text, 0f, -(fm.ascent + fm.descent) / 2f, paint)
            } finally {
                canvas.restoreToCount(checkpoint)
                paint.fontFeatureSettings = savedFeatures
                paint.textAlign = savedAlign
            }
        } else if (g.rotated) {
            // 縦書き中で 90度時計回り描画する文字。
            //
            // フォントメトリクスの em-box 中心 (ascent/descent の中点) を回転軸にすると、
            // "…" のようにインクがベースライン近辺に集中している字は、回転後にカラム中央から
            // 横に大きくズレる (ベースラインと em-box 中心の落差分ぶん左にシフト)。
            //
            // そこで、glyph の実際のインクバウンディングボックスを取り、その中心を回転軸にした
            // 上で、インク中心がカラム中央 (em-box 垂直中心) に来るように追加の縦シフトを当てる。
            // これで三点リーダ … などの約物が正しくカラム中央に乗る。
            //
            // 重要: paint には常時 'vert' 等の縦書き OpenType が載っている。
            // ～ ― ─ … 等は vert 置換で既に縦向きグリフになるフォントが多く、
            // その上から Canvas 90° を重ねると二重回転で再びヨコ向きに見える
            // （素の vertical-rl 商業 EPUB の波線・ダッシュが典型）。
            // Canvas 回転する文字では vert 系フィーチャを一時解除し、
            // 素の横書きグリフを 90° して縦向きにする。
            val savedFeatures = paint.fontFeatureSettings
            try {
                try { paint.fontFeatureSettings = null } catch (_: Throwable) { }
                paint.getTextBounds(g.text, 0, g.text.length, tmpInkBounds)
                val inkCenterY = g.y + (tmpInkBounds.top + tmpInkBounds.bottom) / 2f
                val fm = paint.fontMetrics
                val emCenterY = g.y + (fm.ascent + fm.descent) / 2f
                canvas.save()
                canvas.translate(0f, emCenterY - inkCenterY)
                canvas.rotate(90f, g.x, inkCenterY)
                canvas.drawText(g.text, g.x, g.y, paint)
                canvas.restore()
            } finally {
                try { paint.fontFeatureSettings = savedFeatures } catch (_: Throwable) { }
            }
        } else {
            val yShift = bracketYShift(g.text, paint)
            canvas.drawText(g.text, g.x, g.y + yShift, paint)
        }
    }

    private fun drawImage(canvas: Canvas, img: PositionedImage) {
        val bytes = imageResolver(img.src) ?: return
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            return
        } ?: return
        // アスペクト比を保って bounds にフィット
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0 || bh <= 0) return
        val tw = img.bounds.width()
        val th = img.bounds.height()
        val scale = minOf(tw / bw, th / bh)
        val dw = bw * scale
        val dh = bh * scale
        val left = img.bounds.left + (tw - dw) / 2f
        val top = img.bounds.top + (th - dh) / 2f
        val dst = RectF(left, top, left + dw, top + dh)
        canvas.drawBitmap(bmp, null, dst, imagePaint)
    }

    // --- 公開ページ操作 API ---
    fun pageCount(): Int = pages.size.coerceAtLeast(1)
    fun currentPageIndex(): Int = currentPage
    fun usesBookSpread(): Boolean = spreadGeometry != null
    fun pageTurnStep(): Int = if (usesBookSpread()) 2 else 1

    internal fun firstTextOffset(): Int? = positionIndex.textStartAt(currentPage)

    fun captureReadingPosition(): VerticalReadingPosition? {
        if (!hasChapter) return null
        return positionOverride ?: positionIndex.positionAt(currentPage)
    }

    fun restoreReadingPosition(position: VerticalReadingPosition) {
        if (!hasChapter) return
        pendingAnchorId = null
        pendingStartFromEndInternal = false
        pendingInitialPage = null
        if (pages.isEmpty()) {
            positionOverride = position
            return
        }
        currentPage = positionIndex.pageContaining(position)
        positionOverride = position.copy(pageIndex = currentPage)
        invalidate()
        onPageChanged?.invoke(currentPage, pages.size)
    }

    fun nextPage() {
        if (currentPage < pages.size - 1) {
            currentPage++
            positionOverride = null
            invalidate()
            onPageChanged?.invoke(currentPage, pages.size)
        } else {
            onChapterBoundary?.invoke(+1)
        }
    }

    fun prevPage() {
        if (currentPage > 0) {
            currentPage--
            positionOverride = null
            invalidate()
            onPageChanged?.invoke(currentPage, pages.size)
        } else {
            onChapterBoundary?.invoke(-1)
        }
    }

    fun jumpToPage(page: Int) {
        positionOverride = null
        currentPage = page.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        invalidate()
        onPageChanged?.invoke(currentPage, pages.size.coerceAtLeast(1))
    }

    /**
     * `id="..."` 属性 (XHTML フラグメント) の示すページへジャンプ。
     * 該当アンカーが無ければ false を返して何もしない。
     */
    /**
     * TOC のフラグメントと XHTML の id / xml:id の表記ゆれ (空白・%エンコード) を吸収する。
     */
    private fun lookupAnchorPage(id: String): Int? {
        if (id.isEmpty()) return null
        anchorPages[id]?.let { return it }
        val trimmed = id.trim()
        if (trimmed != id) anchorPages[trimmed]?.let { return it }
        val decoded = Uri.decode(id)
        if (decoded != id) anchorPages[decoded]?.let { return it }
        val decTrim = decoded.trim()
        if (decTrim != decoded) anchorPages[decTrim]?.let { return it }
        return null
    }

    fun jumpToAnchor(anchorId: String): Boolean {
        if (anchorId.isEmpty()) return false
        val page = lookupAnchorPage(anchorId) ?: return false
        jumpToPage(page)
        return true
    }
}

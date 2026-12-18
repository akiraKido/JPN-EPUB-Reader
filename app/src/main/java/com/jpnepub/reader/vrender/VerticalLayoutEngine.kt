package com.jpnepub.reader.vrender

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.jpnepub.reader.epub.TextOrientation
import java.text.BreakIterator
import java.util.Locale

/**
 * 縦書き組版エンジン。
 *
 * 入力: ContentNode のリスト + ページサイズ + スタイルパラメータ
 * 出力: Page のリスト (各ページに配置済み PositionedGlyph/PositionedImage)
 *
 * 方針:
 *  - 各文字を em-box (fontSize × fontSize) の中央に配置する
 *  - カラム(縦1列) は右端から左へ進める
 *  - 1カラム内では上から下へ1文字ずつ配置
 *  - 単独の欧文文字は正立、欧文の語や句は 90 度時計回りに回転
 *  - ルビは基字の右側に小さく配置
 *  - 画像は現在カラム位置から左に画像幅分を確保してインライン配置
 *  - <p> の冒頭は1字分字下げ
 *
 * これにより物理ピクセル座標が事前に確定するため、ページネーションに揺れが無い。
 */
data class PositionedGlyph(
    val text: String,
    val x: Float,           // 描画原点 X (textAlign=CENTER のCX)
    val y: Float,           // 描画原点 Y (ベースライン)
    val rotated: Boolean,   // 90度時計回り回転が必要か (Latin等)
    val isRuby: Boolean,    // ルビ小文字として描画するか
    val sizeScale: Float = 1.0f, // フォントサイズ倍率 (見出しで 1.0 より大)
    val bold: Boolean = false,   // 明示的に太字で描画するか (見出し)
    // 90°回転する横組みラン。値は比例幅で計った送り、y はラン先頭の座標。
    val sidewaysAdvance: Float? = null,
    val link: EpubLink? = null,
    val textGroup: Int = 0, // Word lookup must not join across explicit breaks.
)

data class PositionedImage(
    val src: String,
    val bounds: RectF,      // 描画先の矩形 (物理座標)
)

data class Page(
    val glyphs: List<PositionedGlyph>,
    val images: List<PositionedImage>,
)

/**
 * 組版結果。ページ列に加えて、アンカー id → そのアンカー以降のコンテンツが
 * 最初に現れるページ index のマップを持つ。`#fragment` ジャンプに使う。
 */
data class LayoutResult(
    val pages: List<Page>,
    val anchors: Map<String, Int>,
    val spine: BookSpine? = null,
)

/**
 * 画像の用途分類。
 *  GAIJI    … 文字相当の外字。本文中に em-box 大でインライン配置。
 *  FULLPAGE … 表紙/扉/全面挿絵。本文領域いっぱいに収まる最大サイズで中央配置。
 *  HALFPAGE … 本文挿絵。本文領域の縦横とも半分以内で中央配置。
 */
private enum class ImageClass { GAIJI, FULLPAGE, HALFPAGE }

/** A glyph, a gaiji cell, or an entire ruby group plus the cursor after it. */
private data class InlineUnit(
    val first: Int,
    val last: Int,
    val span: Float,
    val extent: Float, // deepest baseline + descent relative to the unit's first baseline
    val nextIndex: Int,
    val nextOffset: Int = 0,
)
private const val OBJECT_REPLACEMENT = 0xfffc

/** One unit for justification; its internal geometry is never stretched. */
private data class ColumnCluster(
    val first: Int,
    val last: Int,
    val bottom: Float,
    val glyphCount: Int,
    val imageCount: Int,
)

class VerticalLayoutEngine(
    private val pageW: Int,
    private val pageH: Int,
    private val paint: Paint,
    private val rubyPaint: Paint,
    private val paddingLeft: Int,
    private val paddingTop: Int,
    private val paddingRight: Int,
    private val paddingBottom: Int,
    private val lineHeightRatio: Float = 1.0f,   // 文字送り量 (em単位, 1.0=詰め)
    private val columnGapRatio: Float = 0.4f,    // カラム間アキ (em単位)
    // 自動段落インデントは 0 にする。多くの日本語 EPUB では
    // 段落冒頭に "　" (U+3000 全角空白) を明示的に置いているため、
    // 自動で追加するとインデントが二重になる。
    private val paraIndentEm: Float = 0.0f,
    /**
     * 画像のピクセル寸法を返す。外字(gaiji)インライン判定に使う。
     * null を返した場合は判定不能として全面ページ扱いとする。
     */
    private val imageSizeResolver: (String) -> Pair<Int, Int>? = { null },
    /**
     * CSS class -> text-orientation policy (EpubBook.textOrientationClasses を渡す)。
     *
     * TextRun.cssClass に含まれる class 名のいずれかが SIDEWAYS/UPRIGHT を
     * 持っていれば、該当文字は回転しない（フォントが既に横向き/正立グリフを
     * 返すため、これ以上回すと二重回転になる）。
     */
    private val textOrientationClasses: Map<String, TextOrientation> = emptyMap(),
    private val bookSpine: BookSpine? = null,
) {

    fun layout(content: List<ContentNode>, justifyColumns: Boolean = true): LayoutResult {
        val pages = mutableListOf<Page>()
        val anchors = HashMap<String, Int>()
        val fontSize = paint.textSize
        if (fontSize <= 0f || pageW <= 0 || pageH <= 0) {
            return LayoutResult(emptyList(), emptyMap())
        }

        val rubySize = rubyPaint.textSize
        val advance = fontSize * lineHeightRatio                // 1文字進む量
        val rubyGap = rubySize * 0.1f                           // 基字とルビの隙間
        val columnWidth = fontSize + rubySize + rubyGap + fontSize * columnGapRatio

        val topEdge = paddingTop.toFloat()
        val bottomEdge = (pageH - paddingBottom).toFloat()
        val rightEdge = (pageW - paddingRight).toFloat()
        val leftEdge = paddingLeft.toFloat()

        val grid = VerticalColumnGrid.fit(
            pageW.toFloat(), leftEdge, rightEdge, fontSize, rubyGap + rubySize, columnWidth, bookSpine,
        )

        // 基字ベースライン補正: CENTER揃え + 上端を topEdge に合わせたいので
        // fontMetrics を見てアセント分下げる
        val fm = paint.fontMetrics
        val ascent = -fm.ascent
        val firstRowBaseline = topEdge + ascent

        // Small kana use the same font size; only their trailing white space
        // gets a mild optical trim. Cache each ink-bound shift once per layout.
        fun smallKanaTrim(cp: Int): Float = if (cp == 'ッ'.code || cp == 'っ'.code) {
            minOf(fontSize * .17f, advance * .18f)
        } else minOf(fontSize * .12f, advance * .15f)
        val smallKanaOffsets = HashMap<Int, Float>()
        val smallKanaBounds = Rect()
        fun kanaAdvance(cp: Int, scale: Float): Float =
            if (scale == 1f && isOpticalSmallKana(cp)) advance - smallKanaTrim(cp) else advance * scale

        fun smallKanaYShift(cp: Int, text: String): Float = smallKanaOffsets.getOrPut(cp) {
            paint.getTextBounds(text, 0, text.length, smallKanaBounds)
            minOf(fontSize * .06f, (fm.descent - smallKanaBounds.bottom).coerceAtLeast(0f))
        }

        var currentGlyphs = mutableListOf<PositionedGlyph>()
        var currentImages = mutableListOf<PositionedImage>()
        var colIndex = 0              // 現ページ内の何本目のカラムか (0 = 右端)
        var rowY = firstRowBaseline   // 次に置くベースラインY
        var isFirstGlyphOfColumn = true

        fun currentColumnCenterX(): Float = grid.centerAt(colIndex, columnWidth)

        var bodyColumn = true
        val clusters = ArrayList<ColumnCluster>()

        fun rememberCluster(first: Int, last: Int, bottom: Float, glyphs: Int = 1, images: Int = 0) {
            if (justifyColumns && bodyColumn) clusters.add(ColumnCluster(first, last, bottom, glyphs, images))
        }

        fun justifyWrappedColumn() {
            if (clusters.size < 3) return
            val slack = bottomEdge - clusters.maxOf { it.bottom }
            if (slack <= 0.001f || slack > (bottomEdge - topEdge) * 0.24f) return

            // Do not open a gap next to indentation/space or inside a 禁則 pair.
            fun canExpand(i: Int): Boolean {
                val left = clusters[i - 1].last
                val right = clusters[i].first
                return !Kinsoku.isSpace(left) && !Kinsoku.isSpace(right) &&
                    !isOpticalSmallKana(left) && !Kinsoku.keepTogether(left, right)
            }
            val gaps = (1 until clusters.size).count(::canExpand)
            if (gaps == 0) return
            // A normal prose column can distribute several cells of slack when
            // a ruby group is carried to the next column. With only a handful of
            // expandable gaps, retain the tighter limit so short columns stay natural.
            val extra = slack / gaps
            val maxExtra = fontSize * if (gaps >= 12) 0.32f else 0.14f
            if (extra > maxExtra) return

            var glyph = currentGlyphs.size - clusters.sumOf { it.glyphCount }
            var image = currentImages.size - clusters.sumOf { it.imageCount }
            var expandedGaps = 0
            for ((index, cluster) in clusters.withIndex()) {
                if (index > 0 && canExpand(index)) expandedGaps++
                val dy = extra * expandedGaps
                repeat(cluster.glyphCount) {
                    if (dy != 0f) currentGlyphs[glyph] = currentGlyphs[glyph].let { it.copy(y = it.y + dy) }
                    glyph++
                }
                repeat(cluster.imageCount) {
                    if (dy != 0f) {
                        val item = currentImages[image]
                        val bounds = RectF(item.bounds).apply { offset(0f, dy) }
                        currentImages[image] = item.copy(bounds = bounds)
                    }
                    image++
                }
            }
        }

        fun startNewColumn(automatic: Boolean = false) {
            if (automatic) justifyWrappedColumn()
            clusters.clear()
            colIndex++
            rowY = firstRowBaseline
            isFirstGlyphOfColumn = true
            // ページ途中の文章量にかかわらず、同じカラム数・座標を使う。
            if (colIndex >= grid.count) {
                pages.add(Page(currentGlyphs, currentImages))
                currentGlyphs = mutableListOf()
                currentImages = mutableListOf()
                colIndex = 0
                rowY = firstRowBaseline
            }
        }

        fun advanceOneChar(distance: Float = advance) {
            rowY += distance
            isFirstGlyphOfColumn = false
            // Defer wrapping until the next visible unit. We need to distinguish
            // soft wraps from explicit (or exactly full final) paragraph endings.
        }

        fun indentIfParagraphStart(firstCharInPara: Boolean) {
            if (firstCharInPara && isFirstGlyphOfColumn) {
                rowY += advance * paraIndentEm
            }
        }

        var pendingParaIndent = false
        var textGroup = 0

        // アンカーは 0 幅のため、直後に現れる最初のコンテンツが載るページを
        // 記録したい。`pending` に積んで、次の glyph/image 投入時に解決する。
        val pendingAnchorIds = mutableListOf<String>()
        fun resolvePendingAnchors() {
            if (pendingAnchorIds.isEmpty()) return
            val idx = pages.size
            for (id in pendingAnchorIds) {
                if (id !in anchors) anchors[id] = idx
            }
            pendingAnchorIds.clear()
        }

        val rubyFm = rubyPaint.fontMetrics

        val sidewaysPaint by lazy {
            Paint(paint).apply {
                fontFeatureSettings = null
                textAlign = Paint.Align.LEFT
            }
        }

        fun horizontalPaint(scale: Float, bold: Boolean) = sidewaysPaint.apply {
            textSize = fontSize * scale
            isFakeBoldText = paint.isFakeBoldText || bold
        }

        val metricsTolerance = 0.001f

        fun rubyPitch(baseCount: Int, readingCount: Int, scale: Float): Float =
            maxOf(advance * scale, rubySize * 0.72f * readingCount / baseCount)

        fun rubyCell(cp: Int, pitch: Float, scale: Float): Float =
            if (pitch > advance * scale + metricsTolerance) pitch else kanaAdvance(cp, scale)

        fun classifyImage(nodeIndex: Int, node: ContentNode.Image, dims: Pair<Int, Int>?) =
            ImageRoleClassifier.classify(
                ImageRoleClassifier.Input(
                    cssClass = node.cssClass,
                    wrapperClass = node.wrapperClass,
                    inlineInText = node.inlineInText,
                    dims = dims,
                    prevNode = content.getOrNull(nodeIndex - 1),
                    nextNode = content.getOrNull(nodeIndex + 1),
                )
            )

        // Reserve the whole no-break chain before putting any glyphs on a page. A
        // rollback after drawing would have to move ruby, images and resolved anchors
        // too. If an unusually short window cannot hold the chain, preserve the text
        // and let it wrap normally instead of overflowing or emitting empty pages.
        fun reserveInline(
            index: Int, offset: Int, last: Int, span: Float, extent: Float,
            peek: (Int, Int) -> InlineUnit?,
            peekSized: ((Int, Int) -> InlineUnit?)? = null,
        ) {
            if (isFirstGlyphOfColumn) return
            val available = bottomEdge - rowY
            val full = bottomEdge - firstRowBaseline
            var used = span
            var end = extent
            var prev = last
            var cursorIndex = index
            var cursorOffset = offset
            var next = peek(cursorIndex, cursorOffset)
            while (next != null) {
                var spaces = 0f
                while (next != null && Kinsoku.isSpace(next.first)) {
                    spaces += next.span
                    if (used + spaces > full + metricsTolerance) return
                    cursorIndex = next.nextIndex
                    cursorOffset = next.nextOffset
                    next = peek(cursorIndex, cursorOffset)
                }
                if (next == null || !Kinsoku.keepTogether(prev, next.first)) break
                if (peekSized != null && isSidewaysCandidate(next.first)) {
                    next = peekSized(cursorIndex, cursorOffset) ?: next
                }
                end = maxOf(end, used + spaces + next.extent)
                if (end > full + metricsTolerance) return
                used += spaces + next.span
                prev = next.last
                cursorIndex = next.nextIndex
                cursorOffset = next.nextOffset
                next = peek(cursorIndex, cursorOffset)
            }
            if (end > available + metricsTolerance && end <= full + metricsTolerance) startNewColumn(automatic = true)
        }

        fun peekText(text: String, index: Int, offset: Int, scale: Float,
            cssClass: String = "", measureLatin: Boolean = false,
        ): InlineUnit? {
            var p = offset
            while (p < text.length && Kinsoku.skipTextControl(text[p])) p++
            if (p == text.length) return null
            val cp = text.codePointAt(p)
            if (measureLatin && isSidewaysCandidate(cp)) {
                val end = sidewaysEnd(text, p, textOrientation(cssClass))
                if (end > p) {
                    val sample = text.substring(p, end)
                    val words = BreakIterator.getLineInstance(Locale.ENGLISH).apply { setText(sample) }
                    val widthEnd = sample.substring(0, words.following(0)).trimEnd(' ').length
                    if (widthEnd > 0) {
                        val span = horizontalPaint(scale, bold = scale != 1f).measureText(sample, 0, widthEnd)
                        return InlineUnit(cp, sample.codePointBefore(widthEnd), span, span - ascent, index, p + widthEnd)
                    }
                }
            }
            return InlineUnit(cp, cp, kanaAdvance(cp, scale), fm.descent * scale, index, p + Character.charCount(cp))
        }

        fun peekRuby(base: String, reading: String, index: Int, scale: Float): InlineUnit? {
            val count = base.codePointCount(0, base.length)
            if (count == 0) return null
            val pitch = rubyPitch(count, reading.codePointCount(0, reading.length), scale)
            val span = base.codePoints().toArray().fold(0f) { sum, cp -> sum + rubyCell(cp, pitch, scale) }
            val last = base.codePointBefore(base.length)
            val extent = span - rubyCell(last, pitch, scale) +
                (pitch - advance * scale) + fm.descent * scale
            return InlineUnit(base.codePointAt(0), base.codePointBefore(base.length), span, extent, index + 1)
        }

        fun peekBody(index: Int, offset: Int, measureLatin: Boolean = false): InlineUnit? {
            var i = index
            var p = offset
            while (i < content.size) {
                when (val node = content[i]) {
                    is ContentNode.TextRun -> peekText(node.text, i, p, 1f, node.cssClass, measureLatin)?.let { return it }
                    is ContentNode.Ruby -> peekRuby(node.base, node.ruby, i, 1f)?.let { return it }
                    is ContentNode.Anchor -> Unit // zero width; resolve only upon placement
                    is ContentNode.Image -> when (classifyImage(i, node, imageSizeResolver(node.src))) {
                        ImageRoleClassifier.Role.GAIJI -> return InlineUnit(
                            OBJECT_REPLACEMENT, OBJECT_REPLACEMENT, advance, fm.descent, i + 1
                        )
                        ImageRoleClassifier.Role.SKIP -> Unit
                        else -> return null
                    }
                    else -> return null // don't move content across explicit breaks/headings
                }
                i++
                p = 0
            }
            return null
        }

        fun prepareBodyInline(
            index: Int, nextOffset: Int, last: Int, span: Float = advance, extent: Float = fm.descent,
        ) = reserveInline(index, nextOffset, last, span, extent,
            { i, p -> peekBody(i, p) }, { i, p -> peekBody(i, p, measureLatin = true) })

        // 親字と読みを同じ列・ページに置き終わってから列を進める。
        // 一列に収まらない親字は、列ごとに読みも同じ比率で分割する。
        var activeLink: EpubLink? = null

        fun placeRuby(base: String, reading: String, scale: Float = 1f) {
            val n = base.codePointCount(0, base.length)
            if (n == 0) return
            val m = reading.codePointCount(0, reading.length)
            val step = advance * scale
            // 極端に長い読みには親字の前後に余白を足し、縮小しすぎない。
            val pitch = rubyPitch(n, m, scale)
            val baseCodePoints = base.codePoints().toArray()
            val offsets = FloatArray(n + 1)
            for (i in 0 until n) offsets[i + 1] = offsets[i] + rubyCell(baseCodePoints[i], pitch, scale)
            val descent = fm.descent * scale
            val fullHeight = bottomEdge - firstRowBaseline - descent + step
            fun available() = bottomEdge - rowY - descent + step
            if (!isFirstGlyphOfColumn && offsets[n] > available() && offsets[n] <= fullHeight) {
                startNewColumn(automatic = true)
            }
            var basePos = 0
            var readingPos = 0
            var placed = 0
            var read = 0
            while (placed < n) {
                if (!isFirstGlyphOfColumn && available() < offsets[placed + 1] - offsets[placed]) {
                    startNewColumn(automatic = true)
                }
                var count = 1
                while (placed + count < n && offsets[placed + count + 1] - offsets[placed] <= available()) {
                    count++
                }
                val span = minOf(offsets[placed + count] - offsets[placed], available().coerceAtLeast(step))
                val centerX = currentColumnCenterX()
                val startY = rowY + (span - (offsets[placed + count] - offsets[placed]) + pitch - step) / 2f
                var clusterBottom = startY
                val clusterFirst = base.codePointAt(basePos)
                resolvePendingAnchors()
                repeat(count) { i ->
                    val cp = base.codePointAt(basePos)
                    basePos += Character.charCount(cp)
                    val ch = if (Character.isBmpCodePoint(cp)) normalizeForVertical(cp.toChar()) else null
                    val glyphText = ch?.toString() ?: String(Character.toChars(cp))
                    val y = startY + offsets[placed + i] - offsets[placed] +
                        if (scale == 1f && isOpticalSmallKana(cp)) smallKanaYShift(cp, glyphText) else 0f
                    clusterBottom = maxOf(clusterBottom, y + descent)
                    currentGlyphs.add(PositionedGlyph(
                        text = glyphText,
                        x = centerX, y = y,
                        rotated = ch != null && needsRotation(ch, ""),
                        isRuby = false, sizeScale = scale, bold = scale > 1f, link = activeLink, textGroup = textGroup,
                    ))
                }
                placed += count
                val readEnd = ((placed.toLong() * m + n / 2) / n).toInt()
                val readCount = readEnd - read
                if (readCount > 0) {
                    val rubyStep = minOf(span / readCount, rubySize * 1.2f)
                    val rubyScale = minOf(1f, rubyStep / rubySize)
                    val center = rowY + (span - step) / 2f + (fm.ascent + fm.descent) * scale / 2f
                    val rubyStart = center - (readCount - 1) * rubyStep / 2f -
                        (rubyFm.ascent + rubyFm.descent) * rubyScale / 2f
                    val rubyX = centerX + fontSize * scale / 2f + rubyGap + rubySize * rubyScale / 2f
                    clusterBottom = maxOf(clusterBottom, rubyStart + (readCount - 1) * rubyStep + rubyFm.descent * rubyScale)
                    repeat(readCount) { i ->
                        val cp = reading.codePointAt(readingPos)
                        readingPos += Character.charCount(cp)
                        currentGlyphs.add(PositionedGlyph(
                            text = String(Character.toChars(cp)),
                            x = rubyX, y = rubyStart + i * rubyStep,
                            rotated = false, isRuby = true, sizeScale = rubyScale, link = activeLink,
                        ))
                    }
                    read = readEnd
                }
                rememberCluster(clusterFirst, base.codePointBefore(basePos), clusterBottom, glyphs = count + readCount)
                rowY += span
                isFirstGlyphOfColumn = false
                if (placed < n) startNewColumn(automatic = true)
            }
        }

        fun placeSideways(
            text: String, scale: Float, bold: Boolean,
            reserveAfter: ((Int, Float, Float) -> Unit)?,
        ) {
            val runPaint = horizontalPaint(scale, bold)
            val words = BreakIterator.getLineInstance(Locale.ENGLISH).apply { setText(text) }
            var start = 0

            fun trimmedEnd(boundary: Int): Int {
                var end = boundary
                while (end > start && text[end - 1] == ' ') end--
                return end
            }

            while (start < text.length) {
                while (start < text.length && text[start] == ' ') start++
                if (start == text.length) break
                val top = rowY - ascent
                val room = bottomEdge - top
                var bestEnd = start
                var bestNext = start
                var bestWidth = 0f
                var boundary = words.following(start)
                while (boundary != BreakIterator.DONE) {
                    val end = trimmedEnd(boundary)
                    val width = runPaint.measureText(text, start, end)
                    if (width > room) break
                    if (end > start) {
                        bestEnd = end
                        bestNext = boundary
                        bestWidth = width
                    }
                    boundary = words.next()
                }

                if (bestEnd == start) {
                    if (!isFirstGlyphOfColumn) {
                        startNewColumn(automatic = true)
                        continue
                    }
                    // 長すぎる単語/URL だけ、空の列で書記素境界までに分ける。
                    val graphemes = BreakIterator.getCharacterInstance(Locale.ENGLISH).apply { setText(text) }
                    val stop = if (boundary == BreakIterator.DONE) text.length else boundary
                    var next = graphemes.following(start)
                    while (next != BreakIterator.DONE && next <= stop) {
                        val width = runPaint.measureText(text, start, next)
                        if (bestEnd > start && width > room) break
                        bestEnd = next
                        bestNext = next
                        bestWidth = width
                        if (width > room) break // 空の列が書記素1個未満でも進行は止めない。
                        next = graphemes.next()
                    }
                }

                if (bestNext == text.length) {
                    reserveAfter?.invoke(text.codePointBefore(bestEnd), bestWidth, bestWidth - ascent)
                }
                resolvePendingAnchors()
                currentGlyphs.add(PositionedGlyph(
                    text = text.substring(start, bestEnd),
                    x = currentColumnCenterX(),
                    y = rowY - ascent,
                    rotated = true,
                    isRuby = false,
                    sizeScale = scale,
                    bold = bold,
                    sidewaysAdvance = bestWidth,
                    link = activeLink,
                    textGroup = textGroup,
                ))
                rememberCluster(text.codePointAt(start), text.codePointBefore(bestEnd), rowY - ascent + bestWidth)
                rowY += bestWidth
                isFirstGlyphOfColumn = false
                start = bestNext
                if (start < text.length) startNewColumn(automatic = true)
            }
        }

        fun placeText(
            text: String,
            cssClass: String,
            scale: Float = 1f,
            bold: Boolean = false,
            indent: Boolean = false,
            prepare: ((Int, Int, Float, Float) -> Unit)? = null,
        ) {
            val orientation = textOrientation(cssClass)
            var firstChar = indent
            var offset = 0
            var checkedThrough = 0
            while (offset < text.length) {
                val cp = text.codePointAt(offset)
                if (cp == 0x09 || cp == 0x0A || cp == 0x0D) {
                    offset++
                    continue
                }
                if (firstChar) {
                    indentIfParagraphStart(true)
                    firstChar = false
                }
                if (offset >= checkedThrough && orientation != TextOrientation.UPRIGHT && isSidewaysCandidate(cp)) {
                    val end = sidewaysEnd(text, offset, orientation)
                    checkedThrough = if (end > offset) end else candidateEnd(text, offset)
                    if (end > offset) {
                        placeSideways(text.substring(offset, end), scale, bold,
                            if (prepare == null) null else { last, span, extent -> prepare(end, last, span, extent) })
                        offset = end
                        continue
                    }
                }
                if (!isFirstGlyphOfColumn && rowY + fm.descent * scale > bottomEdge) {
                    startNewColumn(automatic = true)
                }
                val glyphAdvance = kanaAdvance(cp, scale)
                prepare?.invoke(offset + Character.charCount(cp), cp, glyphAdvance, fm.descent * scale)
                val c = if (Character.isBmpCodePoint(cp)) normalizeForVertical(cp.toChar()) else null
                val glyphText = c?.toString() ?: String(Character.toChars(cp))
                val glyphY = if (scale == 1f && isOpticalSmallKana(cp)) {
                    rowY + smallKanaYShift(cp, glyphText)
                } else {
                    rowY
                }
                resolvePendingAnchors()
                currentGlyphs.add(PositionedGlyph(
                    text = glyphText,
                    x = currentColumnCenterX(),
                    y = glyphY,
                    rotated = c != null && needsRotation(c, cssClass),
                    isRuby = false,
                    sizeScale = scale,
                    bold = bold,
                    link = activeLink,
                    textGroup = textGroup,
                ))
                // The optical offset is clamped inside the existing descent.
                rememberCluster(cp, cp, rowY + fm.descent * scale)
                if (scale == 1f) {
                    advanceOneChar(glyphAdvance)
                } else {
                    rowY += glyphAdvance
                    isFirstGlyphOfColumn = false
                }
                offset += Character.charCount(cp)
            }
        }

        for ((nodeIndex, node) in content.withIndex()) {
            activeLink = when (node) {
                is ContentNode.TextRun -> node.link
                is ContentNode.Ruby -> node.link
                else -> null
            }
            when (node) {
                is ContentNode.TextRun -> {
                    placeText(node.text, node.cssClass, indent = pendingParaIndent) { offset, cp, span, extent ->
                        prepareBodyInline(nodeIndex, offset, cp, span, extent)
                    }
                    pendingParaIndent = false
                }
                is ContentNode.Ruby -> {
                    indentIfParagraphStart(pendingParaIndent)
                    pendingParaIndent = false
                    peekRuby(node.base, node.ruby, nodeIndex, 1f)?.let { unit ->
                        prepareBodyInline(unit.nextIndex, 0, unit.last, unit.span, unit.extent)
                    }
                    placeRuby(node.base, node.ruby)
                }
                is ContentNode.Image -> {
                    textGroup++
                    // ImageRoleClassifier が class / ラッパー / 行内文脈 / 寸法 / 前後ノードを
                    // 総合して GAIJI / FULLPAGE / HALFPAGE / SKIP を決める。
                    val dims = imageSizeResolver(node.src)
                    val role = classifyImage(nodeIndex, node, dims)
                    if (role == ImageRoleClassifier.Role.SKIP) {
                        // トラッキング用 1×1 ピクセル等は描画しない。
                    } else {
                    val classification = when (role) {
                        ImageRoleClassifier.Role.GAIJI -> ImageClass.GAIJI
                        ImageRoleClassifier.Role.FULLPAGE -> ImageClass.FULLPAGE
                        ImageRoleClassifier.Role.HALFPAGE -> ImageClass.HALFPAGE
                        ImageRoleClassifier.Role.SKIP -> ImageClass.HALFPAGE
                    }
                    val isInlineGaiji = classification == ImageClass.GAIJI

                    if (isInlineGaiji) {
                        if (pendingParaIndent) {
                            indentIfParagraphStart(true)
                            pendingParaIndent = false
                        }
                        if (!isFirstGlyphOfColumn && rowY + fm.descent > bottomEdge) {
                            startNewColumn(automatic = true)
                        }
                        prepareBodyInline(nodeIndex + 1, 0, OBJECT_REPLACEMENT)
                        // class で gaiji 確定だが寸法が取れない場合は正方形扱い。
                        val iw = dims?.first ?: 1
                        val ih = dims?.second ?: 1
                        val cx = currentColumnCenterX()
                        // em-box に内接するサイズでアスペクト比を保つ。
                        // ほとんどの外字は正方形だが念のため。
                        val aspect = iw.toFloat() / ih.toFloat()
                        val targetH: Float
                        val targetW: Float
                        if (aspect >= 1f) {
                            targetW = fontSize
                            targetH = fontSize / aspect
                        } else {
                            targetH = fontSize
                            targetW = fontSize * aspect
                        }
                        // 現在の文字セルの上端 (ベースラインから ascent 分上)
                        val cellTop = rowY - ascent
                        val drawLeft = cx - targetW / 2f
                        val drawTop = cellTop + (fontSize - targetH) / 2f
                        resolvePendingAnchors()
                        currentImages.add(
                            PositionedImage(
                                src = node.src,
                                bounds = RectF(
                                    drawLeft,
                                    drawTop,
                                    drawLeft + targetW,
                                    drawTop + targetH
                                )
                            )
                        )
                        rememberCluster(
                            OBJECT_REPLACEMENT, OBJECT_REPLACEMENT, maxOf(drawTop + targetH, rowY + fm.descent),
                            glyphs = 0, images = 1,
                        )
                        advanceOneChar()
                    } else {
                        clusters.clear()
                        // 挿絵 / 表紙: 1 枚で 1 ページを占有する。
                        //   FULLPAGE → 本文領域いっぱいに収まる最大サイズで中央配置
                        //   HALFPAGE → 本文領域の縦横とも半分以内で中央配置
                        // どちらも元のアスペクト比は維持する。寸法不明時は正方形扱い。
                        if (currentGlyphs.isNotEmpty() || currentImages.isNotEmpty()) {
                            pages.add(Page(currentGlyphs, currentImages))
                            currentGlyphs = mutableListOf()
                            currentImages = mutableListOf()
                            colIndex = 0
                            rowY = firstRowBaseline
                        }
                        val areaW = rightEdge - leftEdge
                        val areaH = bottomEdge - topEdge
                        val scale = if (classification == ImageClass.FULLPAGE) 1.0f else 0.5f
                        val maxW = areaW * scale
                        val maxH = areaH * scale
                        val (iw, ih) = dims ?: Pair(1, 1)
                        val aspect = iw.toFloat() / ih.toFloat()
                        var targetW = maxW
                        var targetH = targetW / aspect
                        if (targetH > maxH) {
                            targetH = maxH
                            targetW = targetH * aspect
                        }
                        val centerX = (leftEdge + rightEdge) / 2f
                        val centerY = (topEdge + bottomEdge) / 2f
                        val drawLeft = centerX - targetW / 2f
                        val drawTop = centerY - targetH / 2f
                        resolvePendingAnchors()
                        currentImages.add(
                            PositionedImage(
                                src = node.src,
                                bounds = RectF(
                                    drawLeft,
                                    drawTop,
                                    drawLeft + targetW,
                                    drawTop + targetH
                                )
                            )
                        )
                        pages.add(Page(currentGlyphs, currentImages))
                        currentGlyphs = mutableListOf()
                        currentImages = mutableListOf()
                        colIndex = 0
                        rowY = firstRowBaseline
                        isFirstGlyphOfColumn = true
                        pendingParaIndent = false
                    }
                    }
                }
                is ContentNode.ParaBreak -> {
                    textGroup++
                    // 段落区切り: 現在カラムを閉じて次カラムへ、次文字で字下げ
                    if (!isFirstGlyphOfColumn) {
                        startNewColumn()
                    }
                    pendingParaIndent = true
                }
                is ContentNode.LineBreak -> {
                    textGroup++
                    if (!isFirstGlyphOfColumn) {
                        startNewColumn()
                    }
                    pendingParaIndent = false
                }
                is ContentNode.Anchor -> {
                    // 0 幅マーカー。実際のページ index は、後続の最初の
                    // glyph/image を配置した時点で確定させる。
                    if (node.id.isNotEmpty()) pendingAnchorIds.add(node.id)
                }
                is ContentNode.PageBreak, is ContentNode.ReadingPageBreak -> {
                    clusters.clear()
                    // 強制改ページ。既に何か出力されているときのみ現ページを確定し、
                    // まだ1文字も出していない状態では無視する (先頭で空ページ防止)。
                    if (currentGlyphs.isNotEmpty() || currentImages.isNotEmpty()) {
                        pages.add(Page(currentGlyphs, currentImages))
                        currentGlyphs = mutableListOf()
                        currentImages = mutableListOf()
                        colIndex = 0
                        rowY = firstRowBaseline
                        isFirstGlyphOfColumn = true
                    }
                    // Pending anchors resolve on the next glyph, not on an empty page.
                    pendingParaIndent = false
                }
                is ContentNode.Heading -> {
                    textGroup++
                    // 見出し: 本文より大きく・太字で描画する専用行。
                    // 必ずカラム先頭から開始する (途中から見出しが始まるのは避ける)。
                    if (!isFirstGlyphOfColumn) {
                        startNewColumn()
                    }
                    bodyColumn = false
                    val scale = headingScale(node.level)
                    val headingAdvance = advance * scale
                    // 拡大字のem-box下端でオーバーフロー判定するための係数
                    val scaledDescent = fm.descent * scale
                    val scaledAscent = ascent * scale
                    val scaledFont = fontSize * scale

                    fun peekHeading(index: Int, offset: Int, measureLatin: Boolean = false): InlineUnit? {
                        var i = index
                        var p = offset
                        while (i < node.parts.size) {
                            when (val part = node.parts[i]) {
                                is ContentNode.HeadingPart.Text -> {
                                    val unit = if (part.reading.isNotBlank()) {
                                        peekRuby(part.text, part.reading, i, scale)
                                    } else {
                                        peekText(part.text, i, p, scale, measureLatin = measureLatin)
                                    }
                                    if (unit != null) return unit
                                }
                                is ContentNode.HeadingPart.Image -> return InlineUnit(
                                    OBJECT_REPLACEMENT, OBJECT_REPLACEMENT, headingAdvance, scaledDescent, i + 1
                                )
                            }
                            i++
                            p = 0
                        }
                        return null
                    }

                    fun prepareHeading(partIndex: Int, nextOffset: Int, cp: Int, span: Float, extent: Float) =
                        reserveInline(partIndex, nextOffset, cp, span, extent,
                            { i, p -> peekHeading(i, p) }, { i, p -> peekHeading(i, p, measureLatin = true) })

                    fun placeHeadingImage(src: String, partIndex: Int) {
                        // 見出し中の外字 (gaiji) を 1 文字分の em-box にインライン配置する。
                        // 寸法不明なら正方形扱いで em-box にフィット。
                        if (rowY + scaledDescent > bottomEdge) {
                            startNewColumn()
                        }
                        prepareHeading(partIndex + 1, 0, OBJECT_REPLACEMENT, headingAdvance, scaledDescent)
                        val dims = imageSizeResolver(src)
                        val aspect = if (dims != null && dims.first > 0 && dims.second > 0) {
                            dims.first.toFloat() / dims.second.toFloat()
                        } else {
                            1f
                        }
                        val targetH: Float
                        val targetW: Float
                        if (aspect >= 1f) {
                            targetW = scaledFont
                            targetH = scaledFont / aspect
                        } else {
                            targetH = scaledFont
                            targetW = scaledFont * aspect
                        }
                        val cx = currentColumnCenterX()
                        val cellTop = rowY - scaledAscent
                        val drawLeft = cx - targetW / 2f
                        val drawTop = cellTop + (scaledFont - targetH) / 2f
                        resolvePendingAnchors()
                        currentImages.add(
                            PositionedImage(
                                src = src,
                                bounds = RectF(
                                    drawLeft,
                                    drawTop,
                                    drawLeft + targetW,
                                    drawTop + targetH
                                )
                            )
                        )
                        rowY += headingAdvance
                        isFirstGlyphOfColumn = false
                    }

                    for ((partIndex, part) in node.parts.withIndex()) {
                        activeLink = (part as? ContentNode.HeadingPart.Text)?.link
                        when (part) {
                            is ContentNode.HeadingPart.Text -> {
                                if (part.reading.isNotBlank()) {
                                    peekRuby(part.text, part.reading, partIndex, scale)?.let { unit ->
                                        prepareHeading(unit.nextIndex, 0, unit.last, unit.span, unit.extent)
                                    }
                                    placeRuby(part.text, part.reading, scale)
                                    continue
                                }
                                placeText(part.text, "", scale = scale, bold = true) { offset, cp, span, extent ->
                                    prepareHeading(partIndex, offset, cp, span, extent)
                                }
                            }
                            is ContentNode.HeadingPart.Image -> {
                                placeHeadingImage(part.src, partIndex)
                            }
                        }
                    }
                    // 見出し直後は必ず次カラムへ回し、本文と同じカラムに続かないようにする。
                    if (!isFirstGlyphOfColumn) {
                        startNewColumn()
                    }
                    bodyColumn = true
                    textGroup++
                    pendingParaIndent = false
                }
            }
        }

        // 直後に可視グリフが無いアンカー (空見出し等) は、現在組み立て中のページ
        // または最終確定ページに紐づける。
        if (pendingAnchorIds.isNotEmpty()) {
            val targetIdx = when {
                currentGlyphs.isNotEmpty() || currentImages.isNotEmpty() -> pages.size
                pages.isNotEmpty() -> pages.size - 1
                else -> 0
            }
            for (aid in pendingAnchorIds) {
                if (aid !in anchors) anchors[aid] = targetIdx
            }
            pendingAnchorIds.clear()
        }

        if (currentGlyphs.isNotEmpty() || currentImages.isNotEmpty()) {
            pages.add(Page(currentGlyphs, currentImages))
        }
        if (pages.isEmpty()) {
            pages.add(Page(emptyList(), emptyList()))
        }
        // 最終ページ以降を指していたアンカーを最終ページに丸める
        if (anchors.isNotEmpty()) {
            val lastIdx = pages.size - 1
            val fixed = HashMap<String, Int>(anchors.size)
            for ((k, v) in anchors) fixed[k] = v.coerceAtMost(lastIdx).coerceAtLeast(0)
            return LayoutResult(pages, fixed, grid.spine)
        }
        return LayoutResult(pages, emptyMap(), grid.spine)
    }

    /**
     * 見出しレベルに対するフォントサイズ倍率。
     *   h1 : 1.6倍  (巻頭・章タイトル)
     *   h2 : 1.4倍  (章タイトル・節タイトル)
     *   h3 : 1.25倍 (節タイトル)
     *   h4〜h6 : 1.15倍 (小見出し)
     *
     * コラム幅は固定なので倍率を上げすぎると左右に食み出すが、
     * 隣接カラムとのアキ (columnGapRatio + rubySize) に収まる範囲を経験的に選ぶ。
     */
    private fun headingScale(level: Int): Float = when (level.coerceIn(1, 6)) {
        1 -> 1.6f
        2 -> 1.4f
        3 -> 1.25f
        else -> 1.15f
    }

    /**
     * 半角 → 全角への縦書き向け正規化。
     *
     *   0-9           -> ０-９  (U+FF10-FF19)
     *   A-Z / a-z     -> Ａ-Ｚ / ａ-ｚ  (U+FF21-FF3A / U+FF41-FF5A)
     *     半角のままだと [needsRotation] で 90° 回転し、縦組みで横倒しに見える。
     *     全角英字は vert で正立しやすい。
     *   ! ? %         -> 全角約物 (! ? %)
     */
    private fun normalizeForVertical(ch: Char): Char {
        val code = ch.code
        return when (code) {
            in 0x30..0x39 -> (code - 0x30 + 0xFF10).toChar()   // 0-9 → ０-９
            in 0x41..0x5A -> (code - 0x41 + 0xFF21).toChar()   // A-Z → Ａ-Ｚ
            in 0x61..0x7A -> (code - 0x61 + 0xFF41).toChar()   // a-z → ａ-ｚ
            0x21 -> '！'  // !
            0x3F -> '？'  // ?
            0x25 -> '％'  // %
            else -> ch
        }
    }

    /**
     * 縦書き時に90度回転して描画すべき文字か判定する。
     *   - [normalizeForVertical] 後も残る ASCII 記号・半角カナ → 回転
     *   - 英字・数字は正規化で全角化するため通常ここに来ない
     *   - 半角カタカナ → 回転 (そもそも縦書きでは全角推奨)
     *   - 全角・CJK・かな → 回転しない (本来の縦書き字形で描画)
     *   - 三点リーダ・二点リーダ・ダッシュ・波ダッシュ等、
     *     「横並び前提のグリフだが縦書きでは縦並びにすべき約物」 → 回転
     *     (Noto Serif CJK JP 等のフォントに vert 置換が用意されていない
     *      ことがあり、フォント任せでは横のまま描画されるため明示指定)
     *
     * [cssClass] は該当文字を包む直近の class (空白区切り複数可, lowercase)。
     * この文字列中のいずれかの class が [textOrientationClasses] で
     * SIDEWAYS / UPRIGHT を持つ場合、CSS が既に向きを指示しているため
     * **Canvas 回転しない**。これにより:
     *   - 素の vertical-rl (Camp A):
     *     静的リストで Canvas 90° 回転。描画時は vert を外す
     *     （VerticalEpubView.drawGlyphCore）→ vert+Canvas 二重回転を回避
     *   - 明示 text-orientation: sideways/upright (Camp B):
     *     CSS に従い Canvas 回転しない → CSS 向き + Canvas の二重を回避
     * を同じ書籍内・同じ文字コードで切り替えられる。
     */
    private fun textOrientation(cssClass: String): TextOrientation {
        if (cssClass.isEmpty() || textOrientationClasses.isEmpty()) return TextOrientation.DEFAULT
        for (token in cssClass.split(WHITESPACE)) {
            val orientation = textOrientationClasses[token]
            if (orientation != null && orientation != TextOrientation.DEFAULT) return orientation
        }
        return TextOrientation.DEFAULT
    }

    private fun isSidewaysLatin(c: Int): Boolean =
        c in 0x41..0x5A || c in 0x61..0x7A ||
            (c > 0x7F && c !in 0xFF00..0xFFEF && Character.isLetter(c) &&
                Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN)

    // 記号・空白・数字には、ラテン文字と同じランに属する場合のみ横組みを適用する。
    // 全角英数字、和文句読点、和文括弧は明示的な正立表記として従来どおり扱う。
    private fun isSidewaysCandidate(c: Int): Boolean =
        c in 0x20..0x7E || c in 0x0300..0x036F || isSidewaysLatin(c) || when (c) {
            0x00A0, 0x2010, 0x2011, 0x2012, 0x2013, 0x2014, 0x2015,
            0x2018, 0x2019, 0x201C, 0x201D, 0x2026, 0x202F, 0x2212 -> true
            else -> false
        }

    private fun isOpticalSmallKana(cp: Int): Boolean =
        cp in 0x31F0..0x31FF || cp <= 0xFFFF && cp.toChar() in OPTICAL_SMALL_KANA

    private fun candidateEnd(text: String, start: Int): Int {
        var end = start
        while (end < text.length) {
            val c = text.codePointAt(end)
            if (!isSidewaysCandidate(c)) break
            end += Character.charCount(c)
        }
        return end
    }

    private fun sidewaysEnd(text: String, start: Int, orientation: TextOrientation): Int {
        if (orientation == TextOrientation.UPRIGHT) return start
        val end = candidateEnd(text, start)
        var i = start
        var hasLatin = false
        var lettersAndDigits = 0
        while (i < end) {
            val cp = text.codePointAt(i)
            when {
                isSidewaysLatin(cp) -> {
                    hasLatin = true
                    lettersAndDigits++
                }
                cp in 0x30..0x39 -> lettersAndDigits++
            }
            if (orientation == TextOrientation.SIDEWAYS && lettersAndDigits > 0) return end
            if (hasLatin && lettersAndDigits >= 2) return end
            i += Character.charCount(cp)
        }
        // In mixed vertical text, separators and punctuation don't turn a
        // single Latin letter (e.g. the H in ジョン・H・ワトソン) sideways.
        return start
    }

    private fun needsRotation(ch: Char, cssClass: String): Boolean {
        // 単字として配置する既存の和文約物処理は変更しない。
        if (textOrientation(cssClass) != TextOrientation.DEFAULT) return false
        val code = ch.code
        // Latin words are rotated as runs; a letter reaching this branch is upright.
        if (isSidewaysLatin(code)) return false
        // ASCII 記号 (スペースは回転不要)
        if (code in 0x21..0x7E) return true
        // 半角記号・半角カナ
        if (code in 0xFF61..0xFFDC) return true
        // Latin-1 Supplement の印字可能
        if (code in 0x00A1..0x00FF) return true
        // 縦書きで縦並びにしたい横書き前提の約物
        when (code) {
            0x2013, // – EN DASH
            0x2014, // — EM DASH
            0x2015, // ― HORIZONTAL BAR (ダッシュ)
            0x2025, // ‥ TWO DOT LEADER
            0x2026, // … HORIZONTAL ELLIPSIS (三点リーダ)
            0x2212, // − MINUS SIGN
            0x22EF, // ⋯ MIDLINE HORIZONTAL ELLIPSIS
            0x3030, // 〰 WAVY DASH
            0x301C, // 〜 WAVE DASH
            0xFF5E, // ～ FULLWIDTH TILDE
            0xFF0D, // － FULLWIDTH HYPHEN-MINUS
            0x2500, // ─ BOX DRAWINGS LIGHT HORIZONTAL
                    //   (一部の商業 EPUB で em dash 代わりに多用される)
            0x2501, // ━ BOX DRAWINGS HEAVY HORIZONTAL
            0x2010, // ‐ HYPHEN
            0x2011, // ‑ NON-BREAKING HYPHEN
            0x2012, // ‒ FIGURE DASH
            0x2043, // ⁃ HYPHEN BULLET
            0xFE58  // ﹘ SMALL EM DASH
            -> return true
        }
        return false
    }

    private companion object {
        const val OPTICAL_SMALL_KANA = "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶ"
        val WHITESPACE = Regex("\\s+")
    }

}

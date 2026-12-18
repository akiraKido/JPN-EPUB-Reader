package com.jpnepub.reader.renderer

import android.util.Base64
import com.jpnepub.reader.epub.EpubBook
import com.jpnepub.reader.epub.EpubParser
import com.jpnepub.reader.epub.SpineItem

class EpubRenderer(private val book: EpubBook, private val config: ReaderConfig) {

    fun renderChapter(index: Int): String {
        if (index < 0 || index >= book.spine.size) return ""

        val spineItem = book.spine[index]
        val rawData = book.resources[spineItem.href] ?: return ""
        val html = EpubParser.decodeWithDetection(rawData)

        val keepPageLayout = book.isManga || spineItem.mediaType.equals("image/svg+xml", ignoreCase = true) ||
            isImageOnlyPage(html) || hasFixedViewport(html)
        return processHtml(html, spineItem, keepPageLayout)
    }

    /**
     * 表紙や挿絵専用ページ（画像メイン・本文テキストがほぼ無い）かを判定。
     * 該当する場合は縦書きCSSを注入しない（画像レイアウトを破壊しないため）。
     */
    private fun isImageOnlyPage(html: String): Boolean {
        val bodyMatch = Regex(
            """<body[^>]*>([\s\S]*?)</body>""",
            RegexOption.IGNORE_CASE
        ).find(html) ?: return false
        val bodyContent = bodyMatch.groupValues[1]
        val hasImageOrSvg = bodyContent.contains("<img", ignoreCase = true) ||
            bodyContent.contains("<svg", ignoreCase = true) ||
            bodyContent.contains("<image", ignoreCase = true)
        if (!hasImageOrSvg) return false
        val textOnly = bodyContent
            .replace(Regex("""<[^>]+>"""), "")
            .replace(Regex("""\s+"""), "")
        return textOnly.length < 50
    }

    // A numeric viewport is the EPUB fixed-layout convention, unlike a
    // responsive viewport with width=device-width and/or an initial scale.
    private fun hasFixedViewport(html: String): Boolean = META_TAG.findAll(html).any { tag ->
        val attrs = HTML_ATTRIBUTE.findAll(tag.value).associate {
            it.groupValues[1].lowercase() to it.groupValues[3].trim()
        }
        if (!attrs["name"].equals("viewport", ignoreCase = true)) return@any false
        val content = attrs["content"].orEmpty()
        FIXED_WIDTH.containsMatchIn(content) && FIXED_HEIGHT.containsMatchIn(content)
    }

    private fun processHtml(html: String, spineItem: SpineItem, keepPageLayout: Boolean): String {
        val chapterDir = spineItem.href.substringBeforeLast('/', "")

        // The WebView loads text/html, where <a .../> opens an anchor instead
        // of closing it. EPUB XHTML uses empty anchors (e.g. code line links).
        // Preserve the target without wrapping the following text in a link.
        var processed = XHTML_TAG.replace(html) { match ->
            val tag = match.value
            if (match.groups[2]?.value.equals("a", ignoreCase = true) && tag.endsWith("/>")) {
                tag.dropLast(2) + "></a>"
            } else tag
        }

        processed = inlineCssLinks(processed, chapterDir)
        processed = inlineResources(processed, chapterDir)
        processed = convertEpubCssInHtml(processed)
        processed = ensureCharsetMeta(processed)
        if (!keepPageLayout) {
            // Prevent Chromium from widening the visible viewport to fit the
            // overflow of a long CSS-column chapter. That shrinks the usable
            // scroll range, even though the logical page counter advances.
            processed = META_TAG.replace(processed) { match ->
                val attrs = HTML_ATTRIBUTE.findAll(match.value).associate {
                    it.groupValues[1].lowercase() to it.groupValues[3].trim()
                }
                if (attrs["name"].equals("viewport", ignoreCase = true)) "" else match.value
            }
        }

        val forceHorizontal = !config.verticalWriting && !keepPageLayout
        if (forceHorizontal) {
            // Rewrite the publisher's declarations as well as supplying a
            // default: a late stylesheet cannot win against inline !important.
            processed = HorizontalWritingCss.rewriteDocument(processed)
        }
        val injectedCss = buildFontFallbackCss(keepPageLayout, forceHorizontal)
        processed = injectCssAtEndOfHead(processed, injectedCss, keepPageLayout)

        return processed
    }

    /**
     * HTML内の <style> タグやインライン style 属性に含まれる
     * -epub- プレフィックスプロパティも変換する。
     */
    private fun convertEpubCssInHtml(html: String): String {
        if (!html.contains("-epub-", ignoreCase = true)) return html
        return convertEpubCssProperties(html)
    }

    private fun buildFontFallbackCss(keepPageLayout: Boolean, forceHorizontal: Boolean): String {
        // 縦書き本文のみ writing-mode と寸法固定を注入する。
        // html の高さを固定しないとコンテンツが縦に無限スクロールし
        // ページネーション計算が壊れるため、必ず100vh/100vwで固定する。
        // 画像メインページ（表紙等）は既存レイアウトを尊重して何も注入しない。
        // 縦書き本文ページ用のCSS。transform ベースのページネーションを採用:
        //   - html: viewport固定 + overflow:hidden (クリッピング層)
        //   - body: writing-mode:vertical-rl + 自然な幅 (左に伸びる) + 安全余白
        //   - ページ送りはJS側で body.transform = translateX(N*clientW)
        // scrollLeft 方式は Chromium の vertical-rl scroll 符号変更、
        // および EPUB 独自CSSの overflow との競合で不安定のため廃止。
        // !important を付けて EPUB 側CSSに負けないようにする。
        val verticalCss = if (book.isVertical && config.verticalWriting && !keepPageLayout) """
html {
    -webkit-writing-mode: vertical-rl !important;
    writing-mode: vertical-rl !important;
    height: 100vh !important;
    width: 100vw !important;
    margin: 0 !important;
    padding: 0 !important;
    overflow: hidden !important;
}
body {
    -webkit-writing-mode: vertical-rl !important;
    writing-mode: vertical-rl !important;
    height: 100vh !important;
    margin: 0 !important;
    padding: 20px 16px !important;
    box-sizing: border-box !important;
    /* ページ送り用 transform の原点を右上に固定 (縦書きの自然な開始位置) */
    transform-origin: top right !important;
    /* body 自体はスクロールさせない (transform で動かす) */
    overflow: visible !important;
    /* widthは指定しない: コンテンツに応じて左方向に自然拡張させる */
}
img, svg, image, video {
    -webkit-writing-mode: horizontal-tb !important;
    writing-mode: horizontal-tb !important;
    max-width: 100% !important;
    max-height: 100% !important;
}
""" else ""

        val horizontalCss = if (forceHorizontal) HorizontalWritingCss.DEFAULTS else ""

        val boldCss = if (config.bold) """
body, body * {
    font-weight: 700 !important;
}
""" else ""

        return """
$verticalCss
$horizontalCss
@font-face {
    font-family: 'JpnEpubFallback';
    src: local('Noto Sans CJK JP'),
         local('Noto Sans JP'),
         local('Noto Serif CJK JP'),
         local('Noto Serif JP'),
         local('Source Han Sans'),
         local('Source Han Serif'),
         local('Hiragino Sans'),
         local('Hiragino Mincho ProN'),
         local('Yu Gothic'),
         local('Yu Mincho'),
         local('Meiryo');
    font-display: swap;
    unicode-range: U+3000-9FFF, U+F900-FAFF, U+FE30-FE4F, U+20000-2FA1F;
}
$boldCss
"""
    }

    private fun inlineCssLinks(html: String, chapterDir: String): String {
        val linkPattern = Regex(
            """<link[^>]*\brel\s*=\s*["']stylesheet["'][^>]*>""",
            RegexOption.IGNORE_CASE
        )
        return linkPattern.replace(html) { match ->
            val hrefMatch = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(match.value)
            val href = hrefMatch?.groupValues?.get(1)
            if (href != null) {
                val cssPath = resolveRelativePath(chapterDir, href)
                val cssData = book.resources[cssPath]
                if (cssData != null) {
                    val cssText = EpubParser.decodeWithDetection(cssData)
                    val cssDir = cssPath.substringBeforeLast('/', "")
                    var processedCss = inlineCssUrls(cssText, cssDir)
                    processedCss = convertEpubCssProperties(processedCss)
                    "<style>\n$processedCss\n</style>"
                } else {
                    match.value
                }
            } else {
                match.value
            }
        }
    }

    /**
     * EPUB3標準の -epub- プレフィックスCSSプロパティを
     * WebViewが認識する標準CSSに変換する。
     * 元のプロパティは残し、標準プロパティを追加する形にする。
     */
    private fun convertEpubCssProperties(css: String): String {
        var result = css
        result = result.replace(
            Regex("""-epub-writing-mode\s*:\s*([^;}\s]+)"""),
            "-epub-writing-mode: $1; writing-mode: $1"
        )
        result = result.replace(
            Regex("""-epub-text-orientation\s*:\s*([^;}\s]+)"""),
            "-epub-text-orientation: $1; text-orientation: $1"
        )
        result = result.replace(
            Regex("""-epub-text-combine\s*:\s*([^;}\s]+)"""),
            "-epub-text-combine: $1; -webkit-text-combine: $1"
        )
        return result
    }

    private fun inlineCssUrls(css: String, cssDir: String): String {
        return css.replace(Regex("""url\s*\(\s*["']?([^"')]+)["']?\s*\)""")) { match ->
            val url = match.groupValues[1]
            if (url.startsWith("data:") || url.startsWith("http")) {
                match.value
            } else {
                val resourcePath = resolveRelativePath(cssDir, url)
                val resourceData = book.resources[resourcePath]
                if (resourceData != null) {
                    val mimeType = guessMimeType(resourcePath)
                    val base64 = Base64.encodeToString(resourceData, Base64.NO_WRAP)
                    "url(data:$mimeType;base64,$base64)"
                } else {
                    match.value
                }
            }
        }
    }

    private fun inlineResources(html: String, chapterDir: String): String {
        return html.replace(Regex("""(src)\s*=\s*["']([^"']+)["']""")) { match ->
            val attr = match.groupValues[1]
            val url = match.groupValues[2]

            if (url.startsWith("data:") || url.startsWith("http") || url.startsWith("#")) {
                match.value
            } else {
                val resourcePath = resolveRelativePath(chapterDir, url)
                val resourceData = book.resources[resourcePath]
                if (resourceData != null && isEmbeddable(resourcePath)) {
                    val mimeType = guessMimeType(resourcePath)
                    val base64 = Base64.encodeToString(resourceData, Base64.NO_WRAP)
                    """$attr="data:$mimeType;base64,$base64""""
                } else {
                    match.value
                }
            }
        }
    }

    private fun injectCssAtEndOfHead(html: String, css: String, keepPageLayout: Boolean): String {
        val fixed = if (keepPageLayout) " data-fixed-page=\"true\"" else ""
        val viewport = if (keepPageLayout) "" else
            """<meta name="viewport" content="width=device-width, initial-scale=1, minimum-scale=1, maximum-scale=1">""" + "\n"
        val styleTag = viewport + "<style id=\"jpnepub-font-fallback\"$fixed>\n$css\n</style>"
            .let { fallback ->
                if (keepPageLayout) fallback
                else fallback + "\n<style id=\"jpnepub-reader-theme\">\n${themeCss(config)}\n</style>"
            }
        return when {
            html.contains("</head>", ignoreCase = true) ->
                html.replaceFirst("</head>", "$styleTag\n</head>", ignoreCase = true)
            html.contains("<body", ignoreCase = true) ->
                html.replaceFirst(Regex("<body", RegexOption.IGNORE_CASE), "$styleTag\n<body")
            else -> "$styleTag\n$html"
        }
    }

    private fun ensureCharsetMeta(html: String): String {
        if (html.contains("charset", ignoreCase = true)) return html

        val meta = """<meta charset="UTF-8">"""
        return when {
            html.contains("<head>", ignoreCase = true) ->
                html.replaceFirst("<head>", "<head>\n$meta", ignoreCase = true)
            html.contains("<head ", ignoreCase = true) -> {
                val headMatch = Regex("<head([^>]*)>", RegexOption.IGNORE_CASE).find(html)
                if (headMatch != null) {
                    html.substring(0, headMatch.range.last + 1) + "\n$meta" +
                        html.substring(headMatch.range.last + 1)
                } else html
            }
            else -> "$meta\n$html"
        }
    }

    private fun resolveRelativePath(base: String, relative: String): String {
        if (relative.startsWith("/")) return relative.removePrefix("/")
        val parts = if (base.isEmpty()) mutableListOf() else base.split("/").toMutableList()
        for (segment in relative.split("/")) {
            when (segment) {
                "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
        }
        return parts.joinToString("/")
    }

    private fun isEmbeddable(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "png", "gif", "svg", "webp", "bmp",
            "otf", "ttf", "woff", "woff2")
    }

    private fun guessMimeType(path: String): String {
        val ext = path.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            "css" -> "text/css"
            "otf" -> "font/otf"
            "ttf" -> "font/ttf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "xhtml", "html", "htm" -> "application/xhtml+xml"
            else -> "application/octet-stream"
        }
    }

    companion object {
        internal fun themeCss(config: ReaderConfig): String {
            val dark = config.darkMode
            val foreground = config.textColor.takeIf { CSS_COLOR.matches(it) } ?: if (dark) "#E0E0E0" else "#1A1A1A"
            val background = config.backgroundColor.takeIf { CSS_COLOR.matches(it) } ?: if (dark) "#1E1E1E" else "#F5F0E8"
            if (!dark) return "html, body { color: $foreground; background-color: $background; --jpnepub-spine-shadow: rgba(56,41,29,.19); }"
            // Dark text theme, not a bitmap filter: photographs, covers and
            // embedded SVG retain their colors.
            return """
html, body {
        color-scheme: dark;
        --jpnepub-spine-shadow: rgba(0,0,0,.38);
        color: $foreground !important;
        background-color: $background !important;
}
body :where(:not(svg, svg *, img, video, canvas, iframe)) {
        color: inherit !important;
        background-color: transparent !important;
}
body a[href] { color: #A8C7FA !important; }
"""
        }

        // Skip markup-looking text inside comments, CDATA, raw-text elements
        // and quoted attributes. Only the matched start tag may be rewritten.
        private val XHTML_TAG = Regex(
            """<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?\]\]>|<(script|style|textarea|title)(?=[\s>])(?:"[^"]*"|'[^']*'|[^<>"']++)*>[\s\S]*?</\1\s*>|<([a-z][\w:.-]*)(?=[\s/>])(?:"[^"]*"|'[^']*'|[^<>"']++)*>""",
            RegexOption.IGNORE_CASE,
        )
        private val CSS_COLOR = Regex("#[0-9a-fA-F]{6}")
        private val META_TAG = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val HTML_ATTRIBUTE = Regex("""([\w:-]+)\s*=\s*(["'])(.*?)\2""")
        private val FIXED_WIDTH = Regex("""(?:^|[,;\s])width\s*=\s*[1-9]\d*(?:\.\d+)?(?=[,;\s]|$)""", RegexOption.IGNORE_CASE)
        private val FIXED_HEIGHT = Regex("""(?:^|[,;\s])height\s*=\s*[1-9]\d*(?:\.\d+)?(?=[,;\s]|$)""", RegexOption.IGNORE_CASE)
    }

}

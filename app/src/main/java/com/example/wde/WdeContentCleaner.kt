package com.example.wde

import com.example.pipeline.AdCleaner
import com.example.pipeline.UnicodeSanitizer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.text.Normalizer

/**
 * Kết quả sau khi lọc sạch DOM và nội dung văn bản của một chương truyện từ trang web.
 */
data class CleanedWebChapter(
    val title: String,
    val paragraphs: List<String>,
    val removedJunkCount: Int
)

/**
 * Bộ lọc làm sạch chuyên sâu cho nội dung quét từ Web truyện (100% Offline):
 * - Loại bỏ triệt để thẻ rác DOM: script, style, iframe, quảng cáo, bình luận, menu điều hướng, thống kê.
 * - Loại bỏ mọi đường dẫn URL (http/https/www), tên miền chèn ngầm, tên miền đánh dấu dấu cách/ký tự lạ.
 * - Loại bỏ các dòng quảng cáo xen giữa bài, lời kêu gọi like/share/donate, thông số lượt xem/ngày đăng/số chữ.
 * - Loại bỏ ký hiệu đặc biệt rác dư thừa, ký tự vô hình (zero-width) và dòng tiêu đề lặp thừa.
 * - Chỉ giữ lại tiêu đề chương chuẩn và các đoạn nội dung truyện sạch sẽ.
 */
object WdeContentCleaner {

    private val urlRegex = Regex(
        """(?i)(?:https?://|ftp://|www\.)[^\s<>\]\)"']+"""
    )

    // Bare domains commonly injected as watermarks/ads in web novels (e.g., truyenfull.vn, metruyencv.com, xyz.net)
    private val bareDomainRegex = Regex(
        """(?i)\b(?:[a-z0-9](?:[a-z0-9\-]{0,36}[a-z0-9])?\.)+(?:vn|com|net|org|info|me|io|cc|tv|xyz|top|site|club|online|pro|vip|app|mobi|co|us|uk|com\.vn|net\.vn|edu\.vn)(?:/[^\s<>\]\)"']*)?\b"""
    )

    // Obfuscated spaced domains like "t r u y e n f u l l . v n" or "truyen . full . com"
    private val obfuscatedDomainRegex = Regex(
        """(?i)(?:[a-z]\s+){4,}[a-z]\s*\.\s*(?:v\s*n|c\s*o\s*m|n\s*e\s*t|o\s*r\s*g)"""
    )

    // Watermark/site-name brackets or parenthetical ads inside paragraphs
    private val bracketedJunkRegex = Regex(
        """(?i)[\[\(【（]\s*(?:nguồn|source|đọc\s+tại|đọc\s+full|truyện\s+full|truyenfull|metruyencv|tangthuvien|sstruyen|truyenyy|truyencv|wikidich|sangtacviet|dtruyen|webtruyen|truyenvn|wattpad|bạch\s+ngọc\s+sách|bachngocsach|chương\s+mới\s+nhất)[^\]\)】）]{0,120}[\]\)】）]"""
    )

    // Navigation / UI / Comment / Stats pure junk lines
    private val webNoiseLinePatterns: List<Regex> = listOf(
        Regex("""^(?:chương\s+(?:trước|sau|tiếp|kế(?:\s+tiếp)?)|prev(?:ious)?|next(?:\s+chapter)?|mục\s+lục|danh\s+sách\s+chương|trở\s+về|quay\s+lại|lên\s+đầu\s+trang|báo\s+lỗi(?:\s+chương)?|bình\s+luận|comment|đánh\s+giá|chia\s+sẻ|theo\s+dõi|yêu\s+thích|đề\s+cử|tặng\s+quà|nạp\s+(?:xu|kẹo|hoa)|mở\s+khóa\s+chương|đăng\s+nhập|đăng\s+ký|cài\s+đặt|cỡ\s+chữ|màu\s+nền|font\s+chữ|tắt\s+quảng\s+cáo|bỏ\s+qua\s+quảng\s+cáo|quảng\s+cáo|sponsored|advertisement)[\s:•·|\-–—!?.<>«»→←]*$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:lượt\s+xem|views?|lượt\s+đọc|số\s+(?:chữ|từ)|tác\s+giả|người\s+đăng|dịch\s+giả|converter|editor|nhóm\s+dịch|nguồn|thể\s+loại|trạng\s+thái|cập\s+nhật|ngày\s+đăng|thời\s+gian|id|mã\s+chương|đánh\s+giá)\s*[:：].{0,100}$""", RegexOption.IGNORE_CASE),
        // Pure statistics / date / counter lines like "12,345 lượt xem • 23 bình luận" or "2025-05-12 14:30:00"
        Regex("""^[\d.,\s:/|\-–—•·]+(?:lượt\s+xem|views?|bình\s+luận|comments?|chữ|từ|words?|likes?|votes?|phút\s+trước|giờ\s+trước|ngày\s+trước|tháng\s+trước)?[\d.,\s:/|\-–—•·]*$""", RegexOption.IGNORE_CASE),
        // Pure numeric codes / hashtag / symbol clutter
        Regex("""^(?:#[\p{L}\d_\-]+\s*)+$"""),
        Regex("""^[\d\s\-_./:|•·,()\[\]{}#@!$%^&*+=~`<>?\\]+$"""),
        // Common Vietnamese web-novel promo sentences
        Regex(""".*(?:đọc\s+truyện\s+(?:chữ|full|online|miễn\s+phí|nhanh\s+nhất|mới\s+nhất|hay\s+nhất)|truy\s+cập\s+ngay|nhấn\s+vào\s+quảng\s+cáo|tải\s+app\s+đọc\s+truyện|theo\s+dõi\s+(?:kênh|page|nhóm|zalo|telegram)|vào\s+nhóm\s+zalo|bạn\s+đang\s+đọc\s+(?:truyện|bản\s+dịch)\s+tại|truyện\s+được\s+(?:đăng|cập\s+nhật|sưu\s+tầm)\s+(?:tại|bởi|trên)|copy\s+từ|ăn\s+cắp\s+truyện|website\s+chính\s+chủ|trang\s+web\s+chính\s+thức|hãy\s+bình\s+luận\s+và\s+đánh\s+giá|nếu\s+thấy\s+hay\s+hãy\s+(?:like|share|vote|chia\s+sẻ|đề\s+cử)).*""", RegexOption.IGNORE_CASE)
    )

    // Excess special symbols / decorative glyph runs inside a paragraph
    private val excessSymbolRunsRegex = Regex("""([*~=_#^•·♦◆★☆●○■□▲△❖✦✧|\\/<>]{3,}|[!?]{4,}|\.{5,})""")

    // Invisible / zero-width / private-use watermark characters
    private val invisibleJunkRegex = Regex("""[\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\u00AD\uE000-\uF8FF]""")

    // DOM selectors guaranteed to be non-story junk
    private val junkDomSelector = listOf(
        "script", "style", "noscript", "iframe", "ins", "form", "button", "input", "select", "textarea",
        "nav", "header", "footer", "aside", "svg", "canvas", "audio", "video", "object", "embed",
        "[hidden]", "[aria-hidden='true']",
        ".ads", ".ad", ".advert", ".advertisement", ".banner", ".quangcao", ".quang-cao", ".qc",
        ".comment", ".comments", "#comments", "#comment", ".fb-comments", ".disqus",
        ".chapter-nav", ".chap-nav", ".navigation", ".pagination", ".breadcrumb", ".breadcrumbs",
        ".share", ".social", ".rating", ".vote", ".report", ".error-report", ".author-note-ad",
        ".related", ".recommend", ".sidebar", ".menu", ".toolbar", ".popup", ".modal",
        ".watermark", ".copyright", ".notice", ".alert", ".donate", ".support"
    ).joinToString(", ")

    // Site suffix separator commonly appended to webpage <title> or headings
    private val siteTitleSuffixRegex = Regex(
        """\s*(?:\||—|–|\s-\s)\s*(?:truyenfull|metruyencv|tangthuvien|sstruyen|truyenyy|dtruyen|webtruyen|wikidich|sangtacviet|wattpad|truyenvn|truyencv|truyện\s+full|đọc\s+truyện|chương\s+mới).*$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Làm sạch tiêu đề sách thu được từ thẻ meta / breadcrumb / document.title.
     */
    fun cleanBookTitle(rawTitle: String, fallbackHost: String): String {
        var s = sanitizeTextBasic(rawTitle)
        s = urlRegex.replace(s, "")
        s = bareDomainRegex.replace(s, "")
        s = siteTitleSuffixRegex.replace(s, "")
        // Strip trailing "- Chương 1..." if title came from a chapter page title
        s = s.replace(Regex("""\s*[-–—|:]\s*(?:chương|hồi|quyển|tập|chapter|chap)\s*\d+.*$""", RegexOption.IGNORE_CASE), "")
        s = s.trim(' ', '-', '–', '—', '|', ':', '•', '·', '«', '»', '[', ']')
        return s.ifBlank {
            val cleanHost = fallbackHost.removePrefix("www.").substringBefore('.').replaceFirstChar { it.uppercase() }
            if (cleanHost.isNotBlank()) "Truyện từ $cleanHost" else "Truyện Web EPUB"
        }
    }

    /**
     * Làm sạch tiêu đề chương.
     */
    fun cleanChapterTitle(rawTitle: String, fallbackIndex: Int): String {
        var s = sanitizeTextBasic(rawTitle)
        s = urlRegex.replace(s, "")
        s = bareDomainRegex.replace(s, "")
        s = siteTitleSuffixRegex.replace(s, "")
        s = excessSymbolRunsRegex.replace(s, " ")
        s = s.replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '–', '—', '|', '•', '·', '*', '=', '~', '#')
        return if (s.length in 2..160) s else "Chương $fallbackIndex"
    }

    /**
     * Làm sạch toàn bộ HTML hoặc danh sách đoạn thô của một chương truyện trích xuất từ DOM.
     */
    fun cleanExtractedChapter(
        rawChapterTitle: String,
        rawContentHtml: String,
        rawFallbackParagraphs: List<String>,
        chapterIndex: Int
    ): CleanedWebChapter {
        var removedCount = 0
        val cleanTitle = cleanChapterTitle(rawChapterTitle, chapterIndex)

        val candidateParagraphs: List<String> = if (rawContentHtml.isNotBlank()) {
            val doc: Document = Jsoup.parseBodyFragment(rawContentHtml)
            doc.select(junkDomSelector).forEach {
                it.remove()
                removedCount++
            }
            // Also run existing AdCleaner on the DOM fragment
            removedCount += AdCleaner.cleanDocument(doc).removedCount

            // Remove anchor-only spam blocks (link density > 85% and short text)
            doc.body().select("div, p, li, span").toList().forEach { el ->
                if (el.parent() != null && isMostlyLinks(el)) {
                    el.remove()
                    removedCount++
                }
            }

            extractParagraphsFromElement(doc.body())
        } else {
            rawFallbackParagraphs
        }

        val cleanedParagraphs = mutableListOf<String>()
        val normalizedTitleKey = normalizeForCompare(cleanTitle)

        for ((idx, rawPara) in candidateParagraphs.withIndex()) {
            val cleaned = cleanSingleParagraph(rawPara)
            if (cleaned == null) {
                removedCount++
                continue
            }
            // Skip duplicate chapter title repeated as first 1-2 lines in body
            if (idx <= 1 && cleanedParagraphs.isEmpty()) {
                val paraKey = normalizeForCompare(cleaned)
                if (paraKey == normalizedTitleKey ||
                    (normalizedTitleKey.length >= 6 && paraKey.length <= normalizedTitleKey.length + 12 && paraKey.contains(normalizedTitleKey))
                ) {
                    removedCount++
                    continue
                }
            }
            // Skip consecutive identical duplicate paragraphs
            if (cleanedParagraphs.lastOrNull() == cleaned) {
                removedCount++
                continue
            }
            cleanedParagraphs.add(cleaned)
        }

        return CleanedWebChapter(
            title = cleanTitle,
            paragraphs = cleanedParagraphs,
            removedJunkCount = removedCount
        )
    }

    /**
     * Làm sạch từng đoạn văn bản đơn lẻ; trả về null nếu toàn bộ đoạn là rác/quảng cáo/thống kê.
     */
    fun cleanSingleParagraph(raw: String): String? {
        var text = sanitizeTextBasic(raw)
        if (text.isBlank()) return null

        // Early check for pure decorative / spam lines
        if (AdCleaner.isDecorativeSeparatorLine(text) || AdCleaner.isPureSpamParagraph(text)) {
            return null
        }
        if (webNoiseLinePatterns.any { it.matches(text) }) {
            return null
        }

        // Strip inline spam, URLs, domains, obfuscated domains, bracketed watermarks
        text = AdCleaner.cleanPlainText(text).first
        if (text.isBlank()) return null
        text = bracketedJunkRegex.replace(text, " ")
        text = urlRegex.replace(text, " ")
        text = obfuscatedDomainRegex.replace(text, " ")
        text = bareDomainRegex.replace(text, " ")
        text = excessSymbolRunsRegex.replace(text, " ")

        // Strip stray leading/trailing ornamental brackets or bullet clutter left after URL removal
        text = text.replace(Regex("""\s+"""), " ")
            .trim()
            .trimStart('*', '=', '~', '#', '|', '•', '·', '>', '<')
            .trimEnd('*', '=', '~', '#', '|', '•', '·')
            .trim()

        if (text.isBlank()) return null

        // Must contain at least 2 real letters (Vietnamese/Latin/Unicode) — drops stray numbers/symbols
        val letterCount = text.count { it.isLetter() }
        if (letterCount < 2) return null

        // Drop lines where > 45% of non-space characters are non-letter symbols/digits (stats/code junk)
        val nonSpaceCount = text.count { !it.isWhitespace() }.coerceAtLeast(1)
        val symbolOrDigitCount = text.count { !it.isLetter() && !it.isWhitespace() && it !in ".,;:!?\"'“”‘’()-–—…" }
        if (nonSpaceCount >= 6 && symbolOrDigitCount.toFloat() / nonSpaceCount > 0.45f) {
            return null
        }

        // Re-check noise patterns after stripping inline URLs/symbols
        if (AdCleaner.isPureSpamParagraph(text) || webNoiseLinePatterns.any { it.matches(text) }) {
            return null
        }

        return text
    }

    private fun sanitizeTextBasic(input: String): String {
        val nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
        val xmlSafe = UnicodeSanitizer.stripIllegalXmlChars(nfc)
        return invisibleJunkRegex.replace(xmlSafe, "")
            .replace('\u00A0', ' ')
            .replace('\t', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun isMostlyLinks(el: Element): Boolean {
        val text = el.text().trim()
        if (text.isEmpty() || text.length > 220) return false
        val links = el.select("a")
        if (links.isEmpty()) return false
        val linkTextLen = links.sumOf { it.text().trim().length }
        return linkTextLen.toFloat() / text.length >= 0.85f
    }

    private fun extractParagraphsFromElement(root: Element): List<String> {
        val result = mutableListOf<String>()
        val buffer = StringBuilder()

        fun flushBuffer() {
            val s = buffer.toString().trim()
            if (s.isNotEmpty()) {
                s.split('\n').forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) result.add(trimmed)
                }
            }
            buffer.setLength(0)
        }

        fun walk(node: Node) {
            when (node) {
                is TextNode -> {
                    buffer.append(node.text())
                }
                is Element -> {
                    val tag = node.tagName().lowercase()
                    when (tag) {
                        "br" -> flushBuffer()
                        "p", "div", "section", "article", "blockquote", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "hr" -> {
                            flushBuffer()
                            for (child in node.childNodes()) {
                                walk(child)
                            }
                            flushBuffer()
                        }
                        else -> {
                            for (child in node.childNodes()) {
                                walk(child)
                            }
                        }
                    }
                }
            }
        }

        walk(root)
        flushBuffer()
        return result
    }

    private fun normalizeForCompare(text: String): String {
        return text.lowercase()
            .replace(Regex("""[^\p{L}\d]+"""), " ")
            .trim()
    }
}

package com.example.pipeline

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.text.Normalizer

/**
 * Step 1 — Root-Cause EPUB XHTML/HTML Text Extractor & Inline-Markup Preserver.
 *
 * Prevents fake intra-word spaces when reading `.xhtml` / `.html` files in EPUBs:
 * 1. NEVER inserts spaces between text nodes separated by inline tags
 *    (`<span>`, `<a>`, `<b>`, `<i>`, `<em>`, `<strong>`, `<font>`, `<u>`, etc.) —
 *    concatenates inline child text directly with zero separator.
 * 2. Emits space/newline boundaries ONLY at block-level tags
 *    (`<p>`, `<div>`, `<br>`, `<li>`, `<h1>`-`<h6>`, `<blockquote>`, table rows/cells).
 * 3. Normalizes Unicode immediately to NFC (`Normalizer.Form.NFC`).
 * 4. Strips invisible intra-word characters: `\u00AD`, `\u200B`, `\u200C`, `\u200D`, `\uFEFF` (plus `\u2060`).
 * 5. Collapses consecutive whitespace into a single ASCII space.
 * 6. Supports updating text in-place while preserving existing inline HTML tags & CSS attributes.
 */
object EpubXhtmlTextExtractor {

    val INLINE_TAGS: Set<String> = setOf(
        "span", "a", "b", "i", "em", "strong", "font",
        "u", "s", "strike", "sub", "sup", "small", "big",
        "abbr", "cite", "code", "mark", "q", "ruby", "rb", "rt",
        "rp", "ins", "del", "bdi", "bdo", "kbd", "samp", "var", "time", "tt"
    )

    val BLOCK_TAGS: Set<String> = setOf(
        "p", "div", "br", "li", "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "ul", "ol", "tr", "td", "th", "dt", "dd",
        "section", "article", "header", "footer", "aside", "nav", "hr", "pre"
    )

    private val multiSpaceRegex = Regex(""" {2,}""")
    private val multiNewlineRegex = Regex("""\n{2,}""")

    /**
     * Strips invisible intra-word characters (`\u00AD`, `\u200B`, `\u200C`, `\u200D`, `\uFEFF`, `\u2060`),
     * normalizes Unicode to NFC, converts exotic whitespace to ASCII spaces, and collapses repeated spaces.
     */
    fun normalizeExtractedString(raw: String, preserveNewlines: Boolean = false): String {
        if (raw.isEmpty()) return ""

        val cleaned = StringBuilder(raw.length)
        for (i in raw.indices) {
            val ch = raw[i]
            when (ch) {
                '\u00AD', '\u200B', '\u200C', '\u200D', '\uFEFF', '\u2060' -> {
                    // Strip hidden intra-word characters completely without inserting a space
                }
                '\r' -> {
                    // Ignore CR; LF handles line breaks
                }
                '\n' -> {
                    cleaned.append(if (preserveNewlines) '\n' else ' ')
                }
                '\t', '\u00A0', '\u1680',
                '\u2000', '\u2001', '\u2002', '\u2003', '\u2004',
                '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200A',
                '\u202F', '\u205F', '\u3000' -> {
                    cleaned.append(' ')
                }
                else -> cleaned.append(ch)
            }
        }

        val stripped = cleaned.toString()
        val nfc = if (Normalizer.isNormalized(stripped, Normalizer.Form.NFC)) {
            stripped
        } else {
            Normalizer.normalize(stripped, Normalizer.Form.NFC)
        }

        return if (preserveNewlines) {
            nfc.split('\n')
                .joinToString("\n") { line -> multiSpaceRegex.replace(line, " ").trim() }
                .replace(multiNewlineRegex, "\n")
                .trim()
        } else {
            multiSpaceRegex.replace(nfc, " ").trim()
        }
    }

    /**
     * Extracts clean text from a single XHTML element (e.g., `<p>`, `<h2>`, `<li>`, `<div>`)
     * by directly concatenating inline tags without adding spaces, while honoring block boundaries.
     */
    fun extractElementText(element: Element): String {
        val sb = StringBuilder(128)
        appendNodeText(element, sb, isRoot = true)
        return normalizeExtractedString(sb.toString(), preserveNewlines = false)
    }

    /**
     * Extracts full structured text from a document/container with newlines strictly at block boundaries.
     */
    fun extractStructuredText(root: Element): String {
        val sb = StringBuilder(512)
        appendNodeText(root, sb, isRoot = true)
        return normalizeExtractedString(sb.toString(), preserveNewlines = true)
    }

    /**
     * Extracts readable paragraphs from an XHTML [Document] without splitting words across inline tags.
     */
    fun extractParagraphs(doc: Document): List<String> {
        val body = doc.body()
        val candidates = body.select("h1, h2, h3, h4, h5, h6, p, blockquote, li, div")
        val paragraphs = mutableListOf<String>()
        val nestedBlockSelector = "p, h1, h2, h3, h4, h5, h6, div, blockquote, li, ul, ol, table"

        for (el in candidates) {
            val tag = el.normalName()
            // Skip container divs/blockquotes/lis that wrap inner block tags so we never duplicate text
            if (tag in setOf("div", "blockquote", "li") && el.select(nestedBlockSelector).any { it !== el }) {
                continue
            }
            val text = extractElementText(el)
            if (text.isNotEmpty()) {
                paragraphs.add(text)
            }
        }

        if (paragraphs.isEmpty()) {
            val structured = extractStructuredText(body)
            if (structured.isNotEmpty()) {
                structured.split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { paragraphs.add(it) }
            }
        }
        return paragraphs
    }

    /**
     * Updates the text of an XHTML [element] while preserving existing inline HTML tags
     * (`<span>`, `<a>`, `<b>`, `<i>`, `<em>`, `<strong>`, `<font>`) and their CSS classes/styles
     * whenever the edit only changes whitespace / invisible characters / Unicode normalization.
     *
     * Falls back to `element.text(updatedText)` if the non-whitespace character sequence changed
     * (e.g., manual spelling edit or word replacement).
     */
    fun applyTextPreservingInlineHtml(element: Element, updatedText: String) {
        val normalizedTarget = normalizeExtractedString(updatedText, preserveNewlines = false)
        if (element.childrenSize() == 0) {
            element.text(normalizedTarget)
            return
        }

        // Only preserve inline-only trees (don't touch nested block or img trees)
        val hasNonInlineChild = element.allElements.any { child ->
            child !== element && child.normalName() !in INLINE_TAGS
        }
        if (hasNonInlineChild) {
            // Preserve non-inline elements like <img> by avoiding destructive overwrite if present
            if (element.select("img, svg").isNotEmpty()) return
            element.text(normalizedTarget)
            return
        }

        val textNodes = collectTextNodesInOrder(element)
        if (textNodes.isEmpty()) {
            element.text(normalizedTarget)
            return
        }

        // Verify non-whitespace NFC character stream matches exactly so we can redistribute spaces safely
        val origNonWsCounts = IntArray(textNodes.size)
        val origStrippedBuilder = StringBuilder(normalizedTarget.length)
        for (i in textNodes.indices) {
            val cleanNode = stripInvisibleAndNfc(textNodes[i].wholeText)
            var nonWs = 0
            for (ch in cleanNode) {
                if (!ch.isWhitespace()) {
                    origStrippedBuilder.append(ch)
                    nonWs++
                }
            }
            origNonWsCounts[i] = nonWs
        }

        val targetStrippedBuilder = StringBuilder(normalizedTarget.length)
        for (ch in normalizedTarget) {
            if (!ch.isWhitespace()) {
                targetStrippedBuilder.append(ch)
            }
        }

        if (origStrippedBuilder.toString() != targetStrippedBuilder.toString()) {
            // Non-whitespace characters changed (e.g. manual typo edit) -> replace element text cleanly
            element.text(normalizedTarget)
            return
        }

        // Redistribute `normalizedTarget` across existing TextNodes matching each node's non-whitespace slice
        val lastNonEmptyIdx = origNonWsCounts.indexOfLast { it > 0 }
        var cursor = 0
        val targetLen = normalizedTarget.length

        for (i in textNodes.indices) {
            val need = origNonWsCounts[i]
            if (need == 0) {
                // Pure-whitespace node between inline tags: keep single space ONLY if cursor currently sits on a space
                if (cursor < targetLen && normalizedTarget[cursor] == ' ') {
                    textNodes[i].text(" ")
                    cursor++
                } else {
                    textNodes[i].text("")
                }
                continue
            }

            val start = cursor
            var seen = 0
            while (cursor < targetLen && seen < need) {
                if (!normalizedTarget[cursor].isWhitespace()) {
                    seen++
                }
                cursor++
            }

            // If this is the last text node with content, consume any remaining tail;
            // otherwise if original node ended with whitespace and target has a space here, attach it cleanly
            if (i == lastNonEmptyIdx) {
                cursor = targetLen
            } else if (cursor < targetLen && normalizedTarget[cursor] == ' ') {
                val origNodeClean = stripInvisibleAndNfc(textNodes[i].wholeText)
                val nextNodeHasCount = (i + 1 < textNodes.size && origNonWsCounts[i + 1] > 0)
                if (origNodeClean.lastOrNull()?.isWhitespace() == true && nextNodeHasCount) {
                    cursor++
                }
            }

            textNodes[i].text(normalizedTarget.substring(start, cursor))
        }
    }

    private fun appendNodeText(node: Node, sb: StringBuilder, isRoot: Boolean) {
        when (node) {
            is TextNode -> {
                // Direct concatenation — NEVER inject synthetic spaces between inline text nodes!
                sb.append(node.wholeText)
            }
            is Element -> {
                val tag = node.normalName()
                if (tag == "script" || tag == "style") return
                if (tag == "br") {
                    if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
                        sb.append('\n')
                    }
                    return
                }

                val isBlockBoundary = !isRoot && tag in BLOCK_TAGS
                if (isBlockBoundary && sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
                    sb.append('\n')
                }

                for (child in node.childNodes()) {
                    appendNodeText(child, sb, isRoot = false)
                }

                if (isBlockBoundary && sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
                    sb.append('\n')
                }
            }
        }
    }

    private fun collectTextNodesInOrder(root: Node): List<TextNode> {
        val result = ArrayList<TextNode>(8)
        fun walk(node: Node) {
            if (node is TextNode) {
                result.add(node)
            } else {
                for (child in node.childNodes()) {
                    walk(child)
                }
            }
        }
        walk(root)
        return result
    }

    private fun stripInvisibleAndNfc(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\u00AD', '\u200B', '\u200C', '\u200D', '\uFEFF', '\u2060' -> Unit
                '\u00A0', '\t', '\r', '\n' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        val s = sb.toString()
        return if (Normalizer.isNormalized(s, Normalizer.Form.NFC)) {
            s
        } else {
            Normalizer.normalize(s, Normalizer.Form.NFC)
        }
    }
}

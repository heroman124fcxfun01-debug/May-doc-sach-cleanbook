package com.example.wde

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Đóng gói danh sách các chương truyện đã quét sạch thành tệp EPUB chuẩn (EPUB 2/3 hybrid)
 * kèm Mục lục đầy đủ (toc.ncx + nav.xhtml), CSS trình bày sách in và siêu dữ liệu UTF-8.
 */
object WdeEpubBuilder {

    fun buildEpub(
        outputFile: File,
        bookTitle: String,
        author: String,
        chapters: List<WdeScrapedChapter>
    ): File {
        require(chapters.isNotEmpty()) { "Không có chương nào để đóng gói thành EPUB." }
        outputFile.parentFile?.mkdirs()

        val safeTitle = bookTitle.trim().ifBlank { "Truyện Web EPUB" }
        val safeAuthor = author.trim().ifBlank { "Sưu tầm Web" }
        val bookUuid = "urn:uuid:${UUID.randomUUID()}"
        val isoTimestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile))).use { zos ->
            // 1. mimetype MUST be the very first entry, stored UNCOMPRESSED (EPUB OCF spec)
            writeStoredEntry(zos, "mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII))

            // 2. META-INF/container.xml
            writeDeflatedText(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""
            )

            // 3. OEBPS/style.css
            writeDeflatedText(
                zos,
                "OEBPS/style.css",
                """body {
  font-family: serif;
  line-height: 1.65;
  margin: 1em;
}
h1.chapter-heading {
  font-size: 1.35em;
  font-weight: bold;
  text-align: center;
  margin: 1.2em 0 1em 0;
}
p {
  text-indent: 1.2em;
  margin: 0 0 0.7em 0;
  text-align: justify;
}
"""
            )

            // 4. Individual chapter XHTML files in exact scraped order
            val chapterItems = chapters.mapIndexed { idx, chap ->
                val num = idx + 1
                val id = "chap_%04d".format(num)
                val href = "chap_%04d.xhtml".format(num)
                val title = chap.title.trim().ifBlank { "Chương $num" }
                val xhtml = buildChapterXhtml(title = title, paragraphs = chap.paragraphs)
                writeDeflatedText(zos, "OEBPS/$href", xhtml)
                Triple(id, href, title)
            }

            // 5. OEBPS/nav.xhtml (EPUB 3 Table of Contents)
            writeDeflatedText(
                zos,
                "OEBPS/nav.xhtml",
                buildNavXhtml(safeTitle, chapterItems)
            )

            // 6. OEBPS/toc.ncx (EPUB 2 backwards-compatible TOC)
            writeDeflatedText(
                zos,
                "OEBPS/toc.ncx",
                buildTocNcx(bookUuid, safeTitle, chapterItems)
            )

            // 7. OEBPS/content.opf (Package Manifest & Spine)
            writeDeflatedText(
                zos,
                "OEBPS/content.opf",
                buildContentOpf(
                    bookUuid = bookUuid,
                    title = safeTitle,
                    author = safeAuthor,
                    modifiedIso = isoTimestamp,
                    chapterItems = chapterItems
                )
            )
        }

        return outputFile
    }

    private fun buildChapterXhtml(title: String, paragraphs: List<String>): String {
        val sb = StringBuilder(2048)
        sb.append(
            """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="vi" lang="vi">
<head>
  <meta charset="utf-8"/>
  <title>${escapeXml(title)}</title>
  <link rel="stylesheet" type="text/css" href="style.css"/>
</head>
<body>
  <h1 class="chapter-heading">${escapeXml(title)}</h1>
"""
        )
        for (para in paragraphs) {
            if (para.isNotBlank()) {
                sb.append("  <p>").append(escapeXml(para)).append("</p>\n")
            }
        }
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    private fun buildNavXhtml(
        bookTitle: String,
        chapterItems: List<Triple<String, String, String>>
    ): String {
        val sb = StringBuilder(1024)
        sb.append(
            """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="vi" lang="vi">
<head>
  <meta charset="utf-8"/>
  <title>Mục lục - ${escapeXml(bookTitle)}</title>
</head>
<body>
  <nav epub:type="toc" id="toc">
    <h1>Mục lục</h1>
    <ol>
"""
        )
        for ((_, href, title) in chapterItems) {
            sb.append("      <li><a href=\"").append(href).append("\">")
                .append(escapeXml(title)).append("</a></li>\n")
        }
        sb.append(
            """    </ol>
  </nav>
</body>
</html>
"""
        )
        return sb.toString()
    }

    private fun buildTocNcx(
        bookUuid: String,
        bookTitle: String,
        chapterItems: List<Triple<String, String, String>>
    ): String {
        val sb = StringBuilder(1024)
        sb.append(
            """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head>
    <meta name="dtb:uid" content="${escapeXml(bookUuid)}"/>
    <meta name="dtb:depth" content="1"/>
    <meta name="dtb:totalPageCount" content="0"/>
    <meta name="dtb:maxPageNumber" content="0"/>
  </head>
  <docTitle><text>${escapeXml(bookTitle)}</text></docTitle>
  <navMap>
"""
        )
        chapterItems.forEachIndexed { idx, (id, href, title) ->
            val order = idx + 1
            sb.append(
                """    <navPoint id="navPoint-$order" playOrder="$order">
      <navLabel><text>${escapeXml(title)}</text></navLabel>
      <content src="$href"/>
    </navPoint>
"""
            )
        }
        sb.append("  </navMap>\n</ncx>\n")
        return sb.toString()
    }

    private fun buildContentOpf(
        bookUuid: String,
        title: String,
        author: String,
        modifiedIso: String,
        chapterItems: List<Triple<String, String, String>>
    ): String {
        val manifest = StringBuilder(1024)
        val spine = StringBuilder(512)
        for ((id, href, _) in chapterItems) {
            manifest.append("    <item id=\"$id\" href=\"$href\" media-type=\"application/xhtml+xml\"/>\n")
            spine.append("    <itemref idref=\"$id\"/>\n")
        }
        return """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="BookId">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="BookId">${escapeXml(bookUuid)}</dc:identifier>
    <dc:title>${escapeXml(title)}</dc:title>
    <dc:creator>${escapeXml(author)}</dc:creator>
    <dc:language>vi</dc:language>
    <meta property="dcterms:modified">$modifiedIso</meta>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="css" href="style.css" media-type="text/css"/>
$manifest  </manifest>
  <spine toc="ncx">
$spine  </spine>
</package>
"""
    }

    private fun writeStoredEntry(zos: ZipOutputStream, name: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun writeDeflatedText(zos: ZipOutputStream, name: String, content: String) {
        val entry = ZipEntry(name).apply { method = ZipEntry.DEFLATED }
        zos.putNextEntry(entry)
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun escapeXml(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> {
                    // Strip invalid XML 1.0 control chars
                    val code = ch.code
                    if (code == 0x9 || code == 0xA || code == 0xD || code >= 0x20) {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }
}

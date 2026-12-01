package com.example.wde

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class WdePipelineUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun contentCleaner_removesAdsUrlsDomainsStatsAndDuplicateHeadings() {
        val rawHtml = """
            <div id="chapter-c">
              <div class="ads">Bỏ qua quảng cáo</div>
              <p>Chương 1: Đêm Trăng Trên Đồi</p>
              <p>Lượt xem: 15,230 • 2025-11-01 12:30</p>
              <p>Gió thu thổi nhẹ qua hàng thông rì rào [Nguồn: truyenfull.vn] trên sườn núi.</p>
              <p>Đọc truyện nhanh nhất tại https://example-novel.vn/chuong-1 để ủng hộ nhóm dịch!</p>
              <p>***** ===== ~~~~~</p>
              <p>Ánh trăng bàng bạc rọi xuống con đường mòn dẫn về ngôi nhà gỗ cũ kỹ. t r u y e n f u l l . v n</p>
              <div class="comments"><p>Hay quá ad ơi ra chương mới đi</p></div>
              <p>Chương tiếp</p>
              <p>12345 | 678 | 90</p>
            </div>
        """.trimIndent()

        val cleaned = WdeContentCleaner.cleanExtractedChapter(
            rawChapterTitle = "Chương 1: Đêm Trăng Trên Đồi - Truyện Full",
            rawContentHtml = rawHtml,
            rawFallbackParagraphs = emptyList(),
            chapterIndex = 1
        )

        assertEquals("Chương 1: Đêm Trăng Trên Đồi", cleaned.title)
        assertEquals(2, cleaned.paragraphs.size)
        assertTrue(cleaned.paragraphs[0].contains("Gió thu thổi nhẹ qua hàng thông rì rào"))
        assertFalse(cleaned.paragraphs[0].contains("truyenfull"))
        assertTrue(cleaned.paragraphs[1].contains("Ánh trăng bàng bạc rọi xuống con đường mòn"))
        assertFalse(cleaned.paragraphs[1].contains("t r u y e n"))
    }

    @Test
    fun epubBuilder_createsValidOrderedEpubWithStoredMimetypeAndToc() {
        val outFile = File(tempFolder.root, "sample_wde.epub")
        val chapters = listOf(
            WdeScrapedChapter(
                index = 0,
                sourceUrl = "https://novel.example/c1",
                title = "Chương 1: Khởi đầu",
                paragraphs = listOf("Đoạn một của chương đầu tiên.", "Đoạn hai đầy cảm xúc.")
            ),
            WdeScrapedChapter(
                index = 1,
                sourceUrl = "https://novel.example/c2",
                title = "Chương 2: Lên đường",
                paragraphs = listOf("Sáng hôm sau trời trong xanh & mát mẻ.")
            )
        )

        WdeEpubBuilder.buildEpub(
            outputFile = outFile,
            bookTitle = "Hành Trình Gió Bụi",
            author = "Web • novel.example",
            chapters = chapters
        )

        assertTrue(outFile.exists() && outFile.length() > 200L)
        ZipFile(outFile).use { zip ->
            val entries = zip.entries().toList()
            assertEquals("mimetype", entries.first().name)
            assertEquals(java.util.zip.ZipEntry.STORED, entries.first().method)
            assertTrue(zip.getEntry("META-INF/container.xml") != null)
            assertTrue(zip.getEntry("OEBPS/content.opf") != null)
            assertTrue(zip.getEntry("OEBPS/toc.ncx") != null)
            assertTrue(zip.getEntry("OEBPS/nav.xhtml") != null)
            val chap2 = zip.getInputStream(zip.getEntry("OEBPS/chap_0002.xhtml")).bufferedReader().readText()
            assertTrue(chap2.contains("Chương 2: Lên đường"))
            assertTrue(chap2.contains("mát mẻ"))
            assertTrue(chap2.contains("&amp;"))
        }
    }
}

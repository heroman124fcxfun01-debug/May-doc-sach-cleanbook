package com.example.pipeline

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

enum class SpacingRepairScope(val label: String) {
    CURRENT_CHAPTER("Chương hiện tại"),
    WHOLE_BOOK("Toàn bộ sách")
}

data class SpacingChangeItem(
    val id: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val paragraphIndex: Int,
    val beforeText: String,
    val afterText: String,
    val reason: String,
    val accepted: Boolean = true
)

data class SpacingSelfTestResult(
    val title: String,
    val input: String,
    val expected: String,
    val actual: String,
    val passed: Boolean
)

/**
 * Coordinates Step 2 + Step 4 + Step 5 Vietnamese Spacing Repair:
 * - Scans current chapter or whole book on background threads with progress callbacks.
 * - Produces per-paragraph diff items so the user can accept or undo every individual fix.
 * - Runs the 5 built-in verification tests displayed inside the app UI.
 */
object SpacingRepairEngine {

    private data class BuiltInTestSpec(
        val title: String,
        val input: String,
        val expected: String
    )

    private val BUILT_IN_TEST_SPECS = listOf(
        BuiltInTestSpec(
            title = "Nối âm tiết nghi ngờ (Viterbi DP)",
            input = "thường xu yên",
            expected = "thường xuyên"
        ),
        BuiltInTestSpec(
            title = "Nối phụ âm đầu bị tách (chữ thường)",
            input = "ng ày hôm nay",
            expected = "ngày hôm nay"
        ),
        BuiltInTestSpec(
            title = "Nối phụ âm đầu bị tách (chữ hoa)",
            input = "Ng ười ta nói",
            expected = "Người ta nói"
        ),
        BuiltInTestSpec(
            title = "Bảo vệ từ ghép độc lập (ba ba)",
            input = "ba ba đi chợ",
            expected = "ba ba đi chợ"
        ),
        BuiltInTestSpec(
            title = "Bảo vệ từ ghép phổ biến (có thể)",
            input = "có thể",
            expected = "có thể"
        )
    )

    /**
     * Runs the 5 built-in Vietnamese spacing repair test cases live and returns PASS/FAIL results.
     */
    fun runBuiltInSelfTests(dict: OfflineVietnameseDict = OfflineVietnameseDict): List<SpacingSelfTestResult> {
        val cleaner = TextCleaner(dict)
        return BUILT_IN_TEST_SPECS.map { spec ->
            val actual = cleaner.cleanParagraph(spec.input).cleanedText
            SpacingSelfTestResult(
                title = spec.title,
                input = spec.input,
                expected = spec.expected,
                actual = actual,
                passed = actual == spec.expected
            )
        }
    }

    /**
     * Scans either the active chapter or the entire book and collects all proposed spacing fixes
     * without mutating the chapters yet (allowing before/after preview + per-change accept/undo).
     */
    suspend fun scanChapters(
        chapters: List<ManualChapterContent>,
        scope: SpacingRepairScope,
        currentChapterIndex: Int,
        protectedProperNouns: Collection<String> = emptyList(),
        dict: OfflineVietnameseDict = OfflineVietnameseDict,
        onProgress: (processedChapters: Int, totalChapters: Int, currentTitle: String) -> Unit = { _, _, _ -> }
    ): List<SpacingChangeItem> = withContext(Dispatchers.Default) {
        if (chapters.isEmpty()) return@withContext emptyList()
        val cleaner = TextCleaner(dict)
        val targetIndices = when (scope) {
            SpacingRepairScope.CURRENT_CHAPTER -> {
                val safeIdx = currentChapterIndex.coerceIn(0, chapters.lastIndex)
                listOf(safeIdx)
            }
            SpacingRepairScope.WHOLE_BOOK -> chapters.indices.toList()
        }

        val total = targetIndices.size.coerceAtLeast(1)
        val changes = mutableListOf<SpacingChangeItem>()

        targetIndices.forEachIndexed { stepIdx, chapIdx ->
            coroutineContext.ensureActive()
            val chapter = chapters[chapIdx]
            onProgress(stepIdx, total, chapter.title.ifBlank { "Chương ${chapIdx + 1}" })

            chapter.currentParagraphs.forEachIndexed { pIdx, original ->
                if (original.isBlank()) return@forEachIndexed
                val res = cleaner.cleanParagraph(original, protectedProperNouns)
                if (res.cleanedText.isNotBlank() && res.cleanedText != original) {
                    val reason = res.reasons.joinToString(" · ")
                        .ifBlank { "Chuẩn hóa khoảng trắng & âm tiết" }
                    changes.add(
                        SpacingChangeItem(
                            id = "sp_${chapIdx}_${pIdx}_${changes.size}",
                            chapterIndex = chapIdx,
                            chapterTitle = chapter.title.ifBlank { "Chương ${chapIdx + 1}" },
                            paragraphIndex = pIdx,
                            beforeText = original,
                            afterText = res.cleanedText,
                            reason = reason,
                            accepted = true
                        )
                    )
                }
            }

            onProgress(stepIdx + 1, total, chapter.title.ifBlank { "Chương ${chapIdx + 1}" })
        }

        changes
    }
}

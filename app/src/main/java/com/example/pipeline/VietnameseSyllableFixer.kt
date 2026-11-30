package com.example.pipeline

import java.text.Normalizer

data class SyllableFixResult(
    val cleanedText: String,
    val fixCount: Int,
    val slidingSpaceFixes: Int = 0,
    val mergeFixes: Int = 0,
    val reasons: List<String> = emptyList()
)

/**
 * 100% Offline Sentence-Context Vietnamese Spacing & Syllable Re-Segmentation Engine.
 *
 * Uses Whole-Clause Beam Viterbi Dynamic Programming over 4-Tier Unigram + Compound-Aware Bigram
 * + Trigram Frequency Scoring (`OfflineVietnameseDict`):
 *
 * - Scans each full punctuation-delimited clause as a single semantic unit rather than greedy
 *   isolated 2-word patches, allowing chained broken words (e.g., `"th ường xu yên"` -> `"thường xuyên"`,
 *   `"ho àn to àn tự nhi ên"` -> `"hoàn toàn tự nhiên"`, `"ch uyển đ ộng"` -> `"chuyển động"`) and
 *   accidental valid-fragment splits (e.g., `"thường xu yên lặng lẽ"` -> `"thường xuyên lặng lẽ"`)
 *   to reinforce each other across full sentence context.
 * - Tier 1 (Common real syllables): +1000
 * - Tier 2 (Disjoint compound Bigram): +2500 (overlapping non-trigram continuation: +1000)
 * - Trigram phrase coherence bonus: +2000
 * - Semantic Unlinked-Merge Normalization (+1000): compensates the 2->1 unigram count drop ONLY
 *   when merging two unlinked Tier-1 fragments into a Tier-1 word that bonds into a real compound
 *   with its left or right sentence neighbor.
 * - Tier 3 (Rare but real valid syllables): +50
 * - Tier 4 (Ghost / theoretical / OCR artifact syllables): -5000
 *
 * Replacement Rule:
 * - Every edited span must improve local + sentence-context score by `>= MIN_SCORE_GAIN (1500)`,
 *   strictly protecting valid Vietnamese prose, proper nouns, and punctuation boundaries.
 * - Clean-clause O(M) fast-path keeps full chapter (~2,300 words) runtime well under 50ms.
 */
class VietnameseSyllableFixer(
    private val dict: OfflineVietnameseDict = OfflineVietnameseDict
) {

    companion object {
        const val MIN_SCORE_GAIN: Int = 1500
        private const val OVERLAP_BIGRAM_BONUS: Int = 1000
        private const val MERGE_COHERENCE_BONUS: Int = 1000
        private const val BEAM_WIDTH: Int = 12
        private const val MAX_CHAR_CANDIDATES: Int = 4
        private const val MAX_SYLLABLE_LEN: Int = 8
        private const val MAX_WINDOW_CHARS: Int = 24
        private const val MAX_OUTPUT_SEGMENTS: Int = 3
        private const val NEG_INF: Int = Int.MIN_VALUE / 4
    }

    private data class WordToken(
        val leadingPunct: String,
        val core: String,
        val trailingPunct: String
    ) {
        val lowerCore: String = core.lowercase()
        fun render(): String = "$leadingPunct$core$trailingPunct"
    }

    private data class CharSplitCandidate(
        val segments: List<String>,
        val internalScore: Int
    )

    private data class BeamKey(
        val prev1: String,
        val prevBonded: Boolean,
        val pendingMergeBonus: Boolean
    )

    private class BeamState(
        val prev2: String,
        val prev1: String,
        val prevBonded: Boolean,
        val pendingMergeBonus: Boolean,
        val score: Int,
        val backPtr: BeamState?,
        val srcStart: Int,
        val srcEnd: Int,
        val emitted: List<String>,
        val isBaselinePath: Boolean
    )

    private data class ClauseStep(
        val srcStart: Int,
        val srcEnd: Int,
        val emitted: List<String>,
        val changed: Boolean
    )

    /**
     * Convenience entry point returning only the repaired string.
     */
    fun fix(rawText: String, protectedProperNouns: Collection<String> = emptyList()): String {
        return fixText(rawText, protectedProperNouns).cleanedText
    }

    /**
     * Repairs broken/slid Vietnamese spaces across an entire paragraph or chapter text
     * using full clause-level semantic context.
     */
    fun fixText(
        rawText: String,
        protectedProperNouns: Collection<String> = emptyList()
    ): SyllableFixResult {
        if (rawText.isBlank() || !dict.isLoaded) {
            return SyllableFixResult(rawText, 0, 0, 0, emptyList())
        }

        val nfc = if (Normalizer.isNormalized(rawText, Normalizer.Form.NFC)) {
            rawText
        } else {
            Normalizer.normalize(rawText, Normalizer.Form.NFC)
        }

        val protectedWords = buildProtectedWordSet(protectedProperNouns)
        val tokens = tokenize(nfc)
        if (tokens.isEmpty()) {
            return SyllableFixResult(nfc, 0, 0, 0, emptyList())
        }

        val outputTokens = ArrayList<WordToken>(tokens.size)
        var slidingFixCount = 0
        var mergeFixCount = 0

        var idx = 0
        while (idx < tokens.size) {
            val first = tokens[idx]
            if (!isEligibleVietnameseCore(first.core, first.lowerCore, protectedWords)) {
                outputTokens.add(first)
                idx++
                continue
            }

            // Collect one maximal contiguous punctuation-free, case-consistent Vietnamese clause
            val clauseEnd = findClauseEnd(tokens, idx, protectedWords)
            val clauseTokens = tokens.subList(idx, clauseEnd)

            if (!clauseNeedsAnalysis(clauseTokens)) {
                outputTokens.addAll(clauseTokens)
                idx = clauseEnd
                continue
            }

            val clauseResult = optimizeClause(clauseTokens)
            outputTokens.addAll(clauseResult.tokens)
            slidingFixCount += clauseResult.slidingFixes
            mergeFixCount += clauseResult.mergeFixes
            idx = clauseEnd
        }

        val totalFixes = slidingFixCount + mergeFixCount
        val reasons = buildList {
            if (slidingFixCount > 0) add("Sửa lỗi trượt khoảng trắng theo ngữ cảnh câu (Viterbi DP)")
            if (mergeFixCount > 0) add("Ghép từ tiếng Việt bị tách theo ngữ cảnh câu (Viterbi DP)")
        }

        val output = if (totalFixes > 0) {
            outputTokens.joinToString(" ") { it.render() }
        } else {
            nfc
        }

        return SyllableFixResult(
            cleanedText = output,
            fixCount = totalFixes,
            slidingSpaceFixes = slidingFixCount,
            mergeFixes = mergeFixCount,
            reasons = reasons
        )
    }

    private data class ClauseOptimizationResult(
        val tokens: List<WordToken>,
        val slidingFixes: Int,
        val mergeFixes: Int
    )

    /**
     * Finds exclusive end index of a maximal contiguous Vietnamese clause starting at [start]:
     * - Never crosses punctuation boundaries (`trailingPunct` / `leadingPunct`).
     * - Never absorbs a mid-clause capitalized token unless part of an ALL-CAPS run
     *   (protects `"khu A"`, `"Chương I"`, proper nouns).
     */
    private fun findClauseEnd(
        tokens: List<WordToken>,
        start: Int,
        protectedWords: Set<String>
    ): Int {
        val firstAllCaps = isAllCaps(tokens[start].core)
        var end = start + 1
        while (end < tokens.size) {
            val prev = tokens[end - 1]
            val next = tokens[end]
            if (prev.trailingPunct.isNotEmpty() || next.leadingPunct.isNotEmpty()) break

            val nextStartsUpper = next.core.firstOrNull()?.isUpperCase() == true
            if (nextStartsUpper && !(firstAllCaps && isAllCaps(next.core))) break

            if (!isEligibleVietnameseCore(next.core, next.lowerCore, protectedWords)) break
            end++
        }
        return end
    }

    /**
     * Ultra-fast O(M) clean-clause gate: bypasses DP allocations in nanoseconds whenever
     * every syllable in the clause is Tier-1 common and no adjacent pair forms a suspicious
     * merge or alternative cut.
     */
    private fun clauseNeedsAnalysis(clause: List<WordToken>): Boolean {
        val m = clause.size
        if (m == 1) {
            val w = clause[0].lowerCore
            return w.length >= 3 && effectiveSyllableScore(w) == OfflineVietnameseDict.SCORE_INVALID_GHOST
        }

        for (i in 0 until m) {
            val w = clause[i].lowerCore
            if (!VietnameseSyllableValidator.isValidSyllable(w) ||
                dict.getSyllableScoreNormalized(w) < OfflineVietnameseDict.SCORE_COMMON
            ) {
                return true
            }
        }

        // All syllables are valid Tier-1 common: only run DP if an adjacent pair is ambiguous/suspicious
        // (e.g., "xu yên" -> "xuyên") or has an alternative character cut while not a protected compound
        for (i in 0 until m - 1) {
            val a = clause[i].lowerCore
            val b = clause[i + 1].lowerCore
            val pairStatus = VietnameseSyllableValidator.classifyPair(a, b, dict)
            if (pairStatus == VietnameseSyllableValidator.PairStatus.PROTECTED_SEPARATE) continue
            if (pairStatus == VietnameseSyllableValidator.PairStatus.INVALID_FRAGMENT_JOIN ||
                pairStatus == VietnameseSyllableValidator.PairStatus.AMBIGUOUS_SUSPICIOUS
            ) {
                return true
            }

            val combinedLen = a.length + b.length
            if (combinedLen <= MAX_WINDOW_CHARS) {
                val raw = a + b
                if (hasAlternativeFirstCut(raw, a.length)) {
                    return true
                }
            }
        }
        return false
    }

    private fun effectiveSyllableScore(lowerNfc: String): Int {
        if (!VietnameseSyllableValidator.isValidSyllable(lowerNfc)) {
            return OfflineVietnameseDict.SCORE_INVALID_GHOST
        }
        val dictScore = dict.getSyllableScoreNormalized(lowerNfc)
        return dictScore
    }

    /**
     * Whole-Clause Beam Viterbi DP across token positions `0..M`.
     * Evaluates keep (1->1), fused split (1->2..3), merge (2->1), and 2/3-token re-segmentation
     * simultaneously across the entire clause, then verifies every edited span meets `MIN_SCORE_GAIN`.
     */
    private fun optimizeClause(clause: List<WordToken>): ClauseOptimizationResult {
        val m = clause.size
        val words = Array(m) { clause[it].lowerCore }
        val wordScores = IntArray(m) { effectiveSyllableScore(words[it]) }

        // beam[pos] holds the surviving BeamStates ending at source token index `pos`
        val beam = Array<HashMap<BeamKey, BeamState>>(m + 1) { HashMap(16) }
        val startState = BeamState(
            prev2 = "",
            prev1 = "",
            prevBonded = false,
            pendingMergeBonus = false,
            score = 0,
            backPtr = null,
            srcStart = 0,
            srcEnd = 0,
            emitted = emptyList(),
            isBaselinePath = true
        )
        beam[0][BeamKey("", false, false)] = startState

        for (pos in 0 until m) {
            val currentStates = selectTopBeamStates(beam[pos])
            if (currentStates.isEmpty()) continue

            val w0 = words[pos]
            val s0 = wordScores[pos]

            // Transition 1: Keep token as-is (1 -> 1)
            val keepList = listOf(w0)
            for (st in currentStates) {
                advanceAndInsert(
                    beam = beam,
                    from = st,
                    srcStart = pos,
                    srcEnd = pos + 1,
                    emitted = keepList,
                    isUnlinkedTier1Merge = false,
                    preservesBaseline = st.isBaselinePath
                )
            }

            // Transition 2: Split fused invalid token (1 -> 2..3), e.g., "ýtới" -> "ý tới"
            if (s0 == OfflineVietnameseDict.SCORE_INVALID_GHOST && w0.length >= 3 && w0.length <= MAX_WINDOW_CHARS) {
                val splits = viterbiCharacterSplits(w0, minSegs = 2, maxSegs = MAX_OUTPUT_SEGMENTS)
                for (cand in splits) {
                    for (st in currentStates) {
                        advanceAndInsert(
                            beam = beam,
                            from = st,
                            srcStart = pos,
                            srcEnd = pos + 1,
                            emitted = cand.segments,
                            isUnlinkedTier1Merge = false,
                            preservesBaseline = false
                        )
                    }
                }
            }

            // Transition 3 & 4: 2-token merge (2 -> 1) and 2-token re-segmentation (2 -> 2..3)
            if (pos + 1 < m) {
                val w1 = words[pos + 1]
                val s1 = wordScores[pos + 1]
                val pairStatus = VietnameseSyllableValidator.classifyPair(w0, w1, dict)
                val bothTier1 = s0 >= OfflineVietnameseDict.SCORE_COMMON && s1 >= OfflineVietnameseDict.SCORE_COMMON
                val isProtectedPair = pairStatus == VietnameseSyllableValidator.PairStatus.PROTECTED_SEPARATE
                val raw2 = w0 + w1

                // 3a. Direct 2 -> 1 merge:
                // - Phonotactic invalid-fragment join (e.g. "ng ày" -> "ngày", "Ng ười" -> "Người", "th ường" -> "thường")
                // - Ambiguous valid-pair arbitration via Viterbi DP (e.g. "xu yên" -> "xuyên")
                // - Never merges protected independent pairs (e.g. "ba ba", "người ta", "có thể")
                if (!isProtectedPair && raw2.length <= MAX_SYLLABLE_LEN && VietnameseSyllableValidator.isValidSyllable(raw2)) {
                    val mergedScore = dict.getSyllableScoreNormalized(raw2)
                    val allowedMerge = when (pairStatus) {
                        VietnameseSyllableValidator.PairStatus.INVALID_FRAGMENT_JOIN -> true
                        VietnameseSyllableValidator.PairStatus.AMBIGUOUS_SUSPICIOUS -> {
                            mergedScore >= OfflineVietnameseDict.SCORE_COMMON
                        }
                        else -> !bothTier1 && mergedScore > OfflineVietnameseDict.SCORE_INVALID_GHOST
                    }
                    if (allowedMerge) {
                        val mergedList = listOf(raw2)
                        val isUnlinkedTier1Merge = bothTier1 &&
                            pairStatus == VietnameseSyllableValidator.PairStatus.AMBIGUOUS_SUSPICIOUS &&
                            mergedScore >= OfflineVietnameseDict.SCORE_COMMON
                        for (st in currentStates) {
                            advanceAndInsert(
                                beam = beam,
                                from = st,
                                srcStart = pos,
                                srcEnd = pos + 2,
                                emitted = mergedList,
                                isUnlinkedTier1Merge = isUnlinkedTier1Merge,
                                preservesBaseline = false
                            )
                        }
                    }
                }

                // 3b. 2 -> 2..3 character re-segmentation (e.g., "cóm ột" -> "có một", "ýt ới" -> "ý tới")
                // Guard: when both input tokens are already valid Tier-1 syllables, never inflate 2 -> 3 words
                // and require all resulting segments to be Tier-1 common (prevents "hãy" -> "hã y").
                if (raw2.length in 3..MAX_WINDOW_CHARS && !isProtectedPair) {
                    if (!bothTier1 || hasAlternativeFirstCut(raw2, w0.length)) {
                        val maxSegsForPair = if (bothTier1) 2 else MAX_OUTPUT_SEGMENTS
                        val splits2 = viterbiCharacterSplits(raw2, minSegs = 2, maxSegs = maxSegsForPair)
                        for (cand in splits2) {
                            if (cand.segments.size == 2 && cand.segments[0] == w0 && cand.segments[1] == w1) continue
                            if (bothTier1 && cand.segments.any { dict.getSyllableScoreNormalized(it) < OfflineVietnameseDict.SCORE_COMMON }) {
                                continue
                            }
                            for (st in currentStates) {
                                advanceAndInsert(
                                    beam = beam,
                                    from = st,
                                    srcStart = pos,
                                    srcEnd = pos + 2,
                                    emitted = cand.segments,
                                    isUnlinkedTier1Merge = false,
                                    preservesBaseline = false
                                )
                            }
                        }
                    }
                }
            }

            // Transition 5: 3-token re-segmentation (3 -> 1..3), e.g., "nữ anh ững" -> "nữa những", "n gà y" -> "ngày"
            if (pos + 2 < m) {
                val w1 = words[pos + 1]
                val w2 = words[pos + 2]
                val s1 = wordScores[pos + 1]
                val s2 = wordScores[pos + 2]
                val anyNonCommon = s0 < OfflineVietnameseDict.SCORE_COMMON ||
                    s1 < OfflineVietnameseDict.SCORE_COMMON ||
                    s2 < OfflineVietnameseDict.SCORE_COMMON
                val raw3Len = w0.length + w1.length + w2.length
                if (anyNonCommon && raw3Len in 3..MAX_WINDOW_CHARS) {
                    val raw3 = w0 + w1 + w2
                    val splits3 = viterbiCharacterSplits(raw3, minSegs = 1, maxSegs = MAX_OUTPUT_SEGMENTS)
                    for (cand in splits3) {
                        if (cand.segments.size == 3 &&
                            cand.segments[0] == w0 &&
                            cand.segments[1] == w1 &&
                            cand.segments[2] == w2
                        ) continue
                        for (st in currentStates) {
                            advanceAndInsert(
                                beam = beam,
                                from = st,
                                srcStart = pos,
                                srcEnd = pos + 3,
                                emitted = cand.segments,
                                isUnlinkedTier1Merge = false,
                                preservesBaseline = false
                            )
                        }
                    }
                }
            }
        }

        // Pick best terminal state reaching `m`
        val finalMap = beam[m]
        val bestFinal = finalMap.values.maxByOrNull { it.score }
            ?: return ClauseOptimizationResult(clause, 0, 0)

        val steps = reconstructSteps(bestFinal, words)
        if (steps.none { it.changed }) {
            return ClauseOptimizationResult(clause, 0, 0)
        }

        // Verify each contiguous group of changed steps against the original clause with local+context scoring
        val finalTokens = ArrayList<WordToken>(m)
        var slidingFixes = 0
        var mergeFixes = 0

        var sIdx = 0
        while (sIdx < steps.size) {
            if (!steps[sIdx].changed) {
                val st = steps[sIdx]
                for (k in st.srcStart until st.srcEnd) {
                    finalTokens.add(clause[k])
                }
                sIdx++
                continue
            }

            // Group adjacent changed steps ONLY when they bond via a compound bigram
            // (e.g. "th ường" + "xu yên" -> "thường" + "xuyên"), so an unrelated high-gain edit
            // can never smuggle a noisy neighboring edit past MIN_SCORE_GAIN.
            var gEnd = sIdx + 1
            while (gEnd < steps.size && steps[gEnd].changed) {
                val prevLast = steps[gEnd - 1].emitted.lastOrNull().orEmpty()
                val nextFirst = steps[gEnd].emitted.firstOrNull().orEmpty()
                if (dict.getBigramBonusNormalized(prevLast, nextFirst) > 0) {
                    gEnd++
                } else {
                    break
                }
            }

            val groupAccepted = verifyChangedGroupGain(steps, sIdx, gEnd, words)
            if (groupAccepted) {
                for (k in sIdx until gEnd) {
                    val st = steps[k]
                    val origSlice = clause.subList(st.srcStart, st.srcEnd)
                    val replacement = buildReplacementTokens(origSlice, st.emitted)
                    finalTokens.addAll(replacement)
                    if (replacement.size < origSlice.size) {
                        mergeFixes++
                    } else {
                        slidingFixes++
                    }
                }
            } else {
                // Did not clear MIN_SCORE_GAIN (1500) -> preserve original tokens untouched
                for (k in sIdx until gEnd) {
                    val st = steps[k]
                    for (t in st.srcStart until st.srcEnd) {
                        finalTokens.add(clause[t])
                    }
                }
            }
            sIdx = gEnd
        }

        return ClauseOptimizationResult(finalTokens, slidingFixes, mergeFixes)
    }

    /**
     * Advances a [BeamState] through [emitted] words using compound-aware Bigram + Trigram scoring
     * and inserts the resulting state into `beam[srcEnd]`.
     */
    private fun advanceAndInsert(
        beam: Array<HashMap<BeamKey, BeamState>>,
        from: BeamState,
        srcStart: Int,
        srcEnd: Int,
        emitted: List<String>,
        isUnlinkedTier1Merge: Boolean,
        preservesBaseline: Boolean
    ) {
        var prev2 = from.prev2
        var prev1 = from.prev1
        var prevBonded = from.prevBonded
        var pendingMerge = from.pendingMergeBonus
        var score = from.score

        for (i in emitted.indices) {
            val cur = emitted[i]
            val rawScore = effectiveSyllableScore(cur)
            score += if (rawScore <= OfflineVietnameseDict.SCORE_INVALID_GHOST &&
                !preservesBaseline &&
                VietnameseSyllableValidator.isValidSyllable(cur)
            ) {
                OfflineVietnameseDict.SCORE_RARE_VALID
            } else {
                rawScore
            }

            val hasBigram = prev1.isNotEmpty() && dict.getBigramBonusNormalized(prev1, cur) > 0
            val hasTrigram = prev2.isNotEmpty() && prev1.isNotEmpty() &&
                dict.getTrigramBonusNormalized(prev2, prev1, cur) > 0

            if (hasBigram) {
                score += if (!prevBonded || hasTrigram) {
                    OfflineVietnameseDict.BIGRAM_BONUS
                } else {
                    OVERLAP_BIGRAM_BONUS
                }
                // Complete pending right-context merge coherence bonus for previous merged word
                if (pendingMerge) {
                    score += MERGE_COHERENCE_BONUS
                    pendingMerge = false
                }
            } else {
                pendingMerge = false
            }

            if (hasTrigram) {
                score += OfflineVietnameseDict.TRIGRAM_BONUS
            }

            // If this step itself is a 2->1 merge of two unlinked Tier-1 syllables:
            // award coherence bonus immediately if bonded on the left, otherwise defer to next word.
            if (isUnlinkedTier1Merge && i == 0) {
                if (hasBigram) {
                    score += MERGE_COHERENCE_BONUS
                    pendingMerge = false
                } else {
                    pendingMerge = true
                }
            }

            prev2 = prev1
            prev1 = cur
            prevBonded = hasBigram
        }

        val targetMap = beam[srcEnd]
        val key = BeamKey(prev1, prevBonded, pendingMerge)
        val existing = targetMap[key]
        if (existing == null || score > existing.score) {
            targetMap[key] = BeamState(
                prev2 = prev2,
                prev1 = prev1,
                prevBonded = prevBonded,
                pendingMergeBonus = pendingMerge,
                score = score,
                backPtr = from,
                srcStart = srcStart,
                srcEnd = srcEnd,
                emitted = emitted,
                isBaselinePath = preservesBaseline
            )
        } else if (preservesBaseline && !existing.isBaselinePath) {
            // Never let the pure-original baseline be completely lost if it ties
            if (score == existing.score) {
                targetMap[key] = BeamState(
                    prev2 = prev2,
                    prev1 = prev1,
                    prevBonded = prevBonded,
                    pendingMergeBonus = pendingMerge,
                    score = score,
                    backPtr = from,
                    srcStart = srcStart,
                    srcEnd = srcEnd,
                    emitted = emitted,
                    isBaselinePath = true
                )
            }
        }
    }

    private fun selectTopBeamStates(map: HashMap<BeamKey, BeamState>): List<BeamState> {
        if (map.size <= BEAM_WIDTH) return map.values.toList()
        val sorted = map.values.sortedByDescending { it.score }
        val top = ArrayList<BeamState>(BEAM_WIDTH + 1)
        var hasBaseline = false
        for (i in 0 until BEAM_WIDTH) {
            val st = sorted[i]
            if (st.isBaselinePath) hasBaseline = true
            top.add(st)
        }
        if (!hasBaseline) {
            sorted.firstOrNull { it.isBaselinePath }?.let { top.add(it) }
        }
        return top
    }

    private fun reconstructSteps(finalState: BeamState, words: Array<String>): List<ClauseStep> {
        val reversed = ArrayList<ClauseStep>()
        var cur: BeamState? = finalState
        while (cur != null && cur.backPtr != null) {
            val srcLen = cur.srcEnd - cur.srcStart
            val changed = srcLen != cur.emitted.size ||
                (0 until srcLen).any { k -> words[cur.srcStart + k] != cur.emitted[k] }
            reversed.add(
                ClauseStep(
                    srcStart = cur.srcStart,
                    srcEnd = cur.srcEnd,
                    emitted = cur.emitted,
                    changed = changed
                )
            )
            cur = cur.backPtr
        }
        reversed.reverse()
        return reversed
    }

    /**
     * Evaluates a contiguous changed group `[groupStartIdx until groupEndIdx]` inside the full
     * clause (with up to 2 words of left & right context) using the exact same compound-aware
     * scoring model, and verifies `candidateScore - originalScore >= MIN_SCORE_GAIN`.
     */
    private fun verifyChangedGroupGain(
        steps: List<ClauseStep>,
        groupStartIdx: Int,
        groupEndIdx: Int,
        words: Array<String>
    ): Boolean {
        val leftWords = ArrayList<String>(2)
        if (groupStartIdx > 0) {
            val prevEmitted = steps[groupStartIdx - 1].emitted
            if (groupStartIdx > 1 && prevEmitted.size == 1) {
                steps[groupStartIdx - 2].emitted.lastOrNull()?.let { leftWords.add(it) }
            }
            if (prevEmitted.size >= 2) {
                leftWords.add(prevEmitted[prevEmitted.lastIndex - 1])
            }
            prevEmitted.lastOrNull()?.let { leftWords.add(it) }
        }

        val rightWords = ArrayList<String>(2)
        var rIdx = groupEndIdx
        while (rIdx < steps.size && rightWords.size < 2) {
            for (w in steps[rIdx].emitted) {
                rightWords.add(w)
                if (rightWords.size >= 2) break
            }
            rIdx++
        }

        val srcStart = steps[groupStartIdx].srcStart
        val srcEnd = steps[groupEndIdx - 1].srcEnd

        val origSeq = ArrayList<String>(leftWords.size + (srcEnd - srcStart) + rightWords.size)
        origSeq.addAll(leftWords)
        for (k in srcStart until srcEnd) origSeq.add(words[k])
        origSeq.addAll(rightWords)

        val candSeq = ArrayList<String>(leftWords.size + (srcEnd - srcStart) + rightWords.size)
        val candMergeFlags = ArrayList<Boolean>(leftWords.size + (srcEnd - srcStart) + rightWords.size)
        for (w in leftWords) {
            candSeq.add(w)
            candMergeFlags.add(false)
        }
        for (k in groupStartIdx until groupEndIdx) {
            val st = steps[k]
            val isUnlinkedTier1Merge = (st.srcEnd - st.srcStart == 2 && st.emitted.size == 1) &&
                dict.getSyllableScoreNormalized(words[st.srcStart]) >= OfflineVietnameseDict.SCORE_COMMON &&
                dict.getSyllableScoreNormalized(words[st.srcStart + 1]) >= OfflineVietnameseDict.SCORE_COMMON &&
                dict.getBigramBonusNormalized(words[st.srcStart], words[st.srcStart + 1]) == 0 &&
                dict.getSyllableScoreNormalized(st.emitted[0]) >= OfflineVietnameseDict.SCORE_COMMON
            for (i in st.emitted.indices) {
                candSeq.add(st.emitted[i])
                candMergeFlags.add(isUnlinkedTier1Merge && i == 0)
            }
        }
        for (w in rightWords) {
            candSeq.add(w)
            candMergeFlags.add(false)
        }

        val origScore = scoreSequence(origSeq, null)
        val candScore = scoreSequence(candSeq, candMergeFlags)
        return (candScore - origScore) >= MIN_SCORE_GAIN
    }

    private fun scoreSequence(seq: List<String>, unlinkedMergeFlags: List<Boolean>?): Int {
        var prev2 = ""
        var prev1 = ""
        var prevBonded = false
        var pendingMerge = false
        var score = 0

        for (i in seq.indices) {
            val cur = seq[i]
            val rawScore = effectiveSyllableScore(cur)
            score += if (rawScore <= OfflineVietnameseDict.SCORE_INVALID_GHOST &&
                unlinkedMergeFlags != null &&
                VietnameseSyllableValidator.isValidSyllable(cur)
            ) {
                OfflineVietnameseDict.SCORE_RARE_VALID
            } else {
                rawScore
            }

            val hasBigram = prev1.isNotEmpty() && dict.getBigramBonusNormalized(prev1, cur) > 0
            val hasTrigram = prev2.isNotEmpty() && prev1.isNotEmpty() &&
                dict.getTrigramBonusNormalized(prev2, prev1, cur) > 0

            if (hasBigram) {
                score += if (!prevBonded || hasTrigram) {
                    OfflineVietnameseDict.BIGRAM_BONUS
                } else {
                    OVERLAP_BIGRAM_BONUS
                }
                if (pendingMerge) {
                    score += MERGE_COHERENCE_BONUS
                    pendingMerge = false
                }
            } else {
                pendingMerge = false
            }

            if (hasTrigram) {
                score += OfflineVietnameseDict.TRIGRAM_BONUS
            }

            if (unlinkedMergeFlags != null && unlinkedMergeFlags[i]) {
                if (hasBigram) {
                    score += MERGE_COHERENCE_BONUS
                    pendingMerge = false
                } else {
                    pendingMerge = true
                }
            }

            prev2 = prev1
            prev1 = cur
            prevBonded = hasBigram
        }
        return score
    }

    /**
     * Character-level Viterbi DP over indices `0..n` partitioning [raw] into `minSegs..maxSegs`
     * real Vietnamese syllables (`score > SCORE_INVALID_GHOST`), returning up to [MAX_CHAR_CANDIDATES]
     * top segmentations so the outer clause DP can pick the best fit in sentence context.
     */
    private fun viterbiCharacterSplits(
        raw: String,
        minSegs: Int,
        maxSegs: Int
    ): List<CharSplitCandidate> {
        val n = raw.length
        if (n == 0) return emptyList()

        val dp = Array(n + 1) { Array<HashMap<String, CharSplitCandidate>?>(maxSegs + 1) { null } }
        dp[0][0] = HashMap<String, CharSplitCandidate>(2).apply {
            put("", CharSplitCandidate(emptyList(), 0))
        }

        for (i in 0 until n) {
            for (segCount in 0 until maxSegs) {
                val states = dp[i][segCount] ?: continue
                val nextSegCount = segCount + 1
                val maxEnd = minOf(n, i + MAX_SYLLABLE_LEN)

                for (j in (i + 1)..maxEnd) {
                    val remainingChars = n - j
                    val remainingSegs = maxSegs - nextSegCount
                    if (remainingChars > remainingSegs * MAX_SYLLABLE_LEN) continue
                    if (remainingChars > 0 && remainingSegs == 0) continue

                    val seg = raw.substring(i, j)
                    val unigramScore = dict.getSyllableScoreNormalized(seg)
                    if (unigramScore <= OfflineVietnameseDict.SCORE_INVALID_GHOST) continue

                    for ((prevSeg, prevCand) in states) {
                        var candScore = prevCand.internalScore + unigramScore
                        if (segCount > 0) {
                            candScore += dict.getBigramBonusNormalized(prevSeg, seg)
                        }
                        var targetMap = dp[j][nextSegCount]
                        if (targetMap == null) {
                            targetMap = HashMap(4)
                            dp[j][nextSegCount] = targetMap
                        }
                        val existing = targetMap[seg]
                        if (existing == null || candScore > existing.internalScore) {
                            targetMap[seg] = CharSplitCandidate(
                                segments = prevCand.segments + seg,
                                internalScore = candScore
                            )
                        }
                    }
                }
            }
        }

        val results = ArrayList<CharSplitCandidate>(8)
        for (segCount in minSegs..maxSegs) {
            val finalStates = dp[n][segCount] ?: continue
            results.addAll(finalStates.values)
        }
        if (results.size <= MAX_CHAR_CANDIDATES) return results
        results.sortByDescending { it.internalScore }
        return results.subList(0, MAX_CHAR_CANDIDATES)
    }

    /**
     * Checks in O(1) whether `raw` has ANY valid first-syllable prefix of length != [originalFirstLen].
     */
    private fun hasAlternativeFirstCut(raw: String, originalFirstLen: Int): Boolean {
        val maxCut = minOf(raw.length, MAX_SYLLABLE_LEN)
        for (cut in 1..maxCut) {
            if (cut == originalFirstLen) continue
            if (dict.isRealSyllableNormalized(raw.substring(0, cut))) {
                return true
            }
        }
        return false
    }

    private fun buildReplacementTokens(
        originalSlice: List<WordToken>,
        segments: List<String>
    ): List<WordToken> {
        val firstOrig = originalSlice.first()
        val lastOrig = originalSlice.last()
        val allCaps = originalSlice.all { isAllCaps(it.core) }
        val firstCapitalized = firstOrig.core.firstOrNull()?.isUpperCase() == true

        return segments.mapIndexed { idx, seg ->
            val cased = when {
                allCaps -> seg.uppercase()
                idx == 0 && firstCapitalized -> seg.replaceFirstChar { it.uppercaseChar() }
                else -> seg
            }
            WordToken(
                leadingPunct = if (idx == 0) firstOrig.leadingPunct else "",
                core = cased,
                trailingPunct = if (idx == segments.lastIndex) lastOrig.trailingPunct else ""
            )
        }
    }

    private fun isAllCaps(core: String): Boolean {
        var hasLetter = false
        for (ch in core) {
            if (ch.isLetter()) {
                hasLetter = true
                if (!ch.isUpperCase()) return false
            }
        }
        return hasLetter
    }

    private fun isEligibleVietnameseCore(
        core: String,
        lowerCore: String,
        protectedWords: Set<String>
    ): Boolean {
        if (core.isEmpty()) return false
        if (!isPureVietnameseLetters(core)) return false
        if (lowerCore in protectedWords && dict.isRealSyllableNormalized(lowerCore)) return false
        return true
    }

    /**
     * Zero-regex check: verifies every char is a Vietnamese alphabet letter
     * (excludes digits and non-Vietnamese Latin letters f, j, w, z).
     */
    private fun isPureVietnameseLetters(word: String): Boolean {
        if (word.isEmpty()) return false
        for (i in word.indices) {
            val ch = word[i]
            if (!ch.isLetter()) return false
            when (ch.lowercaseChar()) {
                'f', 'j', 'w', 'z' -> return false
            }
            // Reject non-Latin scripts (CJK, Cyrillic, etc.)
            if (ch.code > 0x1EF9) return false
        }
        return true
    }

    private fun buildProtectedWordSet(properNouns: Collection<String>): Set<String> {
        if (properNouns.isEmpty()) return emptySet()
        val set = HashSet<String>(properNouns.size * 2)
        for (noun in properNouns) {
            val parts = noun.trim().split(' ')
            for (part in parts) {
                val p = part.trim()
                if (p.length >= 2) {
                    set.add(p.lowercase())
                }
            }
        }
        return set
    }

    private fun tokenize(text: String): List<WordToken> {
        val result = ArrayList<WordToken>(text.length / 5 + 4)
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && text[i] == ' ') i++
            if (i >= n) break
            var j = i
            while (j < n && text[j] != ' ') j++

            val raw = text.substring(i, j)
            var start = 0
            var end = raw.length
            while (start < end && !raw[start].isLetterOrDigit()) start++
            while (end > start && !raw[end - 1].isLetterOrDigit()) end--

            result.add(
                WordToken(
                    leadingPunct = raw.substring(0, start),
                    core = raw.substring(start, end),
                    trailingPunct = raw.substring(end)
                )
            )
            i = j
        }
        return result
    }
}

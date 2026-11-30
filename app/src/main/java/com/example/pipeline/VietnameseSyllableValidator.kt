package com.example.pipeline

import java.text.Normalizer

/**
 * Step 2 — Rule-Based Vietnamese Phonotactic Syllable Validator.
 *
 * Validates Vietnamese syllables purely from phonological and orthographic rules
 * (no exhaustive manual word list required):
 * 1. Optional initial consonant (onset):
 *    `b, c, ch, d, đ, g, gh, gi, h, k, kh, l, m, n, ng, ngh, nh, p, ph, qu, r, s, t, th, tr, v, x` or empty.
 *    Enforces Vietnamese spelling rules (`k/gh/ngh` before `i/e/ê/y`; `c/g/ng` never before `e/ê/i/y`).
 * 2. Vowel nucleus (single vowel, diphthong, or triphthong) with at most 1 tone mark.
 * 3. Optional coda: `c, ch, m, n, ng, nh, p, t` or empty, with nucleus-coda compatibility.
 * 4. Strict stop-coda tone rule: syllables ending in `c, ch, p, t` may ONLY carry sắc (`´`) or nặng (`.`).
 */
object VietnameseSyllableValidator {

    enum class Tone {
        NGANG,
        HUYEN,
        SAC,
        HOI,
        NGA,
        NANG
    }

    enum class PairStatus {
        /** At least one token is phonotactically invalid, while `A + B` IS a valid syllable (e.g. "ng ày", "Ng ười", "th ường"). */
        INVALID_FRAGMENT_JOIN,
        /** Both A and B are valid independent syllables forming a common/protected phrase (e.g. "ba ba", "người ta", "có thể"). */
        PROTECTED_SEPARATE,
        /** Both A and B are valid syllables, `A + B` is ALSO valid, and `"A B"` is not a common compound (e.g. "xu yên" -> "xuyên"). */
        AMBIGUOUS_SUSPICIOUS,
        /** Normal adjacent words that cannot combine into a single valid syllable. */
        NORMAL
    }

    private val THREE_CHAR_ONSETS = setOf("ngh")
    private val TWO_CHAR_ONSETS = setOf("ch", "gh", "gi", "kh", "ng", "nh", "ph", "qu", "th", "tr")
    private val ONE_CHAR_ONSETS = setOf("b", "c", "d", "đ", "g", "h", "k", "l", "m", "n", "p", "r", "s", "t", "v", "x")

    private val TWO_CHAR_CODAS = setOf("ch", "ng", "nh")
    private val ONE_CHAR_CODAS = setOf("c", "m", "n", "p", "t")
    private val STOP_CODAS = setOf("c", "ch", "p", "t")

    // Valid toneless open vowel nuclei (no final consonant)
    private val VALID_OPEN_NUCLEI = setOf(
        // Single vowels (note: ă and â cannot stand open)
        "a", "e", "ê", "i", "o", "ô", "ơ", "u", "ư", "y",
        // Diphthongs & vowel + semivowel
        "ai", "ao", "au", "ay", "âu", "ây",
        "eo", "êu",
        "ia", "iu",
        "oa", "oe", "oi", "ôi", "ơi",
        "ua", "uê", "ui", "uơ", "uy",
        "ưa", "ưi", "ưu",
        "ya",
        // Triphthongs
        "iêu", "yêu",
        "oai", "oao", "oay", "oeo",
        "uai", "uay", "uây", "uôi", "uya", "uyu",
        "ươi", "ươu"
    )

    // Valid toneless nuclei before palatals (`ch`, `nh`)
    private val VALID_PALATAL_CODA_NUCLEI = setOf(
        "a", "ê", "i", "y", "oa", "uê", "uy"
    )

    // Valid toneless nuclei before velars (`c`, `ng`)
    private val VALID_VELAR_CODA_NUCLEI = setOf(
        "a", "ă", "â", "e", "iê", "yê", "o", "oo", "ô", "u", "uâ", "uô", "ư", "ươ", "oa", "oă", "uê", "uyê"
    )

    // Valid toneless nuclei before labials (`m`, `p`)
    private val VALID_LABIAL_CODA_NUCLEI = setOf(
        "a", "ă", "â", "e", "ê", "i", "iê", "yê", "o", "ô", "ơ", "u", "uô", "ư", "ươ",
        "oa", "oă", "oe", "uâ", "uê", "uy"
    )

    // Valid toneless nuclei before alveolars (`n`, `t`)
    private val VALID_ALVEOLAR_CODA_NUCLEI = setOf(
        "a", "ă", "â", "e", "ê", "i", "iê", "yê", "o", "ô", "ơ", "u", "uâ", "uê", "uô",
        "uy", "uyê", "ư", "ươ", "oa", "oă", "oe", "y"
    )

    // Special valid toneless vowel shapes after `qu` (where the `u` in `qu` serves as the labiovelar glide)
    private val VALID_QU_OPEN_NUCLEI = setOf(
        "a", "ai", "ao", "au", "ay", "ây", "e", "eo", "ê", "êu", "i", "o", "ô", "ơ", "y", "ya", "yu"
    )
    private val VALID_QU_CLOSED_NUCLEI = setOf(
        "a", "ă", "â", "e", "ê", "i", "iê", "o", "ô", "ơ", "y", "yê"
    )

    // Zero-onset rhymes that only exist in real Vietnamese with an initial consonant (not standalone)
    private val INVALID_ZERO_ONSET_NUCLEI = setOf(
        "ươi", "ươu", "uôi", "uây", "uay", "uai", "uya", "uyu", "uyê",
        "iê", "iêu", "ia", "iu",
        "uô", "uâ", "uơ", "ua", "ưa", "ưi", "ưu"
    )

    // Explicit protected two-word pairs that MUST NEVER be merged
    val PROTECTED_WORD_PAIRS: Set<String> = hashSetOf(
        "ba ba", "người ta", "có thể", "đi chợ", "hôm nay", "ngày mai", "hôm qua",
        "của tôi", "cho tôi", "chú ý", "có lẽ", "có vẻ", "vì vậy", "như vậy"
    )

    /**
     * Returns `true` iff [raw] is a phonotactically and orthographically valid Vietnamese syllable.
     */
    fun isValidSyllable(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 8) return false

        val nfc = if (Normalizer.isNormalized(trimmed, Normalizer.Form.NFC)) {
            trimmed.lowercase()
        } else {
            Normalizer.normalize(trimmed, Normalizer.Form.NFC).lowercase()
        }

        // Reject any non-Vietnamese letter (digits, punctuation, f/j/w/z, non-Latin scripts)
        for (ch in nfc) {
            if (!ch.isLetter() || ch.code > 0x1EF9) return false
            when (ch) {
                'f', 'j', 'w', 'z' -> return false
            }
        }

        // Extract tone mark(s) & toneless base string preserving ă, â, đ, ê, ô, ơ, ư
        var tone = Tone.NGANG
        var toneCount = 0
        val tonelessBuilder = StringBuilder(nfc.length)
        for (ch in nfc) {
            val (base, chTone) = stripToneKeepVowelShape(ch)
            tonelessBuilder.append(base)
            if (chTone != Tone.NGANG) {
                tone = chTone
                toneCount++
                if (toneCount > 1) return false
            }
        }

        val toneless = tonelessBuilder.toString()
        if (toneless.isEmpty()) return false

        // 1. Parse longest matching onset
        val onset: String
        var remainder: String
        when {
            toneless.length >= 3 && toneless.substring(0, 3) in THREE_CHAR_ONSETS -> {
                onset = toneless.substring(0, 3)
                remainder = toneless.substring(3)
            }
            toneless.length >= 2 && toneless.substring(0, 2) in TWO_CHAR_ONSETS -> {
                onset = toneless.substring(0, 2)
                remainder = toneless.substring(2)
            }
            toneless.substring(0, 1) in ONE_CHAR_ONSETS -> {
                onset = toneless.substring(0, 1)
                remainder = toneless.substring(1)
            }
            else -> {
                onset = ""
                remainder = toneless
            }
        }

        // Special handling for `gi`: if remainder is empty or starts with a coda (e.g. "gì", "gìn", "gỉ"),
        // then the `i` inside `gi` acts as the vowel nucleus itself.
        if (onset == "gi" && (remainder.isEmpty() || !isBaseVowel(remainder[0]))) {
            remainder = "i$remainder"
        }

        // Must have a non-empty rhyme with at least one vowel
        if (remainder.isEmpty()) return false

        // 2. Enforce Vietnamese onset-vowel orthographic rules
        val firstRhymeChar = remainder[0]
        if (!isBaseVowel(firstRhymeChar)) return false

        when (onset) {
            "k", "gh", "ngh" -> {
                if (firstRhymeChar !in setOf('e', 'ê', 'i', 'y')) return false
            }
            "c", "g", "ng" -> {
                if (firstRhymeChar in setOf('e', 'ê', 'i', 'y')) return false
            }
            "p" -> {
                // Native Vietnamese doesn't have bare `p` onset except loanwords/onomatopoeia like "pin", "pa"
                // Allow valid rhyme shapes so loanwords aren't falsely flagged
            }
        }

        // 3. Split rhyme into (nucleus, coda)
        val coda: String
        val nucleus: String
        when {
            remainder.length >= 3 && remainder.substring(remainder.length - 2) in TWO_CHAR_CODAS -> {
                coda = remainder.substring(remainder.length - 2)
                nucleus = remainder.substring(0, remainder.length - 2)
            }
            remainder.length >= 2 && remainder.substring(remainder.length - 1) in ONE_CHAR_CODAS -> {
                coda = remainder.substring(remainder.length - 1)
                nucleus = remainder.substring(0, remainder.length - 1)
            }
            else -> {
                coda = ""
                nucleus = remainder
            }
        }

        if (nucleus.isEmpty()) return false
        // Every character in nucleus must be a base Vietnamese vowel
        for (ch in nucleus) {
            if (!isBaseVowel(ch)) return false
        }

        // 4. Strict Stop-Coda Tone Rule: ending in `c, ch, p, t` MUST carry sắc or nặng tone only!
        if (coda in STOP_CODAS && tone != Tone.SAC && tone != Tone.NANG) {
            return false
        }

        // 5. Special orthographic validation for `qu` and `gi`
        if (onset == "qu") {
            return if (coda.isEmpty()) {
                nucleus in VALID_QU_OPEN_NUCLEI
            } else {
                isValidQuClosedRhyme(nucleus, coda)
            }
        }

        if (onset == "gi" && coda.isNotEmpty() && nucleus == "ê") {
            // `giết`, `giếng`, `giền`, `giếm`, `giếc` represent `gi + iê + coda`
            return coda in setOf("c", "m", "n", "ng", "p", "t")
        }

        // 6. Zero-onset constraints (reject broken vowel-only tails like "ười", "ường", "iền", "uổi")
        if (onset.isEmpty()) {
            if (nucleus in INVALID_ZERO_ONSET_NUCLEI) return false
            if (nucleus == "ươ") {
                when (coda) {
                    "ng" -> if (tone != Tone.NGANG) return false // only "ương" exists standalone, never "ường/ướng/ưởng/ưỡng/ượng"
                    "c", "t" -> if (tone != Tone.SAC) return false // "ước", "ướt" only, never "ược", "ượt"
                    "m" -> if (tone != Tone.NGANG && tone != Tone.SAC) return false // "ươm", "ướm"
                    "n" -> if (tone != Tone.NGANG && tone != Tone.NGA) return false // "ươn", "ưỡn"
                    else -> return false
                }
            }
        }

        // 7. Standard nucleus + coda compatibility check
        return when (coda) {
            "" -> nucleus in VALID_OPEN_NUCLEI
            "ch", "nh" -> nucleus in VALID_PALATAL_CODA_NUCLEI
            "c", "ng" -> nucleus in VALID_VELAR_CODA_NUCLEI
            "m", "p" -> nucleus in VALID_LABIAL_CODA_NUCLEI
            "n", "t" -> nucleus in VALID_ALVEOLAR_CODA_NUCLEI
            else -> false
        }
    }

    /**
     * Classifies an adjacent token pair `(tokenA, tokenB)` according to Step 2 rules:
     * - If either token is phonotactically invalid AND `A + B` is a valid syllable -> [PairStatus.INVALID_FRAGMENT_JOIN].
     * - If `"A B"` is a known common compound/protected pair -> [PairStatus.PROTECTED_SEPARATE].
     * - If both are valid AND `A + B` is also valid AND not a known compound -> [PairStatus.AMBIGUOUS_SUSPICIOUS].
     * - Otherwise -> [PairStatus.NORMAL].
     */
    fun classifyPair(
        tokenA: String,
        tokenB: String,
        dict: OfflineVietnameseDict = OfflineVietnameseDict
    ): PairStatus {
        val a = tokenA.trim().lowercase()
        val b = tokenB.trim().lowercase()
        if (a.isEmpty() || b.isEmpty()) return PairStatus.NORMAL

        val validA = isValidSyllable(a)
        val validB = isValidSyllable(b)
        val merged = a + b
        val validMerged = merged.length <= 8 && isValidSyllable(merged)

        if ((!validA || !validB) && validMerged) {
            return PairStatus.INVALID_FRAGMENT_JOIN
        }

        if (validA && validB) {
            if ("$a $b" in PROTECTED_WORD_PAIRS || (dict.isLoaded && dict.getBigramBonusNormalized(a, b) > 0)) {
                return PairStatus.PROTECTED_SEPARATE
            }
            if (validMerged) {
                return PairStatus.AMBIGUOUS_SUSPICIOUS
            }
        }

        return PairStatus.NORMAL
    }

    private fun isValidQuClosedRhyme(nucleus: String, coda: String): Boolean {
        if (nucleus !in VALID_QU_CLOSED_NUCLEI) return false
        return when (coda) {
            "ch", "nh" -> nucleus in setOf("a", "ê", "i", "y")
            "c", "ng" -> nucleus in setOf("a", "ă", "â", "e", "o", "ô", "yê")
            "m", "p" -> nucleus in setOf("a", "ă", "â", "e", "ê", "i", "o", "ô", "ơ")
            "n", "t" -> nucleus in setOf("a", "ă", "â", "e", "ê", "i", "o", "ô", "ơ", "y", "yê")
            else -> false
        }
    }

    private fun isBaseVowel(ch: Char): Boolean {
        return ch == 'a' || ch == 'ă' || ch == 'â' ||
            ch == 'e' || ch == 'ê' || ch == 'i' ||
            ch == 'o' || ch == 'ô' || ch == 'ơ' ||
            ch == 'u' || ch == 'ư' || ch == 'y'
    }

    /**
     * Maps any accented Vietnamese lowercase character to its toneless vowel/consonant base
     * (preserving `ă, â, đ, ê, ô, ơ, ư`) and its [Tone].
     */
    private fun stripToneKeepVowelShape(ch: Char): Pair<Char, Tone> {
        return when (ch) {
            'à' -> 'a' to Tone.HUYEN
            'á' -> 'a' to Tone.SAC
            'ả' -> 'a' to Tone.HOI
            'ã' -> 'a' to Tone.NGA
            'ạ' -> 'a' to Tone.NANG

            'ằ' -> 'ă' to Tone.HUYEN
            'ắ' -> 'ă' to Tone.SAC
            'ẳ' -> 'ă' to Tone.HOI
            'ẵ' -> 'ă' to Tone.NGA
            'ặ' -> 'ă' to Tone.NANG

            'ầ' -> 'â' to Tone.HUYEN
            'ấ' -> 'â' to Tone.SAC
            'ẩ' -> 'â' to Tone.HOI
            'ẫ' -> 'â' to Tone.NGA
            'ậ' -> 'â' to Tone.NANG

            'è' -> 'e' to Tone.HUYEN
            'é' -> 'e' to Tone.SAC
            'ẻ' -> 'e' to Tone.HOI
            'ẽ' -> 'e' to Tone.NGA
            'ẹ' -> 'e' to Tone.NANG

            'ề' -> 'ê' to Tone.HUYEN
            'ế' -> 'ê' to Tone.SAC
            'ể' -> 'ê' to Tone.HOI
            'ễ' -> 'ê' to Tone.NGA
            'ệ' -> 'ê' to Tone.NANG

            'ì' -> 'i' to Tone.HUYEN
            'í' -> 'i' to Tone.SAC
            'ỉ' -> 'i' to Tone.HOI
            'ĩ' -> 'i' to Tone.NGA
            'ị' -> 'i' to Tone.NANG

            'ò' -> 'o' to Tone.HUYEN
            'ó' -> 'o' to Tone.SAC
            'ỏ' -> 'o' to Tone.HOI
            'õ' -> 'o' to Tone.NGA
            'ọ' -> 'o' to Tone.NANG

            'ồ' -> 'ô' to Tone.HUYEN
            'ố' -> 'ô' to Tone.SAC
            'ổ' -> 'ô' to Tone.HOI
            'ỗ' -> 'ô' to Tone.NGA
            'ộ' -> 'ô' to Tone.NANG

            'ờ' -> 'ơ' to Tone.HUYEN
            'ớ' -> 'ơ' to Tone.SAC
            'ở' -> 'ơ' to Tone.HOI
            'ỡ' -> 'ơ' to Tone.NGA
            'ợ' -> 'ơ' to Tone.NANG

            'ù' -> 'u' to Tone.HUYEN
            'ú' -> 'u' to Tone.SAC
            'ủ' -> 'u' to Tone.HOI
            'ũ' -> 'u' to Tone.NGA
            'ụ' -> 'u' to Tone.NANG

            'ừ' -> 'ư' to Tone.HUYEN
            'ứ' -> 'ư' to Tone.SAC
            'ử' -> 'ư' to Tone.HOI
            'ữ' -> 'ư' to Tone.NGA
            'ự' -> 'ư' to Tone.NANG

            'ỳ' -> 'y' to Tone.HUYEN
            'ý' -> 'y' to Tone.SAC
            'ỷ' -> 'y' to Tone.HOI
            'ỹ' -> 'y' to Tone.NGA
            'ỵ' -> 'y' to Tone.NANG

            else -> ch to Tone.NGANG
        }
    }
}

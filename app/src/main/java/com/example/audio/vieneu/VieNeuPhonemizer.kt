package com.example.audio.vieneu

import java.text.Normalizer
import java.util.Locale

/**
 * Pure-Kotlin Vietnamese + English IPA Grapheme-to-Phoneme (G2P) converter
 * matching the exact 81-symbol `config.json` vocabulary of VieNeu-TTS v3 Nano
 * (`sea-g2p` / eSpeak-ng Northern Vietnamese IPA scheme).
 *
 * Verified tone markers in `config.json` vocab:
 * - Ngang (level): unmarked `""`
 * - Huyền (grave): `"2"` (e.g. `là` -> `lˈaː2`, `nghìn` -> `ŋˈi2n`)
 * - Sắc (acute): `"ɜ"` (U+025C, e.g. `giá` -> `zˈaːɜ`, `bốn` -> `bˈoɜn`, `ét` -> `ˈɛɜt̪`)
 * - Hỏi (hook): `"4"` (e.g. `điểm` -> `ɗˈiɛ4m`, `phẩy` -> `fˈəɪ4`)
 * - Ngã (tilde): `"5"` (e.g. `hãy` -> `hˈa5j`, `mũ` -> `mˈu5`)
 * - Nặng (dot below): `"6"` (e.g. `một` -> `mˈo6t̪`, `dịch` -> `zˈi6c`)
 */
object VieNeuPhonemizer {

    private val EMOTION_TAG_REGEX = Regex("<\\|emotion_([1-9])\\|>")

    private val DEFAULT_EMOTION_TAGS = mapOf(
        "<|emotion_1|>" to "①",
        "<|emotion_2|>" to "②",
        "<|emotion_3|>" to "③",
        "<|emotion_4|>" to "④",
        "<|emotion_5|>" to "⑤",
        "<|emotion_6|>" to "⑥",
        "<|emotion_7|>" to "⑦",
        "<|emotion_8|>" to "⑧",
        "<|emotion_9|>" to "⑨"
    )

    private val TOKEN_REGEX = Regex("[\\p{L}']+|[①②③④⑤⑥⑦⑧⑨]|[!,.?\\-]")

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Converts normalized Vietnamese/mixed text into an IPA phoneme string
     * ready for VieNeu-TTS v3 Nano encoding.
     */
    fun phonemize(
        normalizedText: String,
        emotionTags: Map<String, String> = DEFAULT_EMOTION_TAGS
    ): String {
        if (normalizedText.isBlank()) return ""

        // Map `<|emotion_k|>` tags to single circled-digit tokens (matching v3nano.py)
        val withEmotions = EMOTION_TAG_REGEX.replace(normalizedText) { m ->
            val tag = m.value
            val mapped = emotionTags[tag] ?: DEFAULT_EMOTION_TAGS[tag] ?: ""
            if (mapped.isNotEmpty()) " $mapped " else " "
        }

        val tokens = TOKEN_REGEX.findAll(withEmotions).map { it.value }.toList()
        if (tokens.isEmpty()) return ""

        val out = StringBuilder(tokens.size * 6)
        for (tok in tokens) {
            when {
                tok.length == 1 && tok[0] in setOf('!', ',', '.', '?', '-') -> {
                    out.append(tok)
                }
                tok.length == 1 && tok[0] in '①'..'⑨' -> {
                    if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                    out.append(tok)
                }
                else -> {
                    val ipa = phonemizeWord(tok)
                    if (ipa.isNotEmpty()) {
                        if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                        out.append(ipa)
                    }
                }
            }
        }
        return out.toString().trim()
    }

    /**
     * Encodes an IPA phoneme string into token IDs `[bos, ..., eos]`
     * strictly using `config.json`'s vocab map.
     */
    fun encodeToIds(
        phonemes: String,
        vocab: Map<String, Int>,
        bosId: Int = 1,
        eosId: Int = 2
    ): LongArray {
        val ids = ArrayList<Long>(phonemes.length + 2)
        ids.add(bosId.toLong())
        for (ch in phonemes) {
            val key = ch.toString()
            val id = vocab[key]
            if (id != null) {
                ids.add(id.toLong())
            }
        }
        ids.add(eosId.toLong())
        return ids.toLongArray()
    }

    // -------------------------------------------------------------------------
    // Word Dispatch: Vietnamese vs English Loanword
    // -------------------------------------------------------------------------

    internal fun phonemizeWord(rawWord: String): String {
        val nfc = Normalizer.normalize(rawWord, Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .trim('\'')
        if (nfc.isEmpty()) return ""

        // 1. Direct English / tech lexicon hit (when word has no Vietnamese diacritics)
        if (!hasVietnameseDiacritic(nfc)) {
            ENGLISH_LEXICON[nfc]?.let { return it }
        }

        // 2. Try Vietnamese syllable G2P
        val viIpa = phonemizeVietnameseSyllable(nfc)
        if (viIpa != null) return viIpa

        // 3. Fallback: rule-based English G2P (for multisyllabic or foreign loanwords)
        return phonemizeEnglishFallback(nfc)
    }

    private fun hasVietnameseDiacritic(word: String): Boolean {
        for (ch in word) {
            if (ch == 'đ' || ch in BASE_TONE_MAP) return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // Northern Vietnamese Syllable G2P (sea-g2p / eSpeak-ng vi compatible)
    // -------------------------------------------------------------------------

    private data class StrippedTone(
        val baseVowel: String, // e.g. "a", "ă", "â", "e", "ê", "i", "o", "ô", "ơ", "u", "ư", "y"
        val toneCode: String   // "", "2", "ɜ", "4", "5", "6"
    )

    internal fun phonemizeVietnameseSyllable(word: String): String? {
        if (word.isEmpty()) return null

        // Step 1: Extract tone mark and strip tone from every vowel while preserving vowel quality (ă, â, ê, ô, ơ, ư)
        var tone = ""
        val stripped = StringBuilder(word.length)
        for (ch in word) {
            val info = BASE_TONE_MAP[ch]
            if (info != null) {
                if (info.toneCode.isNotEmpty()) tone = info.toneCode
                stripped.append(info.baseVowel)
            } else {
                stripped.append(ch)
            }
        }
        val plain = stripped.toString()

        // Must only contain valid Vietnamese alphabet letters
        for (ch in plain) {
            if (ch !in VALID_VI_LETTERS) return null
        }

        // Step 2: Parse Onset (Initial Consonant)
        var onsetIpa = ""
        var rest = plain
        var medialGlide = ""

        when {
            plain.startsWith("ngh") -> { onsetIpa = "ŋ"; rest = plain.substring(3) }
            plain.startsWith("ng") -> { onsetIpa = "ŋ"; rest = plain.substring(2) }
            plain.startsWith("nh") -> { onsetIpa = "ɲ"; rest = plain.substring(2) }
            plain.startsWith("ch") -> { onsetIpa = "tʃ"; rest = plain.substring(2) }
            plain.startsWith("tr") -> { onsetIpa = "tʃ"; rest = plain.substring(2) }
            plain.startsWith("kh") -> { onsetIpa = "x"; rest = plain.substring(2) }
            plain.startsWith("ph") -> { onsetIpa = "f"; rest = plain.substring(2) }
            plain.startsWith("th") -> { onsetIpa = "t"; rest = plain.substring(2) }
            plain.startsWith("gh") -> { onsetIpa = "ɣ"; rest = plain.substring(2) }
            plain.startsWith("qu") && plain.length > 2 -> {
                onsetIpa = "k"
                medialGlide = "w"
                rest = plain.substring(2)
            }
            plain.startsWith("gi") -> {
                onsetIpa = "z"
                val afterGi = plain.substring(2)
                rest = if (afterGi.isEmpty()) {
                    // "gi" / "gì" / "gỉ"
                    "i"
                } else if (afterGi[0] == 'ê') {
                    // "giếng", "giết" -> vowel nucleus is "iê"
                    "i$afterGi"
                } else if (isVowelChar(afterGi[0])) {
                    // "giá", "giao", "giường", "giữa" -> "gi" is pure onset /z/
                    afterGi
                } else {
                    // "gìn", "gỉn" -> "i" is the vowel nucleus
                    "i$afterGi"
                }
            }
            else -> {
                val c0 = plain[0]
                val singleOnset = SINGLE_ONSET_MAP[c0]
                if (singleOnset != null) {
                    onsetIpa = singleOnset
                    rest = plain.substring(1)
                }
            }
        }

        if (rest.isEmpty()) return null

        // Step 3: Parse Coda (Final Consonant)
        var codaIpa = ""
        var rhyme = rest
        when {
            rhyme.length >= 3 && rhyme.endsWith("ng") -> {
                codaIpa = "ŋ"
                rhyme = rhyme.dropLast(2)
            }
            rhyme.length >= 3 && rhyme.endsWith("nh") -> {
                codaIpa = "ɲ"
                rhyme = rhyme.dropLast(2)
            }
            rhyme.length >= 3 && rhyme.endsWith("ch") -> {
                codaIpa = "c"
                rhyme = rhyme.dropLast(2)
            }
            rhyme.length >= 2 && rhyme.last() in SINGLE_CODA_MAP -> {
                codaIpa = SINGLE_CODA_MAP.getValue(rhyme.last())
                rhyme = rhyme.dropLast(1)
            }
        }

        if (rhyme.isEmpty()) return null

        // Step 4: Medial labial glide (-o- before a/ă/e, -u- before â/ê/ơ/y/a/ă/e/i)
        if (medialGlide.isEmpty() && rhyme.length >= 2) {
            val first = rhyme[0]
            val second = rhyme[1]
            if (first == 'o' && second in setOf('a', 'ă', 'e')) {
                medialGlide = "w"
                rhyme = rhyme.substring(1)
            } else if (first == 'u' && second in setOf('â', 'ê', 'ơ', 'y', 'ă', 'e')) {
                medialGlide = "w"
                rhyme = rhyme.substring(1)
            } else if (first == 'u' && second == 'a' && codaIpa.isNotEmpty()) {
                medialGlide = "w"
                rhyme = rhyme.substring(1)
            } else if (first == 'u' && second == 'i' && rhyme.length > 2) {
                medialGlide = "w"
                rhyme = rhyme.substring(1)
            }
        }

        // Step 5: Map Vowel Nucleus + Final Off-glide (j / w)
        val (nucleusIpa, offGlide) = mapVietnameseRhyme(rhyme, codaIpa) ?: return null

        // Check if syllable has a valid vowel nucleus
        if (nucleusIpa.isEmpty()) return null

        // Assemble exact `sea-g2p` format:
        // onset + medialGlide + stress('ˈ' content / 'ˌ' function word) + nucleus + tone + offGlide + coda
        val stressMark = if (word in SECONDARY_STRESS_FUNCTION_WORDS) 'ˌ' else 'ˈ'
        return buildString {
            append(onsetIpa)
            append(medialGlide)
            append(stressMark)
            append(nucleusIpa)
            append(tone)
            append(offGlide)
            append(codaIpa)
        }
    }

    private fun mapVietnameseRhyme(rhyme: String, codaIpa: String): Pair<String, String>? {
        // Triphthongs (always open syllable, no consonant coda)
        if (codaIpa.isEmpty()) {
            when (rhyme) {
                "iêu", "yêu" -> return "iɛ" to "w"
                "ươi" -> return "yə" to "j"
                "ươu" -> return "yə" to "w"
                "uôi" -> return "uə" to "j"
                "oai" -> return "waː" to "j"
                "oay" -> return "wa" to "j"
                "oao" -> return "waː" to "w"
                "oeo" -> return "wɛ" to "w"
                "uyê" -> return "wiɛ" to ""
                "uya" -> return "wiɛ" to ""
                "uyu" -> return "wi" to "w"
            }
        }

        // Diphthongs with final consonant coda
        when (rhyme) {
            "iê", "yê" -> return "iɛ" to ""
            "ươ" -> return "yə" to ""
            "uô" -> return "uə" to ""
            "ia", "ya" -> if (codaIpa.isEmpty()) return "iɛ" to ""
            "ưa" -> if (codaIpa.isEmpty()) return "yə" to ""
            "ua" -> if (codaIpa.isEmpty()) return "uə" to ""
            "uy" -> return if (codaIpa.isEmpty()) "wi" to "" else "wi" to ""
        }

        // Diphthongs with vowel + glide (open syllable)
        if (codaIpa.isEmpty()) {
            when (rhyme) {
                "ai" -> return "aː" to "j"
                "ay" -> return "a" to "j"
                "ây" -> return "əɪ" to ""
                "ao" -> return "aː" to "w"
                "au" -> return "a" to "w"
                "âu" -> return "ə" to "w"
                "eo" -> return "ɛ" to "w"
                "êu" -> return "e" to "w"
                "iu" -> return "i" to "w"
                "oi" -> return "ɔ" to "j"
                "ôi" -> return "o" to "j"
                "ơi" -> return "əː" to "j"
                "ui" -> return "u" to "j"
                "ưi" -> return "y" to "j"
                "ưu" -> return "y" to "w"
                "yu" -> return "i" to "w"
                "oe" -> return "wɛ" to ""
                "oa" -> return "waː" to ""
            }
        }

        // Monophthongs
        if (rhyme.length == 1) {
            val ipa = when (rhyme[0]) {
                'a' -> when (codaIpa) {
                    "ɲ", "c" -> "a" // anh, ach -> short /a/
                    else -> "aː"
                }
                'ă' -> "a"
                'â' -> "ə"
                'e' -> "ɛ"
                'ê' -> "e"
                'i', 'y' -> "i"
                'o' -> "ɔ"
                'ô' -> "o"
                'ơ' -> "əː"
                'u' -> "u"
                'ư' -> "y"
                else -> return null
            }
            return ipa to ""
        }

        // Handle "oo" (xoong, boong)
        if (rhyme == "oo") return "ɔː" to ""

        return null
    }

    private fun isVowelChar(ch: Char): Boolean {
        return ch in setOf('a', 'ă', 'â', 'e', 'ê', 'i', 'o', 'ô', 'ơ', 'u', 'ư', 'y')
    }

    // -------------------------------------------------------------------------
    // English Fallback G2P (for embedded English words in Vietnamese books)
    // -------------------------------------------------------------------------

    private fun phonemizeEnglishFallback(word: String): String {
        val sb = StringBuilder(word.length + 4)
        sb.append('ˈ')
        var i = 0
        while (i < word.length) {
            val rem = word.substring(i)
            when {
                rem.startsWith("tion") -> { sb.append("ʃən"); i += 4 }
                rem.startsWith("sion") -> { sb.append("ʒən"); i += 4 }
                rem.startsWith("ch") -> { sb.append("tʃ"); i += 2 }
                rem.startsWith("sh") -> { sb.append("ʃ"); i += 2 }
                rem.startsWith("th") -> { sb.append("θ"); i += 2 }
                rem.startsWith("ph") -> { sb.append("f"); i += 2 }
                rem.startsWith("ng") -> { sb.append("ŋ"); i += 2 }
                rem.startsWith("qu") -> { sb.append("kw"); i += 2 }
                rem.startsWith("ck") -> { sb.append("k"); i += 2 }
                rem.startsWith("ee") || rem.startsWith("ea") -> { sb.append("iː"); i += 2 }
                rem.startsWith("oo") -> { sb.append("uː"); i += 2 }
                rem.startsWith("ou") || rem.startsWith("ow") -> { sb.append("aʊ"); i += 2 }
                rem.startsWith("ai") || rem.startsWith("ay") -> { sb.append("eɪ"); i += 2 }
                rem.startsWith("oi") || rem.startsWith("oy") -> { sb.append("ɔɪ"); i += 2 }
                rem.startsWith("ar") -> { sb.append("ɑːɹ"); i += 2 }
                rem.startsWith("er") || rem.startsWith("ir") || rem.startsWith("ur") -> { sb.append("ɜːɹ"); i += 2 }
                rem.startsWith("or") -> { sb.append("ɔːɹ"); i += 2 }
                else -> {
                    val ch = word[i]
                    val next = word.getOrNull(i + 1)
                    when (ch) {
                        'a' -> sb.append("æ")
                        'b' -> sb.append("b")
                        'c' -> sb.append(if (next in setOf('e', 'i', 'y')) "s" else "k")
                        'd' -> sb.append("d")
                        'e' -> if (i == word.lastIndex && word.length > 2) Unit else sb.append("ɛ")
                        'f' -> sb.append("f")
                        'g' -> sb.append(if (next in setOf('e', 'i', 'y')) "dʒ" else "ɡ")
                        'h' -> sb.append("h")
                        'i' -> sb.append("ɪ")
                        'j' -> sb.append("dʒ")
                        'k' -> sb.append("k")
                        'l' -> sb.append("l")
                        'm' -> sb.append("m")
                        'n' -> sb.append("n")
                        'o' -> sb.append("ɒ".replace('ɒ', 'ɔ'))
                        'p' -> sb.append("p")
                        'q' -> sb.append("k")
                        'r' -> sb.append("ɹ")
                        's' -> sb.append("s")
                        't' -> sb.append("t")
                        'u' -> sb.append("ʌ")
                        'v' -> sb.append("v")
                        'w' -> sb.append("w")
                        'x' -> sb.append("ks")
                        'y' -> sb.append(if (i == 0) "j" else "i")
                        'z' -> sb.append("z")
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }

    // -------------------------------------------------------------------------
    // Tables
    // -------------------------------------------------------------------------

    private val VALID_VI_LETTERS = setOf(
        'a', 'ă', 'â', 'b', 'c', 'd', 'đ', 'e', 'ê', 'g', 'h', 'i', 'k', 'l',
        'm', 'n', 'o', 'ô', 'ơ', 'p', 'q', 'r', 's', 't', 'u', 'ư', 'v', 'x', 'y'
    )

    // Vietnamese grammatical / function words that receive secondary stress `ˌ` in `sea-g2p`
    // (e.g. `là` -> `lˌaː2`, `từ` -> `t̪ˌy2`) so connected speech flows smoothly instead of
    // putting heavy primary stress `ˈ` on every single syllable.
    private val SECONDARY_STRESS_FUNCTION_WORDS = setOf(
        "là", "của", "và", "từ", "trong", "với", "cho", "để", "mà", "thì", "ở",
        "đã", "đang", "sẽ", "cũng", "nhưng", "hay", "hoặc", "vì", "nên", "rằng",
        "như", "về", "đến", "tới", "bằng", "theo", "này", "đó", "ấy", "kia",
        "một", "các", "những", "có", "được", "bị", "phải", "lại", "còn", "đều",
        "vẫn", "bởi", "tại", "vào", "ra", "lên", "xuống", "qua", "cùng", "rồi",
        "nữa", "khi", "lúc", "sau", "trước", "trên", "dưới", "cả", "mọi", "nào",
        "đây", "đấy", "vậy", "thế", "nếu", "tuy", "do", "tôi", "ta", "mình",
        "hắn", "nó", "họ", "chúng"
    )

    private val SINGLE_ONSET_MAP = mapOf(
        'b' to "b",
        'c' to "k",
        'd' to "z",
        'đ' to "ɗ",
        'g' to "ɣ",
        'h' to "h",
        'k' to "k",
        'l' to "l",
        'm' to "m",
        'n' to "n",
        'p' to "p",
        'r' to "ʐ",
        's' to "s",
        't' to "t̪",
        'v' to "v",
        'x' to "s"
    )

    private val SINGLE_CODA_MAP = mapOf(
        'm' to "m",
        'n' to "n",
        'p' to "p",
        't' to "t̪",
        'c' to "k"
    )

    private val ENGLISH_LEXICON = mapOf(
        "ai" to "ˌeɪˈaɪ",
        "android" to "ˈændɹɔɪd",
        "app" to "ˈæp",
        "apple" to "ˈæpəl",
        "audio" to "ˈɔːdioʊ",
        "bank" to "bˈæŋk",
        "bluetooth" to "blˈuːtuːθ",
        "book" to "bˈʊk",
        "chapter" to "tʃˈæptəɹ",
        "cloud" to "klˈaʊd",
        "code" to "kˈoʊd",
        "com" to "kˈɔm",
        "data" to "dˈeɪtə",
        "download" to "dˈaʊnloʊd",
        "ebook" to "ˈiːbʊk",
        "email" to "ˈiːmeɪl",
        "english" to "ˈɪŋɡlɪʃ",
        "epub" to "ˈiːpʌb",
        "example" to "ɛɡzˈæmpəl",
        "facebook" to "fˈeɪsbʊk",
        "file" to "fˈaɪl",
        "google" to "ɡˈuːɡəl",
        "hello" to "həlˈoʊ",
        "highlands" to "hˈaɪləndz",
        "internet" to "ˈɪntəɹnɛt",
        "ios" to "ˌaɪoʊˈɛs",
        "iphone" to "ˈaɪfoʊn",
        "java" to "dʒˈɑːvə",
        "json" to "dʒˈeɪsən",
        "kotlin" to "kˈɔtlɪn",
        "laptop" to "lˈæptɔp",
        "like" to "lˈaɪk",
        "link" to "lˈɪŋk",
        "live" to "lˈaɪv",
        "login" to "lˈɔɡɪn",
        "mail" to "mˈeɪl",
        "mart" to "mˈɑːɹt",
        "mobile" to "mˈoʊbaɪl",
        "model" to "mˈɔdəl",
        "music" to "mjˈuːzɪk",
        "nano" to "nˈænoʊ",
        "ocean" to "ˈoʊʃən",
        "offline" to "ɔflˈaɪn",
        "ok" to "ˌoʊkˈeɪ",
        "okay" to "ˌoʊkˈeɪ",
        "online" to "ɔnlˈaɪn",
        "onnx" to "ˈɔnɪks",
        "pay" to "pˈeɪ",
        "pdf" to "pˌiːdiːˈɛf",
        "phone" to "fˈoʊn",
        "podcast" to "pˈɔdkæst",
        "pro" to "pɹˈoʊ",
        "python" to "pˈaɪθɔn",
        "reader" to "ɹˈiːdəɹ",
        "review" to "ɹɪvjˈuː",
        "server" to "sˈɜːɹvəɹ",
        "shop" to "ʃˈɔp",
        "smart" to "smˈɑːɹt",
        "smartphone" to "smˈɑːɹtfoʊn",
        "sorry" to "sˈɔɹi",
        "spotify" to "spˈɔtɪfaɪ",
        "studio" to "stjˈuːdioʊ",
        "support" to "səpˈɔːɹt",
        "system" to "sˈɪstəm",
        "thank" to "θˈæŋk",
        "thanks" to "θˈæŋks",
        "tiktok" to "tˈɪktɔk",
        "time" to "tˈaɪm",
        "update" to "ʌpdˈeɪt",
        "video" to "vˈɪdioʊ",
        "voice" to "vˈɔɪs",
        "vyn" to "vˈɪn",
        "web" to "wˈɛb",
        "website" to "wˈɛbsaɪt",
        "wifi" to "wˈaɪfaɪ",
        "windows" to "wˈɪndoʊz",
        "youtube" to "jˈuːtuːb"
    )

    private val BASE_TONE_MAP: Map<Char, StrippedTone> = buildMap {
        fun addGroup(base: String, ngang: Char, huyen: Char, sac: Char, hoi: Char, nga: Char, nang: Char) {
            put(ngang, StrippedTone(base, ""))
            put(huyen, StrippedTone(base, "2"))
            put(sac, StrippedTone(base, "ɜ"))
            put(hoi, StrippedTone(base, "4"))
            put(nga, StrippedTone(base, "5"))
            put(nang, StrippedTone(base, "6"))
        }
        addGroup("a", 'a', 'à', 'á', 'ả', 'ã', 'ạ')
        addGroup("ă", 'ă', 'ằ', 'ắ', 'ẳ', 'ẵ', 'ặ')
        addGroup("â", 'â', 'ầ', 'ấ', 'ẩ', 'ẫ', 'ậ')
        addGroup("e", 'e', 'è', 'é', 'ẻ', 'ẽ', 'ẹ')
        addGroup("ê", 'ê', 'ề', 'ế', 'ể', 'ễ', 'ệ')
        addGroup("i", 'i', 'ì', 'í', 'ỉ', 'ĩ', 'ị')
        addGroup("o", 'o', 'ò', 'ó', 'ỏ', 'õ', 'ọ')
        addGroup("ô", 'ô', 'ồ', 'ố', 'ổ', 'ỗ', 'ộ')
        addGroup("ơ", 'ơ', 'ờ', 'ớ', 'ở', 'ỡ', 'ợ')
        addGroup("u", 'u', 'ù', 'ú', 'ủ', 'ũ', 'ụ')
        addGroup("ư", 'ư', 'ừ', 'ứ', 'ử', 'ữ', 'ự')
        addGroup("y", 'y', 'ỳ', 'ý', 'ỷ', 'ỹ', 'ỵ')
    }
}

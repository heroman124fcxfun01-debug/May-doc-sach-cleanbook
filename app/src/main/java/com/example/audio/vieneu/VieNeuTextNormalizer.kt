package com.example.audio.vieneu

import android.content.Context
import java.text.Normalizer
import java.util.Locale

/**
 * Bộ chuẩn hóa văn bản tiếng Việt / Anh cho VieNeu-TTS v3 Nano,
 * chuyển thể từ pipeline chuẩn hóa đa tầng (/vi/vi_mod.rs, num2vi.rs, num2en.rs,
 * datestime.rs, units.rs, misc.rs, technical.rs, translit.rs, brands.tsv).
 */
object VieNeuTextNormalizer {

    private data class BrandRule(
        val regex: Regex,
        val replacement: String,
        val length: Int
    )

    @Volatile
    private var loadedBrandRules: List<BrandRule>? = null

    private val defaultBrandPairs = listOf(
        "zalo pay" to "da lô pay",
        "zalopay" to "da lô pay",
        "zalo" to "da lô",
        "momo" to "mô mô",
        "vinmomo" to "vyn mô mô",
        "bvbank" to "bê vê bank",
        "tpbank" to "tê phê bank",
        "tp bank" to "tê phê bank",
        "oceanbank" to "ocean bank",
        "shinhan" to "sin han",
        "vietcombank" to "việt com bank",
        "napas" to "na pát",
        "viettel" to "việt theo",
        "highlands" to "highlands",
        "airbnb" to "air bi en bi",
        "futa" to "phu ta",
        "vnpay" to "vê en pay",
        "misa" to "mi sa",
        "gomo" to "gô mô",
        "co.opmart" to "cô óp mart",
        "coopmart" to "cô óp mart"
    )

    fun ensureBrandsLoaded(context: Context) {
        if (loadedBrandRules != null) return
        synchronized(this) {
            if (loadedBrandRules != null) return
            val pairs = runCatching {
                context.assets.open("vieneu_nano/brands.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.mapNotNull { raw ->
                        val line = raw.trim()
                        if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
                        val parts = line.split('\t')
                        if (parts.size < 2) return@mapNotNull null
                        val k = parts[0].trim()
                        val v = parts[1].trim()
                        if (k.isEmpty() || v.isEmpty()) null else k to v
                    }.toList()
                }
            }.getOrDefault(defaultBrandPairs)
            loadedBrandRules = compileBrandRules(pairs.ifEmpty { defaultBrandPairs })
        }
    }

    private fun getBrandRules(): List<BrandRule> {
        loadedBrandRules?.let { return it }
        return synchronized(this) {
            loadedBrandRules ?: compileBrandRules(defaultBrandPairs).also { loadedBrandRules = it }
        }
    }

    private fun compileBrandRules(pairs: List<Pair<String, String>>): List<BrandRule> {
        return pairs
            .sortedByDescending { it.first.length }
            .map { (brand, reading) ->
                val escaped = brand.split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
                BrandRule(
                    regex = Regex("(?i)(?<![\\p{L}\\p{N}])$escaped(?![\\p{L}\\p{N}])"),
                    replacement = reading,
                    length = brand.length
                )
            }
    }

    // -------------------------------------------------------------------------
    // Public Entry Point
    // -------------------------------------------------------------------------

    fun normalize(rawText: String, context: Context? = null): String {
        if (context != null) ensureBrandsLoaded(context)
        if (rawText.isBlank()) return ""

        var t = Normalizer.normalize(rawText, Normalizer.Form.NFC)
        t = sanitizeTypography(t)
        t = transliterateForeignLatin(t)
        t = expandUrlsAndEmails(t)
        t = applyBrandRules(t)
        t = expandInlineSuperscripts(t)
        t = expandDatesAndTimes(t)
        t = expandPhoneNumbers(t)
        t = expandCurrencies(t)
        t = expandPercentagesAndRanges(t)
        t = expandUnits(t)
        t = expandRomanNumerals(t)
        t = expandAbbreviations(t)
        t = expandMathAndSymbols(t)
        t = expandDecimalAndIntegerNumbers(t)
        t = cleanupWhitespaceAndPunctuation(t)
        return t
    }

    /**
     * Exact port of `punc_norm` from `phonemize_text.py`:
     * - Short utterances (< 5 words): strip trailing `[.,!?;:…]+` and append `.`
     *   (prevents unnatural pitch spikes / choppy cadence on short clauses or titles).
     * - Longer utterances: ensure terminal punctuation in `[,.!?]`.
     */
    fun puncNorm(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return if (words.size < 5) {
            val stripped = trimmed.trimEnd('.', ',', '!', '?', ';', ':', '…')
            if (stripped.isEmpty()) "" else "$stripped."
        } else {
            if (trimmed.last() in setOf(',', '.', '!', '?')) trimmed else "$trimmed."
        }
    }

    /**
     * Tách đoạn văn thành các đoạn ngắn <= [maxChars] ký tự để đưa vào VieNeu-TTS v3 Nano
     * (tương ứng `chunk_text(..., max_chars=140)` trong `v3nano.py`).
     */
    fun chunkTextForNano(text: String, maxChars: Int = 140): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()
        val limit = maxChars.coerceIn(48, 220)

        val chunks = mutableListOf<String>()
        val paragraphs = cleaned.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }

        for (para in paragraphs) {
            val sentences = splitByRegexKeepDelimiter(para, RE_SENTENCE_SPLIT)
            val current = StringBuilder()

            for (sentence in sentences) {
                val s = sentence.trim()
                if (s.isEmpty()) continue

                if (s.length > limit) {
                    if (current.isNotEmpty()) {
                        chunks.add(current.toString().trim())
                        current.setLength(0)
                    }
                    chunks.addAll(splitOversizedSentence(s, limit))
                } else if (current.isEmpty()) {
                    current.append(s)
                } else if (current.length + 1 + s.length <= limit) {
                    current.append(' ').append(s)
                } else {
                    chunks.add(current.toString().trim())
                    current.setLength(0)
                    current.append(s)
                }
            }
            if (current.isNotEmpty()) {
                chunks.add(current.toString().trim())
            }
        }
        return chunks.filter { it.isNotBlank() }
    }

    private fun splitOversizedSentence(sentence: String, limit: Int): List<String> {
        val clauses = splitByRegexKeepDelimiter(sentence, RE_CLAUSE_SPLIT)
        val result = mutableListOf<String>()
        val buf = StringBuilder()

        for (clause in clauses) {
            val c = clause.trim()
            if (c.isEmpty()) continue
            if (c.length > limit) {
                if (buf.isNotEmpty()) {
                    result.add(buf.toString().trim())
                    buf.setLength(0)
                }
                result.addAll(splitByWords(c, limit))
            } else if (buf.isEmpty()) {
                buf.append(c)
            } else if (buf.length + 1 + c.length <= limit) {
                buf.append(' ').append(c)
            } else {
                result.add(buf.toString().trim())
                buf.setLength(0)
                buf.append(c)
            }
        }
        if (buf.isNotEmpty()) {
            result.add(buf.toString().trim())
        }
        return result
    }

    private fun splitByWords(text: String, limit: Int): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        val buf = StringBuilder()
        for (w in words) {
            if (buf.isEmpty()) {
                buf.append(w)
            } else if (buf.length + 1 + w.length <= limit) {
                buf.append(' ').append(w)
            } else {
                result.add(buf.toString())
                buf.setLength(0)
                buf.append(w)
            }
        }
        if (buf.isNotEmpty()) result.add(buf.toString())
        return result
    }

    private fun splitByRegexKeepDelimiter(input: String, regex: Regex): List<String> {
        val parts = mutableListOf<String>()
        var last = 0
        for (match in regex.findAll(input)) {
            val end = match.range.last + 1
            parts.add(input.substring(last, end))
            last = end
        }
        if (last < input.length) {
            parts.add(input.substring(last))
        }
        return parts
    }

    // -------------------------------------------------------------------------
    // Stage 1: Typography & Foreign Latin Transliteration
    // -------------------------------------------------------------------------

    private fun sanitizeTypography(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '\u200B', '\u200C', '\u200D', '\uFEFF', '\u00AD' -> Unit
                '\u00A0', '\u2002', '\u2003', '\u2009', '\u202F' -> sb.append(' ')
                '“', '”', '„', '«', '»' -> sb.append('"')
                '‘', '’', '‚', '´', '`' -> sb.append('\'')
                '—', '–', '―' -> sb.append(" - ")
                '…' -> sb.append("...")
                '•', '·', '▪', '▫' -> sb.append(", ")
                else -> sb.append(ch)
            }
        }
        var out = sb.toString()
        // Gạch đầu dòng hội thoại ở đầu câu
        out = RE_DIALOGUE_DASH.replace(out, "")
        // Chuyển dấu chấm lửng thành dấu chấm ngắn
        out = RE_ELLIPSIS.replace(out, ".")
        // Loại bỏ dấu ngoặc kép/đơn không cần thiết cho TTS
        out = out.replace("\"", " ")
        return out
    }

    private fun transliterateForeignLatin(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val mapped = FOREIGN_LATIN_MAP[ch]
            if (mapped != null) sb.append(mapped) else sb.append(ch)
        }
        return sb.toString()
    }

    // -------------------------------------------------------------------------
    // Stage 2: URLs, Emails & Brands
    // -------------------------------------------------------------------------

    private fun expandUrlsAndEmails(text: String): String {
        var t = RE_EMAIL.replace(text) { m ->
            val user = m.groupValues[1].replace(".", " chấm ").replace("_", " gạch dưới ")
            val domain = m.groupValues[2].replace(".", " chấm ")
            "$user a còng $domain"
        }
        t = RE_URL.replace(t) { m ->
            val host = m.groupValues[1]
                .removePrefix("www.")
                .replace(".", " chấm ")
                .replace("/", " xuyệt ")
                .replace("-", " ")
            host
        }
        return t
    }

    private fun applyBrandRules(text: String): String {
        var t = text
        for (rule in getBrandRules()) {
            t = rule.regex.replace(t, rule.replacement)
        }
        return t
    }

    // -------------------------------------------------------------------------
    // Stage 3: Superscripts, Dates, Times, Phones
    // -------------------------------------------------------------------------

    private fun expandInlineSuperscripts(text: String): String {
        return text
            .replace("km²", " ki lô mét vuông ")
            .replace("m²", " mét vuông ")
            .replace("cm²", " xen ti mét vuông ")
            .replace("mm²", " mi li mét vuông ")
            .replace("m³", " mét khối ")
            .replace("cm³", " xen ti mét khối ")
            .replace("²", " bình phương ")
            .replace("³", " lập phương ")
            .replace("°C", " độ xê ")
            .replace("°c", " độ xê ")
            .replace("°F", " độ ép ")
            .replace("°", " độ ")
    }

    private fun expandDatesAndTimes(text: String): String {
        var t = text

        // Thứ viết tắt: T2..T7, CN
        t = RE_WEEKDAY_SHORT.replace(t) { m ->
            when (m.groupValues[1].uppercase(Locale.ROOT)) {
                "T2" -> "thứ hai"
                "T3" -> "thứ ba"
                "T4" -> "thứ tư"
                "T5" -> "thứ năm"
                "T6" -> "thứ sáu"
                "T7" -> "thứ bảy"
                else -> m.value
            }
        }

        // Ngày đầy đủ: dd/mm/yyyy hoặc dd-mm-yyyy
        t = RE_DATE_DMY.replace(t) { m ->
            val d = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val mo = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            val y = m.groupValues[3].toIntOrNull() ?: return@replace m.value
            if (d in 1..31 && mo in 1..12 && y in 1000..2999) {
                val dayWord = if (d <= 10) "mùng ${numToVi(d.toLong())}" else numToVi(d.toLong())
                val monthWord = if (mo == 4) "tư" else numToVi(mo.toLong())
                "ngày $dayWord tháng $monthWord năm ${numToVi(y.toLong())}"
            } else {
                m.value
            }
        }

        // Ngày/tháng ngắn: dd/mm (khi đứng sau từ "ngày" hoặc hợp lệ)
        t = RE_DATE_DM_WITH_PREFIX.replace(t) { m ->
            val d = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val mo = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            if (d in 1..31 && mo in 1..12) {
                val dayWord = if (d <= 10) "mùng ${numToVi(d.toLong())}" else numToVi(d.toLong())
                val monthWord = if (mo == 4) "tư" else numToVi(mo.toLong())
                "ngày $dayWord tháng $monthWord"
            } else {
                m.value
            }
        }

        // Giờ dạng 14:30:15 hoặc 14:30
        t = RE_TIME_HMS.replace(t) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val min = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            val sec = m.groupValues[3].toIntOrNull()
            if (h in 0..23 && min in 0..59) {
                buildString {
                    append(numToVi(h.toLong())).append(" giờ")
                    if (min > 0) append(' ').append(numToVi(min.toLong())).append(" phút")
                    if (sec != null && sec in 1..59) {
                        append(' ').append(numToVi(sec.toLong())).append(" giây")
                    }
                }
            } else m.value
        }

        // Giờ dạng 8h30, 8h30p, 14h
        t = RE_TIME_H.replace(t) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val min = m.groupValues[2].toIntOrNull()
            if (h in 0..24 && (min == null || min in 0..59)) {
                if (min != null && min > 0) {
                    "${numToVi(h.toLong())} giờ ${numToVi(min.toLong())} phút"
                } else {
                    "${numToVi(h.toLong())} giờ"
                }
            } else m.value
        }

        return t
    }

    private fun expandPhoneNumbers(text: String): String {
        return RE_VN_PHONE.replace(text) { m ->
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 8..11 && (digits.startsWith("0") || digits.startsWith("1800") || digits.startsWith("1900"))) {
                digits.map { DIGIT_VI[it - '0'] }.joinToString(" ")
            } else {
                m.value
            }
        }
    }

    // -------------------------------------------------------------------------
    // Stage 4: Currencies, Percentages, Ranges, Units
    // -------------------------------------------------------------------------

    private fun expandCurrencies(text: String): String {
        var t = text
        t = RE_DOLLAR_PREFIX.replace(t) { m ->
            "${readFormattedNumber(m.groupValues[1])} đô la"
        }
        t = RE_EURO_PREFIX.replace(t) { m ->
            "${readFormattedNumber(m.groupValues[1])} ơ rô"
        }
        t = RE_CURRENCY_SUFFIX.replace(t) { m ->
            val num = readFormattedNumber(m.groupValues[1])
            val unit = when (m.groupValues[2].lowercase(Locale.ROOT)) {
                "đ", "₫", "vnd", "vnđ" -> "đồng"
                "usd", "$" -> "đô la"
                "eur", "€" -> "ơ rô"
                "jpy", "¥" -> "yên"
                "gbp", "£" -> "bảng anh"
                "k" -> "nghìn"
                "tr" -> "triệu"
                "tỷ", "ty" -> "tỷ"
                else -> m.groupValues[2]
            }
            "$num $unit"
        }
        return t
    }

    private fun expandPercentagesAndRanges(text: String): String {
        var t = RE_PERCENT.replace(text) { m ->
            "${readFormattedNumber(m.groupValues[1])} phần trăm"
        }
        t = RE_NUMBER_RANGE.replace(t) { m ->
            val a = readFormattedNumber(m.groupValues[1])
            val b = readFormattedNumber(m.groupValues[2])
            "$a đến $b"
        }
        return t
    }

    private fun expandUnits(text: String): String {
        return RE_NUMBER_UNIT.replace(text) { m ->
            val numStr = readFormattedNumber(m.groupValues[1])
            val unitRaw = m.groupValues[2].lowercase(Locale.ROOT)
            val unitSpoken = UNIT_MAP[unitRaw] ?: return@replace m.value
            "$numStr $unitSpoken"
        }
    }

    // -------------------------------------------------------------------------
    // Stage 5: Roman Numerals, Abbreviations, Symbols
    // -------------------------------------------------------------------------

    private fun expandRomanNumerals(text: String): String {
        return RE_ROMAN_CONTEXT.replace(text) { m ->
            val prefix = m.groupValues[1]
            val roman = m.groupValues[2]
            val value = romanToInt(roman)
            if (value != null && value in 1..100) {
                "$prefix ${numToVi(value.toLong())}"
            } else {
                m.value
            }
        }
    }

    private fun romanToInt(s: String): Int? {
        if (s.isEmpty()) return null
        val values = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100)
        var total = 0
        var prev = 0
        for (ch in s.reversed()) {
            val v = values[ch] ?: return null
            if (v < prev) total -= v else total += v
            prev = v
        }
        return total
    }

    private fun expandAbbreviations(text: String): String {
        var t = text
        t = RE_TPHCM.replace(t, "thành phố hồ chí minh")
        t = RE_UPPER_ABBR.replace(t) { m ->
            val key = m.value.uppercase(Locale.ROOT)
            ABBR_MAP[key] ?: m.value
        }
        return t
    }

    private fun expandMathAndSymbols(text: String): String {
        var t = text
        t = RE_NEGATIVE_NUM.replace(t) { m ->
            "${m.groupValues[1]}âm ${m.groupValues[2]}"
        }
        t = t.replace(" ≥ ", " lớn hơn hoặc bằng ")
            .replace(" ≤ ", " nhỏ hơn hoặc bằng ")
            .replace(" ≠ ", " khác ")
            .replace(" ± ", " cộng trừ ")
            .replace(" × ", " nhân ")
            .replace(" ÷ ", " chia ")
            .replace(" + ", " cộng ")
            .replace(" = ", " bằng ")
            .replace(" & ", " và ")
            .replace(" → ", " sang ")
            .replace(" -> ", " sang ")
            .replace(" %", " phần trăm")
            .replace("%", " phần trăm")
            .replace("@", " a còng ")
            .replace("#", " thăng ")
        return t
    }

    // -------------------------------------------------------------------------
    // Stage 6: Numbers (Vietnamese Cardinal & Decimal)
    // -------------------------------------------------------------------------

    private fun expandDecimalAndIntegerNumbers(text: String): String {
        var t = RE_NUMBER_TOKEN.replace(text) { m ->
            readFormattedNumber(m.value)
        }
        // Số dính liền sau chữ (ví dụ "v3", "chương2")
        t = RE_LETTER_DIGIT.replace(t) { m ->
            "${m.groupValues[1]} ${readFormattedNumber(m.groupValues[2])}"
        }
        return t
    }

    internal fun readFormattedNumber(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return s

        // Dạng hàng nghìn Việt Nam: 1.000 hoặc 1.200.000 (không kèm dấu phẩy)
        if (RE_VI_THOUSANDS_DOT.matches(s)) {
            val clean = s.replace(".", "")
            return clean.toLongOrNull()?.let { numToVi(it) } ?: readDigits(clean)
        }
        // Dạng hàng nghìn có phần thập phân dấu phẩy: 4.200,5
        if (RE_VI_THOUSANDS_DOT_DECIMAL_COMMA.matches(s)) {
            val parts = s.split(',')
            val intPart = parts[0].replace(".", "")
            val fracPart = parts[1]
            val intWords = intPart.toLongOrNull()?.let { numToVi(it) } ?: readDigits(intPart)
            val fracWords = readFraction(fracPart)
            return "$intWords phẩy $fracWords"
        }
        // Dạng hàng nghìn Anh: 1,000,000
        if (RE_EN_THOUSANDS_COMMA.matches(s)) {
            val clean = s.replace(",", "")
            return clean.toLongOrNull()?.let { numToVi(it) } ?: readDigits(clean)
        }
        // Dạng thập phân dấu phẩy hoặc dấu chấm: 3,14 hoặc 3.14
        val sepIdx = s.indexOfFirst { it == ',' || it == '.' }
        if (sepIdx > 0 && sepIdx < s.lastIndex && s.count { it == ',' || it == '.' } == 1) {
            val intPart = s.substring(0, sepIdx)
            val fracPart = s.substring(sepIdx + 1)
            val intWords = intPart.toLongOrNull()?.let { numToVi(it) } ?: readDigits(intPart)
            val fracWords = readFraction(fracPart)
            return "$intWords phẩy $fracWords"
        }

        // Số nguyên bắt đầu bằng 0 (mã số)
        val digitsOnly = s.filter { it.isDigit() }
        if (digitsOnly.length > 1 && digitsOnly.startsWith("0")) {
            return readDigits(digitsOnly)
        }
        val num = digitsOnly.toLongOrNull()
        return if (num != null && digitsOnly.length <= 15) {
            numToVi(num)
        } else {
            readDigits(digitsOnly)
        }
    }

    private fun readFraction(frac: String): String {
        if (frac.length <= 2 && !frac.startsWith("0")) {
            frac.toLongOrNull()?.let { return numToVi(it) }
        }
        return readDigits(frac)
    }

    private fun readDigits(s: String): String {
        return s.filter { it.isDigit() }.map { DIGIT_VI[it - '0'] }.joinToString(" ")
    }

    fun numToVi(n: Long): String {
        if (n == 0L) return "không"
        if (n < 0L) return "âm ${numToVi(-n)}"

        val scales = arrayOf(
            1_000_000_000_000L to "nghìn tỷ",
            1_000_000_000L to "tỷ",
            1_000_000L to "triệu",
            1_000L to "nghìn"
        )
        val parts = mutableListOf<String>()
        var rem = n
        var hasHigher = false
        for ((scale, label) in scales) {
            if (rem >= scale) {
                val group = (rem / scale).toInt()
                parts.add("${readThreeDigitsVi(group, fullHundred = hasHigher)} $label")
                rem %= scale
                hasHigher = true
            }
        }
        if (rem > 0L) {
            parts.add(readThreeDigitsVi(rem.toInt(), fullHundred = hasHigher))
        }
        return parts.joinToString(" ")
    }

    private fun readThreeDigitsVi(n: Int, fullHundred: Boolean): String {
        val hundreds = n / 100
        val tens = (n % 100) / 10
        val ones = n % 10
        val out = mutableListOf<String>()

        if (hundreds > 0 || fullHundred) {
            out.add("${DIGIT_VI[hundreds]} trăm")
        }

        when {
            tens > 1 -> {
                out.add("${DIGIT_VI[tens]} mươi")
                when (ones) {
                    1 -> out.add("mốt")
                    4 -> out.add("tư")
                    5 -> out.add("lăm")
                    in 2..9 -> out.add(DIGIT_VI[ones])
                }
            }
            tens == 1 -> {
                out.add("mười")
                when (ones) {
                    5 -> out.add("lăm")
                    in 1..9 -> out.add(DIGIT_VI[ones])
                }
            }
            else -> {
                if (ones > 0) {
                    if (hundreds > 0 || fullHundred) out.add("linh")
                    out.add(DIGIT_VI[ones])
                }
            }
        }
        return out.joinToString(" ")
    }

    private fun cleanupWhitespaceAndPunctuation(text: String): String {
        var t = text
            .replace(Regex("[()\\[\\]{}<>*/\\\\|_~^]"), " ")
            .replace(Regex("\\s+([,.!?;:])"), "$1")
            .replace(Regex("([,.!?;:])([^\\s,.!?;:])"), "$1 $2")
            .replace(Regex("[;:]"), ",")
            .replace(Regex("[,]{2,}"), ",")
            .replace(Regex("[.]{2,}"), ".")
            .replace(Regex("\\s+"), " ")
            .trim()
        // Giữ lại dấu kết câu tối thiểu để bộ dự đoán độ dài ngắt hơi tự nhiên
        if (t.isNotEmpty() && t.last() !in setOf('.', '!', '?', ',')) {
            t = "$t."
        }
        return t
    }

    // -------------------------------------------------------------------------
    // Lookup Tables & Compiled Regexes
    // -------------------------------------------------------------------------

    private val DIGIT_VI = arrayOf(
        "không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín"
    )

    private val UNIT_MAP = mapOf(
        "km/h" to "ki lô mét trên giờ",
        "m/s" to "mét trên giây",
        "km" to "ki lô mét",
        "cm" to "xen ti mét",
        "mm" to "mi li mét",
        "dm" to "đề xi mét",
        "kg" to "ki lô gam",
        "mg" to "mi li gam",
        "ml" to "mi li lít",
        "tb" to "tê ra bai",
        "gb" to "ghi ga bai",
        "mb" to "mê ga bai",
        "kb" to "ki lô bai",
        "ghz" to "ghi ga héc",
        "mhz" to "mê ga héc",
        "khz" to "ki lô héc",
        "hz" to "héc",
        "mah" to "mi li am pe giờ",
        "kwh" to "ki lô oát giờ",
        "kw" to "ki lô oát",
        "fps" to "khung hình trên giây",
        "ms" to "mi li giây",
        "ha" to "héc ta",
        "m" to "mét",
        "g" to "gam",
        "l" to "lít",
        "w" to "oát",
        "v" to "vôn"
    )

    private val ABBR_MAP = mapOf(
        "VN" to "việt nam",
        "HCM" to "hồ chí minh",
        "HN" to "hà nội",
        "UBND" to "ủy ban nhân dân",
        "HĐND" to "hội đồng nhân dân",
        "CNTT" to "công nghệ thông tin",
        "THPT" to "trung học phổ thông",
        "THCS" to "trung học cơ sở",
        "ĐH" to "đại học",
        "BV" to "bệnh viện",
        "TP" to "thành phố",
        "NXB" to "nhà xuất bản",
        "NSND" to "nghệ sĩ nhân dân",
        "NSƯT" to "nghệ sĩ ưu tú",
        "PGS" to "phó giáo sư",
        "GS" to "giáo sư",
        "TS" to "tiến sĩ",
        "ThS" to "thạc sĩ",
        "BS" to "bác sĩ",
        "KS" to "kỹ sư",
        "GDP" to "gi đi pi",
        "VAT" to "vê a tê",
        "AI" to "ây ai",
        "IT" to "ai ti",
        "CEO" to "xi i ô",
        "VIP" to "víp",
        "PDF" to "pê đê ép",
        "EPUB" to "i pắp",
        "TTS" to "ti ti ét",
        "CPU" to "xê pê u",
        "GPU" to "gờ pê u",
        "RAM" to "ram",
        "USB" to "u ét bê",
        "URL" to "u rờ lờ",
        "WHO" to "vê kép hát ô",
        "UNESCO" to "u nét cô",
        "ASEAN" to "a xê an",
        "COVID" to "cô vít",
        "MC" to "em xi",
        "TV" to "ti vi",
        "ATM" to "a tê em",
        "QR" to "quy rờ",
        "SIM" to "sim",
        "PIN" to "pin"
    )

    private val FOREIGN_LATIN_MAP = mapOf(
        'ä' to "a", 'Ä' to "A", 'å' to "a", 'Å' to "A", 'æ' to "ae", 'Æ' to "Ae",
        'ç' to "s", 'Ç' to "S", 'ë' to "e", 'Ë' to "E", 'ï' to "i", 'Ï' to "I",
        'ñ' to "nh", 'Ñ' to "Nh", 'ö' to "o", 'Ö' to "O", 'ø' to "o", 'Ø' to "O",
        'œ' to "oe", 'Œ' to "Oe", 'ü' to "u", 'Ü' to "U", 'ÿ' to "y", 'ß' to "ss"
    )

    private val RE_SENTENCE_SPLIT = Regex("(?<=[.!?])\\s+")
    private val RE_CLAUSE_SPLIT = Regex("(?<=[,;:])\\s+")
    private val RE_DIALOGUE_DASH = Regex("(?m)^\\s*[-–—]\\s*")
    private val RE_ELLIPSIS = Regex("\\.{2,}")
    private val RE_EMAIL = Regex("([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})")
    private val RE_URL = Regex("https?://([^\\s]+)")
    private val RE_WEEKDAY_SHORT = Regex("\\b(T[2-7])\\b")
    private val RE_DATE_DMY = Regex("\\b(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})\\b")
    private val RE_DATE_DM_WITH_PREFIX = Regex("(?i)ngày\\s+(\\d{1,2})[/-](\\d{1,2})\\b")
    private val RE_TIME_HMS = Regex("\\b(\\d{1,2}):([0-5]\\d)(?::([0-5]\\d))?\\b")
    private val RE_TIME_H = Regex("\\b(\\d{1,2})[hH](?:([0-5]\\d)(?:[pP]|')?)?\\b")
    private val RE_VN_PHONE = Regex("\\b(?:0\\d{2,3}[\\s.-]?\\d{3}[\\s.-]?\\d{3,4}|1[89]00[\\s.-]?\\d{4,6})\\b")
    private val RE_DOLLAR_PREFIX = Regex("\\$\\s*(\\d+(?:[.,]\\d+)*)")
    private val RE_EURO_PREFIX = Regex("€\\s*(\\d+(?:[.,]\\d+)*)")
    private val RE_CURRENCY_SUFFIX = Regex("(?i)(\\d+(?:[.,]\\d+)*)\\s*(vnđ|vnd|usd|eur|jpy|gbp|đ|₫|tỷ|tr|k)\\b")
    private val RE_PERCENT = Regex("(\\d+(?:[.,]\\d+)*)\\s*%")
    private val RE_NUMBER_RANGE = Regex("\\b(\\d+(?:[.,]\\d+)?)\\s*[-]\\s*(\\d+(?:[.,]\\d+)?)\\b")
    private val RE_NUMBER_UNIT = Regex(
        "(?i)\\b(\\d+(?:[.,]\\d+)*)\\s*(km/h|m/s|kwh|mah|ghz|mhz|khz|fps|km|cm|mm|dm|kg|mg|ml|tb|gb|mb|kb|hz|kw|ms|ha|m|g|l|w|v)(?![\\p{L}])"
    )
    private val RE_ROMAN_CONTEXT = Regex(
        "(?i)\\b(chương|phần|tập|quyển|mục|điều|thế kỷ|quận|loại|cấp|đời|lần)\\s+([IVXLC]{1,7})\\b"
    )
    private val RE_TPHCM = Regex("(?i)\\bTP\\.?\\s*HCM\\b")
    private val RE_UPPER_ABBR = Regex("\\b[A-ZĐƯƠ]{2,6}\\b")
    private val RE_NEGATIVE_NUM = Regex("(^|[\\s(])-(\\d)")
    private val RE_NUMBER_TOKEN = Regex("\\b\\d+(?:[.,]\\d+)*\\b")
    private val RE_LETTER_DIGIT = Regex("([\\p{L}]+)(\\d+)")
    private val RE_VI_THOUSANDS_DOT = Regex("\\d{1,3}(?:\\.\\d{3})+")
    private val RE_VI_THOUSANDS_DOT_DECIMAL_COMMA = Regex("\\d{1,3}(?:\\.\\d{3})+,\\d+")
    private val RE_EN_THOUSANDS_COMMA = Regex("\\d{1,3}(?:,\\d{3})+")
}

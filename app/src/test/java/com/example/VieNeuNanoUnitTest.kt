package com.example

import com.example.audio.vieneu.VieNeuPhonemizer
import com.example.audio.vieneu.VieNeuTextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VieNeuNanoUnitTest {

    private fun loadConfigVocab(): Map<String, Int> {
        val candidates = listOf(
            File("src/main/assets/vieneu_nano/config.json"),
            File("app/src/main/assets/vieneu_nano/config.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate assets/vieneu_nano/config.json")
        val text = file.readText(Charsets.UTF_8)
        val vocabStart = text.indexOf("\"vocab\"")
        val braceOpen = text.indexOf('{', vocabStart)
        val braceClose = text.indexOf('}', braceOpen)
        val vocabBlock = text.substring(braceOpen + 1, braceClose)

        val map = LinkedHashMap<String, Int>()
        val entryRegex = Regex("\"((?:\\\\.|[^\"])*)\"\\s*:\\s*(\\d+)")
        for (match in entryRegex.findAll(vocabBlock)) {
            val rawKey = match.groupValues[1]
            val key = unescapeJsonString(rawKey)
            map[key] = match.groupValues[2].toInt()
        }
        return map
    }

    private fun unescapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    'u' -> {
                        val hex = raw.substring(i + 2, i + 6)
                        sb.append(hex.toInt(16).toChar())
                        i += 6
                    }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(raw[i + 1]); i += 2 }
                }
            } else {
                sb.append(raw[i])
                i++
            }
        }
        return sb.toString()
    }

    @Test
    fun testNormalizerHandlesNumbersDatesBrandsUnits() {
        val sample = "Giá hôm nay là 4.200,5 điểm lúc 14:30 ngày 05/04/2026 tại TP.HCM, thanh toán qua ZaloPay hết 500k."
        val norm = VieNeuTextNormalizer.normalize(sample)

        assertTrue("Expected Vietnamese number reading, got: $norm", norm.contains("bốn nghìn hai trăm phẩy năm"))
        assertTrue("Expected time reading, got: $norm", norm.contains("mười bốn giờ ba mươi phút"))
        assertTrue("Expected date reading, got: $norm", norm.contains("ngày mùng năm tháng tư năm hai nghìn không trăm hai mươi sáu"))
        assertTrue("Expected TP.HCM expansion, got: $norm", norm.contains("thành phố hồ chí minh"))
        assertTrue("Expected ZaloPay brand rule, got: $norm", norm.contains("da lô pay"))
        assertTrue("Expected 500k currency rule, got: $norm", norm.contains("năm trăm nghìn"))
    }

    @Test
    fun testNormalizerChunkTextRespectsMaxChars() {
        val longText = "Đêm trăng trên đồi gió lộng, ánh bạc trải dài qua những rặng thông cổ thụ, " +
            "tiếng chuông chùa ngân vang từ phía thung lũng xa xăm khiến lòng người lắng lại. " +
            "Chương IV bắt đầu bằng cuộc gặp gỡ bất ngờ giữa hai người bạn cũ sau 10 năm xa cách."
        val normalized = VieNeuTextNormalizer.normalize(longText)
        val chunks = VieNeuTextNormalizer.chunkTextForNano(normalized, maxChars = 140)
        assertTrue("Expected multiple chunks", chunks.size >= 2)
        assertTrue("Every chunk must be <= 140 chars: $chunks", chunks.all { it.length <= 140 })
    }

    @Test
    fun testPhonemizerMatchesSeaG2pTonesAndVocab() {
        val vocab = loadConfigVocab()

        // Verify all 6 Vietnamese tones match exact `sea-g2p` / `config.json` symbols
        assertEquals("mˈaː", VieNeuPhonemizer.phonemizeWord("ma"))
        assertEquals("mˈaː2", VieNeuPhonemizer.phonemizeWord("mà"))
        assertEquals("mˈaːɜ", VieNeuPhonemizer.phonemizeWord("má"))
        assertEquals("mˈaː4", VieNeuPhonemizer.phonemizeWord("mả"))
        assertEquals("mˈaː5", VieNeuPhonemizer.phonemizeWord("mã"))
        assertEquals("mˈaː6", VieNeuPhonemizer.phonemizeWord("mạ"))

        // Verify key verified sea-g2p words
        assertEquals("zˈaːɜ", VieNeuPhonemizer.phonemizeWord("giá"))
        assertEquals("bˈoɜn", VieNeuPhonemizer.phonemizeWord("bốn"))
        assertEquals("ŋˈi2n", VieNeuPhonemizer.phonemizeWord("nghìn"))
        assertEquals("ɗˈiɛ4m", VieNeuPhonemizer.phonemizeWord("điểm"))
        assertEquals("mˈo6t̪", VieNeuPhonemizer.phonemizeWord("một"))
        assertEquals("zˈi6c", VieNeuPhonemizer.phonemizeWord("dịch"))
        assertEquals("t̪ˈy2", VieNeuPhonemizer.phonemizeWord("từ"))
        assertEquals("mˈyə2j", VieNeuPhonemizer.phonemizeWord("mười"))

        // Verify full sentence phonemization produces 100% valid config.json tokens
        val sentence = VieNeuTextNormalizer.normalize(
            "Xin chào, đây là giọng đọc sách VieNeu v3 Nano. Hôm nay trời đẹp 25°C, tốc độ 50 km/h!"
        )
        val ipa = VieNeuPhonemizer.phonemize(sentence)
        assertTrue("IPA output must not be blank", ipa.isNotBlank())

        val unknownChars = ipa.filter { ch -> ch.toString() !in vocab }
        assertEquals("All phonemized symbols must exist in config.json vocab, unknown: '$unknownChars' in '$ipa'", "", unknownChars)

        val ids = VieNeuPhonemizer.encodeToIds(ipa, vocab)
        assertEquals(1L, ids.first()) // <bos>
        assertEquals(2L, ids.last())  // <eos>
        assertTrue("Encoded sequence should have meaningful length", ids.size > 20)
    }

    @Test
    fun testEmotionTagMapping() {
        val vocab = loadConfigVocab()
        val ipa = VieNeuPhonemizer.phonemize("<|emotion_1|> Xin chào các bạn.")
        assertTrue("Emotion 1 should map to ①, got: $ipa", ipa.contains("①"))
        val ids = VieNeuPhonemizer.encodeToIds(ipa, vocab)
        assertTrue("Encoded IDs should contain emotion_1 token id 72", 72L in ids)
    }
}

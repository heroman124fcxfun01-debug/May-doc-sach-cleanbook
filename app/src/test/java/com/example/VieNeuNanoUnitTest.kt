package com.example

import com.example.audio.vieneu.VieNeuAudioDecoder
import com.example.audio.vieneu.VieNeuPhonemizer
import com.example.audio.vieneu.VieNeuTextNormalizer
import com.example.audio.vieneu.VieNeuVoiceCloner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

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
        // Note: function words (`mà`, `là`, `một`, `từ`) carry secondary stress `ˌ` as in `sea-g2p`
        assertEquals("mˈaː", VieNeuPhonemizer.phonemizeWord("ma"))
        assertEquals("mˌaː2", VieNeuPhonemizer.phonemizeWord("mà"))
        assertEquals("lˌaː2", VieNeuPhonemizer.phonemizeWord("là"))
        assertEquals("mˈaːɜ", VieNeuPhonemizer.phonemizeWord("má"))
        assertEquals("mˈaː4", VieNeuPhonemizer.phonemizeWord("mả"))
        assertEquals("mˈaː5", VieNeuPhonemizer.phonemizeWord("mã"))
        assertEquals("mˈaː6", VieNeuPhonemizer.phonemizeWord("mạ"))

        // Verify key verified sea-g2p words
        assertEquals("zˈaːɜ", VieNeuPhonemizer.phonemizeWord("giá"))
        assertEquals("bˈoɜn", VieNeuPhonemizer.phonemizeWord("bốn"))
        assertEquals("ŋˈi2n", VieNeuPhonemizer.phonemizeWord("nghìn"))
        assertEquals("ɗˈiɛ4m", VieNeuPhonemizer.phonemizeWord("điểm"))
        assertEquals("mˌo6t̪", VieNeuPhonemizer.phonemizeWord("một"))
        assertEquals("zˈi6c", VieNeuPhonemizer.phonemizeWord("dịch"))
        assertEquals("t̪ˌy2", VieNeuPhonemizer.phonemizeWord("từ"))
        assertEquals("mˈyə2j", VieNeuPhonemizer.phonemizeWord("mười"))
        assertEquals("xwˈi4w", VieNeuPhonemizer.phonemizeWord("khuỷu"))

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

    @Test
    fun testKaldi80MelFbankProducesCmnZeroMeanFeatures() {
        // 1 second of 440 Hz + 880 Hz test tone at 16 kHz
        val sr = 16_000
        val wav = FloatArray(sr) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / sr) + 0.25 * sin(2.0 * PI * 880.0 * i / sr)).toFloat()
        }
        val (fbank, numFrames) = VieNeuAudioDecoder.computeKaldi80MelFbank(wav)

        // snip_edges=true: 1 + (16000 - 400) / 160 = 98 frames
        assertEquals(98, numFrames)
        assertEquals(numFrames * 80, fbank.size)
        assertTrue("All fbank features must be finite", fbank.all { it.isFinite() })

        // Verify utterance CMN: mean of each mel bin across all frames must be ~0.0
        for (m in 0 until 80) {
            var sum = 0.0
            for (t in 0 until numFrames) {
                sum += fbank[t * 80 + m]
            }
            val mean = sum / numFrames
            assertTrue("Bin $m mean should be ~0 after CMN, got $mean", abs(mean) < 1e-4)
        }
    }

    @Test
    fun testWindowedSincResamplerDownsamplingAndUpsampling() {
        val sr48 = 48_000
        val wav48 = FloatArray(sr48 / 2) { i ->
            (0.7 * sin(2.0 * PI * 300.0 * i / sr48)).toFloat()
        }
        val wav16 = VieNeuAudioDecoder.resample(wav48, 48_000, 16_000)
        assertEquals(8_000, wav16.size)
        assertTrue("Resampled 16 kHz signal must remain bounded", wav16.all { it in -1f..1f })

        val wav24 = VieNeuAudioDecoder.resample(wav16, 16_000, 24_000)
        assertEquals(12_000, wav24.size)
        assertTrue("Resampled 24 kHz signal must remain bounded", wav24.all { it in -1f..1f })
    }

    @Test
    fun testGroupLatentAndCropMatchesV3NanoLayout() {
        // C = 2, T = 5, group = 3 -> pads T to 6, T_grp = 2, outChannels = 6
        // Channel 0: [1, 2, 3, 4, 5] -> padded [1, 2, 3, 4, 5, 0]
        // Channel 1: [10, 20, 30, 40, 50] -> padded [10, 20, 30, 40, 50, 0]
        // Expected numpy reshape(1, 2, 2, 3).transpose(0, 1, 3, 2).reshape(1, 6, 2):
        // outCh 0 (c=0,k=0): [1, 4]
        // outCh 1 (c=0,k=1): [2, 5]
        // outCh 2 (c=0,k=2): [3, 0]
        // outCh 3 (c=1,k=0): [10, 40]
        // outCh 4 (c=1,k=1): [20, 50]
        // outCh 5 (c=1,k=2): [30, 0]
        val z = floatArrayOf(1f, 2f, 3f, 4f, 5f, 10f, 20f, 30f, 40f, 50f)
        val (grouped, tGrp) = VieNeuVoiceCloner.groupLatent(z, channels = 2, frames = 5, group = 3)
        assertEquals(2, tGrp)
        assertEquals(12, grouped.size)
        val expected = floatArrayOf(1f, 4f, 2f, 5f, 3f, 0f, 10f, 40f, 20f, 50f, 30f, 0f)
        for (i in expected.indices) {
            assertEquals("Mismatch at index $i", expected[i], grouped[i], 1e-6f)
        }

        val (cropped, keepFrames) = VieNeuVoiceCloner.cropChannelsFirst(grouped, channels = 6, frames = tGrp, maxFrames = 1)
        assertEquals(1, keepFrames)
        val expectedCropped = floatArrayOf(1f, 2f, 3f, 10f, 20f, 30f)
        for (i in expectedCropped.indices) {
            assertEquals("Crop mismatch at index $i", expectedCropped[i], cropped[i], 1e-6f)
        }
    }

    @Test
    fun testPrecleanReferenceAudioTrimsSilenceCollapsesPausesAndNormalizes() {
        val sr = 16_000
        // 1.0s leading silence + 1.0s quiet speech (0.04 amp) + 1.0s long dead pause + 1.0s quiet speech + 1.0s trailing silence
        val total = sr * 5
        val raw = FloatArray(total)
        for (i in sr until sr * 2) {
            raw[i] = (0.04 * sin(2.0 * PI * 320.0 * i / sr)).toFloat() + 0.02f // with DC offset
        }
        for (i in sr * 3 until sr * 4) {
            raw[i] = (0.04 * sin(2.0 * PI * 420.0 * i / sr)).toFloat() + 0.02f
        }

        val cleaned = VieNeuAudioDecoder.precleanReferenceAudio(raw, sr)
        // Leading/trailing 2s silence + ~0.9s of internal pause should be removed -> ~2.1s-2.4s remaining
        assertTrue(
            "Expected silence & long pause trimmed (got ${cleaned.size.toFloat() / sr}s)",
            cleaned.size in (sr * 1.8f).toInt()..(sr * 2.8f).toInt()
        )
        val peak = cleaned.maxOf { abs(it) }
        assertTrue("Expected normalized loudness > 0.10, got peak=$peak", peak > 0.10f)
        assertTrue("Expected no clipping <= 0.95, got peak=$peak", peak <= 0.95f)
    }

    @Test
    fun testExtractBestSpeechWindowSkipsSparseIntro() {
        val sr = 24_000
        // 10s audio: first 4s are sparse/quiet, seconds 4..9 are continuous dense speech
        val wav = FloatArray(sr * 10)
        for (i in (sr * 0.5).toInt() until (sr * 1.0).toInt()) {
            wav[i] = (0.08 * sin(2.0 * PI * 300.0 * i / sr)).toFloat()
        }
        for (i in sr * 4 until sr * 9) {
            wav[i] = (0.25 * sin(2.0 * PI * 350.0 * i / sr)).toFloat()
        }

        val best5s = VieNeuAudioDecoder.extractBestSpeechWindow(wav, sr, windowSec = 5.0f)
        assertEquals(sr * 5, best5s.size)
        // Verify selected 5s window has high speech RMS (came from seconds 4..9, not sparse 0..5)
        var sumSq = 0.0
        for (s in best5s) sumSq += s * s
        val rms = kotlin.math.sqrt(sumSq / best5s.size)
        assertTrue("Expected dense speech window with RMS > 0.14, got $rms", rms > 0.14)
    }

    @Test
    fun testOnnxDenoiserMixedRadix1680StftIstftRoundTrip() {
        // 0.25s multi-tone signal @ 44.1 kHz
        val sr = com.example.audio.vieneu.VieNeuOnnxDenoiser.WAV_RATE
        val n = sr / 4
        val orig = FloatArray(n) { i ->
            (0.45 * sin(2.0 * PI * 220.0 * i / sr) +
                0.30 * sin(2.0 * PI * 1100.0 * i / sr) +
                0.15 * sin(2.0 * PI * 4200.0 * i / sr)).toFloat()
        }
        val padded = FloatArray(n + com.example.audio.vieneu.VieNeuOnnxDenoiser.NPAD)
        System.arraycopy(orig, 0, padded, 0, n)

        val stft = com.example.audio.vieneu.VieNeuOnnxDenoiser.stft(padded)
        assertTrue("Expected positive STFT frames", stft.frames > 10)
        assertEquals(com.example.audio.vieneu.VieNeuOnnxDenoiser.N_FREQ * stft.frames, stft.mag.size)

        val rec = com.example.audio.vieneu.VieNeuOnnxDenoiser.istft(stft.mag, stft.cos, stft.sin, stft.frames)
        assertTrue("Reconstructed length should cover original length", rec.size >= n)

        // Compare interior away from tail replicate boundary
        var maxErr = 0f
        for (i in 0 until n - 1000) {
            val err = abs(rec[i] - orig[i])
            if (err > maxErr) maxErr = err
        }
        assertTrue("STFT->iSTFT 1680-pt roundtrip error too high: $maxErr", maxErr < 1e-4f)
    }

    @Test
    fun testPuncNormMatchesPhonemizeTextRules() {
        assertEquals("Xin chào bạn.", VieNeuTextNormalizer.puncNorm("Xin chào bạn!"))
        assertEquals("Chương một.", VieNeuTextNormalizer.puncNorm("Chương một..."))
        assertEquals(
            "Hôm nay trời rất đẹp phải không?",
            VieNeuTextNormalizer.puncNorm("Hôm nay trời rất đẹp phải không?")
        )
        assertEquals(
            "Một buổi sáng yên bình trên sườn đồi.",
            VieNeuTextNormalizer.puncNorm("Một buổi sáng yên bình trên sườn đồi")
        )
    }

    @Test
    fun testClarityEqAndCosineTrimFadeProduceCleanBoundedPcm16() {
        val sr = 24_000
        // 0.3s leading silence + 0.5s 1 kHz voice-like tone + 0.3s trailing silence
        val wav = FloatArray((sr * 1.1).toInt())
        val toneStart = (sr * 0.3).toInt()
        val toneEnd = (sr * 0.8).toInt()
        for (i in toneStart until toneEnd) {
            wav[i] = (0.5 * sin(2.0 * PI * 300.0 * i / sr) + 0.3 * sin(2.0 * PI * 3600.0 * i / sr)).toFloat()
        }
        val pcm = com.example.audio.vieneu.VieNeuNanoOnnxEngine.postProcessWaveformToPcm16(
            wav = wav,
            sr = sr,
            clarityBoost = true
        )
        // Trimmed to ~0.58s (0.5s tone + 40ms each side)
        assertTrue(
            "Expected trimmed PCM length around 0.55..0.65s, got ${pcm.size.toFloat() / sr}s",
            pcm.size in (sr * 0.52).toInt()..(sr * 0.68).toInt()
        )
        // Cosine fade starts and ends at 0
        assertEquals(0, pcm.first().toInt())
        assertEquals(0, pcm.last().toInt())
        assertTrue("PCM should have active energy", pcm.maxOf { abs(it.toInt()) } > 8000)
    }
}

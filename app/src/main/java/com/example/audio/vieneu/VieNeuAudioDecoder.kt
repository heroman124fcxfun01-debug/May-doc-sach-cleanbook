package com.example.audio.vieneu

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

data class DecodedMonoAudio(
    val samples: FloatArray,
    val sampleRate: Int,
    val durationSec: Float,
    val displayName: String
)

/**
 * On-device audio decoding, high-quality windowed-sinc resampling, and Kaldi-compatible
 * 80-mel FBank extraction (with utterance CMN) for VieNeu-TTS v3 Nano voice cloning.
 */
object VieNeuAudioDecoder {

    const val CAMPLUS_SAMPLE_RATE = 16_000
    const val CODEC_SAMPLE_RATE = 24_000
    const val MIN_CLONE_SECONDS = 1.0f
    const val MAX_CLONE_SECONDS = 30.0f

    private const val FBANK_FRAME_LENGTH = 400 // 25 ms @ 16 kHz
    private const val FBANK_FRAME_SHIFT = 160  // 10 ms @ 16 kHz
    private const val FBANK_N_FFT = 512
    private const val FBANK_NUM_MELS = 80
    private const val FBANK_LOW_FREQ = 20.0
    private const val FBANK_HIGH_FREQ = 8000.0
    private const val FBANK_PREEMPH = 0.97
    private const val FBANK_ENERGY_FLOOR = 1.1920929e-7 // float32 eps (matches Kaldi/torchaudio)

    fun queryDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "audio_sample" } ?: "audio_sample"
    }

    /**
     * Decodes any Android-supported audio URI (WAV, MP3, M4A, AAC, OGG, FLAC, Opus)
     * into mono float32 waveform in [-1, 1], capped at [maxSeconds].
     */
    fun decodeMonoAudio(
        context: Context,
        uri: Uri,
        maxSeconds: Float = MAX_CLONE_SECONDS
    ): DecodedMonoAudio {
        val displayName = queryDisplayName(context, uri)

        // Fast-path for uncompressed PCM / Float32 WAV files
        val wavAttempt = runCatching { tryDecodePcmWav(context, uri, maxSeconds, displayName) }.getOrNull()
        if (wavAttempt != null) {
            return wavAttempt
        }

        // General Android MediaExtractor + MediaCodec decoder (MP3, M4A, OGG, AAC, FLAC, etc.)
        return decodeViaMediaCodec(context, uri, maxSeconds, displayName)
    }

    private fun tryDecodePcmWav(
        context: Context,
        uri: Uri,
        maxSeconds: Float,
        displayName: String
    ): DecodedMonoAudio? {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val header = ByteArray(12)
            if (readFully(stream, header, 12) < 12) return null
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(header, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                return null
            }

            var audioFormat = -1
            var numChannels = 0
            var sampleRate = 0
            var bitsPerSample = 0

            val chunkHeader = ByteArray(8)
            while (readFully(stream, chunkHeader, 8) == 8) {
                val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .int
                    .toLong() and 0xFFFFFFFFL

                if (chunkId == "fmt ") {
                    if (chunkSize < 16L || chunkSize > 1024L) return null
                    val fmtBytes = ByteArray(chunkSize.toInt())
                    if (readFully(stream, fmtBytes, fmtBytes.size) < 16) return null
                    val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                    audioFormat = bb.short.toInt() and 0xFFFF
                    numChannels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int // byteRate
                    bb.short // blockAlign
                    bitsPerSample = bb.short.toInt() and 0xFFFF
                    if (chunkSize % 2L == 1L) stream.skip(1)
                } else if (chunkId == "data") {
                    if ((audioFormat != 1 && audioFormat != 3) || numChannels <= 0 || sampleRate <= 0) {
                        return null
                    }
                    val bytesPerSample = bitsPerSample / 8
                    if (bytesPerSample <= 0) return null
                    val frameBytes = bytesPerSample * numChannels
                    val totalFramesInChunk = chunkSize / frameBytes
                    val maxFrames = (maxSeconds * sampleRate).toLong().coerceAtLeast(1L)
                    val framesToRead = min(totalFramesInChunk, maxFrames).toInt()
                    if (framesToRead <= 0) return null

                    val raw = ByteArray(framesToRead * frameBytes)
                    val actuallyRead = readFully(stream, raw, raw.size)
                    val actualFrames = actuallyRead / frameBytes
                    if (actualFrames <= 0) return null

                    val mono = FloatArray(actualFrames)
                    val bb = ByteBuffer.wrap(raw, 0, actualFrames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)

                    for (f in 0 until actualFrames) {
                        var sum = 0f
                        for (c in 0 until numChannels) {
                            val sample = when {
                                audioFormat == 3 && bitsPerSample == 32 -> bb.float
                                audioFormat == 1 && bitsPerSample == 16 -> bb.short.toFloat() / 32768f
                                audioFormat == 1 && bitsPerSample == 8 -> ((bb.get().toInt() and 0xFF) - 128) / 128f
                                audioFormat == 1 && bitsPerSample == 24 -> {
                                    val b0 = bb.get().toInt() and 0xFF
                                    val b1 = bb.get().toInt() and 0xFF
                                    val b2 = bb.get().toInt() // signed high byte
                                    val v = (b2 shl 16) or (b1 shl 8) or b0
                                    v.toFloat() / 8388608f
                                }
                                audioFormat == 1 && bitsPerSample == 32 -> bb.int.toFloat() / 2147483648f
                                else -> return null
                            }
                            sum += sample
                        }
                        mono[f] = (sum / numChannels).coerceIn(-1f, 1f)
                    }
                    val durationSec = mono.size.toFloat() / sampleRate.toFloat()
                    return DecodedMonoAudio(mono, sampleRate, durationSec, displayName)
                } else {
                    val toSkip = chunkSize + (chunkSize % 2L)
                    var remaining = toSkip
                    while (remaining > 0L) {
                        val skipped = stream.skip(remaining)
                        if (skipped <= 0L) {
                            if (stream.read() == -1) return null
                            remaining -= 1L
                        } else {
                            remaining -= skipped
                        }
                    }
                }
            }
        }
        return null
    }

    private fun readFully(stream: java.io.InputStream, buf: ByteArray, length: Int): Int {
        var offset = 0
        while (offset < length) {
            val read = stream.read(buf, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return offset
    }

    private fun decodeViaMediaCodec(
        context: Context,
        uri: Uri,
        maxSeconds: Float,
        displayName: String
    ): DecodedMonoAudio {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) {
                throw IllegalArgumentException("Tệp không chứa rãnh âm thanh hợp lệ.")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Không xác định được định dạng âm thanh.")
            var sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val maxSamples = (maxSeconds * sampleRate).toInt().coerceAtLeast(sampleRate)
            val pcmOut = ByteArrayOutputStream(min(maxSamples * 2 * channelCount, 4 * 1024 * 1024))
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var collectedFrames = 0

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }

                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                            val bytesPerSample = when (pcmEncoding) {
                                AudioFormat.ENCODING_PCM_FLOAT -> 4
                                AudioFormat.ENCODING_PCM_8BIT -> 1
                                else -> 2
                            }
                            collectedFrames += chunk.size / (bytesPerSample * channelCount)
                        }
                        codec.releaseOutputBuffer(outIdx, false)

                        val maxFramesCurrent = (maxSeconds * sampleRate).toInt()
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                            collectedFrames >= maxFramesCurrent
                        ) {
                            outputDone = true
                        }
                    }
                }
            }

            val rawBytes = pcmOut.toByteArray()
            val bytesPerSample = when (pcmEncoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> 4
                AudioFormat.ENCODING_PCM_8BIT -> 1
                else -> 2
            }
            val frameBytes = bytesPerSample * channelCount
            val totalFrames = min(rawBytes.size / frameBytes, (maxSeconds * sampleRate).toInt())
            if (totalFrames <= 0) {
                throw IllegalArgumentException("Không giải mã được dữ liệu âm thanh từ tệp này.")
            }

            val mono = FloatArray(totalFrames)
            val bb = ByteBuffer.wrap(rawBytes, 0, totalFrames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (f in 0 until totalFrames) {
                var sum = 0f
                for (c in 0 until channelCount) {
                    val sample = when (pcmEncoding) {
                        AudioFormat.ENCODING_PCM_FLOAT -> bb.float
                        AudioFormat.ENCODING_PCM_8BIT -> ((bb.get().toInt() and 0xFF) - 128) / 128f
                        else -> bb.short.toFloat() / 32768f
                    }
                    sum += sample
                }
                mono[f] = (sum / channelCount).coerceIn(-1f, 1f)
            }

            val durationSec = mono.size.toFloat() / sampleRate.toFloat()
            return DecodedMonoAudio(mono, sampleRate, durationSec, displayName)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * High-quality Hann-windowed sinc resampler with anti-aliasing cutoff when downsampling.
     */
    fun resample(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
            return input.copyOf()
        }
        val ratio = dstRate.toDouble() / srcRate.toDouble()
        val outLength = max(1, (input.size * ratio).toInt())
        val out = FloatArray(outLength)

        val cutoff = min(1.0, ratio)
        val halfWidth = if (ratio < 1.0) max(12, (12.0 / ratio).toInt().coerceAtMost(32)) else 12
        val invRatio = 1.0 / ratio

        for (i in 0 until outLength) {
            val srcPos = i * invRatio
            val center = floor(srcPos).toInt()
            val start = max(0, center - halfWidth)
            val end = min(input.size - 1, center + halfWidth)

            var acc = 0.0
            var weightSum = 0.0
            for (j in start..end) {
                val x = srcPos - j
                val sincArg = x * cutoff
                val sincVal = if (kotlin.math.abs(sincArg) < 1e-8) {
                    1.0
                } else {
                    val piX = PI * sincArg
                    sin(piX) / piX
                }
                val normPos = x / halfWidth
                val window = if (kotlin.math.abs(normPos) < 1.0) {
                    0.5 * (1.0 + cos(PI * normPos))
                } else {
                    0.0
                }
                val w = sincVal * window * cutoff
                acc += input[j] * w
                weightSum += w
            }
            out[i] = if (weightSum > 1e-9) (acc / weightSum).toFloat().coerceIn(-1f, 1f) else 0f
        }
        return out
    }

    /**
     * Pre-cleans a user-imported voice cloning reference clip (matching & enhancing
     * `v3nano.py` `_preclean_reference_audio`):
     * 1. Removes DC offset & applies an 80 Hz high-pass filter to eliminate mic rumble/hum.
     * 2. Uses adaptive 20 ms RMS Voice Activity Detection (VAD) to trim leading/trailing
     *    silence and collapse overly long internal pauses (> 260 ms -> 100 ms with crossfade),
     *    preventing `reference_encoder` style tokens from encoding choppy word-by-word pauses.
     * 3. Normalizes active-speech RMS loudness to studio preset levels (~0.11 RMS, peak <= 0.92).
     */
    fun precleanReferenceAudio(samples: FloatArray, sampleRate: Int): FloatArray {
        if (samples.size < 256 || sampleRate <= 0) return samples.copyOf()

        // 1. DC offset removal
        var dcSum = 0.0
        for (s in samples) dcSum += s
        val dcMean = (dcSum / samples.size).toFloat()

        // 2. First-order 80 Hz high-pass filter: y[n] = alpha * (y[n-1] + x[n] - x[n-1])
        val hpAlpha = (1.0 / (1.0 + 2.0 * PI * 80.0 / sampleRate.toDouble())).toFloat()
        val filtered = FloatArray(samples.size)
        var prevX = samples[0] - dcMean
        var prevY = 0f
        filtered[0] = 0f
        var peak = 0f
        for (i in 1 until samples.size) {
            val x = samples[i] - dcMean
            val y = hpAlpha * (prevY + x - prevX)
            filtered[i] = y
            prevX = x
            prevY = y
            val a = kotlin.math.abs(y)
            if (a > peak) peak = a
        }
        if (peak < 1e-5f) return samples.copyOf()

        // 3. 20 ms frame RMS VAD
        val frameSize = max(160, (sampleRate * 20) / 1000)
        val numFrames = filtered.size / frameSize
        if (numFrames < 4) {
            return normalizeRmsAndPeak(filtered, sampleRate)
        }

        val frameRms = FloatArray(numFrames)
        for (f in 0 until numFrames) {
            val base = f * frameSize
            var sumSq = 0.0
            for (i in 0 until frameSize) {
                val v = filtered[base + i].toDouble()
                sumSq += v * v
            }
            frameRms[f] = kotlin.math.sqrt(sumSq / frameSize).toFloat()
        }

        val sortedRms = frameRms.copyOf().also { it.sort() }
        val noiseFloor = sortedRms[(numFrames * 0.15f).toInt().coerceIn(0, numFrames - 1)]
        val speechThr = min(
            peak * 0.22f,
            max(0.008f, max(peak * 0.03f, noiseFloor * 2.4f))
        )

        val isSpeech = BooleanArray(numFrames) { f -> frameRms[f] >= speechThr }
        // Dilate by 1 frame on each side so soft consonants / word endings are preserved
        val active = BooleanArray(numFrames) { f ->
            isSpeech[f] ||
                (f > 0 && isSpeech[f - 1]) ||
                (f + 1 < numFrames && isSpeech[f + 1])
        }

        val firstActive = active.indexOfFirst { it }
        val lastActive = active.indexOfLast { it }
        if (firstActive < 0 || lastActive <= firstActive) {
            return normalizeRmsAndPeak(filtered, sampleRate)
        }

        // Keep 2 frames (40 ms) margin at start and end
        val trimStartFrame = max(0, firstActive - 2)
        val trimEndFrame = min(numFrames - 1, lastActive + 2)

        // Collapse internal silence runs longer than 13 frames (260 ms) down to 5 frames (100 ms)
        val maxSilenceFrames = 13
        val keepHeadSilence = 2
        val keepTailSilence = 3
        val crossfadeSamples = min(frameSize / 2, max(16, (sampleRate * 10) / 1000))

        // Build list of contiguous sample segments to stitch
        val segments = ArrayList<IntRange>()
        var segStartFrame = trimStartFrame
        var f = trimStartFrame
        while (f <= trimEndFrame) {
            if (!active[f]) {
                val silStart = f
                while (f <= trimEndFrame && !active[f]) f++
                val silLen = f - silStart
                if (silLen > maxSilenceFrames && f <= trimEndFrame) {
                    val segEndFrame = min(trimEndFrame, silStart + keepHeadSilence - 1)
                    if (segEndFrame >= segStartFrame) {
                        val s0 = segStartFrame * frameSize
                        val s1 = min(filtered.size, (segEndFrame + 1) * frameSize)
                        segments.add(s0 until s1)
                    }
                    segStartFrame = max(trimStartFrame, f - keepTailSilence)
                }
            } else {
                f++
            }
        }
        val finalStart = segStartFrame * frameSize
        val finalEnd = min(filtered.size, (trimEndFrame + 1) * frameSize)
        if (finalEnd > finalStart) {
            segments.add(finalStart until finalEnd)
        }

        val totalCleanedSamples = segments.sumOf { it.last - it.first + 1 }
        val minKeepSamples = (sampleRate * 0.8f).toInt()
        val cleaned = if (totalCleanedSamples < minKeepSamples && filtered.size >= sampleRate) {
            // Safety fallback: only edge-trim without aggressive internal collapse
            val s0 = trimStartFrame * frameSize
            val s1 = min(filtered.size, (trimEndFrame + 1) * frameSize)
            filtered.copyOfRange(s0, max(s0 + 1, s1))
        } else {
            stitchSegmentsWithCrossfade(filtered, segments, crossfadeSamples)
        }

        return normalizeRmsAndPeak(cleaned, sampleRate)
    }

    /**
     * Selects the most speech-dense, rhythmically steady contiguous [windowSec] window
     * from a pre-cleaned clip so `codec_encoder` -> `reference_encoder` captures fluent
     * speaking prosody rather than quiet intros or sparse pauses.
     */
    fun extractBestSpeechWindow(
        samples: FloatArray,
        sampleRate: Int,
        windowSec: Float = 5.0f
    ): FloatArray {
        val targetSamples = max(1, (sampleRate * windowSec).toInt())
        if (samples.size <= targetSamples) {
            return applyEdgeFade(samples.copyOf(), sampleRate)
        }

        val frameSize = max(160, (sampleRate * 20) / 1000)
        val totalFrames = samples.size / frameSize
        val windowFrames = max(1, targetSamples / frameSize)
        if (totalFrames <= windowFrames) {
            return applyEdgeFade(samples.copyOf(targetSamples), sampleRate)
        }

        val frameRms = FloatArray(totalFrames)
        var maxRms = 0f
        for (f in 0 until totalFrames) {
            val base = f * frameSize
            var sumSq = 0.0
            for (i in 0 until frameSize) {
                val v = samples[base + i].toDouble()
                sumSq += v * v
            }
            val r = kotlin.math.sqrt(sumSq / frameSize).toFloat()
            frameRms[f] = r
            if (r > maxRms) maxRms = r
        }
        val activeThr = max(0.015f, maxRms * 0.14f)

        val stepFrames = max(1, (0.25f * sampleRate / frameSize).toInt())
        var bestStartFrame = 0
        var bestScore = Double.NEGATIVE_INFINITY

        var startF = 0
        val maxStartF = totalFrames - windowFrames
        while (startF <= maxStartF) {
            var activeCount = 0
            var energySum = 0.0
            var energySqSum = 0.0
            var maxSilenceRun = 0
            var curSilenceRun = 0

            for (k in 0 until windowFrames) {
                val r = frameRms[startF + k].toDouble()
                if (r >= activeThr) {
                    activeCount++
                    energySum += r
                    energySqSum += r * r
                    curSilenceRun = 0
                } else {
                    curSilenceRun++
                    if (curSilenceRun > maxSilenceRun) maxSilenceRun = curSilenceRun
                }
            }

            val activeRatio = activeCount.toDouble() / windowFrames.toDouble()
            val meanE = if (activeCount > 0) energySum / activeCount else 0.0
            val varE = if (activeCount > 0) max(0.0, energySqSum / activeCount - meanE * meanE) else 1.0
            val cv = if (meanE > 1e-6) kotlin.math.sqrt(varE) / meanE else 2.0
            val pausePenalty = (maxSilenceRun.toDouble() / windowFrames.toDouble()) * 0.8
            val earlyBias = if (maxStartF > 0) 0.04 * (startF.toDouble() / maxStartF.toDouble()) else 0.0

            // Prefer dense fluent speech, steady loudness, and minimal dead pauses
            val score = activeRatio * 2.0 + (0.35 / (1.0 + cv)) - pausePenalty - earlyBias
            if (score > bestScore) {
                bestScore = score
                bestStartFrame = startF
            }
            startF += stepFrames
        }

        val startSample = (bestStartFrame * frameSize).coerceIn(0, samples.size - targetSamples)
        return applyEdgeFade(samples.copyOfRange(startSample, startSample + targetSamples), sampleRate)
    }

    private fun stitchSegmentsWithCrossfade(
        source: FloatArray,
        segments: List<IntRange>,
        crossfadeSamples: Int
    ): FloatArray {
        if (segments.isEmpty()) return source.copyOf()
        if (segments.size == 1) {
            val r = segments[0]
            return source.copyOfRange(r.first, r.last + 1)
        }

        var totalLen = segments[0].last - segments[0].first + 1
        for (idx in 1 until segments.size) {
            val segLen = segments[idx].last - segments[idx].first + 1
            val overlap = min(crossfadeSamples, min(totalLen, segLen) / 2)
            totalLen += segLen - overlap
        }

        val out = FloatArray(totalLen)
        val firstSeg = segments[0]
        var writePos = firstSeg.last - firstSeg.first + 1
        System.arraycopy(source, firstSeg.first, out, 0, writePos)

        for (idx in 1 until segments.size) {
            val seg = segments[idx]
            val segLen = seg.last - seg.first + 1
            val overlap = min(crossfadeSamples, min(writePos, segLen) / 2)
            if (overlap > 0) {
                val overlapStart = writePos - overlap
                for (i in 0 until overlap) {
                    val alpha = (i + 1).toFloat() / (overlap + 1).toFloat()
                    out[overlapStart + i] = out[overlapStart + i] * (1f - alpha) + source[seg.first + i] * alpha
                }
                val remaining = segLen - overlap
                if (remaining > 0) {
                    System.arraycopy(source, seg.first + overlap, out, writePos, remaining)
                }
                writePos += remaining
            } else {
                System.arraycopy(source, seg.first, out, writePos, segLen)
                writePos += segLen
            }
        }
        return out
    }

    private fun normalizeRmsAndPeak(samples: FloatArray, sampleRate: Int): FloatArray {
        if (samples.isEmpty()) return samples
        var sumSq = 0.0
        var activeCount = 0
        var peak = 0f
        for (s in samples) {
            val a = kotlin.math.abs(s)
            if (a > peak) peak = a
            if (a > 0.005f) {
                sumSq += s.toDouble() * s.toDouble()
                activeCount++
            }
        }
        if (peak < 1e-5f) return samples

        val rms = if (activeCount > 0) kotlin.math.sqrt(sumSq / activeCount).toFloat() else peak * 0.35f
        val targetRms = 0.11f
        val maxPeak = 0.92f
        val gain = min(
            (targetRms / max(rms, 1e-4f)).coerceIn(0.25f, 8.0f),
            maxPeak / peak
        )
        val out = FloatArray(samples.size) { i -> (samples[i] * gain).coerceIn(-1f, 1f) }
        return applyEdgeFade(out, sampleRate)
    }

    private fun applyEdgeFade(samples: FloatArray, sampleRate: Int): FloatArray {
        val fade = min(max(1, (sampleRate * 10) / 1000), samples.size / 4)
        for (i in 0 until fade) {
            val w = i.toFloat() / fade.toFloat()
            samples[i] *= w
            samples[samples.size - 1 - i] *= w
        }
        return samples
    }

    /**
     * Computes Kaldi-compatible 80-mel log filterbank features at 16 kHz with
     * utterance-level Cepstral Mean Normalization (CMN), matching CAM++ (`speaker_encoder.onnx`).
     *
     * @return Pair(flatFbank of size [numFrames * 80], numFrames)
     */
    fun computeKaldi80MelFbank(wav16k: FloatArray): Pair<FloatArray, Int> {
        val padded = if (wav16k.size < FBANK_FRAME_LENGTH) {
            FloatArray(FBANK_FRAME_LENGTH).also { wav16k.copyInto(it) }
        } else {
            wav16k
        }
        val numFrames = 1 + (padded.size - FBANK_FRAME_LENGTH) / FBANK_FRAME_SHIFT
        val melBank = cachedMelFilterbank80
        val poveyWindow = cachedPoveyWindow400

        val features = FloatArray(numFrames * FBANK_NUM_MELS)
        val re = DoubleArray(FBANK_N_FFT)
        val im = DoubleArray(FBANK_N_FFT)
        val frameBuf = DoubleArray(FBANK_FRAME_LENGTH)
        val powerSpec = DoubleArray(FBANK_N_FFT / 2 + 1)
        val binMean = DoubleArray(FBANK_NUM_MELS)

        for (t in 0 until numFrames) {
            val start = t * FBANK_FRAME_SHIFT

            // 1. Copy frame & remove DC offset
            var dcSum = 0.0
            for (i in 0 until FBANK_FRAME_LENGTH) {
                val s = padded[start + i].toDouble()
                frameBuf[i] = s
                dcSum += s
            }
            val dcMean = dcSum / FBANK_FRAME_LENGTH
            for (i in 0 until FBANK_FRAME_LENGTH) {
                frameBuf[i] -= dcMean
            }

            // 2. Pre-emphasis (0.97)
            for (i in FBANK_FRAME_LENGTH - 1 downTo 1) {
                frameBuf[i] = frameBuf[i] - FBANK_PREEMPH * frameBuf[i - 1]
            }
            frameBuf[0] *= (1.0 - FBANK_PREEMPH)

            // 3. Apply Povey window & zero-pad to 512
            for (i in 0 until FBANK_FRAME_LENGTH) {
                re[i] = frameBuf[i] * poveyWindow[i]
                im[i] = 0.0
            }
            for (i in FBANK_FRAME_LENGTH until FBANK_N_FFT) {
                re[i] = 0.0
                im[i] = 0.0
            }

            // 4. Radix-2 512-point FFT -> power spectrum (bins 0..256)
            fftRadix2(re, im)
            for (k in 0..FBANK_N_FFT / 2) {
                powerSpec[k] = re[k] * re[k] + im[k] * im[k]
            }

            // 5. 80-Mel triangular filterbank + natural log
            val rowOffset = t * FBANK_NUM_MELS
            for (m in 0 until FBANK_NUM_MELS) {
                val filter = melBank[m]
                var energy = 0.0
                for (k in filter.startBin..filter.endBin) {
                    energy += powerSpec[k] * filter.weights[k - filter.startBin]
                }
                val logVal = ln(max(energy, FBANK_ENERGY_FLOOR))
                features[rowOffset + m] = logVal.toFloat()
                binMean[m] += logVal
            }
        }

        // 6. Utterance-level Cepstral Mean Normalization (CMN)
        for (m in 0 until FBANK_NUM_MELS) {
            binMean[m] /= numFrames.toDouble()
        }
        for (t in 0 until numFrames) {
            val rowOffset = t * FBANK_NUM_MELS
            for (m in 0 until FBANK_NUM_MELS) {
                features[rowOffset + m] = (features[rowOffset + m] - binMean[m]).toFloat()
            }
        }

        return features to numFrames
    }

    private class SparseMelFilter(
        val startBin: Int,
        val endBin: Int,
        val weights: DoubleArray
    )

    private val cachedPoveyWindow400: DoubleArray by lazy {
        DoubleArray(FBANK_FRAME_LENGTH) { n ->
            val hann = 0.5 - 0.5 * cos(2.0 * PI * n / (FBANK_FRAME_LENGTH - 1))
            hann.pow(0.85)
        }
    }

    private val cachedMelFilterbank80: Array<SparseMelFilter> by lazy {
        val numBins = FBANK_N_FFT / 2 + 1
        val melLow = hzToMelKaldi(FBANK_LOW_FREQ)
        val melHigh = hzToMelKaldi(FBANK_HIGH_FREQ)
        val melDelta = (melHigh - melLow) / (FBANK_NUM_MELS + 1)
        val fftBinWidth = CAMPLUS_SAMPLE_RATE.toDouble() / FBANK_N_FFT.toDouble()

        Array(FBANK_NUM_MELS) { m ->
            val leftMel = melLow + m * melDelta
            val centerMel = melLow + (m + 1) * melDelta
            val rightMel = melLow + (m + 2) * melDelta

            var firstBin = -1
            var lastBin = -1
            val temp = DoubleArray(numBins)
            for (k in 0 until numBins - 1) {
                val freq = k * fftBinWidth
                val mel = hzToMelKaldi(freq)
                val upSlope = (mel - leftMel) / (centerMel - leftMel)
                val downSlope = (rightMel - mel) / (rightMel - centerMel)
                val w = max(0.0, min(upSlope, downSlope))
                if (w > 0.0) {
                    temp[k] = w
                    if (firstBin == -1) firstBin = k
                    lastBin = k
                }
            }
            if (firstBin == -1) {
                SparseMelFilter(0, 0, doubleArrayOf(0.0))
            } else {
                val slice = DoubleArray(lastBin - firstBin + 1) { idx -> temp[firstBin + idx] }
                SparseMelFilter(firstBin, lastBin, slice)
            }
        }
    }

    private fun hzToMelKaldi(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)

    private fun fftRadix2(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        // Cooley-Tukey iterative FFT
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val angleStep = -2.0 * PI / len
            val wLenRe = cos(angleStep)
            val wLenIm = sin(angleStep)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}

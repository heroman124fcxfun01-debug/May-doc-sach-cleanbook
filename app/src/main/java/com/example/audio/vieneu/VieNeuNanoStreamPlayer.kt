package com.example.audio.vieneu

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Producer-Consumer 24 kHz PCM16 streaming player backed by [VieNeuNanoOnnxEngine].
 *
 * - Producer coroutine chunks each sentence (<= 140 chars), normalizes & phonemizes it,
 *   and synthesizes audio ahead of time into a bounded channel (prefetch = 2 chunks).
 * - Consumer coroutine writes PCM16 frames directly to [AudioTrack] with natural
 *   inter-sentence silence (`sentencePauseMs`) and emits live sentence highlight callbacks.
 */
class VieNeuNanoStreamPlayer(private val appContext: Context) {

    private data class RenderedChunk(
        val sentenceIndex: Int,
        val sentenceText: String,
        val isFirstChunkOfSentence: Boolean,
        val isLastChunkOfSentence: Boolean,
        val pcm16: ShortArray
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var engine: VieNeuNanoOnnxEngine? = null

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    private val cancelFlag = AtomicBoolean(false)

    fun stop() {
        cancelFlag.set(true)
        activeJob?.cancel()
        activeJob = null
        releaseTrackSafe()
    }

    fun releaseEngine() {
        stop()
        synchronized(this) {
            runCatching { engine?.close() }
            engine = null
        }
    }

    fun shutdown() {
        releaseEngine()
        scope.cancel()
    }

    /**
     * Plays a list of sentences from a paragraph seamlessly with prefetching.
     */
    fun playSentences(
        sentences: List<String>,
        sentenceIndexOffset: Int,
        voiceName: String,
        steps: Int,
        speed: Float,
        sentencePauseMs: Int,
        onSynthesizingChanged: (Boolean) -> Unit,
        onSentenceStarted: (sentenceIndex: Int, sentenceText: String) -> Unit,
        onCompleted: () -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        if (sentences.isEmpty()) {
            onCompleted()
            return
        }

        val currentCancel = AtomicBoolean(false)
        cancelFlag.set(false)

        activeJob = scope.launch {
            try {
                onSynthesizingChanged(true)
                val readyEngine = ensureEngineReady()
                if (!isActive || cancelFlag.get() || currentCancel.get()) return@launch

                val voiceData = VieNeuVoiceRepository.loadVoiceData(appContext, voiceName)
                    ?: throw IllegalStateException("Không tìm thấy dữ liệu giọng \"$voiceName\" trong voices_v3_nano.json.")

                val sway = if (steps <= 10) -1.0f else 0.0f
                val sampleRate = readyEngine.sampleRate
                val pauseSamples = ((sampleRate * sentencePauseMs.coerceIn(100, 900)) / 1000)
                val silenceBuffer = ShortArray(pauseSamples)

                val channel = Channel<RenderedChunk>(capacity = 2)

                coroutineScope {
                    // Producer: synthesize ahead on IO thread
                    val producer = launch(Dispatchers.IO) {
                        try {
                            sentences.forEachIndexed { idx, rawSentence ->
                                if (!isActive || cancelFlag.get()) return@launch
                                val normalized = VieNeuTextNormalizer.normalize(rawSentence, appContext)
                                val subChunks = VieNeuTextNormalizer.chunkTextForNano(normalized, maxChars = 140)
                                if (subChunks.isEmpty()) return@forEachIndexed

                                subChunks.forEachIndexed { subIdx, subChunk ->
                                    if (!isActive || cancelFlag.get()) return@launch
                                    val pcm = readyEngine.synthesizeTextChunkPcm16(
                                        rawChunkText = subChunk,
                                        voice = voiceData,
                                        steps = steps,
                                        cfg = VieNeuNanoOnnxEngine.DEFAULT_CFG,
                                        sway = sway,
                                        speed = speed,
                                        seed = 42L + (idx * 17L) + subIdx,
                                        isCancelled = { !isActive || cancelFlag.get() }
                                    )
                                    if (!isActive || cancelFlag.get()) return@launch
                                    if (pcm.isNotEmpty()) {
                                        channel.send(
                                            RenderedChunk(
                                                sentenceIndex = sentenceIndexOffset + idx,
                                                sentenceText = rawSentence,
                                                isFirstChunkOfSentence = subIdx == 0,
                                                isLastChunkOfSentence = subIdx == subChunks.lastIndex,
                                                pcm16 = pcm
                                            )
                                        )
                                    }
                                }
                            }
                        } finally {
                            channel.close()
                        }
                    }

                    // Consumer: write PCM16 smoothly to AudioTrack
                    val track = createAudioTrack(sampleRate)
                    activeTrack = track
                    try {
                        track.play()
                        var notifiedReady = false
                        for (chunk in channel) {
                            if (!isActive || cancelFlag.get()) break
                            if (!notifiedReady) {
                                notifiedReady = true
                                onSynthesizingChanged(false)
                            }
                            if (chunk.isFirstChunkOfSentence) {
                                onSentenceStarted(chunk.sentenceIndex, chunk.sentenceText)
                            }
                            writePcmChunked(track, chunk.pcm16) { !isActive || cancelFlag.get() }
                            if (chunk.isLastChunkOfSentence && silenceBuffer.isNotEmpty() && isActive && !cancelFlag.get()) {
                                writePcmChunked(track, silenceBuffer) { !isActive || cancelFlag.get() }
                            }
                        }
                        if (!notifiedReady) {
                            onSynthesizingChanged(false)
                        }
                    } finally {
                        producer.cancel()
                        releaseTrackSafe()
                    }
                }

                if (isActive && !cancelFlag.get()) {
                    onCompleted()
                }
            } catch (_: CancellationException) {
                onSynthesizingChanged(false)
            } catch (t: Throwable) {
                onSynthesizingChanged(false)
                if (!cancelFlag.get()) {
                    onError(t.message ?: "Lỗi tổng hợp giọng nói VieNeu-TTS v3 Nano.")
                }
            }
        }
    }

    /**
     * Synthesizes and plays a short sample phrase for voice preview.
     */
    fun previewVoice(
        voiceName: String,
        steps: Int,
        speed: Float,
        onSynthesizingChanged: (Boolean) -> Unit,
        onCompleted: () -> Unit,
        onError: (String) -> Unit
    ) {
        val sampleText = if (voiceName == VieNeuVoiceRepository.DRAFT_VOICE_KEY) {
            val draftName = VieNeuVoiceRepository.getDraftVoice()?.meta?.name?.takeIf { it.isNotBlank() }
            if (draftName != null) {
                "Xin chào, đây là giọng đọc nhân bản $draftName. Giọng này được tạo từ tệp âm thanh bạn vừa tải lên."
            } else {
                "Xin chào, đây là giọng đọc sách vừa được nhân bản từ tệp âm thanh mẫu của bạn."
            }
        } else {
            "Xin chào, tôi là $voiceName. Đây là giọng đọc sách trí tuệ nhân tạo VieNeu v3 Nano chạy hoàn toàn ngoại tuyến."
        }
        playSentences(
            sentences = listOf(sampleText),
            sentenceIndexOffset = 0,
            voiceName = voiceName,
            steps = steps,
            speed = speed,
            sentencePauseMs = 150,
            onSynthesizingChanged = onSynthesizingChanged,
            onSentenceStarted = { _, _ -> },
            onCompleted = onCompleted,
            onError = onError
        )
    }

    @Synchronized
    private fun ensureEngineReady(): VieNeuNanoOnnxEngine {
        val existing = engine
        if (existing != null && existing.isInitialized) return existing
        val instance = existing ?: VieNeuNanoOnnxEngine(appContext).also { engine = it }
        val res = instance.ensureInitialized()
        if (res.isFailure) {
            throw res.exceptionOrNull() ?: IllegalStateException("Không thể khởi tạo mô hình VieNeu-TTS v3 Nano.")
        }
        return instance
    }

    private fun createAudioTrack(sampleRate: Int): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = max(minBuf * 2, sampleRate / 2) // ~250ms ring buffer
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun writePcmChunked(
        track: AudioTrack,
        pcm: ShortArray,
        isCancelled: () -> Boolean
    ) {
        val blockSize = 2048
        var offset = 0
        while (offset < pcm.size && !isCancelled()) {
            val toWrite = minOf(blockSize, pcm.size - offset)
            val written = runCatching {
                track.write(pcm, offset, toWrite, AudioTrack.WRITE_BLOCKING)
            }.getOrDefault(-1)
            if (written <= 0) break
            offset += written
        }
    }

    private fun releaseTrackSafe() {
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }
}

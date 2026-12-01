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
 * Supports:
 * - [playChapterQueue]: Continuous cross-paragraph playback for Book Reader using ONE persistent
 *   [AudioTrack] and a 6-chunk lookahead prefetch buffer across paragraph boundaries.
 *   Eliminates "đang tải / đang tạo" pauses between sentences and paragraphs.
 * - [playSentences] / [previewVoice]: Single-sample / preview playback in Settings & Studio.
 */
class VieNeuNanoStreamPlayer(private val appContext: Context) {

    data class ChapterParagraphItem(
        val paragraphIndex: Int,
        val sentences: List<String>,
        val startSentenceIndex: Int = 0,
        val voiceName: String,
        val speakerLabel: String,
        val speed: Float
    )

    private data class GroupedPhrase(
        val firstSentenceIndex: Int,
        val speakText: String,
        val displayText: String
    )

    private data class RenderedChunk(
        val sentenceIndex: Int,
        val sentenceText: String,
        val isFirstChunkOfSentence: Boolean,
        val isLastChunkOfSentence: Boolean,
        val pcm16: ShortArray
    )

    private data class RenderedChapterChunk(
        val paragraphIndex: Int,
        val sentencesOfParagraph: List<String>,
        val sentenceIndex: Int,
        val sentenceText: String,
        val speakerLabel: String,
        val isFirstChunkOfPhrase: Boolean,
        val isLastChunkOfPhrase: Boolean,
        val isLastPhraseOfParagraph: Boolean,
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
     * Continuously plays an entire chapter's remaining paragraphs on a SINGLE [AudioTrack]
     * with cross-paragraph prefetching (up to 6 chunks ahead).
     *
     * [onSynthesizingChanged] is set to `true` ONLY while waiting on an empty buffer
     * (initial startup, or if CPU temporarily falls behind), avoiding repeated loading
     * spinners after every single sentence/paragraph.
     */
    fun playChapterQueue(
        items: List<ChapterParagraphItem>,
        steps: Int,
        cfg: Float = VieNeuNanoOnnxEngine.DEFAULT_CFG,
        clarityBoost: Boolean = true,
        sentencePauseMs: Int,
        interParagraphPauseMs: Int,
        onSynthesizingChanged: (Boolean) -> Unit,
        onItemStarted: (
            paragraphIndex: Int,
            sentencesOfParagraph: List<String>,
            sentenceIndex: Int,
            sentenceText: String,
            speakerLabel: String
        ) -> Unit,
        onChapterCompleted: () -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        if (items.isEmpty()) {
            onChapterCompleted()
            return
        }

        cancelFlag.set(false)

        activeJob = scope.launch {
            try {
                onSynthesizingChanged(true)
                val readyEngine = ensureEngineReady()
                if (!isActive || cancelFlag.get()) return@launch

                val sway = computeSmoothSway(steps)
                val sampleRate = readyEngine.sampleRate
                val sentencePauseSamples = (sampleRate * sentencePauseMs.coerceIn(80, 800)) / 1000
                val paragraphPauseSamples = (sampleRate * interParagraphPauseMs.coerceIn(220, 950)) / 1000
                val sentenceSilenceBuffer = ShortArray(sentencePauseSamples)
                val paragraphSilenceBuffer = ShortArray(paragraphPauseSamples)

                val channel = Channel<RenderedChapterChunk>(capacity = CHAPTER_PREFETCH_CAPACITY)

                coroutineScope {
                    // Producer: prefetch continuously across paragraph boundaries
                    val producer = launch(Dispatchers.IO) {
                        val voiceCache = HashMap<String, VieNeuVoiceData>(4)
                        var globalChunkCounter = 0L
                        try {
                            for (item in items) {
                                if (!isActive || cancelFlag.get()) return@launch
                                if (item.sentences.isEmpty()) continue
                                val safeStart = item.startSentenceIndex.coerceIn(0, item.sentences.lastIndex)
                                val slice = item.sentences.subList(safeStart, item.sentences.size)
                                val phrases = groupSentencesForNaturalFlow(slice, safeStart)
                                if (phrases.isEmpty()) continue

                                val voiceData = voiceCache.getOrPut(item.voiceName) {
                                    VieNeuVoiceRepository.loadVoiceData(appContext, item.voiceName)
                                        ?: throw IllegalStateException(
                                            "Không tìm thấy dữ liệu giọng \"${item.voiceName}\"."
                                        )
                                }

                                phrases.forEachIndexed { phraseIdx, phrase ->
                                    if (!isActive || cancelFlag.get()) return@launch
                                    val normalized = VieNeuTextNormalizer.normalize(phrase.speakText, appContext)
                                    // Keep the very first synthesized chunk slightly shorter for fast time-to-first-audio
                                    val chunkLimit = if (globalChunkCounter == 0L) 105 else 140
                                    val subChunks = VieNeuTextNormalizer.chunkTextForNano(normalized, maxChars = chunkLimit)
                                    if (subChunks.isEmpty()) return@forEachIndexed

                                    subChunks.forEachIndexed { subIdx, subChunk ->
                                        if (!isActive || cancelFlag.get()) return@launch
                                        val seed = 42L + (item.paragraphIndex * 131L) + (phraseIdx * 17L) + subIdx
                                        val pcm = readyEngine.synthesizeTextChunkPcm16(
                                            rawChunkText = subChunk,
                                            voice = voiceData,
                                            steps = steps,
                                            cfg = cfg,
                                            sway = sway,
                                            speed = item.speed,
                                            seed = seed,
                                            clarityBoost = clarityBoost,
                                            isCancelled = { !isActive || cancelFlag.get() }
                                        )
                                        if (!isActive || cancelFlag.get()) return@launch
                                        if (pcm.isNotEmpty()) {
                                            globalChunkCounter++
                                            channel.send(
                                                RenderedChapterChunk(
                                                    paragraphIndex = item.paragraphIndex,
                                                    sentencesOfParagraph = item.sentences,
                                                    sentenceIndex = phrase.firstSentenceIndex,
                                                    sentenceText = phrase.displayText,
                                                    speakerLabel = item.speakerLabel,
                                                    isFirstChunkOfPhrase = subIdx == 0,
                                                    isLastChunkOfPhrase = subIdx == subChunks.lastIndex,
                                                    isLastPhraseOfParagraph = phraseIdx == phrases.lastIndex,
                                                    pcm16 = pcm
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            channel.close(t)
                            return@launch
                        }
                        channel.close()
                    }

                    // Consumer: single persistent AudioTrack for seamless cross-paragraph playback
                    val track = createAudioTrack(sampleRate)
                    activeTrack = track
                    var showingLoading = true
                    try {
                        track.play()
                        while (isActive && !cancelFlag.get()) {
                            val immediate = channel.tryReceive()
                            val chunk = when {
                                immediate.isSuccess -> immediate.getOrNull()
                                immediate.isClosed -> {
                                    immediate.exceptionOrNull()?.let { throw it }
                                    break
                                }
                                else -> {
                                    if (!showingLoading) {
                                        showingLoading = true
                                        onSynthesizingChanged(true)
                                    }
                                    val awaited = channel.receiveCatching()
                                    if (awaited.isClosed) {
                                        awaited.exceptionOrNull()?.let { throw it }
                                        break
                                    }
                                    awaited.getOrNull()
                                }
                            } ?: break

                            if (showingLoading) {
                                showingLoading = false
                                onSynthesizingChanged(false)
                            }

                            if (chunk.isFirstChunkOfPhrase) {
                                onItemStarted(
                                    chunk.paragraphIndex,
                                    chunk.sentencesOfParagraph,
                                    chunk.sentenceIndex,
                                    chunk.sentenceText,
                                    chunk.speakerLabel
                                )
                            }

                            writePcmChunked(track, chunk.pcm16) { !isActive || cancelFlag.get() }

                            if (isActive && !cancelFlag.get()) {
                                if (chunk.isLastPhraseOfParagraph && chunk.isLastChunkOfPhrase) {
                                    if (paragraphSilenceBuffer.isNotEmpty()) {
                                        writePcmChunked(track, paragraphSilenceBuffer) { !isActive || cancelFlag.get() }
                                    }
                                } else if (chunk.isLastChunkOfPhrase) {
                                    if (sentenceSilenceBuffer.isNotEmpty()) {
                                        writePcmChunked(track, sentenceSilenceBuffer) { !isActive || cancelFlag.get() }
                                    }
                                }
                            }
                        }
                        if (showingLoading) {
                            onSynthesizingChanged(false)
                        }
                    } finally {
                        producer.cancel()
                        releaseTrackSafe()
                    }
                }

                if (isActive && !cancelFlag.get()) {
                    onChapterCompleted()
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
     * Plays a list of sentences seamlessly with prefetching (used for voice preview & short clips).
     */
    fun playSentences(
        sentences: List<String>,
        sentenceIndexOffset: Int,
        voiceName: String,
        steps: Int,
        cfg: Float = VieNeuNanoOnnxEngine.DEFAULT_CFG,
        clarityBoost: Boolean = true,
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

        cancelFlag.set(false)

        activeJob = scope.launch {
            try {
                onSynthesizingChanged(true)
                val readyEngine = ensureEngineReady()
                if (!isActive || cancelFlag.get()) return@launch

                val voiceData = VieNeuVoiceRepository.loadVoiceData(appContext, voiceName)
                    ?: throw IllegalStateException("Không tìm thấy dữ liệu giọng \"$voiceName\" trong voices_v3_nano.json.")

                val sway = computeSmoothSway(steps)
                val sampleRate = readyEngine.sampleRate
                val pauseSamples = ((sampleRate * sentencePauseMs.coerceIn(100, 900)) / 1000)
                val silenceBuffer = ShortArray(pauseSamples)

                val channel = Channel<RenderedChunk>(capacity = 3)

                coroutineScope {
                    val producer = launch(Dispatchers.IO) {
                        try {
                            val phrases = groupSentencesForNaturalFlow(sentences, sentenceIndexOffset)
                            phrases.forEachIndexed { idx, phrase ->
                                if (!isActive || cancelFlag.get()) return@launch
                                val normalized = VieNeuTextNormalizer.normalize(phrase.speakText, appContext)
                                val subChunks = VieNeuTextNormalizer.chunkTextForNano(normalized, maxChars = 140)
                                if (subChunks.isEmpty()) return@forEachIndexed

                                subChunks.forEachIndexed { subIdx, subChunk ->
                                    if (!isActive || cancelFlag.get()) return@launch
                                    val pcm = readyEngine.synthesizeTextChunkPcm16(
                                        rawChunkText = subChunk,
                                        voice = voiceData,
                                        steps = steps,
                                        cfg = cfg,
                                        sway = sway,
                                        speed = speed,
                                        seed = 42L + (idx * 17L) + subIdx,
                                        clarityBoost = clarityBoost,
                                        isCancelled = { !isActive || cancelFlag.get() }
                                    )
                                    if (!isActive || cancelFlag.get()) return@launch
                                    if (pcm.isNotEmpty()) {
                                        channel.send(
                                            RenderedChunk(
                                                sentenceIndex = phrase.firstSentenceIndex,
                                                sentenceText = phrase.displayText,
                                                isFirstChunkOfSentence = subIdx == 0,
                                                isLastChunkOfSentence = subIdx == subChunks.lastIndex,
                                                pcm16 = pcm
                                            )
                                        )
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            channel.close(t)
                            return@launch
                        }
                        channel.close()
                    }

                    val track = createAudioTrack(sampleRate)
                    activeTrack = track
                    var showingLoading = true
                    try {
                        track.play()
                        while (isActive && !cancelFlag.get()) {
                            val immediate = channel.tryReceive()
                            val chunk = when {
                                immediate.isSuccess -> immediate.getOrNull()
                                immediate.isClosed -> {
                                    immediate.exceptionOrNull()?.let { throw it }
                                    break
                                }
                                else -> {
                                    if (!showingLoading) {
                                        showingLoading = true
                                        onSynthesizingChanged(true)
                                    }
                                    val awaited = channel.receiveCatching()
                                    if (awaited.isClosed) {
                                        awaited.exceptionOrNull()?.let { throw it }
                                        break
                                    }
                                    awaited.getOrNull()
                                }
                            } ?: break

                            if (showingLoading) {
                                showingLoading = false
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
                        if (showingLoading) {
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
        cfg: Float = VieNeuNanoOnnxEngine.DEFAULT_CFG,
        clarityBoost: Boolean = true,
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
            cfg = cfg,
            clarityBoost = clarityBoost,
            speed = speed,
            sentencePauseMs = 150,
            onSynthesizingChanged = onSynthesizingChanged,
            onSentenceStarted = { _, _ -> },
            onCompleted = onCompleted,
            onError = onError
        )
    }

    /**
     * Merges ultra-short adjacent sentences inside a paragraph (< 48 chars) into natural
     * 50–135 char spoken phrases so VieNeu-TTS generates fluent prosody instead of choppy
     * word-by-word isolated fragments.
     */
    private fun groupSentencesForNaturalFlow(
        sentences: List<String>,
        sentenceIndexOffset: Int
    ): List<GroupedPhrase> {
        if (sentences.isEmpty()) return emptyList()
        val result = ArrayList<GroupedPhrase>(sentences.size)
        var i = 0
        while (i < sentences.size) {
            val startIdx = i
            val first = sentences[i].trim()
            i++
            if (first.isEmpty()) continue

            val speakSb = StringBuilder(first)
            while (i < sentences.size && speakSb.length < SHORT_SENTENCE_MERGE_FLOOR) {
                val next = sentences[i].trim()
                if (next.isEmpty()) {
                    i++
                    continue
                }
                val sep = if (speakSb.last() !in ".!?…;:,") ". " else " "
                if (speakSb.length + sep.length + next.length > MERGED_PHRASE_MAX_CHARS) break
                speakSb.append(sep).append(next)
                i++
            }
            val merged = speakSb.toString()
            result.add(
                GroupedPhrase(
                    firstSentenceIndex = sentenceIndexOffset + startIdx,
                    speakText = merged,
                    displayText = merged
                )
            )
        }
        return result
    }

    private fun computeSmoothSway(steps: Int): Float = when {
        steps <= 8 -> -0.6f
        steps <= 12 -> -0.3f
        else -> 0.0f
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

    companion object {
        private const val CHAPTER_PREFETCH_CAPACITY = 6
        private const val SHORT_SENTENCE_MERGE_FLOOR = 48
        private const val MERGED_PHRASE_MAX_CHARS = 135
    }
}

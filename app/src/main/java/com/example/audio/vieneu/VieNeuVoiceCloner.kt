package com.example.audio.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

data class ClonedVoiceDraft(
    val voiceData: VieNeuVoiceData,
    val sourceFileName: String,
    val durationSec: Float
)

/**
 * On-device Instant Voice Cloner for VieNeu-TTS v3 Nano (100% ONNX Runtime CPU, torch-free).
 *
 * Implements the exact `prepare_reference` pipeline from `v3nano.py`:
 * 1. Decode imported audio -> mono float32 (up to 30s).
 * 2. Extract 192-d speaker embedding via `speaker_encoder.onnx` (CAM++ on 16 kHz 80-mel Kaldi FBank + CMN).
 * 3. Extract 24-ch codec latent from first 5.0s @ 24 kHz via `codec_encoder.onnx`.
 * 4. Normalize with `latent_mean` / `latent_std` / `latent_scale` from `config.json`,
 *    group x6 via [groupLatent], crop to `min(floor(5.0 * flow_fps), ref_max_frames)`.
 * 5. Extract `[50, 256]` style tokens via `reference_encoder.onnx`.
 *
 * Sessions are released right after cloning so they consume zero RAM during normal audiobook reading.
 */
object VieNeuVoiceCloner {

    private const val ASSET_CONFIG_PATH = "vieneu_nano/config.json"
    private const val REF_SECONDS = 5.0f
    private const val MAX_REF_SECONDS = 30.0f
    private const val SPEAKER_EMB_DIM = 192
    private const val STYLE_TOKENS_SIZE = 50 * 256

    private data class CloneConfig(
        val latentMean: FloatArray,
        val latentStd: FloatArray,
        val latentScale: Float,
        val latentDim: Int,
        val group: Int,
        val flowFps: Float,
        val refMaxFrames: Int,
        val sampleRate: Int
    )

    @Volatile
    private var cachedConfig: CloneConfig? = null

    /**
     * Exact Kotlin equivalent of `v3nano.py` `_group_latent`:
     * `[1, C, T] -> pad T to multiple of g -> reshape(1, C, T/g, g).transpose(0, 1, 3, 2).reshape(1, C*g, T/g)`.
     *
     * Input [z] is flattened channels-first `[C * T]`.
     * Returns Pair(flattened `[C*g * T_grp]`, `T_grp`).
     */
    fun groupLatent(
        z: FloatArray,
        channels: Int,
        frames: Int,
        group: Int
    ): Pair<FloatArray, Int> {
        val rem = frames % group
        val paddedFrames = if (rem == 0) frames else frames + (group - rem)
        val tGrp = paddedFrames / group
        val outChannels = channels * group
        val out = FloatArray(outChannels * tGrp)

        for (c in 0 until channels) {
            val inChannelBase = c * frames
            for (k in 0 until group) {
                val outChannel = c * group + k
                val outChannelBase = outChannel * tGrp
                for (tg in 0 until tGrp) {
                    val srcT = tg * group + k
                    out[outChannelBase + tg] = if (srcT < frames) z[inChannelBase + srcT] else 0f
                }
            }
        }
        return out to tGrp
    }

    /**
     * Crops a channels-first `[channels, frames]` buffer to `[channels, min(frames, maxFrames)]`.
     */
    fun cropChannelsFirst(
        data: FloatArray,
        channels: Int,
        frames: Int,
        maxFrames: Int
    ): Pair<FloatArray, Int> {
        val keep = min(frames, maxFrames).coerceAtLeast(1)
        if (keep == frames) return data to frames
        val out = FloatArray(channels * keep)
        for (c in 0 until channels) {
            System.arraycopy(data, c * frames, out, c * keep, keep)
        }
        return out to keep
    }

    suspend fun cloneFromUri(
        context: Context,
        audioUri: Uri,
        voiceName: String,
        onProgress: (statusText: String, progress: Float) -> Unit
    ): ClonedVoiceDraft = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val config = loadCloneConfig(appContext)

        // 1. Ensure the 3 ONNX cloning encoders are downloaded (0.0 -> 0.48)
        if (!VieNeuNanoModelManager.areCloneModelsReady(appContext)) {
            VieNeuNanoModelManager.ensureCloneModelsDownloaded(appContext) { status, dlProg ->
                onProgress(status, (dlProg * 0.48f).coerceIn(0.02f, 0.48f))
            }
        }

        // 1b. Optionally download neural speech denoiser (denoiser.onnx) for crystal-clear voice samples (0.48 -> 0.58)
        val denoiserReady = VieNeuNanoModelManager.ensureDenoiserDownloadedOptional(appContext) { status, dlProg ->
            onProgress(status, (0.48f + dlProg * 0.10f).coerceIn(0.48f, 0.58f))
        }

        // 2. Decode imported audio to mono float32 (up to 30s)
        onProgress("Đang giải mã tệp âm thanh...", 0.60f)
        val decoded = VieNeuAudioDecoder.decodeMonoAudio(appContext, audioUri, MAX_REF_SECONDS)
        if (decoded.durationSec < VieNeuAudioDecoder.MIN_CLONE_SECONDS) {
            throw IllegalArgumentException(
                "Tệp âm thanh quá ngắn (${String.format(java.util.Locale.US, "%.1f", decoded.durationSec)} giây). Hãy chọn đoạn ghi âm từ 3 đến 30 giây."
            )
        }
        var maxPeak = 0f
        for (s in decoded.samples) {
            val a = abs(s)
            if (a > maxPeak) maxPeak = a
        }
        if (maxPeak < 1e-4f) {
            throw IllegalArgumentException("Tệp âm thanh bị im lặng hoặc âm lượng quá nhỏ.")
        }

        val env = OrtEnvironment.getEnvironment()
        val sessionOpts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

        try {
            // 2a. Neural speech denoising (Resemble-Enhance ONNX @ 44.1 kHz) when available
            var workingSamples = decoded.samples
            var workingSr = decoded.sampleRate
            var usedNeuralDenoiser = false
            if (denoiserReady) {
                onProgress("Đang khử tạp âm phòng bằng AI (Denoiser 44.1 kHz)...", 0.65f)
                val denoiserPath = VieNeuNanoModelManager
                    .getModelFile(appContext, VieNeuNanoModelManager.FILE_DENOISER)
                    .absolutePath
                val denoisedPair = runCatching {
                    VieNeuOnnxDenoiser.denoise(
                        samples = workingSamples,
                        sampleRate = workingSr,
                        modelPath = denoiserPath,
                        env = env,
                        opts = sessionOpts
                    )
                }.getOrNull()
                if (denoisedPair != null && denoisedPair.first.isNotEmpty()) {
                    workingSamples = denoisedPair.first
                    workingSr = denoisedPair.second
                    usedNeuralDenoiser = true
                }
            }

            // 2b. Pre-clean reference audio (DC/rumble removal, VAD silence trim & pause collapse, RMS norm)
            onProgress("Đang cân bằng âm lượng & nhịp giọng mẫu...", 0.70f)
            val cleanedSamples = VieNeuAudioDecoder.precleanReferenceAudio(
                samples = workingSamples,
                sampleRate = workingSr
            )

            // 3. Extract 192-d speaker embedding via CAM++ (speaker_encoder.onnx) on cleaned speech
            onProgress("Đang trích xuất đặc trưng giọng nói (CAM++)...", 0.76f)
            val wav16k = VieNeuAudioDecoder.resample(
                cleanedSamples,
                workingSr,
                VieNeuAudioDecoder.CAMPLUS_SAMPLE_RATE
            )
            val speakerEmb = runSpeakerEncoder(appContext, env, sessionOpts, wav16k)

            // 4. Resample cleaned speech to 24 kHz, select densest 5.0s fluent window & run codec_encoder.onnx
            onProgress("Đang phân tích ngữ điệu & âm sắc (24 kHz)...", 0.84f)
            val wav24kFull = VieNeuAudioDecoder.resample(
                cleanedSamples,
                workingSr,
                config.sampleRate
            )
            val wav24k = VieNeuAudioDecoder.extractBestSpeechWindow(
                samples = wav24kFull,
                sampleRate = config.sampleRate,
                windowSec = REF_SECONDS
            )
            val (muFlat, muFrames) = runCodecEncoder(appContext, env, sessionOpts, wav24k, config.latentDim)

            // 5. Normalize -> group x6 -> crop -> reference_encoder.onnx
            onProgress("Đang tổng hợp token phong cách giọng đọc...", 0.92f)
            val normalized = FloatArray(muFlat.size)
            for (c in 0 until config.latentDim) {
                val mean = config.latentMean[c]
                val std = config.latentStd[c].takeIf { abs(it) > 1e-6f } ?: 1f
                val scale = config.latentScale
                val base = c * muFrames
                for (t in 0 until muFrames) {
                    normalized[base + t] = ((muFlat[base + t] - mean) / std) * scale
                }
            }

            val (grouped, groupedFrames) = groupLatent(
                z = normalized,
                channels = config.latentDim,
                frames = muFrames,
                group = config.group
            )
            val maxCropFrames = min(floor(REF_SECONDS * config.flowFps).toInt(), config.refMaxFrames)
            val groupedChannels = config.latentDim * config.group
            val (refCropped, refFrames) = cropChannelsFirst(
                data = grouped,
                channels = groupedChannels,
                frames = groupedFrames,
                maxFrames = maxCropFrames
            )

            val styleTokens = runReferenceEncoder(
                context = appContext,
                env = env,
                opts = sessionOpts,
                refData = refCropped,
                refChannels = groupedChannels,
                refFrames = refFrames
            )

            val cleanName = voiceName.trim().ifBlank {
                decoded.displayName.substringBeforeLast('.').ifBlank { "Giọng tự tạo" }
            }
            val voiceMeta = VieNeuVoiceMeta(
                name = cleanName,
                description = if (usedNeuralDenoiser) {
                    "Giọng tự tạo (đã lọc nhiễu AI) • ${decoded.displayName}"
                } else {
                    "Giọng tự tạo • Nhân bản từ ${decoded.displayName}"
                },
                gender = "custom",
                refSeconds = decoded.durationSec,
                isDefault = false,
                isCustom = true
            )
            onProgress("Hoàn tất tạo giọng! Bấm Nghe thử hoặc Lưu.", 1.0f)

            ClonedVoiceDraft(
                voiceData = VieNeuVoiceData(
                    meta = voiceMeta,
                    speakerEmb = speakerEmb,
                    styleTokens = styleTokens
                ),
                sourceFileName = decoded.displayName,
                durationSec = decoded.durationSec
            )
        } finally {
            runCatching { sessionOpts.close() }
        }
    }

    private fun runSpeakerEncoder(
        context: Context,
        env: OrtEnvironment,
        opts: OrtSession.SessionOptions,
        wav16k: FloatArray
    ): FloatArray {
        val modelPath = VieNeuNanoModelManager.getModelFile(context, VieNeuNanoModelManager.FILE_SPEAKER_ENCODER).absolutePath
        env.createSession(modelPath, opts).use { session ->
            val inputName = session.inputNames.first()
            val tensorInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val shape = tensorInfo?.shape

            val inputTensor = if (shape != null && shape.size == 2) {
                // Direct waveform encoder [1, N]
                OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(wav16k),
                    longArrayOf(1L, wav16k.size.toLong())
                )
            } else {
                // Standard CAM++ 80-mel Kaldi FBank with utterance CMN
                val (fbank, numFrames) = VieNeuAudioDecoder.computeKaldi80MelFbank(wav16k)
                val isChannelsFirst = shape != null && shape.size == 3 && shape[1] == 80L && shape[2] != 80L
                if (isChannelsFirst) {
                    val transposed = FloatArray(80 * numFrames)
                    for (t in 0 until numFrames) {
                        for (m in 0 until 80) {
                            transposed[m * numFrames + t] = fbank[t * 80 + m]
                        }
                    }
                    OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(transposed),
                        longArrayOf(1L, 80L, numFrames.toLong())
                    )
                } else {
                    OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(fbank),
                        longArrayOf(1L, numFrames.toLong(), 80L)
                    )
                }
            }

            inputTensor.use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val raw = extractFloatArray(outTensor)
                    if (raw.size < SPEAKER_EMB_DIM) {
                        throw IllegalStateException("speaker_encoder.onnx trả về vector kích thước không hợp lệ (${raw.size}).")
                    }
                    return raw.copyOf(SPEAKER_EMB_DIM)
                }
            }
        }
    }

    private fun runCodecEncoder(
        context: Context,
        env: OrtEnvironment,
        opts: OrtSession.SessionOptions,
        wav24k: FloatArray,
        expectedChannels: Int
    ): Pair<FloatArray, Int> {
        val modelPath = VieNeuNanoModelManager.getModelFile(context, VieNeuNanoModelManager.FILE_CODEC_ENCODER).absolutePath
        env.createSession(modelPath, opts).use { session ->
            val inputName = session.inputNames.first()
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(wav24k),
                longArrayOf(1L, 1L, wav24k.size.toLong())
            ).use { wavTensor ->
                session.run(mapOf(inputName to wavTensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val outShape = outTensor.info.shape
                    val raw = extractFloatArray(outTensor)
                    val frames = when {
                        outShape.size == 3 && outShape[1].toInt() == expectedChannels -> outShape[2].toInt()
                        outShape.size == 3 && outShape[2].toInt() == expectedChannels -> {
                            // Transpose [1, T, C] -> [1, C, T] just in case
                            val tLen = outShape[1].toInt()
                            val transposed = FloatArray(expectedChannels * tLen)
                            for (t in 0 until tLen) {
                                for (c in 0 until expectedChannels) {
                                    transposed[c * tLen + t] = raw[t * expectedChannels + c]
                                }
                            }
                            return transposed to tLen
                        }
                        else -> raw.size / expectedChannels
                    }
                    if (frames <= 0) {
                        throw IllegalStateException("codec_encoder.onnx không trả về khung latent hợp lệ.")
                    }
                    return raw.copyOf(expectedChannels * frames) to frames
                }
            }
        }
    }

    private fun runReferenceEncoder(
        context: Context,
        env: OrtEnvironment,
        opts: OrtSession.SessionOptions,
        refData: FloatArray,
        refChannels: Int,
        refFrames: Int
    ): FloatArray {
        val modelPath = VieNeuNanoModelManager.getModelFile(context, VieNeuNanoModelManager.FILE_REFERENCE_ENCODER).absolutePath
        env.createSession(modelPath, opts).use { session ->
            val refTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(refData),
                longArrayOf(1L, refChannels.toLong(), refFrames.toLong())
            )
            val maskArray = arrayOf(BooleanArray(refFrames) { true })
            val maskTensor = OnnxTensor.createTensor(env, maskArray)

            refTensor.use { rt ->
                maskTensor.use { mt ->
                    session.run(mapOf("ref" to rt, "ref_mask" to mt)).use { result ->
                        val outTensor = result[0] as OnnxTensor
                        val raw = extractFloatArray(outTensor)
                        if (raw.size < STYLE_TOKENS_SIZE) {
                            throw IllegalStateException("reference_encoder.onnx trả về style kích thước không hợp lệ (${raw.size}).")
                        }
                        return raw.copyOf(STYLE_TOKENS_SIZE)
                    }
                }
            }
        }
    }

    private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }

    private fun loadCloneConfig(context: Context): CloneConfig {
        cachedConfig?.let { return it }
        synchronized(this) {
            cachedConfig?.let { return it }
            val jsonText = context.assets.open(ASSET_CONFIG_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(jsonText)
            val meanArr = root.getJSONArray("latent_mean")
            val stdArr = root.getJSONArray("latent_std")
            val mean = FloatArray(meanArr.length()) { idx -> meanArr.getDouble(idx).toFloat() }
            val std = FloatArray(stdArr.length()) { idx -> stdArr.getDouble(idx).toFloat() }
            val cfg = CloneConfig(
                latentMean = mean,
                latentStd = std,
                latentScale = root.optDouble("latent_scale", 0.25).toFloat(),
                latentDim = root.optInt("latent_dim", 24),
                group = root.optInt("group", 6),
                flowFps = root.optDouble("flow_fps", 15.625).toFloat(),
                refMaxFrames = root.optInt("ref_max_frames", 140),
                sampleRate = root.optInt("sample_rate", 24000)
            )
            cachedConfig = cfg
            return cfg
        }
    }
}

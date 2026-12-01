package com.example.audio.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.JsonReader
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-ONNX inference engine for VieNeu-TTS v3 Nano (48M flow-matching TTS, 24 kHz mono),
 * faithful port of `OnnxV3NanoEngine` in `v3nano.py`.
 *
 * Pipeline per chunk:
 * 1. `text_encoder.onnx` (`ids` [1, L], `style` [1, 50, 256]) -> `ctx` [1, L, D]
 * 2. `duration_predictor.onnx` (`ctx`, `ctx_mask` [1, L], `spk` [1, 192]) -> `log_s` -> `T` frames @ 15.625 fps
 * 3. `vector_estimator.onnx` Euler ODE sampling loop (`steps` steps, optional CFG + sway schedule) -> latent `x` [1, 144, T]
 * 4. `codec_decoder.onnx` (`x` [1, 144, T]) -> 24 kHz waveform -> clip + edge trim & fade -> PCM 16-bit
 */
class VieNeuNanoOnnxEngine(private val appContext: Context) : AutoCloseable {

    data class Config(
        val vocab: Map<String, Int>,
        val bosId: Int,
        val eosId: Int,
        val padId: Int,
        val flowFps: Float,
        val sampleRate: Int,
        val cfgDefault: Float,
        val stepsDefault: Int,
        val emotionTags: Map<String, String>
    )

    private var ortEnv: OrtEnvironment? = null
    private var textEncoder: OrtSession? = null
    private var durationPredictor: OrtSession? = null
    private var vectorEstimator: OrtSession? = null
    private var codecDecoder: OrtSession? = null

    private var config: Config? = null
    private var nullSpk: FloatArray? = null        // [192]
    private var nullStyle: FloatArray? = null      // [50 * 256]
    private var nullCtx: FloatArray? = null        // [1 * 2 * D]
    private var nullCtxShape: LongArray? = null    // [1, 2, D]
    private var nullMask: Array<BooleanArray>? = null // [1, 2]

    @Volatile
    private var initialized: Boolean = false

    val isInitialized: Boolean
        get() = initialized

    val sampleRate: Int
        get() = config?.sampleRate ?: DEFAULT_SAMPLE_RATE

    @Synchronized
    fun ensureInitialized(): Result<Unit> {
        if (initialized) return Result.success(Unit)
        return runCatching {
            val modelDir = VieNeuNanoModelManager.getModelDir(appContext)
            if (!VieNeuNanoModelManager.areAllModelsReady(appContext)) {
                throw IllegalStateException("Chưa tải đủ 4 tệp mô hình VieNeu-TTS v3 Nano.")
            }

            val loadedConfig = loadConfigFromAssets(appContext)
            val (loadedNullSpk, loadedNullStyle) = loadConstantsFromAssets(appContext)

            val env = OrtEnvironment.getEnvironment()
            val cores = Runtime.getRuntime().availableProcessors()
            val intraThreads = (cores / 2).coerceIn(2, 4)

            fun buildOptions(): OrtSession.SessionOptions {
                return OrtSession.SessionOptions().apply {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setInterOpNumThreads(1)
                    setIntraOpNumThreads(intraThreads)
                    runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
                }
            }

            val teSession = buildOptions().use { opts ->
                env.createSession(File(modelDir, VieNeuNanoModelManager.FILE_TEXT_ENCODER).absolutePath, opts)
            }
            val dpSession = buildOptions().use { opts ->
                env.createSession(File(modelDir, VieNeuNanoModelManager.FILE_DURATION_PREDICTOR).absolutePath, opts)
            }
            val veSession = buildOptions().use { opts ->
                env.createSession(File(modelDir, VieNeuNanoModelManager.FILE_VECTOR_ESTIMATOR).absolutePath, opts)
            }
            val cdSession = buildOptions().use { opts ->
                env.createSession(File(modelDir, VieNeuNanoModelManager.FILE_CODEC_DECODER).absolutePath, opts)
            }

            // Precompute unconditional text context `_null_ctx` for CFG once (matching v3nano.py lines 124-127)
            val nullIds = longArrayOf(loadedConfig.bosId.toLong(), loadedConfig.eosId.toLong())
            val (computedNullCtx, computedNullCtxShape) = runTextEncoder(
                env = env,
                session = teSession,
                ids = nullIds,
                style = loadedNullStyle
            )

            ortEnv = env
            textEncoder = teSession
            durationPredictor = dpSession
            vectorEstimator = veSession
            codecDecoder = cdSession
            config = loadedConfig
            nullSpk = loadedNullSpk
            nullStyle = loadedNullStyle
            nullCtx = computedNullCtx
            nullCtxShape = computedNullCtxShape
            nullMask = arrayOf(BooleanArray(2) { true })
            initialized = true
        }.onFailure {
            close()
        }
    }

    /**
     * Synthesizes a single text chunk (<= 140 chars) into 24 kHz mono PCM 16-bit samples.
     * Supports cooperative cancellation via [isCancelled] checked between Euler ODE steps.
     */
    fun synthesizeTextChunkPcm16(
        rawChunkText: String,
        voice: VieNeuVoiceData,
        steps: Int = DEFAULT_MOBILE_STEPS,
        cfg: Float = DEFAULT_CFG,
        sway: Float = DEFAULT_SWAY,
        speed: Float = 1.0f,
        seed: Long = 42L,
        isCancelled: () -> Boolean = { false }
    ): ShortArray {
        val cfgObj = config ?: error("VieNeuNanoOnnxEngine chưa được khởi tạo.")
        val normalized = VieNeuTextNormalizer.normalize(rawChunkText, appContext)
        if (normalized.isBlank()) return ShortArray(0)

        val phonemes = VieNeuPhonemizer.phonemize(normalized, cfgObj.emotionTags)
        if (phonemes.isBlank()) return ShortArray(0)

        return synthesizePhonemesPcm16(
            phonemes = phonemes,
            voice = voice,
            steps = steps,
            cfg = cfg,
            sway = sway,
            speed = speed,
            seed = seed,
            isCancelled = isCancelled
        )
    }

    fun synthesizePhonemesPcm16(
        phonemes: String,
        voice: VieNeuVoiceData,
        steps: Int = DEFAULT_MOBILE_STEPS,
        cfg: Float = DEFAULT_CFG,
        sway: Float = DEFAULT_SWAY,
        speed: Float = 1.0f,
        seed: Long = 42L,
        isCancelled: () -> Boolean = { false }
    ): ShortArray {
        val env = ortEnv ?: error("ORT environment chưa sẵn sàng.")
        val te = textEncoder ?: error("text_encoder chưa sẵn sàng.")
        val dp = durationPredictor ?: error("duration_predictor chưa sẵn sàng.")
        val ve = vectorEstimator ?: error("vector_estimator chưa sẵn sàng.")
        val cd = codecDecoder ?: error("codec_decoder chưa sẵn sàng.")
        val cfgObj = config ?: error("config chưa sẵn sàng.")
        val nSpk = nullSpk ?: error("null_spk chưa sẵn sàng.")
        val nStyle = nullStyle ?: error("null_style chưa sẵn sàng.")
        val nCtx = nullCtx ?: error("null_ctx chưa sẵn sàng.")
        val nCtxShape = nullCtxShape ?: error("null_ctx shape chưa sẵn sàng.")
        val nMask = nullMask ?: error("null_mask chưa sẵn sàng.")

        val ids = VieNeuPhonemizer.encodeToIds(
            phonemes = phonemes,
            vocab = cfgObj.vocab,
            bosId = cfgObj.bosId,
            eosId = cfgObj.eosId
        )
        if (ids.size <= 2 || isCancelled()) return ShortArray(0)

        val safeSteps = steps.coerceIn(4, 24)
        val safeSpeed = speed.coerceIn(0.6f, 2.0f)
        val safeCfg = cfg.coerceIn(0f, 5f)
        val safeSway = sway.coerceIn(-1.0f, 0.5f)

        // 1. Text Encoder -> ctx [1, L, D]
        val (ctxData, ctxShape) = runTextEncoder(env, te, ids, voice.styleTokens)
        if (isCancelled()) return ShortArray(0)

        val ctxMaskBool = arrayOf(BooleanArray(ids.size) { true })

        // 2. Duration Predictor -> log_s -> T frames
        val logS = runDurationPredictor(
            env = env,
            session = dp,
            ctxData = ctxData,
            ctxShape = ctxShape,
            ctxMask = ctxMaskBool,
            spk = voice.speakerEmb
        )
        if (isCancelled()) return ShortArray(0)

        val rawSecs = exp(logS.toDouble()) / max(safeSpeed.toDouble(), 1e-3)
        val clampedSecs = min(rawSecs, MAX_CHUNK_SECONDS.toDouble())
        val frames = max(MIN_FRAMES, (clampedSecs * cfgObj.flowFps).roundToInt())

        // 3. Initial Gaussian noise x ~ N(0, 1) of shape [1, 144, T]
        val xSize = LATENT_CHANNELS * frames
        val x = FloatArray(xSize)
        fillGaussianNoise(x, seed)
        val xShape = longArrayOf(1L, LATENT_CHANNELS.toLong(), frames.toLong())

        // Sway time grid matching v3nano.py: tg = u + sway * (cos(pi/2 * u) - 1 + u)
        val tg = FloatArray(safeSteps + 1) { i ->
            val u = i.toFloat() / safeSteps.toFloat()
            if (safeSway != 0f) {
                (u + safeSway * (cos(PI * 0.5 * u).toFloat() - 1.0f + u))
            } else {
                u
            }
        }

        // Reuse condition & null tensors across all Euler steps (big speed & memory win!)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(ctxData), ctxShape).use { ctxTensor ->
            OnnxTensor.createTensor(env, ctxMaskBool).use { ctxMaskTensor ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.speakerEmb), SPK_SHAPE).use { spkTensor ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.styleTokens), STYLE_SHAPE).use { styleTensor ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(nCtx), nCtxShape).use { nullCtxTensor ->
                            OnnxTensor.createTensor(env, nMask).use { nullMaskTensor ->
                                OnnxTensor.createTensor(env, FloatBuffer.wrap(nSpk), SPK_SHAPE).use { nullSpkTensor ->
                                    OnnxTensor.createTensor(env, FloatBuffer.wrap(nStyle), STYLE_SHAPE).use { nullStyleTensor ->
                                        val tArr = FloatArray(1)
                                        val vCondBuf = FloatArray(xSize)
                                        val vUncondBuf = FloatArray(xSize)
                                        for (stepIdx in 0 until safeSteps) {
                                            if (isCancelled()) return ShortArray(0)
                                            tArr[0] = tg[stepIdx]
                                            val dt = tg[stepIdx + 1] - tg[stepIdx]

                                            OnnxTensor.createTensor(env, FloatBuffer.wrap(x), xShape).use { xTensor ->
                                                OnnxTensor.createTensor(env, FloatBuffer.wrap(tArr), T_SHAPE).use { tTensor ->
                                                    val condInputs = mapOf(
                                                        "x" to xTensor,
                                                        "t" to tTensor,
                                                        "ctx" to ctxTensor,
                                                        "ctx_mask" to ctxMaskTensor,
                                                        "spk" to spkTensor,
                                                        "style" to styleTensor
                                                    )
                                                    val condCount = ve.run(condInputs).use { res ->
                                                        copyIntoFloatArray(res[0] as OnnxTensor, vCondBuf)
                                                    }

                                                    if (safeCfg > 0f) {
                                                        if (isCancelled()) return ShortArray(0)
                                                        val uncondInputs = mapOf(
                                                            "x" to xTensor,
                                                            "t" to tTensor,
                                                            "ctx" to nullCtxTensor,
                                                            "ctx_mask" to nullMaskTensor,
                                                            "spk" to nullSpkTensor,
                                                            "style" to nullStyleTensor
                                                        )
                                                        val uncondCount = ve.run(uncondInputs).use { res ->
                                                            copyIntoFloatArray(res[0] as OnnxTensor, vUncondBuf)
                                                        }
                                                        val count = min(x.size, min(condCount, uncondCount))
                                                        for (k in 0 until count) {
                                                            val guided = vUncondBuf[k] + safeCfg * (vCondBuf[k] - vUncondBuf[k])
                                                            x[k] += dt * guided
                                                        }
                                                    } else {
                                                        val count = min(x.size, condCount)
                                                        for (k in 0 until count) {
                                                            x[k] += dt * vCondBuf[k]
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isCancelled()) return ShortArray(0)

        // 4. Codec Decoder -> 24 kHz float waveform
        val wav = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), xShape).use { xTensor ->
            cd.run(mapOf("x" to xTensor)).use { res ->
                extractFloatArray(res[0] as OnnxTensor)
            }
        }

        return postProcessToPcm16(wav, cfgObj.sampleRate)
    }

    @Synchronized
    override fun close() {
        initialized = false
        runCatching { textEncoder?.close() }
        runCatching { durationPredictor?.close() }
        runCatching { vectorEstimator?.close() }
        runCatching { codecDecoder?.close() }
        textEncoder = null
        durationPredictor = null
        vectorEstimator = null
        codecDecoder = null
        nullCtx = null
        nullCtxShape = null
        nullMask = null
    }

    // -------------------------------------------------------------------------
    // ONNX Helpers
    // -------------------------------------------------------------------------

    private fun runTextEncoder(
        env: OrtEnvironment,
        session: OrtSession,
        ids: LongArray,
        style: FloatArray
    ): Pair<FloatArray, LongArray> {
        val idsShape = longArrayOf(1L, ids.size.toLong())
        return OnnxTensor.createTensor(env, LongBuffer.wrap(ids), idsShape).use { idsTensor ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(style), STYLE_SHAPE).use { styleTensor ->
                session.run(mapOf("ids" to idsTensor, "style" to styleTensor)).use { res ->
                    val outTensor = res[0] as OnnxTensor
                    extractFloatArray(outTensor) to outTensor.info.shape
                }
            }
        }
    }

    private fun runDurationPredictor(
        env: OrtEnvironment,
        session: OrtSession,
        ctxData: FloatArray,
        ctxShape: LongArray,
        ctxMask: Array<BooleanArray>,
        spk: FloatArray
    ): Float {
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(ctxData), ctxShape).use { ctxTensor ->
            OnnxTensor.createTensor(env, ctxMask).use { maskTensor ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(spk), SPK_SHAPE).use { spkTensor ->
                    session.run(
                        mapOf(
                            "ctx" to ctxTensor,
                            "ctx_mask" to maskTensor,
                            "spk" to spkTensor
                        )
                    ).use { res ->
                        val arr = extractFloatArray(res[0] as OnnxTensor)
                        arr.firstOrNull() ?: 0f
                    }
                }
            }
        }
    }

    private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
        val buf = tensor.floatBuffer
        val out = FloatArray(buf.remaining())
        buf.get(out)
        return out
    }

    private fun copyIntoFloatArray(tensor: OnnxTensor, dst: FloatArray): Int {
        val buf = tensor.floatBuffer
        val count = min(buf.remaining(), dst.size)
        buf.get(dst, 0, count)
        return count
    }

    private fun fillGaussianNoise(target: FloatArray, seed: Long) {
        val rng = Random(seed)
        var i = 0
        while (i < target.size) {
            var u1 = rng.nextDouble()
            while (u1 <= 1e-12) u1 = rng.nextDouble()
            val u2 = rng.nextDouble()
            val mag = sqrt(-2.0 * ln(u1))
            val theta = 2.0 * PI * u2
            target[i] = (mag * cos(theta)).toFloat()
            if (i + 1 < target.size) {
                target[i + 1] = (mag * sin(theta)).toFloat()
            }
            i += 2
        }
    }

    /**
     * Clips waveform to [-1, 1], trims leading/trailing silence with 20ms pad,
     * applies 10ms fade-in/out (matching `_trim_and_fade` in `v3nano.py`), and converts to PCM16.
     */
    private fun postProcessToPcm16(wav: FloatArray, sr: Int): ShortArray {
        if (wav.isEmpty()) return ShortArray(0)

        for (i in wav.indices) {
            val v = wav[i]
            wav[i] = when {
                v.isNaN() -> 0f
                v > 1f -> 1f
                v < -1f -> -1f
                else -> v
            }
        }

        val thr = 0.004f
        var first = -1
        var last = -1
        for (i in wav.indices) {
            if (abs(wav[i]) > thr) {
                if (first == -1) first = i
                last = i
            }
        }

        val pad = (sr * 25) / 1000
        val start = if (first >= 0) max(0, first - pad) else 0
        val end = if (last >= 0) min(wav.size, last + 1 + pad) else wav.size
        val len = (end - start).coerceAtLeast(0)
        if (len == 0) return ShortArray(0)

        val fade = min((sr * 8) / 1000, len / 2)
        val pcm = ShortArray(len)
        for (i in 0 until len) {
            var sample = wav[start + i]
            if (fade > 0) {
                if (i < fade) {
                    sample *= (i.toFloat() / fade.toFloat())
                } else if (i >= len - fade) {
                    sample *= ((len - 1 - i).toFloat() / fade.toFloat())
                }
            }
            pcm[i] = (sample * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return pcm
    }

    // -------------------------------------------------------------------------
    // Asset Config & Constants Loaders
    // -------------------------------------------------------------------------

    companion object {
        const val DEFAULT_SAMPLE_RATE = 24_000
        const val DEFAULT_MOBILE_STEPS = 8
        const val DEFAULT_CFG = 3.0f
        const val DEFAULT_SWAY = -1.0f
        private const val LATENT_CHANNELS = 144
        private const val MIN_FRAMES = 2
        private const val MAX_CHUNK_SECONDS = 15.0f
        private const val SPEAKER_EMB_DIM = 192
        private const val STYLE_LEN = 50
        private const val STYLE_DIM = 256

        private val SPK_SHAPE = longArrayOf(1L, SPEAKER_EMB_DIM.toLong())
        private val STYLE_SHAPE = longArrayOf(1L, STYLE_LEN.toLong(), STYLE_DIM.toLong())
        private val T_SHAPE = longArrayOf(1L)

        fun loadConfigFromAssets(context: Context): Config {
            val jsonText = context.applicationContext.assets
                .open("vieneu_nano/config.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val root = JSONObject(jsonText)

            val vocabObj = root.getJSONObject("vocab")
            val vocabMap = LinkedHashMap<String, Int>(vocabObj.length())
            val keys = vocabObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                vocabMap[k] = vocabObj.getInt(k)
            }

            val emotionMap = LinkedHashMap<String, String>()
            val emoObj = root.optJSONObject("emotion_tags")
            if (emoObj != null) {
                val eKeys = emoObj.keys()
                while (eKeys.hasNext()) {
                    val k = eKeys.next()
                    emotionMap[k] = emoObj.getString(k)
                }
            }

            return Config(
                vocab = vocabMap,
                bosId = vocabMap["<bos>"] ?: 1,
                eosId = vocabMap["<eos>"] ?: 2,
                padId = vocabMap["<pad>"] ?: 0,
                flowFps = root.optDouble("flow_fps", 15.625).toFloat(),
                sampleRate = root.optInt("sample_rate", DEFAULT_SAMPLE_RATE),
                cfgDefault = root.optDouble("cfg_default", 3.0).toFloat(),
                stepsDefault = root.optInt("steps_default", 16),
                emotionTags = emotionMap
            )
        }

        private fun loadConstantsFromAssets(context: Context): Pair<FloatArray, FloatArray> {
            val spk = FloatArray(SPEAKER_EMB_DIM)
            val style = FloatArray(STYLE_LEN * STYLE_DIM)

            context.applicationContext.assets.open("vieneu_nano/constants.json").use { stream ->
                JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "null_spk" -> {
                                var idx = 0
                                reader.beginArray()
                                while (reader.hasNext()) {
                                    val v = reader.nextDouble().toFloat()
                                    if (idx < spk.size) spk[idx] = v
                                    idx++
                                }
                                reader.endArray()
                            }
                            "null_style" -> {
                                var row = 0
                                reader.beginArray()
                                while (reader.hasNext()) {
                                    var col = 0
                                    reader.beginArray()
                                    while (reader.hasNext()) {
                                        val v = reader.nextDouble().toFloat()
                                        val flat = row * STYLE_DIM + col
                                        if (flat < style.size) style[flat] = v
                                        col++
                                    }
                                    reader.endArray()
                                    row++
                                }
                                reader.endArray()
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
            }
            return spk to style
        }
    }
}

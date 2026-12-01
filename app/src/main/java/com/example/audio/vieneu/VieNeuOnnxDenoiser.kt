package com.example.audio.vieneu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin port of `onnx_denoiser.py` (Resemble-Enhance ONNX Speech Denoiser).
 *
 * Exact STFT/iSTFT contract:
 * - `N_FFT = 1680` (`16 * 3 * 5 * 7`), `HOP = 420`, `WAV_RATE = 44100`, `NPAD = 441`
 * - Periodic Hann window: `0.5 - 0.5 * cos(2 * pi * n / 1680)`
 * - Center reflect pad `(840, 840)`, drop last frame -> `[1, 841, T]` for `mag`, `cos`, `sin`
 * - ONNX outputs `(sep_mag, sep_cos, sep_sin)` -> replicate-pad last frame (`edge`)
 * - WOLA iSTFT with `win^2` normalization, strip `(840, 840)` center pad, slice to original length.
 *
 * Uses a fast mixed-radix Cooley-Tukey FFT (`1680 = 2^4 * 3 * 5 * 7`) for ~150x speedup over naive DFT.
 */
object VieNeuOnnxDenoiser {

    const val N_FFT = 1680
    const val HOP = 420
    const val WAV_RATE = 44_100
    const val NPAD = 441
    const val N_FREQ = N_FFT / 2 + 1 // 841
    private const val PAD_CENTER = N_FFT / 2 // 840

    private val HANN_WIN: DoubleArray by lazy {
        DoubleArray(N_FFT) { n ->
            0.5 - 0.5 * cos(2.0 * PI * n.toDouble() / N_FFT.toDouble())
        }
    }

    private val HANN_WIN_SQ: DoubleArray by lazy {
        DoubleArray(N_FFT) { n ->
            val w = HANN_WIN[n]
            w * w
        }
    }

    /**
     * Runs `denoiser.onnx` on an arbitrary sample-rate mono waveform and returns `(denoised, 44100)`.
     */
    fun denoise(
        samples: FloatArray,
        sampleRate: Int,
        modelPath: String,
        env: OrtEnvironment,
        opts: OrtSession.SessionOptions
    ): Pair<FloatArray, Int> {
        if (samples.isEmpty()) return FloatArray(0) to WAV_RATE

        val wav44k = if (sampleRate != WAV_RATE) {
            VieNeuAudioDecoder.resample(samples, sampleRate, WAV_RATE)
        } else {
            samples.copyOf()
        }
        val origLen = wav44k.size
        if (origLen == 0) return FloatArray(0) to WAV_RATE

        var absMax = 0f
        for (s in wav44k) {
            val a = abs(s)
            if (a > absMax) absMax = a
        }
        if (absMax < 1e-7f) return wav44k to WAV_RATE

        // Normalize by abs_max and zero-pad tail by NPAD (441 samples)
        val padded = FloatArray(origLen + NPAD)
        val invAbsMax = 1f / absMax
        for (i in 0 until origLen) {
            padded[i] = wav44k[i] * invAbsMax
        }

        // _forward: normalize by (max(|w|) + 1e-7)
        var wMax = 0f
        for (s in padded) {
            val a = abs(s)
            if (a > wMax) wMax = a
        }
        val xNorm = FloatArray(padded.size)
        val invWMax = 1f / (wMax + 1e-7f)
        for (i in padded.indices) {
            xNorm[i] = padded[i] * invWMax
        }

        val stft = stft(xNorm)
        if (stft.frames <= 0) return wav44k to WAV_RATE

        val shape = longArrayOf(1L, N_FREQ.toLong(), stft.frames.toLong())
        val (sepMag, sepCos, sepSin) = env.createSession(modelPath, opts).use { session ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(stft.mag), shape).use { magT ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(stft.cos), shape).use { cosT ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(stft.sin), shape).use { sinT ->
                        val inputs = mapOf("mag" to magT, "cos" to cosT, "sin" to sinT)
                        session.run(inputs).use { res ->
                            val m = extractFloatArray(res[0] as OnnxTensor)
                            val c = extractFloatArray(res[1] as OnnxTensor)
                            val s = extractFloatArray(res[2] as OnnxTensor)
                            Triple(m, c, s)
                        }
                    }
                }
            }
        }

        val reconstructed = istft(sepMag, sepCos, sepSin, stft.frames)
        val out = FloatArray(origLen)
        val copyLen = min(origLen, reconstructed.size)
        for (i in 0 until copyLen) {
            val v = reconstructed[i] * absMax
            out[i] = when {
                v.isNaN() || v.isInfinite() -> 0f
                v > 1f -> 1f
                v < -1f -> -1f
                else -> v
            }
        }
        return out to WAV_RATE
    }

    internal data class StftResult(
        val mag: FloatArray,
        val cos: FloatArray,
        val sin: FloatArray,
        val frames: Int
    )

    internal fun stft(x: FloatArray): StftResult {
        val xp = padReflect(x, PAD_CENTER)
        val totalFrames = 1 + (xp.size - N_FFT) / HOP
        val tFrames = totalFrames - 1 // matches Python `spec = rfft(...)[:-1]`
        if (tFrames <= 0) {
            return StftResult(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        }

        val mag = FloatArray(N_FREQ * tFrames)
        val cosArr = FloatArray(N_FREQ * tFrames)
        val sinArr = FloatArray(N_FREQ * tFrames)

        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        val scratchRe = DoubleArray(N_FFT)
        val scratchIm = DoubleArray(N_FFT)
        val win = HANN_WIN

        for (t in 0 until tFrames) {
            val offset = t * HOP
            for (k in 0 until N_FFT) {
                re[k] = xp[offset + k].toDouble() * win[k]
                im[k] = 0.0
            }
            fft1680(re, im, scratchRe, scratchIm, inverse = false)

            for (f in 0 until N_FREQ) {
                val r = re[f]
                val q = im[f]
                val m = hypot(r, q)
                val inv = 1.0 / (m + 1e-8)
                val idx = f * tFrames + t
                mag[idx] = m.toFloat()
                cosArr[idx] = (r * inv).toFloat()
                sinArr[idx] = (q * inv).toFloat()
            }
        }
        return StftResult(mag, cosArr, sinArr, tFrames)
    }

    internal fun istft(
        mag: FloatArray,
        cosArr: FloatArray,
        sinArr: FloatArray,
        tFrames: Int
    ): FloatArray {
        if (tFrames <= 0) return FloatArray(0)
        // Edge-replicate last frame (T -> T + 1)
        val nFrames = tFrames + 1
        val outLen = N_FFT + HOP * (nFrames - 1)
        val out = DoubleArray(outLen)
        val wsum = DoubleArray(outLen)

        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        val scratchRe = DoubleArray(N_FFT)
        val scratchIm = DoubleArray(N_FFT)
        val win = HANN_WIN
        val winSq = HANN_WIN_SQ

        for (t in 0 until nFrames) {
            val srcT = if (t < tFrames) t else tFrames - 1
            for (f in 0 until N_FREQ) {
                val idx = f * tFrames + srcT
                val m = mag[idx].toDouble()
                re[f] = m * cosArr[idx].toDouble()
                im[f] = m * sinArr[idx].toDouble()
            }
            // Hermitian symmetry for real inverse FFT
            for (f in 1 until N_FFT / 2) {
                re[N_FFT - f] = re[f]
                im[N_FFT - f] = -im[f]
            }

            fft1680(re, im, scratchRe, scratchIm, inverse = true)

            val pos = t * HOP
            for (k in 0 until N_FFT) {
                out[pos + k] += re[k] * win[k]
                wsum[pos + k] += winSq[k]
            }
        }

        val trimmedLen = (outLen - 2 * PAD_CENTER).coerceAtLeast(0)
        val result = FloatArray(trimmedLen)
        for (i in 0 until trimmedLen) {
            val src = i + PAD_CENTER
            val denom = max(wsum[src], 1e-11)
            result[i] = (out[src] / denom).toFloat()
        }
        return result
    }

    /**
     * Exact equivalent of `np.pad(x, (pad, pad), mode="reflect")` (safe even for very short arrays).
     */
    internal fun padReflect(x: FloatArray, pad: Int): FloatArray {
        val n = x.size
        if (n == 0) return FloatArray(pad * 2)
        if (n == 1) return FloatArray(n + pad * 2) { x[0] }

        val out = FloatArray(n + pad * 2)
        val period = 2 * (n - 1)
        fun reflectIndex(i: Int): Int {
            var r = i % period
            if (r < 0) r += period
            return if (r < n) r else period - r
        }

        for (i in 0 until pad) {
            out[i] = x[reflectIndex(pad - i)]
        }
        System.arraycopy(x, 0, out, pad, n)
        for (i in 0 until pad) {
            out[pad + n + i] = x[reflectIndex(n - 2 - i)]
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Mixed-Radix Stockham FFT for N = 1680 = 2 * 2 * 2 * 2 * 3 * 5 * 7
    // -------------------------------------------------------------------------

    private val FACTORS_1680 = intArrayOf(2, 2, 2, 2, 3, 5, 7)

    /**
     * In-place complex FFT/IFFT of length [N_FFT] (1680) using Stockham auto-sort mixed-radix stages.
     * When [inverse] is true, scales by `1 / 1680`.
     */
    internal fun fft1680(
        re: DoubleArray,
        im: DoubleArray,
        bufRe: DoubleArray,
        bufIm: DoubleArray,
        inverse: Boolean
    ) {
        val n = N_FFT
        val sign = if (inverse) 1.0 else -1.0

        var srcRe = re
        var srcIm = im
        var dstRe = bufRe
        var dstIm = bufIm

        var stride = 1 // length L of sub-DFTs already computed
        for (r in FACTORS_1680) {
            val m = n / (stride * r) // number of remaining sub-DFTs after this stage
            val angleStep = sign * (2.0 * PI) / (stride * r).toDouble()

            for (k in 0 until stride) {
                for (q in 0 until r) {
                    val outGroupBase = (k + q * stride) * m
                    val kq = k + q * stride
                    // p = 0: twiddle is always 1 + 0i
                    val inBase0 = (k * r) * m
                    for (j in 0 until m) {
                        dstRe[outGroupBase + j] = srcRe[inBase0 + j]
                        dstIm[outGroupBase + j] = srcIm[inBase0 + j]
                    }
                    // p = 1..r-1: hoist twiddle cos/sin out of the j loop for ~10x speedup
                    for (p in 1 until r) {
                        val twAngle = angleStep * (p * kq).toDouble()
                        val wr = cos(twAngle)
                        val wi = sin(twAngle)
                        val inBaseP = (k * r + p) * m
                        for (j in 0 until m) {
                            val xr = srcRe[inBaseP + j]
                            val xi = srcIm[inBaseP + j]
                            val outIdx = outGroupBase + j
                            dstRe[outIdx] += xr * wr - xi * wi
                            dstIm[outIdx] += xr * wi + xi * wr
                        }
                    }
                }
            }

            // Swap ping-pong buffers
            val tmpRe = srcRe; srcRe = dstRe; dstRe = tmpRe
            val tmpIm = srcIm; srcIm = dstIm; dstIm = tmpIm
            stride *= r
        }

        // Since FACTORS_1680 has 7 stages (odd), final data resides in bufRe/bufIm -> copy back to re/im
        if (srcRe !== re) {
            if (inverse) {
                val invN = 1.0 / n.toDouble()
                for (i in 0 until n) {
                    re[i] = srcRe[i] * invN
                    im[i] = srcIm[i] * invN
                }
            } else {
                System.arraycopy(srcRe, 0, re, 0, n)
                System.arraycopy(srcIm, 0, im, 0, n)
            }
        } else if (inverse) {
            val invN = 1.0 / n.toDouble()
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }
}

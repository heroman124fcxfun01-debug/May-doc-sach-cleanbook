package com.example.audio.vieneu

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

sealed interface VieNeuModelDownloadState {
    data class NotDownloaded(
        val downloadedCount: Int = 0,
        val totalCount: Int = VieNeuNanoModelManager.MODEL_FILES.size,
        val partialBytes: Long = 0L
    ) : VieNeuModelDownloadState

    data class Downloading(
        val currentFileName: String,
        val fileIndex: Int,
        val totalFiles: Int,
        val fileBytesDownloaded: Long,
        val fileTotalBytes: Long,
        val overallProgress: Float
    ) : VieNeuModelDownloadState

    data class Ready(
        val totalSizeBytes: Long
    ) : VieNeuModelDownloadState

    data class Error(
        val message: String,
        val downloadedCount: Int,
        val totalCount: Int = VieNeuNanoModelManager.MODEL_FILES.size
    ) : VieNeuModelDownloadState
}

/**
 * Manages downloading, verifying, and removing the 4 VieNeu-TTS v3 Nano ONNX weights
 * from HuggingFace (`pnnbao-ump/VieNeu-TTS-v3-Nano`) into internal app storage
 * (`filesDir/vieneu_nano_models/`).
 */
object VieNeuNanoModelManager {

    const val HF_REPO_ID = "pnnbao-ump/VieNeu-TTS-v3-Nano"
    const val HF_TURBO_REPO_ID = "pnnbao-ump/VieNeu-TTS-v3-Turbo"
    private const val HF_BASE_URL = "https://huggingface.co/$HF_REPO_ID/resolve/main"
    private const val HF_TURBO_BASE_URL = "https://huggingface.co/$HF_TURBO_REPO_ID/resolve/main"
    private const val MODELS_DIR_NAME = "vieneu_nano_models"
    private const val MIN_VALID_FILE_BYTES = 16_384L

    const val FILE_TEXT_ENCODER = "text_encoder.onnx"
    const val FILE_DURATION_PREDICTOR = "duration_predictor.onnx"
    const val FILE_VECTOR_ESTIMATOR = "vector_estimator.onnx"
    const val FILE_CODEC_DECODER = "codec_decoder.onnx"

    // 3 bộ encoder ONNX dùng riêng cho tính năng Nhân bản giọng (Instant Voice Cloning)
    const val FILE_SPEAKER_ENCODER = "speaker_encoder.onnx"
    const val FILE_CODEC_ENCODER = "codec_encoder.onnx"
    const val FILE_REFERENCE_ENCODER = "reference_encoder.onnx"

    // Bộ khử nhiễu AI cho giọng mẫu (Resemble-Enhance ONNX — tùy chọn, tự fallback nếu không tải được)
    const val FILE_DENOISER = "denoiser.onnx"

    val MODEL_FILES: List<String> = listOf(
        FILE_TEXT_ENCODER,
        FILE_DURATION_PREDICTOR,
        FILE_VECTOR_ESTIMATOR,
        FILE_CODEC_DECODER
    )

    val CLONE_MODEL_FILES: List<String> = listOf(
        FILE_SPEAKER_ENCODER,
        FILE_CODEC_ENCODER,
        FILE_REFERENCE_ENCODER
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val _state = MutableStateFlow<VieNeuModelDownloadState>(VieNeuModelDownloadState.NotDownloaded())
    val state: StateFlow<VieNeuModelDownloadState> = _state.asStateFlow()

    @Volatile
    private var downloadJob: Job? = null

    fun getModelDir(context: Context): File {
        return File(context.applicationContext.filesDir, MODELS_DIR_NAME)
    }

    fun getModelFile(context: Context, fileName: String): File {
        return File(getModelDir(context), fileName)
    }

    fun areAllModelsReady(context: Context): Boolean {
        val dir = getModelDir(context)
        return MODEL_FILES.all { name ->
            val f = File(dir, name)
            f.exists() && f.length() >= MIN_VALID_FILE_BYTES
        }
    }

    fun areCloneModelsReady(context: Context): Boolean {
        val dir = getModelDir(context)
        return CLONE_MODEL_FILES.all { name ->
            val f = File(dir, name)
            f.exists() && f.length() >= MIN_VALID_FILE_BYTES
        }
    }

    fun isDenoiserReady(context: Context): Boolean {
        val f = File(getModelDir(context), FILE_DENOISER)
        return f.exists() && f.length() >= MIN_VALID_FILE_BYTES
    }

    fun refreshStatus(context: Context): VieNeuModelDownloadState {
        if (downloadJob?.isActive == true) {
            return _state.value
        }
        val dir = getModelDir(context)
        var readyCount = 0
        var totalBytes = 0L
        for (name in MODEL_FILES) {
            val f = File(dir, name)
            if (f.exists() && f.length() >= MIN_VALID_FILE_BYTES) {
                readyCount++
                totalBytes += f.length()
            }
        }
        val next = if (readyCount == MODEL_FILES.size) {
            VieNeuModelDownloadState.Ready(totalSizeBytes = totalBytes)
        } else {
            VieNeuModelDownloadState.NotDownloaded(
                downloadedCount = readyCount,
                totalCount = MODEL_FILES.size,
                partialBytes = totalBytes
            )
        }
        _state.value = next
        return next
    }

    fun startDownload(context: Context) {
        val appContext = context.applicationContext
        if (downloadJob?.isActive == true) return
        if (areAllModelsReady(appContext)) {
            refreshStatus(appContext)
            return
        }

        downloadJob = scope.launch {
            val dir = getModelDir(appContext).apply { mkdirs() }
            val totalFiles = MODEL_FILES.size
            try {
                for ((index, fileName) in MODEL_FILES.withIndex()) {
                    if (!isActive) throw CancellationException()
                    val destFile = File(dir, fileName)
                    if (destFile.exists() && destFile.length() >= MIN_VALID_FILE_BYTES) {
                        val doneProgress = (index + 1).toFloat() / totalFiles.toFloat()
                        _state.value = VieNeuModelDownloadState.Downloading(
                            currentFileName = fileName,
                            fileIndex = index + 1,
                            totalFiles = totalFiles,
                            fileBytesDownloaded = destFile.length(),
                            fileTotalBytes = destFile.length(),
                            overallProgress = doneProgress
                        )
                        continue
                    }

                    val partFile = File(dir, "$fileName.part")
                    val existingBytes = if (partFile.exists()) partFile.length() else 0L
                    val url = "$HF_BASE_URL/$fileName"

                    _state.value = VieNeuModelDownloadState.Downloading(
                        currentFileName = fileName,
                        fileIndex = index + 1,
                        totalFiles = totalFiles,
                        fileBytesDownloaded = existingBytes,
                        fileTotalBytes = 0L,
                        overallProgress = index.toFloat() / totalFiles.toFloat()
                    )

                    downloadSingleFile(
                        url = url,
                        partFile = partFile,
                        destFile = destFile,
                        existingBytes = existingBytes
                    ) { downloaded, total ->
                        val fileFraction = if (total > 0L) {
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val overall = ((index + fileFraction) / totalFiles.toFloat()).coerceIn(0f, 0.999f)
                        _state.value = VieNeuModelDownloadState.Downloading(
                            currentFileName = fileName,
                            fileIndex = index + 1,
                            totalFiles = totalFiles,
                            fileBytesDownloaded = downloaded,
                            fileTotalBytes = total,
                            overallProgress = overall
                        )
                    }
                }

                // Final validation
                if (areAllModelsReady(appContext)) {
                    val totalSize = MODEL_FILES.sumOf { File(dir, it).length() }
                    _state.value = VieNeuModelDownloadState.Ready(totalSizeBytes = totalSize)
                } else {
                    _state.value = VieNeuModelDownloadState.Error(
                        message = "Tải xuống chưa hoàn tất đầy đủ 4 tệp mô hình. Vui lòng thử lại.",
                        downloadedCount = countReadyFiles(dir)
                    )
                }
            } catch (_: CancellationException) {
                downloadJob = null
                refreshStatus(appContext)
            } catch (e: Exception) {
                val friendly = when {
                    e.message?.contains("Unable to resolve host", ignoreCase = true) == true ->
                        "Không có kết nối mạng để tải mô hình VieNeu v3 Nano."
                    e.message?.contains("timeout", ignoreCase = true) == true ->
                        "Kết nối tải mô hình bị quá thời gian. Vui lòng thử lại để tiếp tục."
                    else -> e.message ?: "Lỗi khi tải mô hình VieNeu v3 Nano từ HuggingFace."
                }
                _state.value = VieNeuModelDownloadState.Error(
                    message = friendly,
                    downloadedCount = countReadyFiles(dir)
                )
            } finally {
                downloadJob = null
            }
        }
    }

    fun cancelDownload(context: Context) {
        downloadJob?.cancel()
        downloadJob = null
        refreshStatus(context)
    }

    fun deleteModels(context: Context) {
        downloadJob?.cancel()
        downloadJob = null
        val dir = getModelDir(context)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        _state.value = VieNeuModelDownloadState.NotDownloaded(
            downloadedCount = 0,
            totalCount = MODEL_FILES.size,
            partialBytes = 0L
        )
    }

    suspend fun ensureCloneModelsDownloaded(
        context: Context,
        onProgress: (statusText: String, overallProgress: Float) -> Unit
    ) {
        val appContext = context.applicationContext
        if (areCloneModelsReady(appContext)) {
            onProgress("Đã sẵn sàng 3 bộ encoder nhân bản giọng", 1f)
            return
        }
        val dir = getModelDir(appContext).apply { mkdirs() }
        val totalFiles = CLONE_MODEL_FILES.size
        for ((index, fileName) in CLONE_MODEL_FILES.withIndex()) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw CancellationException()
            val destFile = File(dir, fileName)
            if (destFile.exists() && destFile.length() >= MIN_VALID_FILE_BYTES) {
                onProgress(
                    "Đã có $fileName (${index + 1}/$totalFiles)",
                    (index + 1).toFloat() / totalFiles.toFloat()
                )
                continue
            }
            val partFile = File(dir, "$fileName.part")
            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            val url = "$HF_BASE_URL/$fileName"
            val label = when (fileName) {
                FILE_SPEAKER_ENCODER -> "encoder giọng nói"
                FILE_CODEC_ENCODER -> "encoder âm sắc"
                FILE_REFERENCE_ENCODER -> "encoder phong cách"
                else -> fileName
            }
            onProgress(
                "Đang tải $label (${index + 1}/$totalFiles)...",
                index.toFloat() / totalFiles.toFloat()
            )
            val currentCtx = kotlinx.coroutines.currentCoroutineContext()
            downloadSingleFile(
                url = url,
                partFile = partFile,
                destFile = destFile,
                existingBytes = existingBytes,
                isCancelled = { !currentCtx.isActive }
            ) { downloaded, total ->
                val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                val overall = ((index + frac) / totalFiles.toFloat()).coerceIn(0f, 0.999f)
                val sizeStr = if (total > 0L) {
                    "${formatBytes(downloaded)}/${formatBytes(total)}"
                } else {
                    formatBytes(downloaded)
                }
                onProgress("Đang tải $label (${index + 1}/$totalFiles • $sizeStr)", overall)
            }
        }
        if (!areCloneModelsReady(appContext)) {
            throw IllegalStateException("Chưa tải đủ 3 tệp encoder nhân bản giọng. Vui lòng thử lại.")
        }
        onProgress("Đã tải xong 3 bộ encoder nhân bản giọng", 1f)
    }

    /**
     * Tải bộ khử nhiễu AI `denoiser.onnx` (Resemble-Enhance) theo cơ chế tùy chọn:
     * ưu tiên repo Nano, tự động fallback sang repo Turbo (giống `v3nano.py`).
     * Trả về `true` nếu sẵn sàng, `false` nếu lỗi mạng/không có tệp để không chặn quá trình tạo giọng.
     */
    suspend fun ensureDenoiserDownloadedOptional(
        context: Context,
        onProgress: (statusText: String, progress: Float) -> Unit
    ): Boolean {
        val appContext = context.applicationContext
        if (isDenoiserReady(appContext)) {
            onProgress("Bộ khử nhiễu AI giọng mẫu đã sẵn sàng", 1f)
            return true
        }
        val dir = getModelDir(appContext).apply { mkdirs() }
        val destFile = File(dir, FILE_DENOISER)
        val partFile = File(dir, "$FILE_DENOISER.part")
        val candidateUrls = listOf(
            "$HF_BASE_URL/$FILE_DENOISER",
            "$HF_TURBO_BASE_URL/$FILE_DENOISER"
        )
        val currentCtx = kotlinx.coroutines.currentCoroutineContext()
        for (url in candidateUrls) {
            if (!currentCtx.isActive) throw CancellationException()
            val ok = runCatching {
                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                onProgress("Đang tải bộ lọc khử nhiễu AI cho giọng mẫu...", 0.05f)
                downloadSingleFile(
                    url = url,
                    partFile = partFile,
                    destFile = destFile,
                    existingBytes = existingBytes,
                    isCancelled = { !currentCtx.isActive }
                ) { downloaded, total ->
                    val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.3f
                    val sizeStr = if (total > 0L) "${formatBytes(downloaded)}/${formatBytes(total)}" else formatBytes(downloaded)
                    onProgress("Đang tải bộ lọc khử nhiễu AI ($sizeStr)", frac)
                }
                isDenoiserReady(appContext)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                runCatching { partFile.delete() }
            }.getOrDefault(false)
            if (ok) {
                onProgress("Đã tải xong bộ lọc khử nhiễu AI", 1f)
                return true
            }
        }
        return false
    }

    private fun countReadyFiles(dir: File): Int {
        return MODEL_FILES.count { name ->
            val f = File(dir, name)
            f.exists() && f.length() >= MIN_VALID_FILE_BYTES
        }
    }

    private fun downloadSingleFile(
        url: String,
        partFile: File,
        destFile: File,
        existingBytes: Long,
        isCancelled: () -> Boolean = { downloadJob?.isCancelled == true },
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "EpubCleanAI-Android/2.0")
        if (existingBytes > 0L) {
            requestBuilder.header("Range", "bytes=$existingBytes-")
        }

        val call = httpClient.newCall(requestBuilder.build())
        call.execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                // If Range was invalid (416), clean part file and retry from scratch
                if (response.code == 416 && existingBytes > 0L) {
                    partFile.delete()
                    downloadSingleFile(url, partFile, destFile, 0L, isCancelled, onProgress)
                    return
                }
                throw IllegalStateException("Máy chủ HuggingFace trả về mã ${response.code} khi tải ${destFile.name}.")
            }

            val body = response.body ?: throw IllegalStateException("Phản hồi rỗng khi tải ${destFile.name}.")
            val isResuming = response.code == 206 && existingBytes > 0L
            val contentLength = body.contentLength()
            val totalBytes = if (contentLength > 0L) {
                if (isResuming) existingBytes + contentLength else contentLength
            } else {
                0L
            }

            var downloaded = if (isResuming) existingBytes else 0L
            var lastEmitTime = 0L

            body.byteStream().use { input ->
                FileOutputStream(partFile, isResuming).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted || isCancelled()) {
                            throw CancellationException()
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitTime >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                            lastEmitTime = now
                            onProgress(downloaded, totalBytes)
                        }
                    }
                    output.flush()
                }
            }

            if (partFile.length() < MIN_VALID_FILE_BYTES) {
                partFile.delete()
                throw IllegalStateException("Tệp ${destFile.name} tải về bị hỏng hoặc quá nhỏ.")
            }

            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
            onProgress(destFile.length(), destFile.length())
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 100.0) {
            String.format(java.util.Locale.US, "%.0f MB", mb)
        } else {
            String.format(java.util.Locale.US, "%.1f MB", mb)
        }
    }
}

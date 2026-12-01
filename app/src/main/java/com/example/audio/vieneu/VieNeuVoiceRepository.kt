package com.example.audio.vieneu

import android.content.Context
import android.util.JsonReader
import android.util.LruCache
import com.example.data.ReaderVoiceProfile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

data class VieNeuVoiceMeta(
    val name: String,
    val description: String,
    val gender: String,
    val refSeconds: Float,
    val isDefault: Boolean = false,
    val isCustom: Boolean = false
) {
    val isFemale: Boolean
        get() = gender.equals("female", ignoreCase = true)

    val shortTag: String
        get() = when {
            isCustom -> "Tự tạo"
            isFemale -> "Nữ"
            else -> "Nam"
        }
}

data class VieNeuVoiceData(
    val meta: VieNeuVoiceMeta,
    val speakerEmb: FloatArray, // [192]
    val styleTokens: FloatArray // [50 * 256]
)

/**
 * Memory-efficient loader for `assets/vieneu_nano/voices_v3_nano.json` PLUS
 * persistent local storage for user-cloned custom voices (`filesDir/vieneu_nano_custom_voices/`).
 */
object VieNeuVoiceRepository {

    const val DEFAULT_VOICE_NAME = "Minh Quân"
    const val DRAFT_VOICE_KEY = "__vieneu_draft_voice__"

    private const val ASSET_VOICES_PATH = "vieneu_nano/voices_v3_nano.json"
    private const val CUSTOM_VOICES_DIR = "vieneu_nano_custom_voices"
    private const val CUSTOM_INDEX_FILE = "custom_voices_index.json"
    private const val SPEAKER_EMB_DIM = 192
    private const val STYLE_LEN = 50
    private const val STYLE_DIM = 256
    private const val TOTAL_FLOATS_PER_VOICE = SPEAKER_EMB_DIM + STYLE_LEN * STYLE_DIM

    @Volatile
    private var cachedCatalog: List<VieNeuVoiceMeta>? = null

    @Volatile
    private var draftVoice: VieNeuVoiceData? = null

    private val embeddingCache = LruCache<String, VieNeuVoiceData>(4)

    private data class CustomVoiceRecord(
        val id: String,
        val name: String,
        val description: String,
        val refSeconds: Float,
        val createdAt: Long
    )

    fun setDraftVoice(voiceData: VieNeuVoiceData?) {
        draftVoice = voiceData
    }

    fun getDraftVoice(): VieNeuVoiceData? = draftVoice

    fun clearDraftVoice() {
        draftVoice = null
    }

    fun loadVoiceCatalog(context: Context): List<VieNeuVoiceMeta> {
        cachedCatalog?.let { return it }
        synchronized(this) {
            cachedCatalog?.let { return it }

            val customMetas = loadCustomRecords(context.applicationContext)
                .sortedByDescending { it.createdAt }
                .map { rec ->
                    VieNeuVoiceMeta(
                        name = rec.name,
                        description = rec.description,
                        gender = "custom",
                        refSeconds = rec.refSeconds,
                        isDefault = false,
                        isCustom = true
                    )
                }

            val presets = mutableListOf<VieNeuVoiceMeta>()
            var defaultName = DEFAULT_VOICE_NAME

            runCatching {
                context.applicationContext.assets.open(ASSET_VOICES_PATH).use { stream ->
                    JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "default_voice" -> defaultName = reader.nextString()
                                "presets" -> {
                                    reader.beginObject()
                                    while (reader.hasNext()) {
                                        val voiceName = reader.nextName()
                                        var desc = ""
                                        var gender = "male"
                                        var refSec = 0f
                                        reader.beginObject()
                                        while (reader.hasNext()) {
                                            when (reader.nextName()) {
                                                "description" -> desc = reader.nextString()
                                                "gender" -> gender = reader.nextString()
                                                "ref_seconds" -> refSec = reader.nextDouble().toFloat()
                                                else -> reader.skipValue()
                                            }
                                        }
                                        reader.endObject()
                                        presets.add(
                                            VieNeuVoiceMeta(
                                                name = voiceName,
                                                description = desc,
                                                gender = gender,
                                                refSeconds = refSec,
                                                isDefault = voiceName == defaultName,
                                                isCustom = false
                                            )
                                        )
                                    }
                                    reader.endObject()
                                }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                    }
                }
            }

            // Order: custom cloned voices first (newest first), then default preset, then storytelling presets
            val sortedPresets = presets.sortedWith(
                compareByDescending<VieNeuVoiceMeta> { it.name == defaultName }
                    .thenByDescending {
                        it.description.contains("đọc truyện", ignoreCase = true) ||
                            it.description.contains("kể chuyện", ignoreCase = true)
                    }
                    .thenBy { it.name }
            )
            val combined = customMetas + sortedPresets
            cachedCatalog = combined
            return combined
        }
    }

    fun loadVoiceData(context: Context, requestedName: String): VieNeuVoiceData? {
        if (requestedName == DRAFT_VOICE_KEY) {
            return draftVoice
        }

        val targetName = requestedName.ifBlank { DEFAULT_VOICE_NAME }
        embeddingCache.get(targetName)?.let { return it }

        val appContext = context.applicationContext

        // 1. Check custom user-cloned voices first
        val customData = runCatching { loadCustomVoiceDataByName(appContext, targetName) }.getOrNull()
        if (customData != null) {
            embeddingCache.put(targetName, customData)
            return customData
        }

        // 2. Fallback to preset catalog
        val catalog = loadVoiceCatalog(appContext)
        val resolvedName = catalog.firstOrNull { !it.isCustom && it.name == targetName }?.name
            ?: catalog.firstOrNull { it.isDefault }?.name
            ?: catalog.firstOrNull { !it.isCustom }?.name
            ?: return null

        embeddingCache.get(resolvedName)?.let { return it }

        val parsed = runCatching {
            parseSingleVoiceFromAssets(appContext, resolvedName)
        }.getOrNull() ?: return null

        embeddingCache.put(resolvedName, parsed)
        return parsed
    }

    /**
     * Persists a newly cloned voice (`speakerEmb [192]` + `styleTokens [50*256]`) into internal storage
     * (~51 KB binary file) so it survives app restarts and can be selected immediately for book reading.
     */
    fun saveCustomVoice(
        context: Context,
        rawName: String,
        speakerEmb: FloatArray,
        styleTokens: FloatArray,
        refSeconds: Float,
        sourceFileName: String
    ): VieNeuVoiceMeta {
        synchronized(this) {
            val appContext = context.applicationContext
            val dir = getCustomVoicesDir(appContext).apply { mkdirs() }
            val existing = loadCustomRecords(appContext).toMutableList()

            val baseName = rawName.trim().ifBlank { "Giọng tự tạo ${existing.size + 1}" }
            // Avoid colliding with preset names or existing custom names
            val presetNames = loadVoiceCatalog(appContext).filter { !it.isCustom }.map { it.name }.toSet()
            var finalName = baseName
            var suffix = 2
            while (finalName in presetNames) {
                finalName = "$baseName ($suffix)"
                suffix++
            }

            // If a custom voice with the same name exists, overwrite its data
            val prevRecord = existing.firstOrNull { it.name.equals(finalName, ignoreCase = true) }
            val voiceId = prevRecord?.id ?: UUID.randomUUID().toString().replace("-", "").take(12)
            existing.removeAll { it.id == voiceId }

            val binFile = File(dir, "$voiceId.bin")
            val bb = ByteBuffer.allocate(TOTAL_FLOATS_PER_VOICE * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until SPEAKER_EMB_DIM) {
                bb.putFloat(if (i < speakerEmb.size) speakerEmb[i] else 0f)
            }
            val styleSize = STYLE_LEN * STYLE_DIM
            for (i in 0 until styleSize) {
                bb.putFloat(if (i < styleTokens.size) styleTokens[i] else 0f)
            }
            binFile.writeBytes(bb.array())

            val durationText = String.format(java.util.Locale.US, "%.1fs", refSeconds)
            val description = "Giọng tự tạo • $durationText (${sourceFileName.take(28)})"
            val newRecord = CustomVoiceRecord(
                id = voiceId,
                name = finalName,
                description = description,
                refSeconds = refSeconds,
                createdAt = System.currentTimeMillis()
            )
            existing.add(0, newRecord)
            saveCustomRecords(appContext, existing)

            val meta = VieNeuVoiceMeta(
                name = finalName,
                description = description,
                gender = "custom",
                refSeconds = refSeconds,
                isDefault = false,
                isCustom = true
            )
            val savedData = VieNeuVoiceData(
                meta = meta,
                speakerEmb = speakerEmb.copyOf(SPEAKER_EMB_DIM),
                styleTokens = styleTokens.copyOf(styleSize)
            )
            embeddingCache.put(finalName, savedData)
            cachedCatalog = null
            return meta
        }
    }

    fun deleteCustomVoice(context: Context, voiceName: String): List<VieNeuVoiceMeta> {
        synchronized(this) {
            val appContext = context.applicationContext
            val dir = getCustomVoicesDir(appContext)
            val existing = loadCustomRecords(appContext).toMutableList()
            val removed = existing.filter { it.name == voiceName }
            if (removed.isNotEmpty()) {
                removed.forEach { rec ->
                    runCatching { File(dir, "${rec.id}.bin").delete() }
                    embeddingCache.remove(rec.name)
                }
                existing.removeAll { it.name == voiceName }
                saveCustomRecords(appContext, existing)
                cachedCatalog = null
            }
            return loadVoiceCatalog(appContext)
        }
    }

    /**
     * Maps the app's 6 character voice profiles (`FEMALE_1..3`, `MALE_1..3`)
     * to distinct VieNeu-TTS v3 Nano preset voices for multi-character audiobook reading.
     */
    fun mapCharacterProfileToVoice(
        profile: ReaderVoiceProfile,
        fallbackNarratorVoice: String
    ): String {
        return when (profile) {
            ReaderVoiceProfile.FEMALE_1 -> "Mỹ Duyên"
            ReaderVoiceProfile.FEMALE_2 -> "Trúc Ly"
            ReaderVoiceProfile.FEMALE_3 -> "Ái Hân"
            ReaderVoiceProfile.MALE_1 -> "Minh Quân"
            ReaderVoiceProfile.MALE_2 -> "Đức Trí"
            ReaderVoiceProfile.MALE_3 -> "Anh Khôi"
        }.ifBlank { fallbackNarratorVoice }
    }

    fun clearCache() {
        embeddingCache.evictAll()
        cachedCatalog = null
    }

    private fun getCustomVoicesDir(context: Context): File {
        return File(context.filesDir, CUSTOM_VOICES_DIR)
    }

    private fun loadCustomRecords(context: Context): List<CustomVoiceRecord> {
        val indexFile = File(getCustomVoicesDir(context), CUSTOM_INDEX_FILE)
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
            val list = mutableListOf<CustomVoiceRecord>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("id")
                val name = obj.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) {
                    val binFile = File(getCustomVoicesDir(context), "$id.bin")
                    if (binFile.exists() && binFile.length() == TOTAL_FLOATS_PER_VOICE * 4L) {
                        list.add(
                            CustomVoiceRecord(
                                id = id,
                                name = name,
                                description = obj.optString("description", "Giọng tự tạo"),
                                refSeconds = obj.optDouble("refSeconds", 5.0).toFloat(),
                                createdAt = obj.optLong("createdAt", 0L)
                            )
                        )
                    }
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun saveCustomRecords(context: Context, records: List<CustomVoiceRecord>) {
        val dir = getCustomVoicesDir(context).apply { mkdirs() }
        val arr = JSONArray()
        records.forEach { rec ->
            arr.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("name", rec.name)
                    put("description", rec.description)
                    put("refSeconds", rec.refSeconds.toDouble())
                    put("createdAt", rec.createdAt)
                }
            )
        }
        File(dir, CUSTOM_INDEX_FILE).writeText(arr.toString(), Charsets.UTF_8)
    }

    private fun loadCustomVoiceDataByName(context: Context, voiceName: String): VieNeuVoiceData? {
        val rec = loadCustomRecords(context).firstOrNull { it.name == voiceName } ?: return null
        val binFile = File(getCustomVoicesDir(context), "${rec.id}.bin")
        if (!binFile.exists()) return null
        val bytes = binFile.readBytes()
        if (bytes.size < TOTAL_FLOATS_PER_VOICE * 4) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val spk = FloatArray(SPEAKER_EMB_DIM) { bb.float }
        val style = FloatArray(STYLE_LEN * STYLE_DIM) { bb.float }
        return VieNeuVoiceData(
            meta = VieNeuVoiceMeta(
                name = rec.name,
                description = rec.description,
                gender = "custom",
                refSeconds = rec.refSeconds,
                isDefault = false,
                isCustom = true
            ),
            speakerEmb = spk,
            styleTokens = style
        )
    }

    private fun parseSingleVoiceFromAssets(context: Context, voiceName: String): VieNeuVoiceData? {
        context.assets.open(ASSET_VOICES_PATH).use { stream ->
            JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                var defaultName = DEFAULT_VOICE_NAME
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "default_voice" -> defaultName = reader.nextString()
                        "presets" -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val currentName = reader.nextName()
                                if (currentName != voiceName) {
                                    reader.skipValue()
                                    continue
                                }
                                var desc = ""
                                var gender = "male"
                                var refSec = 0f
                                val spk = FloatArray(SPEAKER_EMB_DIM)
                                val style = FloatArray(STYLE_LEN * STYLE_DIM)

                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "description" -> desc = reader.nextString()
                                        "gender" -> gender = reader.nextString()
                                        "ref_seconds" -> refSec = reader.nextDouble().toFloat()
                                        "speaker_emb" -> {
                                            var idx = 0
                                            reader.beginArray()
                                            while (reader.hasNext()) {
                                                val v = reader.nextDouble().toFloat()
                                                if (idx < spk.size) spk[idx] = v
                                                idx++
                                            }
                                            reader.endArray()
                                        }
                                        "style" -> {
                                            var row = 0
                                            reader.beginArray()
                                            while (reader.hasNext()) {
                                                var col = 0
                                                reader.beginArray()
                                                while (reader.hasNext()) {
                                                    val v = reader.nextDouble().toFloat()
                                                    val flatIdx = row * STYLE_DIM + col
                                                    if (flatIdx < style.size) style[flatIdx] = v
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
                                return VieNeuVoiceData(
                                    meta = VieNeuVoiceMeta(
                                        name = currentName,
                                        description = desc,
                                        gender = gender,
                                        refSeconds = refSec,
                                        isDefault = currentName == defaultName,
                                        isCustom = false
                                    ),
                                    speakerEmb = spk,
                                    styleTokens = style
                                )
                            }
                            reader.endObject()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
        }
        return null
    }
}

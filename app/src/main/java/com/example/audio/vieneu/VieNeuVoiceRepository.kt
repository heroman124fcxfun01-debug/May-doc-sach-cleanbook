package com.example.audio.vieneu

import android.content.Context
import android.util.JsonReader
import android.util.LruCache
import com.example.data.ReaderVoiceProfile
import java.io.InputStreamReader

data class VieNeuVoiceMeta(
    val name: String,
    val description: String,
    val gender: String,
    val refSeconds: Float,
    val isDefault: Boolean = false
) {
    val isFemale: Boolean
        get() = gender.equals("female", ignoreCase = true)

    val shortTag: String
        get() = if (isFemale) "Nữ" else "Nam"
}

data class VieNeuVoiceData(
    val meta: VieNeuVoiceMeta,
    val speakerEmb: FloatArray, // [192]
    val styleTokens: FloatArray // [50 * 256]
)

/**
 * Memory-efficient loader for `assets/vieneu_nano/voices_v3_nano.json`.
 * Uses Android's streaming [JsonReader] so listing voices uses almost zero RAM
 * and only the active voice(s) have their 50x256 style matrices cached (LRU of 4).
 */
object VieNeuVoiceRepository {

    const val DEFAULT_VOICE_NAME = "Minh Quân"
    private const val ASSET_VOICES_PATH = "vieneu_nano/voices_v3_nano.json"
    private const val SPEAKER_EMB_DIM = 192
    private const val STYLE_LEN = 50
    private const val STYLE_DIM = 256

    @Volatile
    private var cachedCatalog: List<VieNeuVoiceMeta>? = null

    private val embeddingCache = LruCache<String, VieNeuVoiceData>(4)

    fun loadVoiceCatalog(context: Context): List<VieNeuVoiceMeta> {
        cachedCatalog?.let { return it }
        synchronized(this) {
            cachedCatalog?.let { return it }
            val result = mutableListOf<VieNeuVoiceMeta>()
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
                                        result.add(
                                            VieNeuVoiceMeta(
                                                name = voiceName,
                                                description = desc,
                                                gender = gender,
                                                refSeconds = refSec,
                                                isDefault = voiceName == defaultName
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

            // Order: default voice first, then storytelling voices, then remaining
            val sorted = result.sortedWith(
                compareByDescending<VieNeuVoiceMeta> { it.name == defaultName }
                    .thenByDescending {
                        it.description.contains("đọc truyện", ignoreCase = true) ||
                            it.description.contains("kể chuyện", ignoreCase = true)
                    }
                    .thenBy { it.name }
            )
            cachedCatalog = sorted
            return sorted
        }
    }

    fun loadVoiceData(context: Context, requestedName: String): VieNeuVoiceData? {
        val targetName = requestedName.ifBlank { DEFAULT_VOICE_NAME }
        embeddingCache.get(targetName)?.let { return it }

        val catalog = loadVoiceCatalog(context)
        val resolvedName = catalog.firstOrNull { it.name == targetName }?.name
            ?: catalog.firstOrNull { it.isDefault }?.name
            ?: catalog.firstOrNull()?.name
            ?: return null

        embeddingCache.get(resolvedName)?.let { return it }

        val parsed = runCatching {
            parseSingleVoiceFromAssets(context.applicationContext, resolvedName)
        }.getOrNull() ?: return null

        embeddingCache.put(resolvedName, parsed)
        return parsed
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
                                        isDefault = currentName == defaultName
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

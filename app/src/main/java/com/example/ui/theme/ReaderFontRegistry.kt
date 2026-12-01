package com.example.ui.theme

import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.R
import com.example.data.CustomImportedFont
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Thông tin một font chữ có thể dùng trong trình đọc sách (gồm 13 font chuẩn máy đọc sách & sách in tích hợp sẵn và font người dùng nhập).
 */
data class ReaderFontOption(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val isCustom: Boolean = false,
    val filePath: String? = null
)

/**
 * Quản lý toàn bộ font chữ Offline cho BookReaderScreen:
 * - 13 font chữ chuyên máy đọc sách & sách in có chân cao cấp hỗ trợ đầy đủ dấu tiếng Việt:
 *   `Literata`, `Source Serif 4`, `Newsreader`, `Crimson Pro`, `Bitter`, `Noto Serif`,
 *   `Lora`, `Merriweather`, `EB Garamond`, `Spectral`, `Alegreya`, `Vollkorn`, `IBM Plex Serif`
 * - Font `.ttf` / `.otf` do người dùng tự nhập (lưu cục bộ trong `filesDir/book_library/custom_fonts/`)
 */
object ReaderFontRegistry {

    const val DEFAULT_FONT_ID = "literata"

    private val customFontCache = ConcurrentHashMap<String, FontFamily>()

    private val literataFamily: FontFamily by lazy {
        FontFamily(Font(R.font.literata, FontWeight.Normal))
    }

    private val sourceSerif4Family: FontFamily by lazy {
        FontFamily(Font(R.font.source_serif_4, FontWeight.Normal))
    }

    private val newsreaderFamily: FontFamily by lazy {
        FontFamily(Font(R.font.newsreader, FontWeight.Normal))
    }

    private val crimsonProFamily: FontFamily by lazy {
        FontFamily(Font(R.font.crimson_pro, FontWeight.Normal))
    }

    private val bitterFamily: FontFamily by lazy {
        FontFamily(Font(R.font.bitter, FontWeight.Normal))
    }

    private val notoSerifFamily: FontFamily by lazy {
        FontFamily(Font(R.font.noto_serif, FontWeight.Normal))
    }

    private val loraFamily: FontFamily by lazy {
        FontFamily(Font(R.font.lora, FontWeight.Normal))
    }

    private val merriweatherFamily: FontFamily by lazy {
        FontFamily(Font(R.font.merriweather, FontWeight.Normal))
    }

    private val ebGaramondFamily: FontFamily by lazy {
        FontFamily(Font(R.font.eb_garamond, FontWeight.Normal))
    }

    private val spectralFamily: FontFamily by lazy {
        FontFamily(Font(R.font.spectral, FontWeight.Normal))
    }

    private val alegreyaFamily: FontFamily by lazy {
        FontFamily(Font(R.font.alegreya, FontWeight.Normal))
    }

    private val vollkornFamily: FontFamily by lazy {
        FontFamily(Font(R.font.vollkorn, FontWeight.Normal))
    }

    private val ibmPlexSerifFamily: FontFamily by lazy {
        FontFamily(Font(R.font.ibm_plex_serif, FontWeight.Normal))
    }

    val builtInFonts: List<ReaderFontOption> = listOf(
        ReaderFontOption(
            id = "literata",
            displayName = "Literata",
            subtitle = "Chuẩn máy đọc sách (Play Books), sắc nét"
        ),
        ReaderFontOption(
            id = "source_serif_4",
            displayName = "Source Serif 4",
            subtitle = "Chuẩn sách in xuất bản (Adobe), nét thanh rõ"
        ),
        ReaderFontOption(
            id = "newsreader",
            displayName = "Newsreader",
            subtitle = "Chuẩn máy đọc sách dài (kiểu Bookerly), êm mắt"
        ),
        ReaderFontOption(
            id = "crimson_pro",
            displayName = "Crimson Pro",
            subtitle = "Chuẩn sách in cổ điển thanh thoát, nhẹ mắt"
        ),
        ReaderFontOption(
            id = "bitter",
            displayName = "Bitter",
            subtitle = "Chuẩn máy đọc sách E-Ink (kiểu Caecilia)"
        ),
        ReaderFontOption(
            id = "noto_serif",
            displayName = "Noto Serif",
            subtitle = "Chuẩn sách in tiếng Việt, dấu cân đối"
        ),
        ReaderFontOption(
            id = "lora",
            displayName = "Lora",
            subtitle = "Chữ tiểu thuyết văn học mềm mại"
        ),
        ReaderFontOption(
            id = "merriweather",
            displayName = "Merriweather",
            subtitle = "Chữ sách in rõ ràng, dễ đọc lâu"
        ),
        ReaderFontOption(
            id = "eb_garamond",
            displayName = "EB Garamond",
            subtitle = "Chữ sách in cổ điển châu Âu sang trọng"
        ),
        ReaderFontOption(
            id = "spectral",
            displayName = "Spectral",
            subtitle = "Chữ sách hiện đại êm mắt trên màn hình"
        ),
        ReaderFontOption(
            id = "alegreya",
            displayName = "Alegreya",
            subtitle = "Chữ văn học in sách, nhịp đọc tự nhiên"
        ),
        ReaderFontOption(
            id = "vollkorn",
            displayName = "Vollkorn",
            subtitle = "Chữ sách in dày dặn, ấm áp như mực thật"
        ),
        ReaderFontOption(
            id = "ibm_plex_serif",
            displayName = "IBM Plex Serif",
            subtitle = "Chữ sách in hiện đại sắc sảo, dễ quét nhanh"
        )
    )

    fun allFontOptions(customFonts: List<CustomImportedFont>): List<ReaderFontOption> {
        val customOptions = customFonts.map { cf ->
            ReaderFontOption(
                id = cf.id,
                displayName = cf.displayName,
                subtitle = "Font đã nhập (.ttf/.otf)",
                isCustom = true,
                filePath = cf.filePath
            )
        }
        return customOptions + builtInFonts
    }

    fun findFontDisplayName(fontId: String, customFonts: List<CustomImportedFont>): String {
        return allFontOptions(customFonts).firstOrNull { it.id == fontId }?.displayName
            ?: builtInFonts.first().displayName
    }

    fun resolveFontFamily(fontId: String, customFonts: List<CustomImportedFont>): FontFamily {
        return when (fontId) {
            "literata" -> literataFamily
            "source_serif_4" -> sourceSerif4Family
            "newsreader" -> newsreaderFamily
            "crimson_pro" -> crimsonProFamily
            "bitter" -> bitterFamily
            "noto_serif" -> notoSerifFamily
            "lora" -> loraFamily
            "merriweather" -> merriweatherFamily
            "eb_garamond" -> ebGaramondFamily
            "spectral" -> spectralFamily
            "alegreya" -> alegreyaFamily
            "vollkorn" -> vollkornFamily
            "ibm_plex_serif" -> ibmPlexSerifFamily
            else -> {
                val custom = customFonts.firstOrNull { it.id == fontId }
                if (custom != null) {
                    loadCustomFontFamily(custom.filePath) ?: literataFamily
                } else {
                    literataFamily
                }
            }
        }
    }

    fun loadCustomFontFamily(filePath: String): FontFamily? {
        customFontCache[filePath]?.let { return it }
        val file = File(filePath)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val typeface = Typeface.createFromFile(file)
            val family = FontFamily(typeface)
            customFontCache[filePath] = family
            family
        }.getOrNull()
    }

    fun evictCachedFont(filePath: String) {
        customFontCache.remove(filePath)
    }
}

package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.vieneu.VieNeuModelDownloadState
import com.example.audio.vieneu.VieNeuNanoModelManager
import com.example.audio.vieneu.VieNeuVoiceMeta
import com.example.data.LibraryManager
import com.example.data.ReaderPreferences
import com.example.data.TtsEngineType
import com.example.ui.theme.IosBlue
import com.example.ui.theme.IosGreen
import com.example.ui.theme.IosRed
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Bộ chọn chuyển đổi giữa TTS Hệ thống và VieNeu-TTS v3 Nano (ONNX AI 24 kHz).
 */
@Composable
fun TtsEngineModeSelector(
    selectedEngine: TtsEngineType,
    onSelectEngine: (TtsEngineType) -> Unit,
    modifier: Modifier = Modifier
) {
    val cardBg = neoSecondaryPaperColor()
    val itemBg = neoPaperSurfaceColor()
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(end = 3.dp, bottom = 3.dp)
            .neoHardOffsetShadow(cornerRadius = 15.dp, offsetX = 3.dp, offsetY = 3.dp, shadowColor = shadowCol)
            .clip(RoundedCornerShape(15.dp))
            .background(cardBg)
            .border(1.5.dp, borderCol, RoundedCornerShape(15.dp))
            .padding(12.dp)
            .testTag("tts_engine_selector_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Bộ máy đọc sách (TTS Engine)",
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            color = primaryInk
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TtsEngineType.entries.forEach { engine ->
                val selected = selectedEngine == engine
                val isNano = engine == TtsEngineType.VIENEU_NANO
                NeoBrutalistPressBox(
                    onClick = { onSelectEngine(engine) },
                    isPill = false,
                    cornerRadius = 12.dp,
                    shadowOffset = 2.dp,
                    pressDepth = 2.dp,
                    borderWidth = 1.5.dp,
                    containerColor = if (selected) IosBlue else itemBg,
                    borderColor = borderCol,
                    shadowColor = shadowCol,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("tts_engine_option_${engine.storageKey}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (isNano) Icons.Rounded.AutoAwesome else Icons.Rounded.RecordVoiceOver,
                            contentDescription = engine.label,
                            tint = if (selected) Color.White else IosBlue,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = engine.label,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (selected) Color.White else primaryInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isNano) "AI 24 kHz" else "Có sẵn",
                                fontSize = 9.5.sp,
                                color = if (selected) Color.White.copy(alpha = 0.88f) else secondaryInk,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Khối cài đặt đầy đủ cho VieNeu-TTS v3 Nano (tải 4 tệp ONNX từ HuggingFace,
 * chọn 11 giọng preset từ voices_v3_nano.json, nghe thử, chọn Euler steps, tốc độ & nhịp nghỉ).
 */
@Composable
fun VieNeuNanoSettingsSection(
    readerPrefs: ReaderPreferences,
    modelState: VieNeuModelDownloadState,
    voices: List<VieNeuVoiceMeta>,
    activePreviewTag: String?,
    isSynthesizingAi: Boolean,
    previewTag: String,
    onDownloadModels: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModels: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (voiceName: String, steps: Int, speed: Float) -> Unit,
    onSelectSteps: (Int) -> Unit,
    onChangeSpeechRate: (Float) -> Unit,
    onChangeSentencePauseMs: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val cardBg = neoSecondaryPaperColor()
    val itemBg = neoPaperSurfaceColor()
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    var voiceDropdownExpanded by remember { mutableStateOf(false) }
    val selectedVoiceMeta = voices.firstOrNull { it.name == readerPrefs.vieNeuVoiceName }
    val isPreviewingThis = activePreviewTag == previewTag
    val isReady = modelState is VieNeuModelDownloadState.Ready
    val effectiveSpeed = if (readerPrefs.advancedCustomEnabled) {
        readerPrefs.customSpeechRate
    } else {
        readerPrefs.speechRate
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(end = 3.dp, bottom = 3.dp)
            .neoHardOffsetShadow(cornerRadius = 15.dp, offsetX = 3.dp, offsetY = 3.dp, shadowColor = shadowCol)
            .clip(RoundedCornerShape(15.dp))
            .background(cardBg)
            .border(1.5.dp, borderCol, RoundedCornerShape(15.dp))
            .padding(12.dp)
            .testTag("vieneu_nano_settings_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(IosBlue)
                    .border(1.5.dp, borderCol, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "VieNeu-TTS v3 Nano (AI Offline)",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = primaryInk
                )
                Text(
                    text = "48M tham số • ONNX CPU 24 kHz • 11 giọng Việt tự nhiên",
                    fontSize = 10.sp,
                    color = secondaryInk
                )
            }
        }

        // 1. Khối trạng thái & tải 4 tệp mô hình ONNX
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(itemBg)
                .border(1.5.dp, borderCol, RoundedCornerShape(12.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (modelState) {
                is VieNeuModelDownloadState.Ready -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Mô hình sẵn sàng",
                                tint = IosGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = "Sẵn sàng đọc Offline (4/4 tệp ONNX)",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk
                                )
                                Text(
                                    text = "Dung lượng lưu máy: ${VieNeuNanoModelManager.formatBytes(modelState.totalSizeBytes)}",
                                    fontSize = 10.sp,
                                    color = secondaryInk
                                )
                            }
                        }

                        NeoBrutalistPressBox(
                            onClick = onDeleteModels,
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.dp,
                            borderWidth = 1.2.dp,
                            containerColor = IosRed.copy(alpha = 0.12f),
                            borderColor = IosRed,
                            shadowColor = shadowCol,
                            modifier = Modifier.testTag("vieneu_delete_models_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Xóa mô hình",
                                    tint = IosRed,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Xóa",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = IosRed
                                )
                            }
                        }
                    }
                }

                is VieNeuModelDownloadState.Downloading -> {
                    val pct = (modelState.overallProgress * 100f).roundToInt().coerceIn(0, 100)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Đang tải tệp ${modelState.fileIndex}/${modelState.totalFiles}: ${modelState.currentFileName}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = primaryInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sizeLabel = if (modelState.fileTotalBytes > 0L) {
                                "${VieNeuNanoModelManager.formatBytes(modelState.fileBytesDownloaded)} / ${VieNeuNanoModelManager.formatBytes(modelState.fileTotalBytes)} • $pct%"
                            } else {
                                "${VieNeuNanoModelManager.formatBytes(modelState.fileBytesDownloaded)} • $pct%"
                            }
                            Text(
                                text = sizeLabel,
                                fontSize = 10.sp,
                                color = secondaryInk
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        NeoBrutalistPressBox(
                            onClick = onCancelDownload,
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.dp,
                            borderWidth = 1.2.dp,
                            containerColor = IosRed.copy(alpha = 0.14f),
                            borderColor = IosRed,
                            shadowColor = shadowCol,
                            modifier = Modifier.testTag("vieneu_cancel_download_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Hủy tải",
                                    tint = IosRed,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "Hủy",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = IosRed
                                )
                            }
                        }
                    }

                    LinearProgressIndicator(
                        progress = { modelState.overallProgress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(50)),
                        color = IosBlue,
                        trackColor = borderCol.copy(alpha = 0.25f)
                    )
                }

                is VieNeuModelDownloadState.Error -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = "Lỗi tải mô hình",
                            tint = IosRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = modelState.message,
                            fontSize = 10.5.sp,
                            color = IosRed,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    NeoBrutalistPressBox(
                        onClick = onDownloadModels,
                        isPill = false,
                        cornerRadius = 10.dp,
                        shadowOffset = 2.dp,
                        pressDepth = 2.dp,
                        borderWidth = 1.5.dp,
                        containerColor = IosBlue,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vieneu_retry_download_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 9.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Thử tải tiếp (${modelState.downloadedCount}/${modelState.totalCount} tệp xong)",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                }

                is VieNeuModelDownloadState.NotDownloaded -> {
                    Text(
                        text = if (modelState.downloadedCount > 0) {
                            "Đã tải ${modelState.downloadedCount}/${modelState.totalCount} tệp ONNX. Tải tiếp để đọc sách 100% ngoại tuyến."
                        } else {
                            "Cần tải 1 lần 4 tệp trọng số ONNX từ HuggingFace (${VieNeuNanoModelManager.HF_REPO_ID}) để đọc sách không cần mạng."
                        },
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        color = secondaryInk
                    )
                    NeoBrutalistPressBox(
                        onClick = onDownloadModels,
                        isPill = false,
                        cornerRadius = 10.dp,
                        shadowOffset = 2.dp,
                        pressDepth = 2.dp,
                        borderWidth = 1.5.dp,
                        containerColor = IosBlue,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vieneu_download_models_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 9.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (modelState.downloadedCount > 0) {
                                    "Tải tiếp mô hình VieNeu v3 Nano"
                                } else {
                                    "Tải mô hình VieNeu v3 Nano"
                                },
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }

        // 2. Chọn giọng đọc Preset (11 giọng từ voices_v3_nano.json) + Nghe thử
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Giọng đọc VieNeu v3 Nano",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = primaryInk
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    NeoBrutalistPressBox(
                        onClick = { voiceDropdownExpanded = true },
                        isPill = false,
                        cornerRadius = 12.dp,
                        shadowOffset = 2.dp,
                        pressDepth = 2.dp,
                        borderWidth = 1.5.dp,
                        containerColor = itemBg,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vieneu_voice_dropdown_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = readerPrefs.vieNeuVoiceName,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = primaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = selectedVoiceMeta?.description ?: "Giọng tiếng Việt tự nhiên",
                                    fontSize = 10.sp,
                                    color = secondaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Chọn giọng VieNeu Nano",
                                tint = IosBlue,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Neo3DDropdownMenu(
                        expanded = voiceDropdownExpanded,
                        onDismissRequest = { voiceDropdownExpanded = false },
                        containerColor = itemBg
                    ) {
                        voices.forEach { voice ->
                            val isSelected = voice.name == readerPrefs.vieNeuVoiceName
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = voice.name,
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                color = if (isSelected) IosBlue else primaryInk
                                            )
                                            Text(
                                                text = voice.description,
                                                fontSize = 10.sp,
                                                color = secondaryInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = IosBlue,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    onSelectVoice(voice.name)
                                    voiceDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                // Nút nghe thử / dừng giọng AI
                NeoBrutalistPressBox(
                    onClick = {
                        onPreviewVoice(
                            readerPrefs.vieNeuVoiceName,
                            readerPrefs.vieNeuSteps,
                            effectiveSpeed
                        )
                    },
                    isPill = false,
                    cornerRadius = 12.dp,
                    shadowOffset = 2.dp,
                    pressDepth = 2.dp,
                    borderWidth = 1.5.dp,
                    containerColor = when {
                        isPreviewingThis -> IosRed
                        isReady -> IosBlue
                        else -> itemBg
                    },
                    borderColor = borderCol,
                    shadowColor = shadowCol,
                    modifier = Modifier.testTag("vieneu_preview_voice_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isPreviewingThis && isSynthesizingAi) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = if (isPreviewingThis) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPreviewingThis) "Dừng nghe thử" else "Nghe thử giọng VieNeu",
                                tint = if (isPreviewingThis || isReady) Color.White else secondaryInk,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = if (isPreviewingThis) "Dừng" else "Thử",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (isPreviewingThis || isReady) Color.White else secondaryInk
                        )
                    }
                }
            }
        }

        HorizontalDivider(thickness = 0.8.dp, color = borderCol.copy(alpha = 0.25f))

        // 3. Số bước Euler ODE (Tốc độ sinh giọng CPU vs Độ mượt)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = IosBlue,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Chất lượng sinh giọng (Bước Euler)",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryInk
                    )
                }
                Text(
                    text = "${readerPrefs.vieNeuSteps} bước",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = IosBlue
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val options = listOf(
                    6 to "Nhanh",
                    8 to "Cân bằng",
                    12 to "Mượt",
                    16 to "Chuẩn"
                )
                options.forEach { (stepVal, label) ->
                    val selected = readerPrefs.vieNeuSteps == stepVal
                    NeoBrutalistPressBox(
                        onClick = { onSelectSteps(stepVal) },
                        isPill = false,
                        cornerRadius = 10.dp,
                        shadowOffset = 2.dp,
                        pressDepth = 1.dp,
                        borderWidth = 1.2.dp,
                        containerColor = if (selected) IosBlue else itemBg,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("vieneu_steps_$stepVal")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "$stepVal",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (selected) Color.White else primaryInk
                            )
                            Text(
                                text = label,
                                fontSize = 9.sp,
                                color = if (selected) Color.White.copy(alpha = 0.88f) else secondaryInk,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            Text(
                text = "Khuyên dùng 8 bước trên điện thoại (nhanh gấp đôi, tự nhiên với sway=-1).",
                fontSize = 9.5.sp,
                color = secondaryInk
            )
        }

        HorizontalDivider(thickness = 0.8.dp, color = borderCol.copy(alpha = 0.25f))

        // 4. Tốc độ đọc & Nhịp nghỉ giữa các câu
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Tốc độ đọc", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = primaryInk)
                Text(
                    text = String.format(Locale.US, "%.2fx", effectiveSpeed),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = IosBlue
                )
            }
            Slider(
                value = effectiveSpeed.coerceIn(LibraryManager.MIN_ADVANCED_RATE, LibraryManager.MAX_ADVANCED_RATE),
                onValueChange = onChangeSpeechRate,
                valueRange = LibraryManager.MIN_ADVANCED_RATE..LibraryManager.MAX_ADVANCED_RATE,
                colors = SliderDefaults.colors(
                    thumbColor = IosBlue,
                    activeTrackColor = IosBlue,
                    inactiveTrackColor = borderCol.copy(alpha = 0.25f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .testTag("vieneu_speed_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Ngắt nghỉ giữa câu", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = primaryInk)
                Text(
                    text = "${readerPrefs.sentencePauseMs} ms",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = IosBlue
                )
            }
            Slider(
                value = readerPrefs.sentencePauseMs.toFloat().coerceIn(
                    LibraryManager.MIN_SENTENCE_PAUSE_MS.toFloat(),
                    LibraryManager.MAX_SENTENCE_PAUSE_MS.toFloat()
                ),
                onValueChange = { onChangeSentencePauseMs(it.roundToInt()) },
                valueRange = LibraryManager.MIN_SENTENCE_PAUSE_MS.toFloat()..LibraryManager.MAX_SENTENCE_PAUSE_MS.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = IosBlue,
                    activeTrackColor = IosBlue,
                    inactiveTrackColor = borderCol.copy(alpha = 0.25f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .testTag("vieneu_pause_slider")
            )
        }
    }
}

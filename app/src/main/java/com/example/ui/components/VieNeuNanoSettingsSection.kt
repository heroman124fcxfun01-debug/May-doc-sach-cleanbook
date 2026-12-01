package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.example.audio.vieneu.VieNeuVoiceRepository
import com.example.data.LibraryManager
import com.example.data.ReaderPreferences
import com.example.data.TtsEngineType
import com.example.ui.VieNeuCloneUiState
import com.example.ui.theme.IosBlue
import com.example.ui.theme.IosGreen
import com.example.ui.theme.IosRed
import java.util.Locale
import kotlin.math.abs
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
 * Khối cài đặt đầy đủ cho VieNeu-TTS v3 Nano:
 * - Tải 4 tệp ONNX tổng hợp giọng nói từ HuggingFace
 * - Chọn giọng đọc (giọng tự tạo + 11 giọng preset) & nghe thử
 * - Nhân bản giọng đọc mới (Import âm thanh -> Tạo -> Nghe thử -> Lưu)
 * - Chọn bước Euler, tốc độ đọc & nhịp nghỉ câu
 */
@Composable
fun VieNeuNanoSettingsSection(
    readerPrefs: ReaderPreferences,
    modelState: VieNeuModelDownloadState,
    voices: List<VieNeuVoiceMeta>,
    cloneState: VieNeuCloneUiState = VieNeuCloneUiState(),
    activePreviewTag: String?,
    isSynthesizingAi: Boolean,
    previewTag: String,
    onDownloadModels: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModels: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onDeleteCustomVoice: (String) -> Unit = {},
    onPreviewVoice: (voiceName: String, steps: Int, speed: Float) -> Unit,
    onPreviewCloneDraft: (steps: Int, speed: Float) -> Unit = { _, _ -> },
    onImportCloneAudio: (Uri) -> Unit = {},
    onUpdateCloneVoiceName: (String) -> Unit = {},
    onCreateClonedVoice: () -> Unit = {},
    onSaveClonedVoice: () -> Unit = {},
    onSelectSteps: (Int) -> Unit,
    onSelectCfg: (Float) -> Unit = {},
    onToggleClarityBoost: (Boolean) -> Unit = {},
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
    val clonePreviewTag = "${previewTag}_clone_draft"
    val isPreviewingCloneDraft = activePreviewTag == clonePreviewTag
    val isReady = modelState is VieNeuModelDownloadState.Ready
    val effectiveSpeed = if (readerPrefs.advancedCustomEnabled) {
        readerPrefs.customSpeechRate
    } else {
        readerPrefs.speechRate
    }

    // Zero-permission SAF audio document picker (WAV, MP3, M4A, OGG, AAC, FLAC)
    val cloneAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            if (uri != null) {
                onImportCloneAudio(uri)
            }
        }
    )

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
                    text = "48M tham số • ONNX CPU 24 kHz • Hỗ trợ nhân bản giọng",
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

        // 2. Chọn giọng đọc (Giọng tự tạo + 11 giọng preset) + Nghe thử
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = readerPrefs.vieNeuVoiceName,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = primaryInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (selectedVoiceMeta?.isCustom == true) {
                                        Text(
                                            text = "Tự tạo",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.White,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(IosGreen)
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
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
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(
                                                    text = voice.name,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                    color = if (isSelected) IosBlue else primaryInk,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (voice.isCustom) {
                                                    Text(
                                                        text = "Clone",
                                                        fontSize = 8.5.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = Color.White,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(5.dp))
                                                            .background(IosGreen)
                                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = voice.description,
                                                fontSize = 10.sp,
                                                color = secondaryInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (voice.isCustom) {
                                            IconButton(
                                                onClick = {
                                                    onDeleteCustomVoice(voice.name)
                                                },
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .testTag("vieneu_delete_custom_voice_${voice.name}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = "Xóa giọng tự tạo ${voice.name}",
                                                    tint = IosRed,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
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

                // Nút nghe thử / dừng giọng AI đang chọn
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

        // 2.5 KHỐI NHÂN BẢN GIỌNG ĐỌC TỪ TỆP ÂM THANH (IMPORT -> TẠO -> NGHE THỬ -> LƯU)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(itemBg)
                .border(1.5.dp, borderCol, RoundedCornerShape(12.dp))
                .padding(10.dp)
                .testTag("vieneu_voice_clone_card"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Nhân bản giọng đọc mới (Voice Clone)",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = primaryInk
                )
                Text(
                    text = "Import âm thanh mẫu (5–30s), bấm Tạo rồi Nghe thử và Lưu để đọc sách.",
                    fontSize = 10.sp,
                    lineHeight = 13.5.sp,
                    color = secondaryInk
                )
            }

            // Nút IMPORT ở trên cùng
            NeoBrutalistPressBox(
                onClick = {
                    if (!cloneState.isCloning) {
                        cloneAudioPicker.launch(arrayOf("audio/*"))
                    }
                },
                isPill = false,
                cornerRadius = 11.dp,
                shadowOffset = 2.dp,
                pressDepth = 2.dp,
                borderWidth = 1.5.dp,
                containerColor = if (cloneState.importedUri != null) IosBlue.copy(alpha = 0.13f) else cardBg,
                borderColor = if (cloneState.importedUri != null) IosBlue else borderCol,
                shadowColor = shadowCol,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vieneu_clone_import_button")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (cloneState.importedUri != null) Icons.Rounded.AudioFile else Icons.Rounded.FileUpload,
                        contentDescription = "Import tệp âm thanh giọng mẫu",
                        tint = IosBlue,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = if (cloneState.importedFileName != null) {
                            "Đã chọn: ${cloneState.importedFileName}"
                        } else {
                            "Import âm thanh giọng mẫu"
                        },
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (cloneState.importedUri != null) IosBlue else primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Ô đặt tên giọng đọc mới (hiện ngay khi đã import tệp âm thanh)
            if (cloneState.importedUri != null) {
                OutlinedTextField(
                    value = cloneState.customVoiceName,
                    onValueChange = onUpdateCloneVoiceName,
                    enabled = !cloneState.isCloning,
                    singleLine = true,
                    label = {
                        Text(
                            text = "Tên giọng đọc mới",
                            fontSize = 11.sp
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryInk
                    ),
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = IosBlue,
                        unfocusedBorderColor = borderCol.copy(alpha = 0.6f),
                        focusedLabelColor = IosBlue,
                        unfocusedLabelColor = secondaryInk
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vieneu_clone_name_input")
                )
            }

            // Thanh tiến trình khi đang Tạo giọng
            if (cloneState.isCloning) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = cloneState.cloneStatusText ?: "Đang trích xuất đặc trưng giọng đọc...",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = IosBlue,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { cloneState.cloneProgress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50)),
                        color = IosBlue,
                        trackColor = borderCol.copy(alpha = 0.2f)
                    )
                }
            } else if (!cloneState.errorMessage.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = IosRed,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = cloneState.errorMessage,
                        fontSize = 10.sp,
                        color = IosRed,
                        lineHeight = 13.5.sp
                    )
                }
            } else if (cloneState.draftReady && !cloneState.cloneStatusText.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = IosGreen,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = cloneState.cloneStatusText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = IosGreen
                    )
                }
            }

            // Hàng 3 nút phía dưới: [ Tạo ]  [ Nghe thử ]  [ Lưu ]
            // Nghe thử & Lưu chỉ SÁNG lên và cho phép bấm sau khi bấm Tạo hoàn tất (draftReady == true)!
            val canCreate = cloneState.importedUri != null && !cloneState.isCloning
            val postCreateActionsLit = cloneState.draftReady && !cloneState.isCloning

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                // 1. Nút TẠO
                CloneActionTileButton(
                    label = if (cloneState.isCloning) "Đang tạo" else "Tạo",
                    icon = Icons.Rounded.AutoFixHigh,
                    contentDescription = "Tạo giọng đọc nhân bản",
                    enabled = canCreate,
                    isLit = canCreate,
                    isLoading = cloneState.isCloning,
                    activeColor = IosBlue,
                    inactiveBg = cardBg,
                    borderCol = borderCol,
                    shadowCol = shadowCol,
                    inactiveInk = secondaryInk,
                    onClick = onCreateClonedVoice,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vieneu_clone_create_button")
                )

                // 2. Nút NGHE THỬ (chỉ sáng lên sau khi Tạo xong!)
                CloneActionTileButton(
                    label = if (isPreviewingCloneDraft) "Dừng" else "Nghe thử",
                    icon = if (isPreviewingCloneDraft) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPreviewingCloneDraft) "Dừng nghe thử giọng vừa tạo" else "Nghe thử giọng vừa tạo",
                    enabled = postCreateActionsLit,
                    isLit = postCreateActionsLit,
                    isLoading = isPreviewingCloneDraft && isSynthesizingAi,
                    activeColor = if (isPreviewingCloneDraft) IosRed else IosBlue,
                    inactiveBg = cardBg,
                    borderCol = borderCol,
                    shadowCol = shadowCol,
                    inactiveInk = secondaryInk,
                    onClick = {
                        onPreviewCloneDraft(readerPrefs.vieNeuSteps, effectiveSpeed)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vieneu_clone_preview_button")
                )

                // 3. Nút LƯU (chỉ sáng lên sau khi Tạo xong!)
                CloneActionTileButton(
                    label = "Lưu",
                    icon = Icons.Rounded.Save,
                    contentDescription = "Lưu giọng đọc mới",
                    enabled = postCreateActionsLit,
                    isLit = postCreateActionsLit,
                    isLoading = false,
                    activeColor = IosGreen,
                    inactiveBg = cardBg,
                    borderCol = borderCol,
                    shadowCol = shadowCol,
                    inactiveInk = secondaryInk,
                    onClick = onSaveClonedVoice,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vieneu_clone_save_button")
                )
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
                text = "Mặc định 12 bước cho giọng trong và mượt. Chọn 8 bước nếu máy cấu hình nhẹ.",
                fontSize = 9.5.sp,
                color = secondaryInk
            )
        }

        HorizontalDivider(thickness = 0.8.dp, color = borderCol.copy(alpha = 0.25f))

        // 3b. Độ thanh thoát giọng đọc (CFG) & Bộ lọc trong giọng (Clarity EQ 24 kHz)
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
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
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = IosBlue,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Độ thanh thoát (CFG)",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryInk
                    )
                }
                Text(
                    text = String.format(Locale.US, "%.1f", readerPrefs.vieNeuCfg),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = IosBlue
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val cfgOptions = listOf(
                    2.0f to "Mềm mại",
                    2.5f to "Thanh thoát",
                    3.0f to "Rõ nét"
                )
                cfgOptions.forEach { (cfgVal, label) ->
                    val selected = abs(readerPrefs.vieNeuCfg - cfgVal) < 0.15f
                    NeoBrutalistPressBox(
                        onClick = { onSelectCfg(cfgVal) },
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
                            .testTag("vieneu_cfg_${(cfgVal * 10).roundToInt()}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.1f", cfgVal),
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(itemBg)
                    .border(1.dp, borderCol.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable { onToggleClarityBoost(!readerPrefs.vieNeuClarityBoost) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("vieneu_clarity_eq_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Lọc trong giọng (Clarity EQ)",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryInk
                    )
                    Text(
                        text = "Khử âm đục 260 Hz & tăng độ thoáng âm sắc 24 kHz",
                        fontSize = 9.5.sp,
                        color = secondaryInk,
                        lineHeight = 13.sp
                    )
                }
                Switch(
                    checked = readerPrefs.vieNeuClarityBoost,
                    onCheckedChange = onToggleClarityBoost,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = IosBlue
                    ),
                    modifier = Modifier.testTag("vieneu_clarity_eq_switch")
                )
            }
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

@Composable
private fun CloneActionTileButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    isLit: Boolean,
    isLoading: Boolean,
    activeColor: Color,
    inactiveBg: Color,
    borderCol: Color,
    shadowCol: Color,
    inactiveInk: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (isLit || isLoading) {
        NeoBrutalistPressBox(
            onClick = { if (enabled) onClick() },
            isPill = false,
            cornerRadius = 10.dp,
            shadowOffset = 2.dp,
            pressDepth = 2.dp,
            borderWidth = 1.5.dp,
            containerColor = activeColor,
            borderColor = borderCol,
            shadowColor = shadowCol,
            modifier = modifier
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(17.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = contentDescription,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = label,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        // Trạng thái mờ / tắt (chưa sáng) cho đến khi bấm Tạo xong
        Box(
            modifier = modifier
                .alpha(0.42f)
                .clip(RoundedCornerShape(10.dp))
                .background(inactiveBg)
                .border(1.2.dp, borderCol.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                .padding(vertical = 8.dp, horizontal = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = inactiveInk,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = label,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = inactiveInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

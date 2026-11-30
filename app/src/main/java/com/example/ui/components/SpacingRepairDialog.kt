package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.pipeline.SpacingChangeItem
import com.example.pipeline.SpacingRepairScope
import com.example.pipeline.SpacingSelfTestResult
import com.example.pipeline.TextDiffHelper
import com.example.ui.SpacingRepairUiState

private val PassGreen = Color(0xFF15803D)
private val PassGreenSoft = Color(0x2216A34A)
private val FailRed = Color(0xFFB91C1C)
private val FailRedSoft = Color(0x22DC2626)
private val DiffRemovedBg = Color(0x38DC2626)
private val DiffRemovedText = Color(0xFF881313)
private val DiffAddedBg = Color(0x3816A34A)
private val DiffAddedText = Color(0xFF14532D)

/**
 * Step 4 & Step 5 Dialog:
 * - Tab 0 ("Sửa khoảng trắng"): Scan active chapter or whole book with progress bar,
 *   inspect highlighted before/after diffs, accept or undo each individual fix, and apply safely
 *   while preserving original EPUB HTML/CSS structure.
 * - Tab 1 ("Kiểm thử (5 test)"): Live PASS/FAIL verification for the 5 Vietnamese spacing test cases.
 */
@Composable
fun SpacingRepairDialog(
    state: SpacingRepairUiState,
    canScanBook: Boolean,
    initialTab: Int = 0,
    onSelectScope: (SpacingRepairScope) -> Unit,
    onRunScan: (SpacingRepairScope) -> Unit,
    onToggleChangeAccepted: (String) -> Unit,
    onSetAllAccepted: (Boolean) -> Unit,
    onApplyAccepted: () -> Unit,
    onRunSelfTests: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!state.visible) return

    var activeTab by remember(state.visible, initialTab, canScanBook) {
        mutableIntStateOf(if (!canScanBook) 1 else initialTab.coerceIn(0, 1))
    }

    val acceptedCount = remember(state.changes) { state.changes.count { it.accepted } }
    val passedTests = remember(state.selfTestResults) { state.selfTestResults.count { it.passed } }
    val totalTests = state.selfTestResults.size
    val dialogShape = RoundedCornerShape(20.dp)

    Dialog(
        onDismissRequest = { if (!state.isScanning) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !state.isScanning,
            dismissOnClickOutside = !state.isScanning,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 20.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(end = 4.dp, bottom = 4.dp)
                .neoHardOffsetShadow(
                    cornerRadius = 20.dp,
                    offsetX = 4.dp,
                    offsetY = 4.dp,
                    shadowColor = SepiaInk
                )
                .clip(dialogShape)
                .background(SepiaBg)
                .border(1.8.dp, SepiaInk, dialogShape)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(SepiaAmber)
                            .border(1.5.dp, SepiaInk, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            tint = SepiaInk,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Sửa lỗi khoảng trắng tiếng Việt",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = SepiaInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Ngữ âm âm tiết + Viterbi DP · Giữ nguyên HTML/CSS",
                            fontSize = 11.sp,
                            color = SepiaInkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { if (!state.isScanning) onDismiss() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("spacing_repair_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Đóng hộp thoại sửa khoảng trắng",
                            tint = SepiaInk
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 2-Tab Selector: "Sửa khoảng trắng" | "Kiểm thử (X/5)"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (canScanBook) {
                        SpacingTabPill(
                            label = "Sửa khoảng trắng",
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("spacing_tab_repair")
                        )
                    }
                    val testLabel = if (totalTests > 0) {
                        "Kiểm thử ($passedTests/$totalTests)"
                    } else {
                        "Kiểm thử"
                    }
                    SpacingTabPill(
                        label = testLabel,
                        selected = activeTab == 1,
                        onClick = {
                            activeTab = 1
                            if (state.selfTestResults.isEmpty()) onRunSelfTests()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("spacing_tab_selftest")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (activeTab == 0 && canScanBook) {
                    SpacingRepairTabContent(
                        state = state,
                        acceptedCount = acceptedCount,
                        onSelectScope = onSelectScope,
                        onRunScan = onRunScan,
                        onToggleChangeAccepted = onToggleChangeAccepted,
                        onSetAllAccepted = onSetAllAccepted,
                        onApplyAccepted = onApplyAccepted,
                        onDismiss = onDismiss
                    )
                } else {
                    SpacingSelfTestTabContent(
                        results = state.selfTestResults,
                        passedCount = passedTests,
                        onRunSelfTests = onRunSelfTests,
                        onDismiss = onDismiss
                    )
                }
            }
        }
    }
}

@Composable
private fun SpacingRepairTabContent(
    state: SpacingRepairUiState,
    acceptedCount: Int,
    onSelectScope: (SpacingRepairScope) -> Unit,
    onRunScan: (SpacingRepairScope) -> Unit,
    onToggleChangeAccepted: (String) -> Unit,
    onSetAllAccepted: (Boolean) -> Unit,
    onApplyAccepted: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // Scope selector: Chương hiện tại vs Toàn bộ sách
        Text(
            text = "Phạm vi quét",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = SepiaInkMuted
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SpacingRepairScope.entries.forEach { scope ->
                val selected = state.scope == scope
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) SepiaAccentSoft else SepiaCard)
                        .border(
                            width = if (selected) 1.6.dp else 1.dp,
                            color = if (selected) SepiaAccent else SepiaBorder,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable(enabled = !state.isScanning) { onSelectScope(scope) }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("spacing_scope_${scope.name.lowercase()}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = scope.label,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = if (selected) SepiaAccent else SepiaInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Primary Scan Button
        NeoBrutalistPressBox(
            onClick = { onRunScan(state.scope) },
            enabled = !state.isScanning,
            isPill = true,
            shadowOffset = 2.5.dp,
            pressDepth = 2.dp,
            borderWidth = 1.5.dp,
            containerColor = SepiaAccent,
            borderColor = SepiaInk,
            shadowColor = SepiaInk,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("spacing_repair_run_button")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (state.isScanning) "Đang quét lỗi khoảng trắng…" else "Sửa lỗi khoảng trắng",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }
        }

        // Progress Bar while scanning
        if (state.isScanning) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { state.progressFraction.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = SepiaAccent,
                trackColor = SepiaChrome
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.progressMessage.ifBlank { "Đang phân tích văn bản…" },
                fontSize = 11.5.sp,
                color = SepiaInkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(thickness = 1.dp, color = SepiaBorder)
        Spacer(modifier = Modifier.height(8.dp))

        // Diff Preview Area
        when {
            !state.hasScanned && !state.isScanning -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SepiaCard)
                        .border(1.dp, SepiaBorder, RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Bấm \"Sửa lỗi khoảng trắng\" để quét và xem trước so sánh từng chỗ trước khi áp dụng.",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = SepiaInkMuted
                    )
                }
            }

            state.hasScanned && state.changes.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 110.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PassGreenSoft)
                        .border(1.2.dp, PassGreen, RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = PassGreen,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Không phát hiện lỗi tách âm tiết hoặc khoảng trắng sai trong phạm vi đã chọn.",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PassGreen
                        )
                    }
                }
            }

            state.changes.isNotEmpty() -> {
                // Summary & Bulk Accept/Undo row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Tìm thấy ${state.changes.size} chỗ · Chấp nhận $acceptedCount/${state.changes.size}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = SepiaInk
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Chọn hết",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = SepiaAccent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onSetAllAccepted(true) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .testTag("spacing_accept_all_button")
                        )
                        Text(
                            text = "Hoàn tác hết",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = FailRed,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onSetAllAccepted(false) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .testTag("spacing_reject_all_button")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)
                ) {
                    items(state.changes, key = { it.id }) { item ->
                        SpacingDiffItemCard(
                            item = item,
                            onToggleAccepted = { onToggleChangeAccepted(item.id) }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Footer buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NeoBrutalistPressBox(
                onClick = onDismiss,
                enabled = !state.isScanning,
                isPill = true,
                shadowOffset = 2.dp,
                pressDepth = 2.dp,
                borderWidth = 1.5.dp,
                containerColor = SepiaCard,
                borderColor = SepiaInk,
                shadowColor = SepiaInk,
                modifier = Modifier
                    .weight(0.4f)
                    .height(48.dp)
            ) {
                Text(
                    text = "Đóng",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = SepiaInk
                )
            }

            NeoBrutalistPressBox(
                onClick = onApplyAccepted,
                enabled = !state.isScanning && acceptedCount > 0,
                isPill = true,
                shadowOffset = 2.dp,
                pressDepth = 2.dp,
                borderWidth = 1.5.dp,
                containerColor = if (acceptedCount > 0) PassGreen else SepiaChrome,
                borderColor = SepiaInk,
                shadowColor = SepiaInk,
                modifier = Modifier
                    .weight(0.6f)
                    .height(48.dp)
                    .testTag("spacing_repair_apply_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (acceptedCount > 0) Color.White else SepiaInkMuted,
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = "Áp dụng ($acceptedCount chỗ)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (acceptedCount > 0) Color.White else SepiaInkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SpacingDiffItemCard(
    item: SpacingChangeItem,
    onToggleAccepted: () -> Unit
) {
    val diffPair = remember(item.beforeText, item.afterText) {
        TextDiffHelper.buildDiffAnnotatedPair(
            original = item.beforeText,
            current = item.afterText,
            removedBackground = DiffRemovedBg,
            removedTextColor = DiffRemovedText,
            addedBackground = DiffAddedBg,
            addedTextColor = DiffAddedText
        )
    }
    val shape = RoundedCornerShape(12.dp)
    val borderColor = if (item.accepted) PassGreen.copy(alpha = 0.7f) else SepiaBorder

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (item.accepted) SepiaCard else SepiaChrome.copy(alpha = 0.6f))
            .border(1.3.dp, borderColor, shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${item.chapterTitle} · Đoạn #${item.paragraphIndex + 1}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = SepiaInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.reason,
                    fontSize = 10.sp,
                    color = SepiaInkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Row(
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (item.accepted) PassGreenSoft else Color(0x24D97706))
                    .border(
                        width = 1.2.dp,
                        color = if (item.accepted) PassGreen else Color(0xFFB45309),
                        shape = RoundedCornerShape(50)
                    )
                    .clickable(onClick = onToggleAccepted)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("spacing_toggle_${item.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = if (item.accepted) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.Undo,
                    contentDescription = if (item.accepted) "Chấp nhận sửa lỗi này" else "Đã hoàn tác sửa lỗi này",
                    tint = if (item.accepted) PassGreen else Color(0xFFB45309),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (item.accepted) "Chấp nhận" else "Hoàn tác",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (item.accepted) PassGreen else Color(0xFFB45309)
                )
            }
        }

        // Before block
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x14DC2626))
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = "TRƯỚC",
                fontSize = 9.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = FailRed
            )
            Text(
                text = diffPair.originalAnnotated,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = SepiaInk
            )
        }

        // After block
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x1416A34A))
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (item.accepted) "SAU (SẼ ÁP DỤNG)" else "SAU (ĐÃ HOÀN TÁC)",
                fontSize = 9.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (item.accepted) PassGreen else SepiaInkMuted
            )
            Text(
                text = diffPair.currentAnnotated,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = if (item.accepted) SepiaInk else SepiaInkMuted
            )
        }
    }
}

@Composable
private fun SpacingSelfTestTabContent(
    results: List<SpacingSelfTestResult>,
    passedCount: Int,
    onRunSelfTests: () -> Unit,
    onDismiss: () -> Unit
) {
    val allPassed = results.isNotEmpty() && passedCount == results.size

    Column(modifier = Modifier.fillMaxWidth()) {
        // Summary Banner + Re-run button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (allPassed) PassGreenSoft else FailRedSoft)
                .border(1.3.dp, if (allPassed) PassGreen else FailRed, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Science,
                    contentDescription = null,
                    tint = if (allPassed) PassGreen else FailRed,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = if (allPassed) {
                            "Tất cả kiểm thử đều ĐẠT ($passedCount/${results.size} PASS)"
                        } else {
                            "Kết quả kiểm thử: $passedCount/${results.size} PASS"
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (allPassed) PassGreen else FailRed
                    )
                    Text(
                        text = "Bộ 5 trường hợp kiểm thử tách âm tiết & bảo vệ từ ghép",
                        fontSize = 10.5.sp,
                        color = SepiaInkMuted
                    )
                }
            }
            IconButton(
                onClick = onRunSelfTests,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("spacing_selftest_rerun_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Chạy lại bộ kiểm thử",
                    tint = SepiaInk
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(results) { res ->
                val cardShape = RoundedCornerShape(12.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(SepiaCard)
                        .border(
                            width = 1.2.dp,
                            color = if (res.passed) PassGreen.copy(alpha = 0.65f) else FailRed,
                            shape = cardShape
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = res.title,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = SepiaInk,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (res.passed) PassGreen else FailRed)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = if (res.passed) Icons.Rounded.Check else Icons.Rounded.Error,
                                contentDescription = if (res.passed) "Đạt" else "Thất bại",
                                tint = Color.White,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (res.passed) "PASS" else "FAIL",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                    Text(
                        text = "Đầu vào: \"${res.input}\"",
                        fontSize = 12.sp,
                        color = SepiaInkMuted
                    )
                    Text(
                        text = "Kỳ vọng: \"${res.expected}\"",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SepiaInk
                    )
                    Text(
                        text = "Thực tế: \"${res.actual}\"",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (res.passed) PassGreen else FailRed
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        NeoBrutalistPressBox(
            onClick = onDismiss,
            isPill = true,
            shadowOffset = 2.dp,
            pressDepth = 2.dp,
            borderWidth = 1.5.dp,
            containerColor = SepiaCard,
            borderColor = SepiaInk,
            shadowColor = SepiaInk,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(
                text = "Đóng",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = SepiaInk
            )
        }
    }
}

@Composable
private fun SpacingTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) SepiaInk else SepiaCard)
            .border(1.5.dp, SepiaInk, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (selected) Color.White else SepiaInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

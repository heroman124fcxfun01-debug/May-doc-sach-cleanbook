package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.NeoBrutalistPressBox
import com.example.ui.components.neoHardOffsetShadow
import com.example.ui.components.neoHardShadowColor
import com.example.ui.components.neoInkBorderColor
import com.example.ui.components.neoPaperSurfaceColor
import com.example.ui.components.neoSecondaryPaperColor
import com.example.ui.theme.IosBlue
import com.example.ui.theme.IosGreen
import com.example.ui.theme.IosOrange
import com.example.ui.theme.IosRed
import com.example.ui.theme.NeoInkLight
import com.example.wde.WdeRecentBookRecord
import com.example.wde.WdeScrapePhase
import com.example.wde.WdeSessionState

private data class WdeQuickSite(
    val label: String,
    val url: String
)

private val QUICK_NOVEL_SITES = listOf(
    WdeQuickSite("Google", "https://www.google.com"),
    WdeQuickSite("Truyện Full", "https://truyenfull.vision"),
    WdeQuickSite("Mê Truyện Chữ", "https://metruyencv.com"),
    WdeQuickSite("Tàng Thư Viện", "https://truyen.tangthuvien.vn"),
    WdeQuickSite("Sstruyen", "https://sstruyen.vn")
)

/**
 * Tab 4: WDE (Web Download EPUB) — Trình duyệt Web & Tự động Quét truyện thành EPUB.
 * Giữ phong cách tối giản kiểu iPhone (nút bo tròn viên thuốc, cỡ chữ nhỏ gọn, trực quan).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WdeScreen(
    wdeState: WdeSessionState,
    onOpenBrowserClick: () -> Unit,
    onOpenUrlInBrowser: (String) -> Unit,
    onStopAndSaveClick: () -> Unit,
    onOpenScrapedBook: (String) -> Unit,
    onDismissCompleted: () -> Unit
) {
    val paperBg = neoPaperSurfaceColor()
    val trayBg = neoSecondaryPaperColor()
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    var quickUrlInput by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("wde_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "WDE",
                    fontSize = 22.sp,
                    lineHeight = 26.sp,
                    letterSpacing = (-0.4).sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("wde_header_title")
                )
                Text(
                    text = "Trình duyệt Web & Tự động Quét truyện thành EPUB",
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Active Session Status Card (Running / Obstacle Paused / Building / Completed / Error)
            if (wdeState.phase != WdeScrapePhase.IDLE) {
                WdeActiveSessionCard(
                    state = wdeState,
                    onOpenBrowser = onOpenBrowserClick,
                    onStopAndSave = onStopAndSaveClick,
                    onOpenBook = onOpenScrapedBook,
                    onDismiss = onDismissCompleted
                )
            }

            // Primary Hero Card: "Duyệt web" pill button + Quick URL bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 3.dp, bottom = 3.dp)
                    .neoHardOffsetShadow(
                        cornerRadius = 18.dp,
                        offsetX = 3.dp,
                        offsetY = 3.dp,
                        shadowColor = shadowCol
                    )
                    .clip(RoundedCornerShape(18.dp))
                    .background(paperBg)
                    .border(1.5.dp, borderCol, RoundedCornerShape(18.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(IosBlue.copy(alpha = 0.14f))
                                .border(1.3.dp, borderCol, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                tint = IosBlue,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Trình duyệt Web gốc",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = primaryInk,
                                maxLines = 1
                            )
                            Text(
                                text = "Mở trang chương đầu tiên rồi bấm Quét để gom thành EPUB sạch.",
                                fontSize = 11.sp,
                                lineHeight = 14.5.sp,
                                color = secondaryInk
                            )
                        }
                    }

                    // Prominent iPhone-style Pill CTA: "Duyệt web"
                    NeoBrutalistPressBox(
                        onClick = onOpenBrowserClick,
                        isPill = true,
                        shadowOffset = 3.dp,
                        pressDepth = 2.dp,
                        borderWidth = 1.5.dp,
                        containerColor = IosBlue,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("wde_browse_web_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OpenInBrowser,
                                contentDescription = "Duyệt web",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (wdeState.isActiveJob) "Mở lại trình duyệt đang quét" else "Duyệt web",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                    }

                    // Quick URL pill input
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(50))
                            .background(trayBg)
                            .border(1.2.dp, borderCol.copy(alpha = 0.65f), RoundedCornerShape(50))
                            .padding(start = 14.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = null,
                            tint = secondaryInk,
                            modifier = Modifier.size(16.dp)
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (quickUrlInput.isEmpty()) {
                                Text(
                                    text = "Dán link chương truyện hoặc từ khóa…",
                                    fontSize = 11.5.sp,
                                    color = secondaryInk.copy(alpha = 0.7f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = quickUrlInput,
                                onValueChange = { quickUrlInput = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 12.sp,
                                    color = primaryInk,
                                    fontWeight = FontWeight.Medium
                                ),
                                cursorBrush = SolidColor(IosBlue),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        if (quickUrlInput.isNotBlank()) {
                                            val target = quickUrlInput.trim()
                                            quickUrlInput = ""
                                            onOpenUrlInBrowser(target)
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wde_quick_url_input")
                            )
                        }
                        NeoBrutalistPressBox(
                            onClick = {
                                if (quickUrlInput.isNotBlank()) {
                                    val target = quickUrlInput.trim()
                                    quickUrlInput = ""
                                    onOpenUrlInBrowser(target)
                                } else {
                                    onOpenBrowserClick()
                                }
                            },
                            isPill = true,
                            shadowOffset = 1.5.dp,
                            pressDepth = 1.5.dp,
                            borderWidth = 1.2.dp,
                            containerColor = paperBg,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .height(32.dp)
                                .testTag("wde_quick_go_button")
                        ) {
                            Text(
                                text = "Đi",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = primaryInk,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }

                    // Quick site shortcut pills
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        QUICK_NOVEL_SITES.forEach { site ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(trayBg)
                                    .border(1.dp, borderCol.copy(alpha = 0.45f), RoundedCornerShape(50))
                                    .clickable { onOpenUrlInBrowser(site.url) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = site.label,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryInk,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Compact Feature Highlights Card (iPhone minimalist rows)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(paperBg)
                    .border(1.2.dp, borderCol.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Quy trình tự động",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = primaryInk
                    )
                    WdeCompactGuideRow(
                        badge = "1",
                        text = "Mở chương đầu tiên trong WebView, hỗ trợ đăng nhập & cookie."
                    )
                    WdeCompactGuideRow(
                        badge = "2",
                        text = "Bấm Quét -> tự lọc sạch quảng cáo, link rác và tự chuyển chương liên tục."
                    )
                    WdeCompactGuideRow(
                        badge = "3",
                        text = "Chạy ẩn dưới nền; tự dừng & báo ngay nếu gặp Captcha/quảng cáo che màn hình."
                    )
                }
            }

            // Recent Scraped EPUBs Section
            if (wdeState.recentBooks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Truyện đã quét gần đây (${wdeState.recentBooks.size})",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = primaryInk
                    )
                    wdeState.recentBooks.forEach { rec ->
                        WdeRecentBookRow(
                            record = rec,
                            onReadClick = { onOpenScrapedBook(rec.bookId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WdeActiveSessionCard(
    state: WdeSessionState,
    onOpenBrowser: () -> Unit,
    onStopAndSave: () -> Unit,
    onOpenBook: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val paperBg = neoPaperSurfaceColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    val accentColor = when (state.phase) {
        WdeScrapePhase.RUNNING -> IosBlue
        WdeScrapePhase.PAUSED_OBSTACLE -> IosOrange
        WdeScrapePhase.BUILDING_EPUB -> IosBlue
        WdeScrapePhase.COMPLETED -> IosGreen
        WdeScrapePhase.ERROR -> IosRed
        WdeScrapePhase.IDLE -> IosBlue
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 3.dp, bottom = 3.dp)
            .neoHardOffsetShadow(
                cornerRadius = 16.dp,
                offsetX = 3.dp,
                offsetY = 3.dp,
                shadowColor = shadowCol
            )
            .clip(RoundedCornerShape(16.dp))
            .background(paperBg)
            .border(1.5.dp, accentColor, RoundedCornerShape(16.dp))
            .padding(12.dp)
            .testTag("wde_active_session_card")
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (state.phase) {
                    WdeScrapePhase.RUNNING, WdeScrapePhase.BUILDING_EPUB -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.2.dp,
                            color = accentColor
                        )
                    }

                    WdeScrapePhase.PAUSED_OBSTACLE -> {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    WdeScrapePhase.COMPLETED -> {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    else -> {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    val heading = when (state.phase) {
                        WdeScrapePhase.RUNNING -> "Đang quét (${state.scrapedChapterCount} chương)"
                        WdeScrapePhase.PAUSED_OBSTACLE -> "Tạm dừng — Cần xử lý thủ công"
                        WdeScrapePhase.BUILDING_EPUB -> "Đang đóng gói EPUB…"
                        WdeScrapePhase.COMPLETED -> "Quét xong: ${state.completedBookTitle.orEmpty()}"
                        WdeScrapePhase.ERROR -> "Lỗi quét truyện"
                        WdeScrapePhase.IDLE -> ""
                    }
                    Text(
                        text = heading,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val detail = when (state.phase) {
                        WdeScrapePhase.PAUSED_OBSTACLE -> state.obstacleReason ?: state.statusMessage
                        WdeScrapePhase.ERROR -> state.errorMessage ?: "Đã xảy ra lỗi."
                        else -> state.statusMessage.ifBlank { state.bookTitle }
                    }
                    Text(
                        text = detail,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = secondaryInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (state.phase == WdeScrapePhase.COMPLETED || state.phase == WdeScrapePhase.ERROR) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Đóng thông báo",
                            tint = secondaryInk,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (state.phase) {
                    WdeScrapePhase.RUNNING -> {
                        NeoBrutalistPressBox(
                            onClick = onOpenBrowser,
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.5.dp,
                            borderWidth = 1.2.dp,
                            containerColor = IosBlue,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                        ) {
                            Text(
                                text = "Xem trình duyệt",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                        NeoBrutalistPressBox(
                            onClick = onStopAndSave,
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.5.dp,
                            borderWidth = 1.2.dp,
                            containerColor = IosRed,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Dừng & Lưu",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    WdeScrapePhase.PAUSED_OBSTACLE -> {
                        NeoBrutalistPressBox(
                            onClick = onOpenBrowser,
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.5.dp,
                            borderWidth = 1.3.dp,
                            containerColor = IosOrange,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .testTag("wde_card_obstacle_continue")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = NeoInkLight,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Tiếp tục",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = NeoInkLight
                                )
                            }
                        }
                        if (state.scrapedChapterCount > 0) {
                            NeoBrutalistPressBox(
                                onClick = onStopAndSave,
                                isPill = true,
                                shadowOffset = 2.dp,
                                pressDepth = 1.5.dp,
                                borderWidth = 1.2.dp,
                                containerColor = neoSecondaryPaperColor(),
                                borderColor = borderCol,
                                shadowColor = shadowCol,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                            ) {
                                Text(
                                    text = "Lưu ${state.scrapedChapterCount} chương",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk
                                )
                            }
                        }
                    }

                    WdeScrapePhase.COMPLETED -> {
                        val bookId = state.completedBookId
                        if (!bookId.isNullOrBlank()) {
                            NeoBrutalistPressBox(
                                onClick = { onOpenBook(bookId) },
                                isPill = true,
                                shadowOffset = 2.dp,
                                pressDepth = 1.5.dp,
                                borderWidth = 1.3.dp,
                                containerColor = IosGreen,
                                borderColor = borderCol,
                                shadowColor = shadowCol,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .testTag("wde_completed_open_book_button")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoStories,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Mở đọc ngay (${state.completedChapterCount} chương)",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun WdeCompactGuideRow(badge: String, text: String) {
    val borderCol = neoInkBorderColor()
    val trayBg = neoSecondaryPaperColor()
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(19.dp)
                .clip(CircleShape)
                .background(trayBg)
                .border(1.dp, borderCol.copy(alpha = 0.6f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = badge,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = text,
            fontSize = 11.sp,
            lineHeight = 14.5.sp,
            color = secondaryInk,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun WdeRecentBookRow(
    record: WdeRecentBookRecord,
    onReadClick: () -> Unit
) {
    val paperBg = neoPaperSurfaceColor()
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(paperBg)
            .border(1.2.dp, borderCol.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
            .clickable(onClick = onReadClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(IosGreen.copy(alpha = 0.14f))
                .border(1.dp, borderCol.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoStories,
                contentDescription = null,
                tint = IosGreen,
                modifier = Modifier.size(16.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = record.title,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${record.chapterCount} chương • ${record.sourceHost}",
                fontSize = 10.5.sp,
                color = secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        NeoBrutalistPressBox(
            onClick = onReadClick,
            isPill = true,
            shadowOffset = 1.5.dp,
            pressDepth = 1.5.dp,
            borderWidth = 1.2.dp,
            containerColor = IosBlue,
            borderColor = borderCol,
            shadowColor = shadowCol,
            modifier = Modifier.height(30.dp)
        ) {
            Text(
                text = "Đọc",
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
        }
    }
}

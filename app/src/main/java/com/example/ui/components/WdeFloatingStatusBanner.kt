package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.IosBlue
import com.example.ui.theme.IosGreen
import com.example.ui.theme.IosOrange
import com.example.ui.theme.NeoInkLight
import com.example.wde.WdeScrapePhase
import com.example.wde.WdeSessionState

/**
 * Thanh thông báo nổi dạng viên thuốc hiển thị khi WDE đang quét ẩn dưới nền,
 * gặp sự cố cần xử lý thủ công (nút "Tiếp tục"), hoặc đã tạo xong EPUB (nút "Đọc ngay").
 */
@Composable
fun FloatingWdeStatusBanner(
    wdeState: WdeSessionState,
    onOpenBrowser: () -> Unit,
    onOpenCompletedBook: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val paperBg = neoPaperSurfaceColor()
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    val accent = when (wdeState.phase) {
        WdeScrapePhase.PAUSED_OBSTACLE -> IosOrange
        WdeScrapePhase.COMPLETED -> IosGreen
        else -> IosBlue
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .neoHardOffsetShadow(
                cornerRadius = 999.dp,
                offsetX = 3.dp,
                offsetY = 3.dp,
                shadowColor = shadowCol
            )
            .clip(RoundedCornerShape(50))
            .background(paperBg)
            .border(1.5.dp, accent, RoundedCornerShape(50))
            .clickable {
                when (wdeState.phase) {
                    WdeScrapePhase.COMPLETED -> {
                        wdeState.completedBookId?.let(onOpenCompletedBook)
                    }
                    else -> onOpenBrowser()
                }
            }
            .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp)
            .testTag("floating_wde_status_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (wdeState.phase) {
            WdeScrapePhase.RUNNING, WdeScrapePhase.BUILDING_EPUB -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = IosBlue
                )
            }

            WdeScrapePhase.PAUSED_OBSTACLE -> {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = IosOrange,
                    modifier = Modifier.size(18.dp)
                )
            }

            WdeScrapePhase.COMPLETED -> {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = IosGreen,
                    modifier = Modifier.size(18.dp)
                )
            }

            else -> Unit
        }

        Column(modifier = Modifier.weight(1f)) {
            val title = when (wdeState.phase) {
                WdeScrapePhase.RUNNING -> "WDE • Đang quét ${wdeState.scrapedChapterCount} chương"
                WdeScrapePhase.BUILDING_EPUB -> "WDE • Đang đóng gói EPUB…"
                WdeScrapePhase.PAUSED_OBSTACLE -> "WDE tạm dừng — Gặp quảng cáo/sự cố"
                WdeScrapePhase.COMPLETED -> "Quét xong: ${wdeState.completedBookTitle.orEmpty()}"
                else -> ""
            }
            val sub = when (wdeState.phase) {
                WdeScrapePhase.PAUSED_OBSTACLE -> wdeState.obstacleReason.orEmpty()
                WdeScrapePhase.COMPLETED -> "${wdeState.completedChapterCount} chương đã lưu vào Thư viện"
                else -> wdeState.lastChapterTitle.ifBlank { wdeState.bookTitle }
            }
            Text(
                text = title,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (sub.isNotBlank()) {
                Text(
                    text = sub,
                    fontSize = 10.sp,
                    color = secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        when (wdeState.phase) {
            WdeScrapePhase.PAUSED_OBSTACLE -> {
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(50))
                        .background(IosOrange)
                        .border(1.2.dp, borderCol, RoundedCornerShape(50))
                        .clickable(onClick = onOpenBrowser)
                        .padding(horizontal = 11.dp)
                        .testTag("floating_wde_continue_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Tiếp tục",
                            tint = NeoInkLight,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Tiếp tục",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = NeoInkLight
                        )
                    }
                }
            }

            WdeScrapePhase.COMPLETED -> {
                val bookId = wdeState.completedBookId
                if (!bookId.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(50))
                            .background(IosGreen)
                            .border(1.2.dp, borderCol, RoundedCornerShape(50))
                            .clickable { onOpenCompletedBook(bookId) }
                            .padding(horizontal = 11.dp)
                            .testTag("floating_wde_open_book_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoStories,
                                contentDescription = "Đọc ngay",
                                tint = Color.White,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Đọc ngay",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Đóng",
                        tint = secondaryInk,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            else -> {
                Box(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(50))
                        .background(IosBlue)
                        .border(1.1.dp, borderCol, RoundedCornerShape(50))
                        .clickable(onClick = onOpenBrowser)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Mở Web",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

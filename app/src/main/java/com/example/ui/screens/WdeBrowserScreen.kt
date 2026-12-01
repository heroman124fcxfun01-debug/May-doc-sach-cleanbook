package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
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
import com.example.wde.WdeScrapePhase
import com.example.wde.WdeScraperEngine
import com.example.wde.WdeSessionState

/**
 * Màn hình Trình duyệt Web gốc (Native Android WebView) cho tính năng WDE:
 * - Thanh trên cùng kiểu iPhone tối giản: Nút quay lại, thanh địa chỉ URL viên thuốc, nút tải lại, nút nổi bật "Quét".
 * - Hộp thoại hỏi chạy ẩn dưới nền ("Bạn có muốn cho quá trình quét chạy ẩn dưới ứng dụng không?" — Có / Không).
 * - Hỗ trợ tự động dừng khi gặp quảng cáo che màn hình / Captcha và hiển thị nút nổi "Tiếp tục quét" ở góc màn hình.
 */
@Composable
fun WdeBrowserScreen(
    wdeState: WdeSessionState,
    onCloseBrowser: () -> Unit,
    onMinimizeToBackground: () -> Unit,
    onOpenCompletedBook: (String) -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val paperBg = neoPaperSurfaceColor()
    val trayBg = neoSecondaryPaperColor()
    val borderCol = neoInkBorderColor()
    val shadowCol = neoHardShadowColor()
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant

    var urlDraft by remember { mutableStateOf(wdeState.currentUrl) }
    var showBackgroundAskDialog by remember { mutableStateOf(false) }
    var pendingBookTitle by remember { mutableStateOf("") }

    // Sync address bar whenever WebView navigates to a new URL
    LaunchedEffect(wdeState.currentUrl) {
        if (wdeState.currentUrl.isNotBlank()) {
            urlDraft = wdeState.currentUrl
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Back button navigates WebView history first; if at root, exits browser screen cleanly
    BackHandler {
        if (showBackgroundAskDialog) {
            showBackgroundAskDialog = false
        } else if (!WdeScraperEngine.goBack(context)) {
            onCloseBrowser()
        }
    }

    // Container hosting the persistent singleton WebView
    var hostContainer by remember { mutableStateOf<FrameLayout?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            hostContainer?.let { WdeScraperEngine.detachWebViewIfHostedBy(it) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("wde_browser_screen")
    ) {
        // =====================================================================
        // 1. TOP MINIMALIST iPHONE BROWSER BAR (Back | URL Pill | Reload | Quét)
        // =====================================================================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(paperBg)
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Back button (quay lại trang trước, hoặc đóng trình duyệt nếu không còn lịch sử)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(trayBg)
                    .border(1.1.dp, borderCol.copy(alpha = 0.6f), CircleShape)
                    .clickable {
                        if (!WdeScraperEngine.goBack(context)) {
                            onCloseBrowser()
                        }
                    }
                    .testTag("wde_browser_back_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBackIosNew,
                    contentDescription = "Quay lại",
                    tint = primaryInk,
                    modifier = Modifier.size(15.dp)
                )
            }

            // URL Pill Address Bar
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(50))
                    .background(trayBg)
                    .border(1.1.dp, borderCol.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                BasicTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 11.5.sp,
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
                            focusManager.clearFocus()
                            WdeScraperEngine.loadUrlOrSearch(context, urlDraft)
                        }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("wde_browser_url_input")
                )
                if (urlDraft.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Xóa địa chỉ",
                        tint = secondaryInk,
                        modifier = Modifier
                            .size(14.dp)
                            .clickable { urlDraft = "" }
                    )
                }
            }

            // Reload button
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(trayBg)
                    .border(1.1.dp, borderCol.copy(alpha = 0.6f), CircleShape)
                    .clickable { WdeScraperEngine.reload(context) }
                    .testTag("wde_browser_reload_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Tải lại",
                    tint = primaryInk,
                    modifier = Modifier.size(17.dp)
                )
            }

            // Prominent Pill Action Button: "Quét" (or "Dừng" when actively scanning)
            val isScanningNow = wdeState.phase == WdeScrapePhase.RUNNING
            NeoBrutalistPressBox(
                onClick = {
                    focusManager.clearFocus()
                    if (isScanningNow) {
                        WdeScraperEngine.stopAndBuildEpub(context)
                    } else {
                        ensureNotificationPermission()
                        WdeScraperEngine.inspectCurrentBookTitle(context) { detectedTitle ->
                            pendingBookTitle = detectedTitle
                            showBackgroundAskDialog = true
                        }
                    }
                },
                isPill = true,
                shadowOffset = 2.dp,
                pressDepth = 1.5.dp,
                borderWidth = 1.3.dp,
                containerColor = if (isScanningNow) IosRed else IosBlue,
                borderColor = borderCol,
                shadowColor = shadowCol,
                modifier = Modifier
                    .height(36.dp)
                    .testTag("wde_browser_scan_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (isScanningNow) Icons.Rounded.Stop else Icons.Rounded.AutoAwesome,
                        contentDescription = if (isScanningNow) "Dừng quét" else "Quét",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (isScanningNow) "Dừng" else "Quét",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Close / Return to WDE Hub
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onCloseBrowser)
                    .testTag("wde_browser_close_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Đóng trình duyệt",
                    tint = secondaryInk,
                    modifier = Modifier.size(17.dp)
                )
            }
        }

        // Thin loading progress indicator
        if (wdeState.isPageLoading && wdeState.loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { wdeState.loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = IosBlue,
                trackColor = Color.Transparent
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(borderCol.copy(alpha = 0.2f))
            )
        }

        // =====================================================================
        // 2. EMBEDDED NATIVE WEBVIEW + FLOATING OVERLAYS
        // =====================================================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).also { frame ->
                        hostContainer = frame
                        WdeScraperEngine.attachWebView(ctx, frame)
                    }
                },
                update = { frame ->
                    hostContainer = frame
                    WdeScraperEngine.attachWebView(frame.context, frame)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("wde_native_webview_container")
            )

            // 2a. Obstacle top hint pill (compact so user can freely click ads/captcha on page)
            androidx.compose.animation.AnimatedVisibility(
                visible = wdeState.phase == WdeScrapePhase.PAUSED_OBSTACLE,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xF0FFF4DF))
                        .border(1.4.dp, IosOrange, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = Color(0xFFB45309),
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Tạm dừng quét (đã giữ ${wdeState.scrapedChapterCount} chương)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = NeoInkLight,
                            maxLines = 1
                        )
                        Text(
                            text = wdeState.obstacleReason
                                ?: "Hãy bấm bỏ qua quảng cáo hoặc xác minh rồi bấm \"Tiếp tục quét\" ở góc.",
                            fontSize = 10.5.sp,
                            lineHeight = 13.5.sp,
                            color = Color(0xFF4B3619),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 2b. Compact floating corner button: "Tiếp tục quét" (Human-in-the-Loop Resume)
            androidx.compose.animation.AnimatedVisibility(
                visible = wdeState.phase == WdeScrapePhase.PAUSED_OBSTACLE,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (wdeState.scrapedChapterCount > 0) {
                        NeoBrutalistPressBox(
                            onClick = { WdeScraperEngine.stopAndBuildEpub(context) },
                            isPill = true,
                            shadowOffset = 2.5.dp,
                            pressDepth = 2.dp,
                            borderWidth = 1.4.dp,
                            containerColor = paperBg,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("wde_obstacle_save_now_button")
                        ) {
                            Text(
                                text = "Lưu ${wdeState.scrapedChapterCount} ch.",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = primaryInk,
                                modifier = Modifier.padding(horizontal = 13.dp)
                            )
                        }
                    }

                    NeoBrutalistPressBox(
                        onClick = { WdeScraperEngine.resumeAfterObstacle(context) },
                        isPill = true,
                        shadowOffset = 3.dp,
                        pressDepth = 2.dp,
                        borderWidth = 1.5.dp,
                        containerColor = IosGreen,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("wde_resume_scan_corner_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Tiếp tục quét",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Tiếp tục quét",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // 2c. Live Foreground Scraping Pill Bar (when RUNNING and user chose to watch in browser)
            androidx.compose.animation.AnimatedVisibility(
                visible = wdeState.phase == WdeScrapePhase.RUNNING ||
                    wdeState.phase == WdeScrapePhase.BUILDING_EPUB,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .neoHardOffsetShadow(
                            cornerRadius = 999.dp,
                            offsetX = 3.dp,
                            offsetY = 3.dp,
                            shadowColor = shadowCol
                        )
                        .clip(RoundedCornerShape(50))
                        .background(paperBg)
                        .border(1.5.dp, borderCol, RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = IosBlue
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (wdeState.phase == WdeScrapePhase.BUILDING_EPUB) {
                                "Đang đóng gói EPUB…"
                            } else {
                                "Đang quét: ${wdeState.scrapedChapterCount} chương"
                            },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = primaryInk,
                            maxLines = 1
                        )
                        Text(
                            text = wdeState.lastChapterTitle.ifBlank { wdeState.statusMessage },
                            fontSize = 10.sp,
                            color = secondaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (wdeState.phase == WdeScrapePhase.RUNNING) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(trayBg)
                                .border(1.dp, borderCol.copy(alpha = 0.6f), RoundedCornerShape(50))
                                .clickable {
                                    WdeScraperEngine.switchToBackgroundMode(context)
                                    onMinimizeToBackground()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("wde_browser_minimize_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VisibilityOff,
                                    contentDescription = "Chạy ẩn",
                                    tint = primaryInk,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "Chạy ẩn",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(IosRed)
                                .border(1.dp, borderCol, RoundedCornerShape(50))
                                .clickable { WdeScraperEngine.stopAndBuildEpub(context) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("wde_browser_stop_save_button")
                        ) {
                            Text(
                                text = "Lưu",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            // 2d. Completed Overlay Pill inside WebView
            androidx.compose.animation.AnimatedVisibility(
                visible = wdeState.phase == WdeScrapePhase.COMPLETED && !wdeState.completedBookId.isNullOrBlank(),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .neoHardOffsetShadow(
                            cornerRadius = 18.dp,
                            offsetX = 3.dp,
                            offsetY = 3.dp,
                            shadowColor = shadowCol
                        )
                        .clip(RoundedCornerShape(18.dp))
                        .background(paperBg)
                        .border(1.5.dp, IosGreen, RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Đã tạo xong EPUB (${wdeState.completedChapterCount} chương)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = primaryInk,
                            maxLines = 1
                        )
                        Text(
                            text = wdeState.completedBookTitle.orEmpty(),
                            fontSize = 10.5.sp,
                            color = secondaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    NeoBrutalistPressBox(
                        onClick = {
                            wdeState.completedBookId?.let(onOpenCompletedBook)
                        },
                        isPill = true,
                        shadowOffset = 2.dp,
                        pressDepth = 1.5.dp,
                        borderWidth = 1.2.dp,
                        containerColor = IosGreen,
                        borderColor = borderCol,
                        shadowColor = shadowCol,
                        modifier = Modifier.height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoStories,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Đọc ngay",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }

    // =========================================================================
    // 3. BACKGROUND MODE CONFIRMATION DIALOG ("Có" / "Không")
    // =========================================================================
    if (showBackgroundAskDialog) {
        Dialog(onDismissRequest = { showBackgroundAskDialog = false }) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = paperBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.5.dp, borderCol, RoundedCornerShape(22.dp))
                    .testTag("wde_background_confirm_dialog")
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Bắt đầu tự động quét truyện",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = primaryInk
                    )

                    Text(
                        text = "Bạn có muốn cho quá trình quét chạy ẩn dưới ứng dụng không?",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        color = secondaryInk
                    )

                    // Editable compact book title field
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Tên sách EPUB",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = secondaryInk
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(trayBg)
                                .border(1.1.dp, borderCol.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            BasicTextField(
                                value = pendingBookTitle,
                                onValueChange = { pendingBookTitle = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryInk
                                ),
                                cursorBrush = SolidColor(IosBlue),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wde_dialog_book_title_input")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NeoBrutalistPressBox(
                            onClick = {
                                showBackgroundAskDialog = false
                                WdeScraperEngine.startNewScrapingSession(
                                    context = context,
                                    customBookTitle = pendingBookTitle,
                                    runInBackground = false
                                )
                            },
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.5.dp,
                            borderWidth = 1.3.dp,
                            containerColor = trayBg,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("wde_background_no_button")
                        ) {
                            Text(
                                text = "Không",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = primaryInk
                            )
                        }

                        NeoBrutalistPressBox(
                            onClick = {
                                showBackgroundAskDialog = false
                                WdeScraperEngine.startNewScrapingSession(
                                    context = context,
                                    customBookTitle = pendingBookTitle,
                                    runInBackground = true
                                )
                                onMinimizeToBackground()
                            },
                            isPill = true,
                            shadowOffset = 2.dp,
                            pressDepth = 1.5.dp,
                            borderWidth = 1.3.dp,
                            containerColor = IosBlue,
                            borderColor = borderCol,
                            shadowColor = shadowCol,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("wde_background_yes_button")
                        ) {
                            Text(
                                text = "Có",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

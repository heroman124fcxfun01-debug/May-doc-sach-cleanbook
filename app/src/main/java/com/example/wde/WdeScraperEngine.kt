package com.example.wde

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.data.LibraryManager
import com.example.service.WdeScraperForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import kotlin.coroutines.resume

private const val TAG = "WdeScraperEngine"
private const val PREFS_WDE = "wde_scraper_prefs_v1"
private const val KEY_RECENT_BOOKS = "recent_books_json"
private const val KEY_LAST_URL = "last_url"
private const val MAX_CHAPTERS_SAFETY = 2000

/**
 * Động cơ trung tâm quản lý:
 * 1. Trình duyệt Android WebView gốc dùng chung xuyên suốt vòng đời ứng dụng (giữ nguyên Cookie, phiên đăng nhập, JS).
 * 2. Chu trình Tự động Quét chương -> Làm sạch DOM/văn bản -> Tự động bấm chuyển chương tiếp theo.
 * 3. Chế độ chạy ẩn dưới nền gắn với `WdeScraperForegroundService` & giữ WebView sống khi thu nhỏ.
 * 4. Cơ chế Human-in-the-Loop: tự động tạm dừng ngay khi gặp quảng cáo che màn hình / Captcha / lỗi tải trang,
 *    bắn thông báo kèm nút "Tiếp tục", và cho phép người dùng xử lý thủ công rồi bấm "Tiếp tục quét".
 * 5. Đóng gói tệp EPUB chuẩn kèm Mục lục và tự động nhập thẳng vào `LibraryManager`.
 */
object WdeScraperEngine {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(WdeSessionState())
    val state: StateFlow<WdeSessionState> = _state.asStateFlow()

    private val _navigationEvents = MutableSharedFlow<WdeNavigationEvent>(extraBufferCapacity = 8)
    val navigationEvents: SharedFlow<WdeNavigationEvent> = _navigationEvents.asSharedFlow()

    private val _libraryUpdatedEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val libraryUpdatedEvents: SharedFlow<String> = _libraryUpdatedEvents.asSharedFlow()

    @Volatile
    private var appContext: Context? = null

    private var webView: WebView? = null
    private var scrapeJob: Job? = null

    private val collectedChapters = mutableListOf<WdeScrapedChapter>()
    private val visitedUrls = LinkedHashSet<String>()
    private val seenContentFingerprints = HashSet<Int>()

    @Volatile
    private var pageLoadSequence: Long = 0L

    @Volatile
    private var isPageCurrentlyLoading: Boolean = false

    @Volatile
    private var lastMainFrameError: String? = null

    @Volatile
    private var lastAnalyzedUrlScraped: String? = null

    fun ensureInitialized(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            loadPersistedMetadata(context.applicationContext)
        }
    }

    fun emitNavigationEvent(event: WdeNavigationEvent) {
        _navigationEvents.tryEmit(event)
    }

    /**
     * Khởi tạo (nếu chưa có) và trả về đối tượng WebView gốc duy nhất,
     * hỗ trợ đầy đủ JavaScript, Cookie, phiên đăng nhập và hiển thị chuẩn di động.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun obtainWebView(context: Context): WebView {
        ensureInitialized(context)
        val existing = webView
        if (existing != null) return existing

        val ctx = context.applicationContext
        val wv = WebView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                // Clean mobile Chrome user-agent for responsive mobile web novel layouts
                userAgentString =
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            }

            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    _state.update {
                        it.copy(
                            loadProgress = newProgress.coerceIn(0, 100),
                            isPageLoading = newProgress < 100
                        )
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val safeTitle = title?.trim().orEmpty()
                    if (safeTitle.isNotEmpty()) {
                        _state.update { it.copy(pageTitle = safeTitle) }
                    }
                }

                override fun onJsAlert(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?
                ): Boolean {
                    result?.confirm()
                    return true
                }

                override fun onJsConfirm(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?
                ): Boolean {
                    result?.cancel()
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase().orEmpty()
                    // Keep http/https inside the embedded WebView; block external app-intent redirects (e.g. ad redirects)
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    isPageCurrentlyLoading = true
                    lastMainFrameError = null
                    val safeUrl = url.orEmpty()
                    if (safeUrl.startsWith("http://") || safeUrl.startsWith("https://")) {
                        persistLastUrl(safeUrl)
                    }
                    _state.update {
                        it.copy(
                            currentUrl = safeUrl.ifBlank { it.currentUrl },
                            isPageLoading = true,
                            loadProgress = 12,
                            canGoBack = view?.canGoBack() == true,
                            canGoForward = view?.canGoForward() == true
                        )
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    isPageCurrentlyLoading = false
                    pageLoadSequence++
                    runCatching { CookieManager.getInstance().flush() }
                    val safeUrl = url.orEmpty()
                    val safeTitle = view?.title?.trim().orEmpty()
                    _state.update {
                        it.copy(
                            currentUrl = safeUrl.ifBlank { it.currentUrl },
                            pageTitle = safeTitle.ifBlank { it.pageTitle },
                            isPageLoading = false,
                            loadProgress = 100,
                            canGoBack = view?.canGoBack() == true,
                            canGoForward = view?.canGoForward() == true
                        )
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            error?.description?.toString().orEmpty()
                        } else {
                            ""
                        }
                        lastMainFrameError = "Không thể tải trang web (${desc.ifBlank { "Lỗi kết nối" }})."
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true) {
                        val code = errorResponse?.statusCode ?: 0
                        if (code >= 400) {
                            lastMainFrameError = "Trang web trả về mã lỗi HTTP $code."
                        }
                    }
                }
            }

            val initialUrl = _state.value.currentUrl.ifBlank { WdeSessionState.DEFAULT_HOME_URL }
            loadUrl(initialUrl)
        }

        webView = wv
        return wv
    }

    /**
     * Gắn WebView sống vào một FrameLayout hiển thị (hoặc khung giữ nền 1dp khi thu nhỏ).
     */
    fun attachWebView(context: Context, container: FrameLayout) {
        val wv = obtainWebView(context)
        val currentParent = wv.parent as? ViewGroup
        if (currentParent !== container) {
            currentParent?.removeView(wv)
            container.removeAllViews()
            container.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        wv.onResume()
        wv.resumeTimers()
    }

    fun detachWebViewIfHostedBy(container: FrameLayout) {
        val wv = webView ?: return
        if (wv.parent === container) {
            container.removeView(wv)
        }
    }

    fun loadUrlOrSearch(context: Context, rawInput: String) {
        val wv = obtainWebView(context)
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        val normalized = normalizeUserUrl(trimmed)
        lastMainFrameError = null
        wv.loadUrl(normalized)
        _state.update { it.copy(currentUrl = normalized, errorMessage = null) }
    }

    fun reload(context: Context) {
        lastMainFrameError = null
        obtainWebView(context).reload()
    }

    fun goBack(context: Context): Boolean {
        val wv = obtainWebView(context)
        if (wv.canGoBack()) {
            wv.goBack()
            return true
        }
        return false
    }

    /**
     * Lấy nhanh gợi ý tên truyện từ trang WebView hiện tại để điền sẵn vào hộp thoại xác nhận "Quét".
     */
    fun inspectCurrentBookTitle(context: Context, onResult: (String) -> Unit) {
        val wv = obtainWebView(context)
        engineScope.launch {
            val rawJson = evaluateJsSuspend(wv, WdeDomExtractorJs.QUICK_PAGE_META_JS)
            val fallbackHost = runCatching { Uri.parse(wv.url.orEmpty()).host.orEmpty() }.getOrDefault("")
            val rawBookTitle = parseJsonObject(rawJson)?.optString("bookTitle").orEmpty()
                .ifBlank { wv.title.orEmpty() }
            val cleaned = WdeContentCleaner.cleanBookTitle(rawBookTitle, fallbackHost)
            onResult(cleaned)
        }
    }

    /**
     * Bắt đầu một phiên Tự động Quét & Chuyển chương mới từ trang chương hiện tại trên WebView.
     */
    fun startNewScrapingSession(
        context: Context,
        customBookTitle: String,
        runInBackground: Boolean
    ) {
        ensureInitialized(context)
        val ctx = context.applicationContext
        val wv = obtainWebView(ctx)

        scrapeJob?.cancel()
        collectedChapters.clear()
        visitedUrls.clear()
        seenContentFingerprints.clear()
        lastAnalyzedUrlScraped = null
        lastMainFrameError = null

        val host = runCatching { Uri.parse(wv.url.orEmpty()).host.orEmpty() }.getOrDefault("")
        val resolvedBookTitle = WdeContentCleaner.cleanBookTitle(
            customBookTitle.ifBlank { wv.title.orEmpty() },
            host
        )

        _state.update {
            it.copy(
                phase = WdeScrapePhase.RUNNING,
                isRunningInBackground = runInBackground,
                bookTitle = resolvedBookTitle,
                bookAuthor = if (host.isNotBlank()) "Web • ${host.removePrefix("www.")}" else "Sưu tầm Web",
                scrapedChapterCount = 0,
                lastChapterTitle = "",
                statusMessage = "Đang phân tích nội dung chương đầu tiên…",
                obstacleReason = null,
                completedBookId = null,
                completedBookTitle = null,
                completedChapterCount = 0,
                errorMessage = null
            )
        }

        // Luôn bật Foreground Service (DATA_SYNC) để đảm bảo tiến trình không bị hệ thống ngắt giữa chừng
        WdeScraperForegroundService.updateProgress(
            context = ctx,
            bookTitle = resolvedBookTitle,
            detail = "Đang quét chương đầu tiên…",
            chapterCount = 0
        )

        launchScrapeLoop(ctx)
    }

    /**
     * Thu nhỏ phiên đang chạy xuống nền (nếu ban đầu người dùng chọn "Không" nhưng sau đó muốn thu nhỏ).
     */
    fun switchToBackgroundMode(context: Context) {
        ensureInitialized(context)
        _state.update { it.copy(isRunningInBackground = true) }
        val st = _state.value
        if (st.phase == WdeScrapePhase.RUNNING) {
            WdeScraperForegroundService.updateProgress(
                context = context.applicationContext,
                bookTitle = st.bookTitle,
                detail = st.statusMessage.ifBlank { "Đang quét chương tiếp theo…" },
                chapterCount = st.scrapedChapterCount
            )
        }
    }

    /**
     * Gọi khi người dùng đã tự xử lý quảng cáo / Captcha xong trên WebView và bấm nút nổi "Tiếp tục quét".
     */
    fun resumeAfterObstacle(context: Context) {
        ensureInitialized(context)
        val ctx = context.applicationContext
        if (_state.value.phase != WdeScrapePhase.PAUSED_OBSTACLE) return

        lastMainFrameError = null
        _state.update {
            it.copy(
                phase = WdeScrapePhase.RUNNING,
                obstacleReason = null,
                statusMessage = "Đang tiếp tục quét từ trang hiện tại…"
            )
        }
        val st = _state.value
        WdeScraperForegroundService.updateProgress(
            context = ctx,
            bookTitle = st.bookTitle,
            detail = "Đã tiếp tục quét sau khi xử lý sự cố…",
            chapterCount = st.scrapedChapterCount
        )
        launchScrapeLoop(ctx)
    }

    /**
     * Dừng quét ngay lập tức và đóng gói toàn bộ các chương đã quét được thành tệp EPUB lưu vào Thư viện.
     */
    fun stopAndBuildEpub(context: Context) {
        ensureInitialized(context)
        val ctx = context.applicationContext
        scrapeJob?.cancel()
        scrapeJob = null

        if (collectedChapters.isEmpty()) {
            WdeScraperForegroundService.stop(ctx)
            _state.update {
                it.copy(
                    phase = WdeScrapePhase.IDLE,
                    isRunningInBackground = false,
                    statusMessage = "Đã dừng quét (chưa có chương nào được lưu).",
                    obstacleReason = null
                )
            }
            return
        }

        engineScope.launch {
            finalizeAndPackageEpub(ctx)
        }
    }

    fun dismissBannerOrCompleted() {
        _state.update { st ->
            if (st.phase == WdeScrapePhase.COMPLETED || st.phase == WdeScrapePhase.ERROR) {
                st.copy(
                    phase = WdeScrapePhase.IDLE,
                    isRunningInBackground = false,
                    statusMessage = "",
                    obstacleReason = null,
                    errorMessage = null
                )
            } else {
                st
            }
        }
    }

    private fun launchScrapeLoop(ctx: Context) {
        scrapeJob?.cancel()
        scrapeJob = engineScope.launch {
            val wv = obtainWebView(ctx)
            try {
                while (collectedChapters.size < MAX_CHAPTERS_SAFETY) {
                    // 1. Đợi trang web tải xong & DOM ổn định
                    waitForPageSettled(maxWaitMs = 15_000L)

                    val mainErr = lastMainFrameError
                    if (!mainErr.isNullOrBlank()) {
                        pauseForObstacle(ctx, "$mainErr Vui lòng tải lại hoặc kiểm tra trang web rồi tiếp tục.")
                        return@launch
                    }

                    // 1b. Tự động lướt xuống cuối trang để kích hoạt lazy-load nội dung & làm hiện nút chuyển chương/trang ở chân trang
                    _state.update {
                        it.copy(statusMessage = "Đang lướt cuối trang & quét toàn bộ cấu trúc chương…")
                    }
                    scrollPageToBottomSmoothly(wv)

                    // 2. Chạy bộ phân tích toàn bộ trang (5 tầng tìm nút chuyển chương/trang + phát hiện sự cố)
                    val rawJson = evaluateJsSuspend(wv, WdeDomExtractorJs.ANALYZE_AND_EXTRACT_JS)
                    val parsed = parseJsonObject(rawJson)
                    if (parsed == null) {
                        pauseForObstacle(ctx, "Không đọc được cấu trúc trang web hiện tại.")
                        return@launch
                    }

                    val ok = parsed.optBoolean("ok", false)
                    val obstacle = parsed.optString("obstacle").trim()
                    if (!ok || obstacle.isNotEmpty()) {
                        pauseForObstacle(
                            ctx,
                            obstacle.ifBlank { "Trang web gặp sự cố cản trở quá trình quét." }
                        )
                        return@launch
                    }

                    val pageUrl = parsed.optString("url").trim().ifBlank { wv.url.orEmpty() }
                    val normalizedUrlKey = normalizeUrlKey(pageUrl)

                    val rawChapterTitle = parsed.optString("chapterTitle")
                    val rawContentHtml = parsed.optString("contentHtml")
                    val fallbackArr = parsed.optJSONArray("fallbackParagraphs")
                    val fallbackList = buildList {
                        if (fallbackArr != null) {
                            for (i in 0 until fallbackArr.length()) {
                                val s = fallbackArr.optString(i).trim()
                                if (s.isNotEmpty()) add(s)
                            }
                        }
                    }

                    val hasNextElement = parsed.optBoolean("hasNextElement", false)
                    val hasNextSelect = parsed.optBoolean("hasNextSelect", false)
                    val nextHref = parsed.optString("nextHref").trim()
                    val nextStrategy = parsed.optString("nextStrategy", "none")
                    val nextDisabled = parsed.optBoolean("nextDisabled", false)
                    val rightEdgeSafe = parsed.optBoolean("rightEdgeSafe", true)

                    // Trích xuất & làm sạch nội dung trước để kiểm tra trùng bằng dấu vân tay nội dung
                    // (hỗ trợ cả các trang đọc sách lật trang trên cùng 1 URL mà không đổi địa chỉ!)
                    val nextChapNum = collectedChapters.size + 1
                    val cleaned = withContext(Dispatchers.Default) {
                        WdeContentCleaner.cleanExtractedChapter(
                            rawChapterTitle = rawChapterTitle,
                            rawContentHtml = rawContentHtml,
                            rawFallbackParagraphs = fallbackList,
                            chapterIndex = nextChapNum
                        )
                    }

                    val totalChars = cleaned.paragraphs.sumOf { it.length }
                    val fingerprint = if (cleaned.paragraphs.isNotEmpty()) {
                        buildContentFingerprint(cleaned.paragraphs)
                    } else {
                        0
                    }
                    val alreadyScrapedSameContent = fingerprint != 0 && fingerprint in seenContentFingerprints

                    if (!alreadyScrapedSameContent) {
                        if (cleaned.paragraphs.isEmpty() || totalChars < 80) {
                            pauseForObstacle(
                                ctx,
                                "Không trích xuất được nội dung truyện sạch trên trang này (có thể đang bị che quảng cáo, yêu cầu đăng nhập hoặc tải lỗi)."
                            )
                            return@launch
                        }

                        seenContentFingerprints.add(fingerprint)
                        if (normalizedUrlKey.isNotEmpty()) {
                            visitedUrls.add(normalizedUrlKey)
                        }
                        lastAnalyzedUrlScraped = normalizedUrlKey

                        // Auto-refine book title on chapter 1 if still generic
                        val currentBookTitle = _state.value.bookTitle
                        val detectedBookTitle = parsed.optString("bookTitle").trim()
                        val host = runCatching { Uri.parse(pageUrl).host.orEmpty() }.getOrDefault("")
                        val updatedBookTitle = if (collectedChapters.isEmpty() && currentBookTitle.startsWith("Truyện từ") && detectedBookTitle.isNotBlank()) {
                            WdeContentCleaner.cleanBookTitle(detectedBookTitle, host)
                        } else {
                            currentBookTitle
                        }

                        // Nếu là trang kế tiếp trên cùng URL với tiêu đề chương giống chương trước -> ghi rõ phần/trang
                        val resolvedChapterTitle = if (collectedChapters.isNotEmpty() &&
                            collectedChapters.last().title.equals(cleaned.title, ignoreCase = true)
                        ) {
                            "${cleaned.title} (Trang ${collectedChapters.size + 1})"
                        } else {
                            cleaned.title
                        }

                        collectedChapters.add(
                            WdeScrapedChapter(
                                index = nextChapNum - 1,
                                sourceUrl = pageUrl,
                                title = resolvedChapterTitle,
                                paragraphs = cleaned.paragraphs
                            )
                        )

                        val count = collectedChapters.size
                        val statusMsg = "Đã quét $count chương • $resolvedChapterTitle"
                        _state.update {
                            it.copy(
                                bookTitle = updatedBookTitle,
                                scrapedChapterCount = count,
                                lastChapterTitle = resolvedChapterTitle,
                                statusMessage = statusMsg
                            )
                        }
                        WdeScraperForegroundService.updateProgress(
                            context = ctx,
                            bookTitle = updatedBookTitle,
                            detail = resolvedChapterTitle,
                            chapterCount = count
                        )
                    }

                    // 3. Chuyển sang chương/trang tiếp theo theo chuỗi chiến lược thông minh:
                    //    (a) URL chương kế tiếp / nút chuyển chương tìm được từ quét toàn trang / <select> danh sách chương
                    //    (b) Nếu không thấy nút rõ ràng -> thử chạm cạnh phải màn hình (như máy đọc sách web)
                    //    (c) Dự phòng phím mũi tên phải (ArrowRight)
                    val prevSeq = pageLoadSequence
                    val prevUrl = pageUrl
                    val prevProbeHash = evaluateJsSuspend(wv, WdeDomExtractorJs.CONTENT_HASH_PROBE_JS).hashCode()

                    val hasValidNextHref = nextHref.isNotBlank() &&
                        normalizeUrlKey(nextHref) != normalizedUrlKey &&
                        normalizeUrlKey(nextHref) !in visitedUrls

                    var advanced = false
                    lastMainFrameError = null

                    if (hasValidNextHref || hasNextElement || hasNextSelect) {
                        val methodLabel = when (nextStrategy) {
                            "pagination" -> "chuyển trang kế tiếp"
                            "select_dropdown" -> "chọn chương tiếp trong danh sách"
                            "url_increment" -> "mở đường dẫn chương kế tiếp"
                            "script_json" -> "tải chương tiếp theo"
                            else -> "bấm nút chương sau"
                        }
                        _state.update {
                            it.copy(statusMessage = "Đang $methodLabel (chương ${collectedChapters.size + 1})…")
                        }

                        if (hasValidNextHref) {
                            wv.loadUrl(nextHref)
                            advanced = waitForNavigationOrDomChange(
                                wv = wv,
                                prevSeq = prevSeq,
                                prevUrl = prevUrl,
                                prevProbeHash = prevProbeHash,
                                timeoutMs = 16_000L
                            )
                        }
                        // Nếu tải trực tiếp href chưa đổi (hoặc là nút JS/SPA/<select>) -> kích hoạt click DOM trực tiếp
                        if (!advanced && (hasNextElement || hasNextSelect)) {
                            val clickResult = evaluateJsSuspend(wv, WdeDomExtractorJs.CLICK_NEXT_CHAPTER_JS)
                            if (!clickResult.contains("NOT_FOUND") && !clickResult.contains("ERROR")) {
                                advanced = waitForNavigationOrDomChange(
                                    wv = wv,
                                    prevSeq = prevSeq,
                                    prevUrl = prevUrl,
                                    prevProbeHash = prevProbeHash,
                                    timeoutMs = 14_000L
                                )
                            }
                        }
                    }

                    // 3b. Chưa chuyển được (hoặc trang ẩn nút, dùng cơ chế chạm cạnh phải để lật trang/chương)
                    if (!advanced && !nextDisabled && rightEdgeSafe && lastMainFrameError.isNullOrBlank()) {
                        _state.update {
                            it.copy(statusMessage = "Đang thử chạm cạnh phải màn hình để chuyển trang…")
                        }
                        performRightEdgeTap(wv)
                        advanced = waitForNavigationOrDomChange(
                            wv = wv,
                            prevSeq = prevSeq,
                            prevUrl = prevUrl,
                            prevProbeHash = prevProbeHash,
                            timeoutMs = 4_200L
                        )
                    }

                    // 3c. Dự phòng cuối: gửi phím mũi tên phải (ArrowRight) — phổ biến trên nhiều trang truyện chữ
                    if (!advanced && !nextDisabled && lastMainFrameError.isNullOrBlank()) {
                        evaluateJsSuspend(wv, WdeDomExtractorJs.PRESS_ARROW_RIGHT_JS)
                        advanced = waitForNavigationOrDomChange(
                            wv = wv,
                            prevSeq = prevSeq,
                            prevUrl = prevUrl,
                            prevProbeHash = prevProbeHash,
                            timeoutMs = 3_500L
                        )
                    }

                    if (!advanced) {
                        if (!lastMainFrameError.isNullOrBlank()) {
                            pauseForObstacle(ctx, lastMainFrameError!!)
                            return@launch
                        }
                        val hadNoNextAtAll = !hasValidNextHref && !hasNextElement && !hasNextSelect
                        if (nextDisabled || (hadNoNextAtAll && collectedChapters.size >= 2)) {
                            // Đã đến chương cuối cùng của truyện -> hoàn tất & đóng gói EPUB
                            break
                        } else {
                            pauseForObstacle(
                                ctx,
                                "Đã quét toàn bộ trang và thử chạm cạnh phải nhưng chưa chuyển được sang chương tiếp (có thể gặp quảng cáo, hết chương hoặc cần thao tác tay)."
                            )
                            return@launch
                        }
                    }

                    // Nghỉ ngắn lịch sự giữa các chương để DOM/JS render đầy đủ & tránh bị chặn rate-limit
                    delay(700L)
                }

                // Kết thúc vòng lặp thành công -> đóng gói EPUB & lưu vào Thư viện
                finalizeAndPackageEpub(ctx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Auto-scrape loop failed", t)
                pauseForObstacle(
                    ctx,
                    "Lỗi trong lúc quét: ${t.localizedMessage ?: "Không xác định"}."
                )
            }
        }
    }

    private fun pauseForObstacle(ctx: Context, reason: String) {
        scrapeJob?.cancel()
        scrapeJob = null
        val count = collectedChapters.size
        _state.update {
            it.copy(
                phase = WdeScrapePhase.PAUSED_OBSTACLE,
                obstacleReason = reason,
                statusMessage = "Tạm dừng: $reason"
            )
        }
        WdeScraperForegroundService.notifyObstacle(
            context = ctx,
            reason = reason,
            chapterCount = count
        )
    }

    private suspend fun finalizeAndPackageEpub(ctx: Context) {
        val chaptersSnapshot = collectedChapters.toList()
        if (chaptersSnapshot.isEmpty()) {
            WdeScraperForegroundService.stop(ctx)
            _state.update {
                it.copy(
                    phase = WdeScrapePhase.ERROR,
                    errorMessage = "Chưa có chương nào để đóng gói EPUB."
                )
            }
            return
        }

        val currentTitle = _state.value.bookTitle.ifBlank { "Truyện Web EPUB" }
        val currentAuthor = _state.value.bookAuthor.ifBlank { "Sưu tầm Web" }

        _state.update {
            it.copy(
                phase = WdeScrapePhase.BUILDING_EPUB,
                statusMessage = "Đang tổng hợp ${chaptersSnapshot.size} chương thành tệp EPUB…",
                obstacleReason = null
            )
        }
        WdeScraperForegroundService.updateProgress(
            context = ctx,
            bookTitle = currentTitle,
            detail = "Đang đóng gói ${chaptersSnapshot.size} chương thành EPUB…",
            chapterCount = chaptersSnapshot.size
        )

        val result = withContext(Dispatchers.IO) {
            runCatching {
                val epubDir = File(ctx.filesDir, "wde_epubs").apply { mkdirs() }
                val safeSlug = currentTitle
                    .replace(Regex("""[^\p{L}\d]+"""), "_")
                    .trim('_')
                    .take(48)
                    .ifBlank { "wde_book" }
                val epubFile = File(epubDir, "${safeSlug}_${System.currentTimeMillis()}.epub")

                WdeEpubBuilder.buildEpub(
                    outputFile = epubFile,
                    bookTitle = currentTitle,
                    author = currentAuthor,
                    chapters = chaptersSnapshot
                )

                val libraryManager = LibraryManager(ctx)
                val imported = libraryManager.importCleanedEpubFromFile(
                    context = ctx,
                    cleanedEpubFile = epubFile,
                    fallbackTitle = currentTitle
                ).getOrThrow()

                imported
            }
        }

        result.onSuccess { book ->
            val host = runCatching {
                Uri.parse(chaptersSnapshot.firstOrNull()?.sourceUrl.orEmpty()).host.orEmpty()
                    .removePrefix("www.")
            }.getOrDefault("Web")
            val record = WdeRecentBookRecord(
                bookId = book.id,
                title = book.title,
                sourceHost = host.ifBlank { "Web" },
                chapterCount = chaptersSnapshot.size,
                createdAtMillis = System.currentTimeMillis()
            )
            saveRecentBookRecord(ctx, record)

            _state.update {
                it.copy(
                    phase = WdeScrapePhase.COMPLETED,
                    isRunningInBackground = false,
                    completedBookId = book.id,
                    completedBookTitle = book.title,
                    completedChapterCount = chaptersSnapshot.size,
                    statusMessage = "Hoàn tất! Đã lưu \"${book.title}\" (${chaptersSnapshot.size} chương) vào Thư viện.",
                    obstacleReason = null,
                    errorMessage = null
                )
            }
            _libraryUpdatedEvents.tryEmit(book.id)

            WdeScraperForegroundService.notifyCompleted(
                context = ctx,
                bookId = book.id,
                bookTitle = book.title,
                chapterCount = chaptersSnapshot.size
            )
        }.onFailure { err ->
            Log.e(TAG, "Failed to package WDE EPUB", err)
            WdeScraperForegroundService.stop(ctx)
            _state.update {
                it.copy(
                    phase = WdeScrapePhase.ERROR,
                    isRunningInBackground = false,
                    errorMessage = "Không thể đóng gói EPUB: ${err.localizedMessage ?: "Lỗi không xác định"}"
                )
            }
        }
    }

    private suspend fun scrollPageToBottomSmoothly(wv: WebView) {
        // Lướt 3 nhịp (45% -> 85% -> 100%) để kích hoạt nội dung lazy-load và làm hiện nút chuyển chương ở cuối trang
        val steps = floatArrayOf(0.45f, 0.85f, 1.0f)
        for (ratio in steps) {
            evaluateJsSuspend(wv, WdeDomExtractorJs.scrollToFractionJs(ratio))
            delay(220L)
        }
        // Nghỉ nhẹ cho thanh điều hướng cuối trang hoàn tất render
        delay(260L)
    }

    /**
     * Thực hiện chạm thật vào cạnh phải màn hình WebView (92% chiều rộng, 50% chiều cao)
     * bằng Android MotionEvent (khi đang hiển thị) kết hợp sự kiện chạm JS (hỗ trợ cả khi chạy ẩn).
     */
    private suspend fun performRightEdgeTap(wv: WebView) {
        val w = wv.width
        val h = wv.height
        if (w >= 48 && h >= 48) {
            val tapX = w * 0.92f
            val tapY = h * 0.50f
            val downTime = SystemClock.uptimeMillis()
            val downEv = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
            wv.dispatchTouchEvent(downEv)
            downEv.recycle()

            delay(55L)

            val upTime = SystemClock.uptimeMillis()
            val upEv = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, tapX, tapY, 0)
            wv.dispatchTouchEvent(upEv)
            upEv.recycle()
        } else {
            // Khi WebView đang thu nhỏ chạy ẩn dưới nền (1dp) -> gửi sự kiện chạm trực tiếp vào DOM ở cạnh phải viewport
            evaluateJsSuspend(wv, WdeDomExtractorJs.TAP_RIGHT_EDGE_JS)
        }
    }

    private suspend fun waitForPageSettled(maxWaitMs: Long) {
        val start = System.currentTimeMillis()
        while (isPageCurrentlyLoading && System.currentTimeMillis() - start < maxWaitMs) {
            delay(200L)
        }
        // Chờ thêm 500ms để các script render nội dung trên trang chạy xong
        delay(500L)
    }

    private suspend fun waitForNavigationOrDomChange(
        wv: WebView,
        prevSeq: Long,
        prevUrl: String,
        prevProbeHash: Int,
        timeoutMs: Long
    ): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (!lastMainFrameError.isNullOrBlank()) return false
            if (pageLoadSequence > prevSeq && !isPageCurrentlyLoading) {
                return true
            }
            val nowUrl = wv.url.orEmpty()
            if (nowUrl.isNotBlank() && nowUrl != prevUrl) {
                if (!isPageCurrentlyLoading) {
                    delay(450L)
                    return true
                }
            }
            // Kiểm tra trường hợp SPA/AJAX hoặc web đọc truyện lật trang tại chỗ (cùng URL nhưng nội dung đã đổi!)
            if (System.currentTimeMillis() - start >= 950L && !isPageCurrentlyLoading) {
                val probe = evaluateJsSuspend(wv, WdeDomExtractorJs.CONTENT_HASH_PROBE_JS)
                if (probe.length > 40 && probe.hashCode() != prevProbeHash) {
                    delay(350L)
                    return true
                }
            }
            delay(250L)
        }
        if (pageLoadSequence > prevSeq || (wv.url.orEmpty().isNotBlank() && wv.url.orEmpty() != prevUrl)) {
            return true
        }
        val finalProbe = evaluateJsSuspend(wv, WdeDomExtractorJs.CONTENT_HASH_PROBE_JS)
        return finalProbe.length > 40 && finalProbe.hashCode() != prevProbeHash
    }

    private suspend fun evaluateJsSuspend(wv: WebView, script: String): String {
        return suspendCancellableCoroutine { cont ->
            try {
                wv.evaluateJavascript(script) { raw ->
                    if (cont.isActive) {
                        cont.resume(raw.orEmpty())
                    }
                }
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume("")
            }
        }
    }

    /**
     * `WebView.evaluateJavascript` trả về chuỗi JSON được bọc trong dấu ngoặc kép (VD: `"{\"ok\":true}"`).
     */
    private fun parseJsonObject(jsResult: String): JSONObject? {
        val trimmed = jsResult.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
        return runCatching {
            val tok = JSONTokener(trimmed).nextValue()
            when (tok) {
                is JSONObject -> tok
                is String -> JSONObject(tok)
                else -> null
            }
        }.getOrNull()
    }

    private fun normalizeUserUrl(input: String): String {
        val trimmed = input.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        // Looks like a domain (contains a dot and no spaces)
        if (!trimmed.contains(' ') && trimmed.contains('.')) {
            return "https://$trimmed"
        }
        return "https://www.google.com/search?q=${Uri.encode(trimmed)}"
    }

    private fun normalizeUrlKey(url: String): String {
        return url.trim()
            .substringBefore('#')
            .trimEnd('/')
            .lowercase()
    }

    private fun buildContentFingerprint(paragraphs: List<String>): Int {
        val sample = paragraphs.take(4).joinToString("|").take(400)
        return sample.hashCode()
    }

    private fun loadPersistedMetadata(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS_WDE, Context.MODE_PRIVATE)
        val lastUrl = prefs.getString(KEY_LAST_URL, null)?.takeIf { it.isNotBlank() }
            ?: WdeSessionState.DEFAULT_HOME_URL
        val recentJson = prefs.getString(KEY_RECENT_BOOKS, null).orEmpty()
        val recentList = parseRecentBooks(recentJson)
        _state.update {
            it.copy(
                currentUrl = lastUrl,
                recentBooks = recentList
            )
        }
    }

    private fun persistLastUrl(url: String) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_WDE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_URL, url)
            .apply()
    }

    private fun saveRecentBookRecord(ctx: Context, record: WdeRecentBookRecord) {
        val updated = (listOf(record) + _state.value.recentBooks.filterNot { it.bookId == record.bookId })
            .take(15)
        val arr = JSONArray()
        updated.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("bookId", r.bookId)
                    put("title", r.title)
                    put("sourceHost", r.sourceHost)
                    put("chapterCount", r.chapterCount)
                    put("createdAtMillis", r.createdAtMillis)
                }
            )
        }
        ctx.getSharedPreferences(PREFS_WDE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECENT_BOOKS, arr.toString())
            .apply()
        _state.update { it.copy(recentBooks = updated) }
    }

    private fun parseRecentBooks(json: String): List<WdeRecentBookRecord> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("bookId").trim()
                    val title = obj.optString("title").trim()
                    if (id.isNotEmpty() && title.isNotEmpty()) {
                        add(
                            WdeRecentBookRecord(
                                bookId = id,
                                title = title,
                                sourceHost = obj.optString("sourceHost", "Web"),
                                chapterCount = obj.optInt("chapterCount", 1).coerceAtLeast(1),
                                createdAtMillis = obj.optLong("createdAtMillis", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}

package com.example.wde

/**
 * Trạng thái vòng đời của tiến trình quét truyện Web -> EPUB (WDE).
 */
enum class WdeScrapePhase {
    IDLE,
    RUNNING,
    PAUSED_OBSTACLE,
    BUILDING_EPUB,
    COMPLETED,
    ERROR
}

/**
 * Một chương truyện đã được trích xuất và làm sạch từ trang web.
 */
data class WdeScrapedChapter(
    val index: Int,
    val sourceUrl: String,
    val title: String,
    val paragraphs: List<String>,
    val scrapedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Bản ghi lịch sử truyện đã quét xong để mở nhanh trên giao diện WDE.
 */
data class WdeRecentBookRecord(
    val bookId: String,
    val title: String,
    val sourceHost: String,
    val chapterCount: Int,
    val createdAtMillis: Long
)

/**
 * Ảnh chụp trạng thái trình duyệt WebView + tiến trình Auto-Scraper theo thời gian thực.
 */
data class WdeSessionState(
    val phase: WdeScrapePhase = WdeScrapePhase.IDLE,
    val isRunningInBackground: Boolean = false,
    val currentUrl: String = DEFAULT_HOME_URL,
    val pageTitle: String = "",
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isPageLoading: Boolean = false,
    val loadProgress: Int = 0,
    val bookTitle: String = "",
    val bookAuthor: String = "Sưu tầm Web",
    val scrapedChapterCount: Int = 0,
    val lastChapterTitle: String = "",
    val statusMessage: String = "",
    val obstacleReason: String? = null,
    val completedBookId: String? = null,
    val completedBookTitle: String? = null,
    val completedChapterCount: Int = 0,
    val errorMessage: String? = null,
    val recentBooks: List<WdeRecentBookRecord> = emptyList()
) {
    val isActiveJob: Boolean
        get() = phase == WdeScrapePhase.RUNNING ||
            phase == WdeScrapePhase.PAUSED_OBSTACLE ||
            phase == WdeScrapePhase.BUILDING_EPUB

    companion object {
        const val DEFAULT_HOME_URL = "https://www.google.com"
    }
}

/**
 * Lệnh điều hướng một lần khi người dùng chạm vào thông báo hệ thống hoặc banner nổi.
 */
sealed interface WdeNavigationEvent {
    data object OpenBrowser : WdeNavigationEvent
    data class OpenBook(val bookId: String) : WdeNavigationEvent
}

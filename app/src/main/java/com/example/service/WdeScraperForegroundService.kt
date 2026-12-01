package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.wde.WdeScraperEngine

private const val WDE_PROGRESS_CHANNEL_ID = "wde_scraper_progress_channel"
private const val WDE_ALERT_CHANNEL_ID = "wde_scraper_alert_channel"
private const val WDE_PROGRESS_NOTIF_ID = 5301
private const val WDE_OBSTACLE_NOTIF_ID = 5302
private const val WDE_COMPLETED_NOTIF_ID = 5303

/**
 * Android Foreground Service giữ tiến trình tự động quét truyện Web -> EPUB (WDE)
 * chạy ổn định dưới nền ngay cả khi người dùng thu nhỏ trình duyệt, chuyển tab hoặc tắt màn hình.
 */
class WdeScraperForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannels()
        when (intent?.action) {
            ACTION_START_OR_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Đang quét truyện Web" }
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty().ifBlank { "Đang trích xuất nội dung chương…" }
                val count = intent.getIntExtra(EXTRA_CHAPTER_COUNT, 0)
                // Clear any stale obstacle alert once scraping resumes
                notificationManager().cancel(WDE_OBSTACLE_NOTIF_ID)
                val notif = buildProgressNotification(title, detail, count)
                startForegroundCompat(notif)
            }

            ACTION_NOTIFY_OBSTACLE -> {
                val reason = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
                    .ifBlank { "Trang web đang bị chặn bởi quảng cáo hoặc xác minh." }
                val count = intent.getIntExtra(EXTRA_CHAPTER_COUNT, 0)
                // Keep service foregrounded in paused state so WebView stays alive in memory
                val pausedProgress = buildPausedForegroundNotification(reason, count)
                startForegroundCompat(pausedProgress)
                // Also fire a high-priority heads-up alert with explicit "Tiếp tục" action button
                val alert = buildObstacleAlertNotification(reason, count)
                notificationManager().notify(WDE_OBSTACLE_NOTIF_ID, alert)
            }

            ACTION_NOTIFY_COMPLETED -> {
                val bookId = intent.getStringExtra(EXTRA_BOOK_ID).orEmpty()
                val bookTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Truyện Web EPUB" }
                val count = intent.getIntExtra(EXTRA_CHAPTER_COUNT, 0)
                notificationManager().cancel(WDE_OBSTACLE_NOTIF_ID)
                stopForegroundCompat()
                if (bookId.isNotBlank()) {
                    val doneNotif = buildCompletedNotification(bookId, bookTitle, count)
                    notificationManager().notify(WDE_COMPLETED_NOTIF_ID, doneNotif)
                }
                stopSelf()
            }

            ACTION_STOP_AND_SAVE -> {
                WdeScraperEngine.stopAndBuildEpub(applicationContext)
            }

            ACTION_STOP_SERVICE -> {
                notificationManager().cancel(WDE_OBSTACLE_NOTIF_ID)
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notificationManager(): NotificationManager {
        return getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                WDE_PROGRESS_NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(WDE_PROGRESS_NOTIF_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildProgressNotification(
        bookTitle: String,
        detail: String,
        chapterCount: Int
    ): Notification {
        val openBrowserPending = createMainActivityPendingIntent(
            requestCode = 5311,
            wdeAction = WDE_NAV_OPEN_BROWSER,
            bookId = null
        )
        val stopSaveIntent = Intent(this, WdeScraperForegroundService::class.java).apply {
            action = ACTION_STOP_AND_SAVE
        }
        val stopSavePending = PendingIntent.getService(
            this,
            5312,
            stopSaveIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val header = if (chapterCount > 0) {
            "WDE • Đã quét $chapterCount chương"
        } else {
            "WDE • Đang quét truyện"
        }

        return NotificationCompat.Builder(this, WDE_PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(header)
            .setContentText("$bookTitle — $detail")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$bookTitle\n$detail"))
            .setContentIntent(openBrowserPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Mở Web", openBrowserPending)
            .addAction(0, "Dừng & Lưu", stopSavePending)
            .build()
    }

    private fun buildPausedForegroundNotification(reason: String, chapterCount: Int): Notification {
        val openBrowserPending = createMainActivityPendingIntent(
            requestCode = 5313,
            wdeAction = WDE_NAV_OPEN_BROWSER,
            bookId = null
        )
        return NotificationCompat.Builder(this, WDE_PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("WDE • Tạm dừng (đã quét $chapterCount chương)")
            .setContentText(reason)
            .setContentIntent(openBrowserPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Tiếp tục", openBrowserPending)
            .build()
    }

    private fun buildObstacleAlertNotification(reason: String, chapterCount: Int): Notification {
        val openBrowserPending = createMainActivityPendingIntent(
            requestCode = 5314,
            wdeAction = WDE_NAV_OPEN_BROWSER,
            bookId = null
        )
        val bodyText = "$reason Bấm \"Tiếp tục\" để mở trang WebView xử lý thủ công rồi quét tiếp (đã giữ $chapterCount chương)."
        return NotificationCompat.Builder(this, WDE_ALERT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Quét truyện tạm dừng — Cần xử lý")
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setContentIntent(openBrowserPending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .addAction(0, "Tiếp tục", openBrowserPending)
            .build()
    }

    private fun buildCompletedNotification(
        bookId: String,
        bookTitle: String,
        chapterCount: Int
    ): Notification {
        val openBookPending = createMainActivityPendingIntent(
            requestCode = 5315,
            wdeAction = WDE_NAV_OPEN_BOOK,
            bookId = bookId
        )
        val bodyText = "Đã tạo xong EPUB \"$bookTitle\" ($chapterCount chương) và lưu vào Thư viện sách. Chạm để mở đọc ngay."
        return NotificationCompat.Builder(this, WDE_ALERT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Quét truyện hoàn tất!")
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setContentIntent(openBookPending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .addAction(0, "Đọc ngay", openBookPending)
            .build()
    }

    private fun createMainActivityPendingIntent(
        requestCode: Int,
        wdeAction: String,
        bookId: String?
    ): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_WDE_NAV_ACTION, wdeAction)
            if (!bookId.isNullOrBlank()) {
                putExtra(EXTRA_WDE_NAV_BOOK_ID, bookId)
            }
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = notificationManager()
            val progressChannel = NotificationChannel(
                WDE_PROGRESS_CHANNEL_ID,
                "Quét truyện Web chạy nền (WDE)",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hiển thị tiến độ quét chương truyện Web thành EPUB khi chạy ẩn dưới nền."
                setShowBadge(false)
            }
            val alertChannel = NotificationChannel(
                WDE_ALERT_CHANNEL_ID,
                "Thông báo sự cố & hoàn tất WDE",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Cảnh báo khi gặp quảng cáo/Captcha cần xử lý và báo khi tạo xong tệp EPUB."
            }
            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    companion object {
        const val ACTION_START_OR_UPDATE = "com.example.wde.ACTION_START_OR_UPDATE"
        const val ACTION_NOTIFY_OBSTACLE = "com.example.wde.ACTION_NOTIFY_OBSTACLE"
        const val ACTION_NOTIFY_COMPLETED = "com.example.wde.ACTION_NOTIFY_COMPLETED"
        const val ACTION_STOP_AND_SAVE = "com.example.wde.ACTION_STOP_AND_SAVE"
        const val ACTION_STOP_SERVICE = "com.example.wde.ACTION_STOP_SERVICE"

        const val EXTRA_TITLE = "extra_wde_title"
        const val EXTRA_DETAIL = "extra_wde_detail"
        const val EXTRA_CHAPTER_COUNT = "extra_wde_chapter_count"
        const val EXTRA_BOOK_ID = "extra_wde_book_id"

        const val EXTRA_WDE_NAV_ACTION = "extra_wde_nav_action"
        const val EXTRA_WDE_NAV_BOOK_ID = "extra_wde_nav_book_id"
        const val WDE_NAV_OPEN_BROWSER = "open_wde_browser"
        const val WDE_NAV_OPEN_BOOK = "open_wde_book"

        fun updateProgress(
            context: Context,
            bookTitle: String,
            detail: String,
            chapterCount: Int
        ) {
            val intent = Intent(context, WdeScraperForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, bookTitle)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_CHAPTER_COUNT, chapterCount)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun notifyObstacle(context: Context, reason: String, chapterCount: Int) {
            val intent = Intent(context, WdeScraperForegroundService::class.java).apply {
                action = ACTION_NOTIFY_OBSTACLE
                putExtra(EXTRA_DETAIL, reason)
                putExtra(EXTRA_CHAPTER_COUNT, chapterCount)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun notifyCompleted(
            context: Context,
            bookId: String,
            bookTitle: String,
            chapterCount: Int
        ) {
            val intent = Intent(context, WdeScraperForegroundService::class.java).apply {
                action = ACTION_NOTIFY_COMPLETED
                putExtra(EXTRA_BOOK_ID, bookId)
                putExtra(EXTRA_TITLE, bookTitle)
                putExtra(EXTRA_CHAPTER_COUNT, chapterCount)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, WdeScraperForegroundService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            runCatching { context.startService(intent) }
        }
    }
}

package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.ErrorMemoryManager
import com.example.pipeline.FilePathResolver
import com.example.pipeline.ProcessingPhase
import com.example.service.BookAudioPlaybackService
import com.example.service.WdeScraperForegroundService
import com.example.ui.BookLibraryViewModel
import com.example.ui.LibraryImportFlowState
import com.example.ui.MainViewModel
import com.example.ui.components.AppMainTab
import com.example.ui.components.EpubMetadataEditorDialog
import com.example.ui.components.FloatingBackgroundAudioBanner
import com.example.ui.components.FloatingBottomNavBar
import com.example.ui.components.FloatingWdeStatusBanner
import com.example.ui.components.LibraryReaderGeneralSettingsSheet
import com.example.ui.components.SettingsDialog
import com.example.ui.components.SpacingRepairDialog
import com.example.ui.screens.BookLibraryScreen
import com.example.ui.screens.BookReaderScreen
import com.example.ui.screens.MainScreen
import com.example.ui.screens.ManualEditorScreen
import com.example.ui.screens.ProcessingScreen
import com.example.ui.screens.ReviewScreen
import com.example.ui.screens.StudioScreen
import com.example.ui.screens.WdeBrowserScreen
import com.example.ui.screens.WdeScreen
import com.example.ui.theme.EpubCleanAITheme
import com.example.wde.WdeNavigationEvent
import com.example.wde.WdeScrapePhase
import com.example.wde.WdeScraperEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val ROUTE_HOME = "home"
const val ROUTE_BOOK_LIBRARY = "book_library"
const val ROUTE_BOOK_READER = "book_reader"
const val ROUTE_PROCESSING = "processing"
const val ROUTE_REVIEW = "review"
const val ROUTE_MANUAL_EDITOR = "manual_editor"
const val ROUTE_WDE_BROWSER = "wde_browser"

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // Cài đặt trình bắt lỗi toàn cục ngay từ đầu để lưu stacktrace & hiển thị hộp thoại thay vì văng im lặng
        CrashReportStore.installUncaughtExceptionHandler(applicationContext)
        super.onCreate(savedInstanceState)
        WdeScraperEngine.ensureInitialized(applicationContext)
        handleWdeNavigationIntent(intent)

        // Khởi tạo tài nguyên PDFBox bất đồng bộ trên Dispatchers.IO (không chặn Main Thread lúc mở app)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { PDFBoxResourceLoader.init(applicationContext) }
        }

        // Request highest supported display refresh rate (90Hz/120Hz) for ultra-smooth transitions
        enableHighRefreshRate()

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )

        setContent {
            val viewModel: MainViewModel = viewModel()
            val libraryViewModel: BookLibraryViewModel = viewModel()
            val isDarkMode by viewModel.isDarkMode.collectAsStateWithLifecycle()
            var forceLightSystemBars by remember { mutableStateOf(false) }

            LaunchedEffect(isDarkMode, forceLightSystemBars) {
                val useDarkBars = isDarkMode && !forceLightSystemBars
                enableEdgeToEdge(
                    statusBarStyle = if (useDarkBars) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    },
                    navigationBarStyle = if (useDarkBars) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    }
                )
            }

            EpubCleanAITheme(darkTheme = isDarkMode) {
                EpubCleanNavHost(
                    viewModel = viewModel,
                    libraryViewModel = libraryViewModel,
                    onForceLightBarsChanged = { forceLightSystemBars = it }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWdeNavigationIntent(intent)
    }

    private fun handleWdeNavigationIntent(intent: Intent?) {
        val action = intent?.getStringExtra(WdeScraperForegroundService.EXTRA_WDE_NAV_ACTION) ?: return
        when (action) {
            WdeScraperForegroundService.WDE_NAV_OPEN_BROWSER -> {
                WdeScraperEngine.emitNavigationEvent(WdeNavigationEvent.OpenBrowser)
            }
            WdeScraperForegroundService.WDE_NAV_OPEN_BOOK -> {
                val bookId = intent.getStringExtra(WdeScraperForegroundService.EXTRA_WDE_NAV_BOOK_ID)
                if (!bookId.isNullOrBlank()) {
                    WdeScraperEngine.emitNavigationEvent(WdeNavigationEvent.OpenBook(bookId))
                }
            }
        }
        intent.removeExtra(WdeScraperForegroundService.EXTRA_WDE_NAV_ACTION)
        intent.removeExtra(WdeScraperForegroundService.EXTRA_WDE_NAV_BOOK_ID)
    }

    private fun enableHighRefreshRate() {
        runCatching {
            val activeDisplay: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            }
            val currentMode = activeDisplay?.mode ?: return
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
            if (bestMode != null && bestMode.refreshRate > currentMode.refreshRate) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                }
            }
        }
    }
}

@Composable
private fun EpubCleanNavHost(
    viewModel: MainViewModel,
    libraryViewModel: BookLibraryViewModel,
    onForceLightBarsChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val lifecycleOwner = LocalLifecycleOwner.current

    val recentFiles by viewModel.recentFiles.collectAsStateWithLifecycle()
    val isResumingDraft by viewModel.isResumingDraft.collectAsStateWithLifecycle()
    val autoSaveDraft by viewModel.autoSaveDraft.collectAsStateWithLifecycle()
    val customReplaceRules by viewModel.customReplaceRules.collectAsStateWithLifecycle()
    val errorMemoryAutoApply by viewModel.errorMemoryAutoApply.collectAsStateWithLifecycle()
    val errorMemoryRuleCount by viewModel.errorMemoryRuleCount.collectAsStateWithLifecycle()
    val statusToastMessage by viewModel.statusToastMessage.collectAsStateWithLifecycle()
    val hasAllFilesAccess by viewModel.hasAllFilesAccess.collectAsStateWithLifecycle()
    val snapshot by viewModel.processingSnapshot.collectAsStateWithLifecycle()
    val saveUiState by viewModel.saveUiState.collectAsStateWithLifecycle()
    val homeError by viewModel.homeErrorBanner.collectAsStateWithLifecycle()
    val isDarkMode by viewModel.isDarkMode.collectAsStateWithLifecycle()
    val cleaningOptions by viewModel.cleaningOptions.collectAsStateWithLifecycle()
    val isLoadingMetadata by viewModel.isLoadingMetadata.collectAsStateWithLifecycle()
    val pendingImport by viewModel.pendingImport.collectAsStateWithLifecycle()
    val customSaveFolderLabel by viewModel.customSaveFolderLabel.collectAsStateWithLifecycle()
    val manualEditorState by viewModel.manualEditorState.collectAsStateWithLifecycle()
    val batchCleanState by viewModel.batchCleanState.collectAsStateWithLifecycle()
    val spacingRepairState by viewModel.spacingRepairState.collectAsStateWithLifecycle()

    val libraryBooks by libraryViewModel.books.collectAsStateWithLifecycle()
    val libraryCollections by libraryViewModel.collections.collectAsStateWithLifecycle()
    val isImportingLibraryBook by libraryViewModel.isImporting.collectAsStateWithLifecycle()
    val libraryImportFlowState by libraryViewModel.importFlowState.collectAsStateWithLifecycle()
    val libraryToastMessage by libraryViewModel.statusMessage.collectAsStateWithLifecycle()
    val bookReaderState by libraryViewModel.readerState.collectAsStateWithLifecycle()
    val bookReaderPrefs by libraryViewModel.readerPrefs.collectAsStateWithLifecycle()
    val customFonts by libraryViewModel.customFonts.collectAsStateWithLifecycle()
    val customAmbientTracks by libraryViewModel.customAmbientTracks.collectAsStateWithLifecycle()
    val isImportingAmbient by libraryViewModel.isImportingAmbient.collectAsStateWithLifecycle()
    val audioPlaybackState by libraryViewModel.audioPlaybackState.collectAsStateWithLifecycle()
    val vieNeuModelState by libraryViewModel.vieNeuModelState.collectAsStateWithLifecycle()
    val vieNeuVoices by libraryViewModel.vieNeuVoices.collectAsStateWithLifecycle()
    val vieNeuCloneState by libraryViewModel.vieNeuCloneState.collectAsStateWithLifecycle()
    val wdeState by WdeScraperEngine.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        WdeScraperEngine.ensureInitialized(context)
    }

    LaunchedEffect(Unit) {
        WdeScraperEngine.libraryUpdatedEvents.collect {
            libraryViewModel.refreshLibrary()
        }
    }

    LaunchedEffect(Unit) {
        WdeScraperEngine.navigationEvents.collect { event ->
            when (event) {
                is WdeNavigationEvent.OpenBrowser -> {
                    navController.navigate(ROUTE_WDE_BROWSER) {
                        launchSingleTop = true
                    }
                }
                is WdeNavigationEvent.OpenBook -> {
                    libraryViewModel.openBookById(event.bookId) {
                        navController.navigate(ROUTE_BOOK_READER) {
                            launchSingleTop = true
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(statusToastMessage) {
        val msg = statusToastMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            viewModel.clearStatusToast()
        }
    }

    LaunchedEffect(libraryToastMessage) {
        val msg = libraryToastMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            libraryViewModel.clearStatusMessage()
        }
    }

    LaunchedEffect(audioPlaybackState.playbackNotice) {
        val notice = audioPlaybackState.playbackNotice
        if (!notice.isNullOrBlank()) {
            Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
            com.example.service.AudioPlaybackStateHolder.clearNotice()
        }
    }

    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    LaunchedEffect(currentBackStackEntry?.destination?.route) {
        val route = currentBackStackEntry?.destination?.route
        onForceLightBarsChanged(route == ROUTE_MANUAL_EDITOR || route == ROUTE_BOOK_READER)
    }

    var activeMainTab by rememberSaveable { mutableStateOf(AppMainTab.CLEAN_EPUB) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showLibraryReaderSettingsSheet by remember { mutableStateOf(false) }
    var showReviewMetadataDialog by remember { mutableStateOf(false) }
    var coverPickerForReview by remember { mutableStateOf(false) }
    var pendingCrashReport by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val savedCrash = withContext(Dispatchers.IO) {
            CrashReportStore.readPendingCrashReport(context)
        }
        if (!savedCrash.isNullOrBlank()) {
            pendingCrashReport = savedCrash
        }
    }

    LaunchedEffect(activeMainTab) {
        if (activeMainTab == AppMainTab.BOOK_LIBRARY || activeMainTab == AppMainTab.STUDIO) {
            libraryViewModel.refreshLibrary()
        }
    }

    // Re-check MANAGE_EXTERNAL_STORAGE & newly installed offline TTS voices on ON_RESUME
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshStoragePermission()
                if (libraryViewModel.audioPlaybackState.value.isTtsReady) {
                    BookAudioPlaybackService.refreshDeviceVoices(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Request POST_NOTIFICATIONS on Android 13+ for Foreground Service progress & background audio controls
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { /* Service continues safely regardless of notification permission */ }
    )

    LaunchedEffect(audioPlaybackState.isPlaying) {
        if (audioPlaybackState.isPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val legacyStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
        onResult = { viewModel.refreshStoragePermission() }
    )

    // Zero-permission Android Photo Picker for changing book cover
    val coverPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            if (uri != null) {
                viewModel.onCoverImagePicked(uri, forReviewScreen = coverPickerForReview)
            }
        }
    )

    // System Folder Picker (SAF OpenDocumentTree) for re-selecting output save folder
    val saveFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
        onResult = { treeUri ->
            if (treeUri != null) {
                viewModel.onSaveFolderPicked(treeUri)
            }
        }
    )

    // Upgrade 1.3: SAF Export Error Memory Library (`EpubCleanAI_ErrorLib.json`)
    val exportErrorLibLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
        onResult = { uri ->
            if (uri != null) {
                viewModel.exportErrorMemoryLibrary(uri)
            }
        }
    )

    // Upgrade 1.3: SAF Import & Merge Error Memory Library (`.json`)
    val importErrorLibLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            if (uri != null) {
                viewModel.importErrorMemoryLibrary(uri)
            }
        }
    )

    // Direct offline single/multi-book picker for Book Library (.epub / .pdf)
    val libraryImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = { uris ->
            if (uris.isNotEmpty()) {
                libraryViewModel.onLibraryFilesPicked(uris)
            }
        }
    )

    // Batch multi-book auto-clean picker for Cleanbook (automatically cleans & saves all books)
    val cleanbookBatchLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = { uris ->
            if (uris.isNotEmpty()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val notifGranted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!notifGranted) {
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                viewModel.startBatchAutoClean(uris)
            }
        }
    )

    // Offline font importer (.ttf / .otf) for Book Reader general settings
    val fontImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            if (uri != null) {
                libraryViewModel.importCustomFont(uri)
            }
        }
    )

    // Offline background music importer (.mp3 / .m4a / .wav / .ogg)
    val ambientImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            if (uri != null) {
                libraryViewModel.importCustomAmbientTrack(uri)
            }
        }
    )

    // System file picker for .epub and .pdf -> opens Metadata & Cover Editor before scanning
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            if (uri != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val notifGranted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!notifGranted) {
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                viewModel.onFilePicked(uri)
            }
        }
    )

    // Automatic screen transition when processing completes in foreground or background
    LaunchedEffect(snapshot.phase, libraryImportFlowState) {
        val currentRoute = navController.currentDestination?.route
        if (libraryImportFlowState is LibraryImportFlowState.CleaningInProgress) {
            when (snapshot.phase) {
                ProcessingPhase.COMPLETED -> {
                    val ws = snapshot.workspace
                    if (ws != null) {
                        val totalFixes = snapshot.stats.junkLinksRemoved +
                            snapshot.stats.whitespaceFixes +
                            snapshot.stats.spellingFixes +
                            snapshot.stats.mergedParagraphs +
                            snapshot.stats.headersFootersRemoved +
                            snapshot.stats.footnotesRemoved +
                            snapshot.stats.unicodeSanitized +
                            snapshot.stats.dialoguesFormatted
                        libraryViewModel.onCleaningCompletedForLibrary(ws, totalFixes)
                    }
                }
                ProcessingPhase.ERROR -> {
                    libraryViewModel.onCleaningFailedOrCancelled(
                        snapshot.errorMessage ?: "Quá trình dọn sách gặp lỗi."
                    )
                }
                ProcessingPhase.CANCELLED -> {
                    libraryViewModel.onCleaningFailedOrCancelled(null)
                }
                else -> Unit
            }
        } else if (snapshot.phase == ProcessingPhase.COMPLETED && currentRoute == ROUTE_PROCESSING) {
            navController.navigate(ROUTE_REVIEW) {
                popUpTo(ROUTE_PROCESSING) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = FilePathResolver.buildAllFilesAccessIntent(context)
            runCatching { context.startActivity(intent) }
        } else {
            legacyStorageLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    fun openEpubExternally(absolutePath: String?, uriString: String?) {
        val intent = FilePathResolver.buildOpenEpubIntent(context, absolutePath, uriString)
        if (intent != null) {
            runCatching { context.startActivity(intent) }.onFailure {
                Toast.makeText(
                    context,
                    "Không tìm thấy ứng dụng đọc EPUB trên thiết bị.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val currentRoute = currentBackStackEntry?.destination?.route

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = ROUTE_HOME,
            enterTransition = {
                slideInHorizontally(
                    initialOffsetX = { fullWidth -> (fullWidth * 0.22f).toInt() },
                    animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
                ) + fadeIn(animationSpec = tween(durationMillis = 220))
            },
            exitTransition = {
                slideOutHorizontally(
                    targetOffsetX = { fullWidth -> -(fullWidth * 0.10f).toInt() },
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)
                ) + fadeOut(animationSpec = tween(durationMillis = 180))
            },
            popEnterTransition = {
                slideInHorizontally(
                    initialOffsetX = { fullWidth -> -(fullWidth * 0.14f).toInt() },
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)
                ) + fadeIn(animationSpec = tween(durationMillis = 200))
            },
            popExitTransition = {
                slideOutHorizontally(
                    targetOffsetX = { fullWidth -> (fullWidth * 0.25f).toInt() },
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)
                ) + fadeOut(animationSpec = tween(durationMillis = 180))
            }
        ) {
        composable(ROUTE_HOME) {
            AnimatedContent(
                targetState = activeMainTab,
                transitionSpec = {
                    val movingForward = targetState.ordinal > initialState.ordinal
                    val enter = slideInHorizontally(
                        initialOffsetX = { width ->
                            if (movingForward) (width * 0.08f).toInt() else -(width * 0.08f).toInt()
                        },
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 460f)
                    ) + fadeIn(
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                    ) + scaleIn(
                        initialScale = 0.985f,
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 460f)
                    )
                    val exit = slideOutHorizontally(
                        targetOffsetX = { width ->
                            if (movingForward) -(width * 0.06f).toInt() else (width * 0.06f).toInt()
                        },
                        animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing)
                    ) + fadeOut(
                        animationSpec = tween(durationMillis = 150)
                    ) + scaleOut(
                        targetScale = 0.985f,
                        animationSpec = tween(durationMillis = 170)
                    )
                    enter togetherWith exit
                },
                label = "main_tab_120fps_transition"
            ) { tab ->
                when (tab) {
                    AppMainTab.CLEAN_EPUB -> {
                        MainScreen(
                            recentFiles = recentFiles,
                            isOpeningEditor = isResumingDraft,
                            hasAllFilesAccess = hasAllFilesAccess,
                            cleaningOptions = cleaningOptions,
                            isLoadingMetadata = isLoadingMetadata,
                            batchCleanState = batchCleanState,
                            errorBanner = homeError,
                            onSelectFileClick = {
                                documentPickerLauncher.launch(
                                    arrayOf(
                                        "application/epub+zip",
                                        "application/pdf",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            onBatchCleanClick = {
                                cleanbookBatchLauncher.launch(
                                    arrayOf(
                                        "application/epub+zip",
                                        "application/pdf",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            onCancelBatchClean = { viewModel.cancelBatchAutoClean() },
                            onDismissBatchClean = { viewModel.dismissBatchCleanState() },
                            onRequestStoragePermission = ::requestStorageAccess,
                            onOpenSettingsClick = { showSettingsDialog = true },
                            onUpdateCleaningOptions = { viewModel.updateCleaningOptions(it) },
                            onContinueEditHistoryFile = { entry ->
                                viewModel.continueEditingHistoryItem(entry) {
                                    navController.navigate(ROUTE_MANUAL_EDITOR) {
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onOpenHistoryFile = { entry ->
                                openEpubExternally(entry.filePath, entry.uriString)
                            },
                            onReprocessHistoryFile = { entry ->
                                viewModel.reprocessHistoryItem(entry)
                            },
                            onLearnErrorsFromHistory = { entry ->
                                viewModel.learnErrorsFromHistory(entry)
                            },
                            onDeleteHistoryFile = { id -> viewModel.deleteHistoryItem(id) },
                            onClearAllHistory = { viewModel.clearAllHistory() },
                            onDismissError = { viewModel.clearHomeError() }
                        )
                    }

                    AppMainTab.BOOK_LIBRARY -> {
                        BookLibraryScreen(
                            books = libraryBooks,
                            collections = libraryCollections,
                            isImporting = isImportingLibraryBook,
                            importFlowState = libraryImportFlowState,
                            cleaningProgressPercent = (snapshot.progressFraction * 100f).toInt().coerceIn(0, 100),
                            cleaningStatusMessage = snapshot.statusDetail,
                            onOpenReaderGeneralSettingsClick = { showLibraryReaderSettingsSheet = true },
                            onImportBookClick = {
                                libraryImportLauncher.launch(
                                    arrayOf(
                                        "application/epub+zip",
                                        "application/pdf",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            onConfirmCleanBeforeImport = {
                                val source = libraryViewModel.startCleaningFlowForPickedFile()
                                if (source != null) {
                                    viewModel.startAutoCleanForLibraryImport(source)
                                }
                            },
                            onConfirmDirectImportNoClean = {
                                libraryViewModel.confirmDirectImportWithoutCleaning()
                            },
                            onConfirmBatchClean = {
                                libraryViewModel.startBatchImportIntoLibrary(
                                    cleanBeforeImport = true,
                                    cleaningOptions = cleaningOptions
                                )
                            },
                            onConfirmBatchNoClean = {
                                libraryViewModel.startBatchImportIntoLibrary(
                                    cleanBeforeImport = false,
                                    cleaningOptions = cleaningOptions
                                )
                            },
                            onCancelBatchImport = {
                                libraryViewModel.cancelBatchImport()
                            },
                            onCancelAutoClean = {
                                viewModel.cancelProcessing()
                                libraryViewModel.dismissImportFlow()
                            },
                            onContinueEditCleanedBook = {
                                libraryViewModel.dismissImportFlow()
                                navController.navigate(ROUTE_REVIEW) {
                                    launchSingleTop = true
                                }
                            },
                            onAcceptCleanedBookOk = {
                                libraryViewModel.dismissImportFlow()
                                viewModel.resetProcessingSession()
                            },
                            onDismissImportFlow = {
                                libraryViewModel.dismissImportFlow()
                            },
                            onOpenBook = { book ->
                                libraryViewModel.openBookForReading(book) {
                                    navController.navigate(ROUTE_BOOK_READER) {
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onDeleteBook = { bookId -> libraryViewModel.deleteBook(bookId) },
                            onCreateCollection = { name -> libraryViewModel.createCollection(name) },
                            onSetCollectionBooks = { colId, bookIds ->
                                libraryViewModel.setCollectionBooks(colId, bookIds)
                            },
                            onAddBookToCollection = { colId, bookId ->
                                libraryViewModel.addBookToCollection(colId, bookId)
                            },
                            onDeleteCollection = { colId -> libraryViewModel.deleteCollection(colId) }
                        )
                    }

                    AppMainTab.STUDIO -> {
                        StudioScreen(
                            readerPrefs = bookReaderPrefs,
                            audioPlaybackState = audioPlaybackState,
                            onSelectNarratorVoice = { profile -> libraryViewModel.selectNarratorVoice(profile) },
                            onSelectSystemVoice = { voiceName -> libraryViewModel.selectSystemDeviceVoice(voiceName) },
                            onToggleAdvancedCustom = { enabled -> libraryViewModel.setAdvancedVoiceCustomEnabled(enabled) },
                            onAdvancedPitchChanged = { pitch -> libraryViewModel.setAdvancedCustomPitch(pitch) },
                            onAdvancedRateChanged = { rate -> libraryViewModel.setAdvancedCustomSpeechRate(rate) },
                            onSentencePauseChanged = { pauseMs -> libraryViewModel.setSentencePauseMs(pauseMs) },
                            onResetAdvancedDefaults = { libraryViewModel.resetAdvancedVoiceSettings() },
                            onSelectAmbientSound = { track -> libraryViewModel.selectAmbientSound(track) },
                            customAmbientTracks = customAmbientTracks,
                            isImportingAmbient = isImportingAmbient,
                            onImportCustomAmbientClick = { ambientImportLauncher.launch(arrayOf("audio/*")) },
                            onSelectCustomAmbient = { id -> libraryViewModel.selectCustomAmbientTrack(id) },
                            onDeleteCustomAmbient = { id -> libraryViewModel.deleteCustomAmbientTrack(id) },
                            onChangeAmbientVolume = { vol -> libraryViewModel.setAmbientVolume(vol) },
                            onToggleAutoPlayAmbient = { enabled ->
                                libraryViewModel.setAutoPlayAmbientWithAudio(enabled)
                            },
                            vieNeuModelState = vieNeuModelState,
                            vieNeuVoices = vieNeuVoices,
                            vieNeuCloneState = vieNeuCloneState,
                            onSelectTtsEngine = { engine -> libraryViewModel.selectTtsEngineType(engine) },
                            onSelectVieNeuVoice = { name -> libraryViewModel.selectVieNeuVoice(name) },
                            onDeleteCustomVieNeuVoice = { name -> libraryViewModel.deleteCustomVieNeuVoice(name) },
                            onSelectVieNeuSteps = { steps -> libraryViewModel.selectVieNeuSteps(steps) },
                            onSelectVieNeuCfg = { cfg -> libraryViewModel.selectVieNeuCfg(cfg) },
                            onToggleVieNeuClarityBoost = { enabled -> libraryViewModel.setVieNeuClarityBoost(enabled) },
                            onDownloadVieNeuModels = { libraryViewModel.downloadVieNeuModels() },
                            onCancelVieNeuDownload = { libraryViewModel.cancelVieNeuDownload() },
                            onDeleteVieNeuModels = { libraryViewModel.deleteVieNeuModels() },
                            onImportVieNeuCloneAudio = { uri -> libraryViewModel.onImportVieNeuCloneAudio(uri) },
                            onUpdateVieNeuCloneVoiceName = { name -> libraryViewModel.onUpdateVieNeuCloneVoiceName(name) },
                            onCreateClonedVieNeuVoice = { libraryViewModel.createClonedVieNeuVoice() },
                            onSaveClonedVieNeuVoice = { libraryViewModel.saveClonedVieNeuVoice() }
                        )
                    }

                    AppMainTab.WDE -> {
                        WdeScreen(
                            wdeState = wdeState,
                            onOpenBrowserClick = {
                                navController.navigate(ROUTE_WDE_BROWSER) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenUrlInBrowser = { rawUrl ->
                                WdeScraperEngine.loadUrlOrSearch(context, rawUrl)
                                navController.navigate(ROUTE_WDE_BROWSER) {
                                    launchSingleTop = true
                                }
                            },
                            onStopAndSaveClick = {
                                WdeScraperEngine.stopAndBuildEpub(context)
                            },
                            onOpenScrapedBook = { bookId ->
                                libraryViewModel.openBookById(bookId) {
                                    navController.navigate(ROUTE_BOOK_READER) {
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onDismissCompleted = {
                                WdeScraperEngine.dismissBannerOrCompleted()
                            }
                        )
                    }
                }
            }
        }

        composable(ROUTE_WDE_BROWSER) {
            WdeBrowserScreen(
                wdeState = wdeState,
                onCloseBrowser = {
                    navController.popBackStack()
                },
                onMinimizeToBackground = {
                    navController.popBackStack()
                },
                onOpenCompletedBook = { bookId ->
                    libraryViewModel.openBookById(bookId) {
                        navController.navigate(ROUTE_BOOK_READER) {
                            launchSingleTop = true
                        }
                    }
                }
            )
        }

        composable(ROUTE_BOOK_READER) {
            BookReaderScreen(
                readerState = bookReaderState,
                readerPrefs = bookReaderPrefs,
                customFonts = customFonts,
                audioPlaybackState = audioPlaybackState,
                onBackClick = { chapIdx, paraIdx ->
                    libraryViewModel.saveReadingProgress(chapIdx, paraIdx)
                    navController.popBackStack()
                },
                onSelectChapter = { chapIdx, startPara, continueAudio ->
                    libraryViewModel.selectChapter(chapIdx, startPara, continueAudio)
                },
                onConsumeAutoContinueAudio = { libraryViewModel.consumeAutoContinueAudioFlag() },
                onSaveProgress = { chapIdx, paraIdx ->
                    libraryViewModel.saveReadingProgress(chapIdx, paraIdx)
                },
                onSelectFont = { fontId -> libraryViewModel.selectReaderFont(fontId) },
                onSetFontSize = { size -> libraryViewModel.setReaderFontSize(size) },
                onAdjustFontSize = { delta -> libraryViewModel.adjustReaderFontSize(delta) },
                onSelectPaperTheme = { theme -> libraryViewModel.selectReaderPaperTheme(theme) },
                onSelectScrollDirection = { dir -> libraryViewModel.selectScrollDirection(dir) },
                onSelectHorizontalPageEffect = { effect -> libraryViewModel.selectHorizontalPageEffect(effect) },
                onAdjustPageMargin = { delta -> libraryViewModel.adjustPageMargin(delta) },
                onAdjustLineHeight = { delta -> libraryViewModel.adjustLineHeightMultiplier(delta) },
                onAdjustLetterSpacing = { delta -> libraryViewModel.adjustLetterSpacing(delta) },
                onCycleSpeechRate = { libraryViewModel.cycleSpeechRate() },
                onCycleVoiceProfile = { libraryViewModel.cycleVoiceProfile() },
                onSelectNarratorVoice = { profile -> libraryViewModel.selectNarratorVoice(profile) },
                onSelectSystemVoice = { voiceName -> libraryViewModel.selectSystemDeviceVoice(voiceName) },
                onToggleAdvancedCustom = { enabled -> libraryViewModel.setAdvancedVoiceCustomEnabled(enabled) },
                onAdvancedPitchChanged = { pitch -> libraryViewModel.setAdvancedCustomPitch(pitch) },
                onAdvancedRateChanged = { rate -> libraryViewModel.setAdvancedCustomSpeechRate(rate) },
                onSentencePauseChanged = { pauseMs -> libraryViewModel.setSentencePauseMs(pauseMs) },
                onResetAdvancedDefaults = { libraryViewModel.resetAdvancedVoiceSettings() },
                onToggleCharacterVoicesEnabled = { enabled -> libraryViewModel.setCharacterVoicesEnabled(enabled) },
                onScanCharacters = { libraryViewModel.scanCharactersForCurrentBook() },
                onToggleCharacterPickerExpanded = { libraryViewModel.toggleCharacterVoicePicker() },
                onConfirmCharacterAssignments = { map ->
                    libraryViewModel.confirmCharacterVoiceAssignments(map)
                },
                onHideCharacterPicker = { libraryViewModel.hideCharacterVoicePicker() },
                onSelectAmbientSound = { track -> libraryViewModel.selectAmbientSound(track) },
                onChangeAmbientVolume = { vol -> libraryViewModel.setAmbientVolume(vol) },
                customAmbientTracks = customAmbientTracks,
                onImportCustomAmbientClick = { ambientImportLauncher.launch(arrayOf("audio/*")) },
                onSelectCustomAmbient = { id -> libraryViewModel.selectCustomAmbientTrack(id) },
                onDeleteCustomAmbient = { id -> libraryViewModel.deleteCustomAmbientTrack(id) },
                vieNeuModelState = vieNeuModelState,
                vieNeuVoices = vieNeuVoices,
                vieNeuCloneState = vieNeuCloneState,
                onSelectTtsEngine = { engine -> libraryViewModel.selectTtsEngineType(engine) },
                onSelectVieNeuVoice = { name -> libraryViewModel.selectVieNeuVoice(name) },
                onDeleteCustomVieNeuVoice = { name -> libraryViewModel.deleteCustomVieNeuVoice(name) },
                onSelectVieNeuSteps = { steps -> libraryViewModel.selectVieNeuSteps(steps) },
                onSelectVieNeuCfg = { cfg -> libraryViewModel.selectVieNeuCfg(cfg) },
                onToggleVieNeuClarityBoost = { enabled -> libraryViewModel.setVieNeuClarityBoost(enabled) },
                onDownloadVieNeuModels = { libraryViewModel.downloadVieNeuModels() },
                onCancelVieNeuDownload = { libraryViewModel.cancelVieNeuDownload() },
                onDeleteVieNeuModels = { libraryViewModel.deleteVieNeuModels() },
                onImportVieNeuCloneAudio = { uri -> libraryViewModel.onImportVieNeuCloneAudio(uri) },
                onUpdateVieNeuCloneVoiceName = { name -> libraryViewModel.onUpdateVieNeuCloneVoiceName(name) },
                onCreateClonedVieNeuVoice = { libraryViewModel.createClonedVieNeuVoice() },
                onSaveClonedVieNeuVoice = { libraryViewModel.saveClonedVieNeuVoice() }
            )
        }

        composable(ROUTE_PROCESSING) {
            ProcessingScreen(
                snapshot = snapshot,
                onCancelClick = {
                    viewModel.cancelProcessing()
                },
                onRetryClick = {
                    viewModel.retryProcessing()
                },
                onBackHomeClick = {
                    viewModel.resetProcessingSession()
                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                }
            )
        }

        composable(ROUTE_REVIEW) {
            ReviewScreen(
                snapshot = snapshot,
                saveUiState = saveUiState,
                customSaveFolderLabel = customSaveFolderLabel,
                onToggleRegenerateToc = { enabled -> viewModel.setRegenerateToc(enabled) },
                onToggleDiff = { diffId -> viewModel.toggleDiffAccepted(diffId) },
                onSetAllDiffs = { accepted -> viewModel.setAllDiffsAccepted(accepted) },
                onEditMetadataClick = { showReviewMetadataDialog = true },
                onPickSaveFolderClick = { saveFolderPickerLauncher.launch(null) },
                onSaveWithMode = { mode -> viewModel.saveProcessedBook(mode) },
                onContinueEdit = { mode ->
                    viewModel.openManualEditor(mode)
                    navController.navigate(ROUTE_MANUAL_EDITOR) {
                        launchSingleTop = true
                    }
                },
                onOpenSavedFile = { absPath, uriStr -> openEpubExternally(absPath, uriStr) },
                onFinishToHome = {
                    viewModel.resetProcessingSession()
                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                },
                onDismissSaveError = { viewModel.dismissSaveState() }
            )
        }

        composable(ROUTE_MANUAL_EDITOR) {
            ManualEditorScreen(
                editorState = manualEditorState,
                snapshot = snapshot,
                saveUiState = saveUiState,
                customSaveFolderLabel = customSaveFolderLabel,
                autoSaveDraft = autoSaveDraft,
                customReplaceRules = customReplaceRules,
                onSelectChapter = { chapIdx, paraIdx ->
                    viewModel.selectManualChapter(chapIdx, paraIdx)
                },
                onActiveParagraphChanged = { paraIdx ->
                    viewModel.setActiveParagraphIndex(paraIdx)
                },
                onToggleEditMode = { viewModel.toggleManualEditMode() },
                onToggleCompareMode = { viewModel.toggleManualCompareMode() },
                onAdjustFontSize = { delta -> viewModel.adjustManualFontSize(delta) },
                onSelectReadingMode = { mode -> viewModel.setManualReadingMode(mode) },
                onUpdateParagraph = { chapIdx, paraIdx, text ->
                    viewModel.updateManualParagraph(chapIdx, paraIdx, text)
                },
                onUndoEdit = { viewModel.undoManualEdit() },
                onSetSkipUndoConfirm = { skip -> viewModel.setSkipUndoConfirm(skip) },
                onAddManualToc = { chapIdx, paraIdx, title ->
                    viewModel.addManualTocBookmark(chapIdx, paraIdx, title)
                },
                onAddNewChapter = { title -> viewModel.addNewChapterInManualEditor(title) },
                onRenameTocItem = { id, newTitle -> viewModel.renameTocItem(id, newTitle) },
                onDeleteTocItem = { id -> viewModel.deleteTocItem(id) },
                onSplitChapterAtActiveParagraph = { viewModel.splitCurrentChapterAtActiveParagraph() },
                onMergeChapterWithNext = { sourceIdx -> viewModel.mergeChapterWithNext(sourceIdx) },
                onSearchQueryChange = { q -> viewModel.updateManualSearchQuery(q) },
                onReplaceQueryChange = { r -> viewModel.updateManualReplaceQuery(r) },
                onNavigateSearchMatch = { step -> viewModel.navigateSearchMatch(step) },
                onReplaceCurrentMatch = { viewModel.replaceCurrentSearchMatch() },
                onReplaceAllMatches = { viewModel.replaceAllSearchMatches() },
                onSaveDraftClick = { viewModel.saveCurrentManualDraft(showFeedback = true) },
                onAutoSaveDraft = { viewModel.saveCurrentManualDraft(showFeedback = false) },
                onAddCustomReplaceRule = { find, repl -> viewModel.addCustomReplaceRule(find, repl) },
                onDeleteCustomReplaceRule = { id -> viewModel.deleteCustomReplaceRule(id) },
                onApplyAllCustomReplaceRules = { viewModel.applyAllCustomReplaceRulesToBook() },
                onClearFeedback = { viewModel.clearManualFeedbackMessage() },
                onPickSaveFolderClick = { saveFolderPickerLauncher.launch(null) },
                onSaveWithMode = { mode -> viewModel.saveFromManualEditor(mode) },
                onOpenSavedFile = { absPath, uriStr -> openEpubExternally(absPath, uriStr) },
                onBackToReview = { navController.popBackStack() },
                onSaveDraftAndExitToHome = {
                    viewModel.saveCurrentManualDraft(showFeedback = false) {
                        viewModel.resetProcessingSession()
                        navController.popBackStack(ROUTE_HOME, inclusive = false)
                    }
                },
                onFinishToHome = {
                    viewModel.resetProcessingSession()
                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                },
                onDismissSaveError = { viewModel.dismissSaveState() },
                spacingRepairState = spacingRepairState,
                onOpenSpacingRepair = { viewModel.openSpacingRepairDialog(initialTab = 0) },
                onSelectSpacingScope = { scope -> viewModel.setSpacingRepairScope(scope) },
                onRunSpacingRepairScan = { scope -> viewModel.runSpacingRepairScan(scope) },
                onToggleSpacingChangeAccepted = { id -> viewModel.toggleSpacingChangeAccepted(id) },
                onSetAllSpacingChangesAccepted = { acc -> viewModel.setAllSpacingChangesAccepted(acc) },
                onApplyAcceptedSpacingChanges = { viewModel.applyAcceptedSpacingChanges() },
                onRunSpacingSelfTests = { viewModel.runSpacingSelfTests() },
                onDismissSpacingRepair = { viewModel.dismissSpacingRepairDialog() }
            )
        }
        }

        // Invisible 1dp WebView host keeping Chromium JS & timers alive while WDE scrapes in background
        if (wdeState.phase == WdeScrapePhase.RUNNING && currentRoute != ROUTE_WDE_BROWSER) {
            var hiddenHost by remember { mutableStateOf<FrameLayout?>(null) }
            DisposableEffect(Unit) {
                onDispose {
                    hiddenHost?.let { WdeScraperEngine.detachWebViewIfHostedBy(it) }
                }
            }
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).also { frame ->
                        hiddenHost = frame
                        WdeScraperEngine.attachWebView(ctx, frame)
                    }
                },
                update = { frame ->
                    hiddenHost = frame
                    WdeScraperEngine.attachWebView(frame.context, frame)
                },
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0f)
            )
        }

        // Persistent floating WDE banner when running in background, paused on obstacle, or newly completed
        val showWdeFloatingBanner = currentRoute != ROUTE_WDE_BROWSER && (
            (wdeState.phase == WdeScrapePhase.RUNNING && wdeState.isRunningInBackground) ||
                wdeState.phase == WdeScrapePhase.BUILDING_EPUB ||
                wdeState.phase == WdeScrapePhase.PAUSED_OBSTACLE ||
                (wdeState.phase == WdeScrapePhase.COMPLETED && !wdeState.completedBookId.isNullOrBlank())
            )
        val hasAudioBannerVisible = audioPlaybackState.hasActiveSession && currentRoute != ROUTE_BOOK_READER
        AnimatedVisibility(
            visible = showWdeFloatingBanner,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .widthIn(max = 560.dp)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = when {
                        currentRoute == ROUTE_HOME && hasAudioBannerVisible -> 150.dp
                        currentRoute == ROUTE_HOME -> 82.dp
                        hasAudioBannerVisible -> 78.dp
                        else -> 12.dp
                    }
                )
        ) {
            FloatingWdeStatusBanner(
                wdeState = wdeState,
                onOpenBrowser = {
                    navController.navigate(ROUTE_WDE_BROWSER) {
                        launchSingleTop = true
                    }
                },
                onOpenCompletedBook = { bookId ->
                    WdeScraperEngine.dismissBannerOrCompleted()
                    libraryViewModel.openBookById(bookId) {
                        navController.navigate(ROUTE_BOOK_READER) {
                            launchSingleTop = true
                        }
                    }
                },
                onDismiss = {
                    WdeScraperEngine.dismissBannerOrCompleted()
                }
            )
        }

        // Persistent floating Now Playing pill when background audio is active outside BookReaderScreen
        AnimatedVisibility(
            visible = audioPlaybackState.hasActiveSession && currentRoute != ROUTE_BOOK_READER && currentRoute != ROUTE_WDE_BROWSER,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .widthIn(max = 560.dp)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = if (currentRoute == ROUTE_HOME) 82.dp else 10.dp
                )
        ) {
            FloatingBackgroundAudioBanner(
                playbackState = audioPlaybackState,
                onOpenBookClick = {
                    libraryViewModel.openCurrentlyPlayingBook {
                        navController.navigate(ROUTE_BOOK_READER) {
                            launchSingleTop = true
                        }
                    }
                },
                onTogglePlayPause = {
                    BookAudioPlaybackService.togglePlayPause(context)
                },
                onStopClick = {
                    BookAudioPlaybackService.stop(context)
                }
            )
        }

        // Frosted-Glass Floating Bottom Navigation Pill (4 Tabs: Cleanbook | Thư viện | Studio | WDE)
        AnimatedVisibility(
            visible = currentRoute == ROUTE_HOME,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            FloatingBottomNavBar(
                selectedTab = activeMainTab,
                onSelectTab = { selected -> activeMainTab = selected }
            )
        }
    }

    // Ultra-Compact Floating Settings Dialog (Light/Dark + Auto-Save + Error Memory + Embedded Custom Replace Table + App Info)
    SettingsDialog(
        visible = showSettingsDialog,
        isDarkMode = isDarkMode,
        autoSaveDraft = autoSaveDraft,
        customReplaceRules = customReplaceRules,
        errorMemoryAutoApply = errorMemoryAutoApply,
        errorMemoryRuleCount = errorMemoryRuleCount,
        onToggleDarkMode = { enabled -> viewModel.setDarkMode(enabled) },
        onToggleAutoSaveDraft = { enabled -> viewModel.setAutoSaveDraft(enabled) },
        onAddCustomReplaceRule = { find, repl -> viewModel.addCustomReplaceRule(find, repl) },
        onDeleteCustomReplaceRule = { id -> viewModel.deleteCustomReplaceRule(id) },
        onToggleErrorMemoryAutoApply = { enabled -> viewModel.setErrorMemoryAutoApply(enabled) },
        onExportErrorMemoryClick = {
            exportErrorLibLauncher.launch(ErrorMemoryManager.DEFAULT_EXPORT_FILENAME)
        },
        onImportErrorMemoryClick = {
            importErrorLibLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        },
        onOpenSpacingSelfTests = {
            viewModel.openSpacingRepairDialog(initialTab = 1)
        },
        onDismiss = { showSettingsDialog = false }
    )

    // Standalone Spacing Self-Test viewer when opened outside ManualEditorScreen (e.g., from Settings)
    if (currentRoute != ROUTE_MANUAL_EDITOR) {
        SpacingRepairDialog(
            state = spacingRepairState,
            canScanBook = manualEditorState.chapters.isNotEmpty(),
            initialTab = spacingRepairState.initialTab,
            onSelectScope = { scope -> viewModel.setSpacingRepairScope(scope) },
            onRunScan = { scope -> viewModel.runSpacingRepairScan(scope) },
            onToggleChangeAccepted = { id -> viewModel.toggleSpacingChangeAccepted(id) },
            onSetAllAccepted = { acc -> viewModel.setAllSpacingChangesAccepted(acc) },
            onApplyAccepted = { viewModel.applyAcceptedSpacingChanges() },
            onRunSelfTests = { viewModel.runSpacingSelfTests() },
            onDismiss = { viewModel.dismissSpacingRepairDialog() }
        )
    }

    // Library General Reading & Audio Settings Sheet (2 side-by-side iOS pills)
    if (showLibraryReaderSettingsSheet) {
        LibraryReaderGeneralSettingsSheet(
            readerPrefs = bookReaderPrefs,
            customFonts = customFonts,
            onSelectFont = { fontId -> libraryViewModel.selectReaderFont(fontId) },
            onImportFontClick = {
                fontImportLauncher.launch(
                    arrayOf(
                        "font/ttf",
                        "font/otf",
                        "application/x-font-ttf",
                        "application/x-font-otf",
                        "application/octet-stream",
                        "*/*"
                    )
                )
            },
            onDeleteCustomFont = { fontId -> libraryViewModel.deleteCustomFont(fontId) },
            onSelectScrollDirection = { dir -> libraryViewModel.selectScrollDirection(dir) },
            onSelectHorizontalPageEffect = { effect -> libraryViewModel.selectHorizontalPageEffect(effect) },
            onSetFontSize = { size -> libraryViewModel.setReaderFontSize(size) },
            onAdjustFontSize = { delta -> libraryViewModel.adjustReaderFontSize(delta) },
            onAdjustPageMargin = { delta -> libraryViewModel.adjustPageMargin(delta) },
            onAdjustLineHeight = { delta -> libraryViewModel.adjustLineHeightMultiplier(delta) },
            onSelectNarratorVoice = { profile -> libraryViewModel.selectNarratorVoice(profile) },
            customAmbientTracks = customAmbientTracks,
            onImportCustomAmbientClick = { ambientImportLauncher.launch(arrayOf("audio/*")) },
            onSelectCustomAmbient = { id -> libraryViewModel.selectCustomAmbientTrack(id) },
            onDeleteCustomAmbient = { id -> libraryViewModel.deleteCustomAmbientTrack(id) },
            onSelectAmbientSound = { track -> libraryViewModel.selectAmbientSound(track) },
            onToggleAutoPlayAmbient = { enabled -> libraryViewModel.setAutoPlayAmbientWithAudio(enabled) },
            onDismiss = { showLibraryReaderSettingsSheet = false }
        )
    }

    // Floating iOS Metadata & Cover Editor Dialog immediately on file import
    val currentPending = pendingImport
    if (currentPending != null) {
        EpubMetadataEditorDialog(
            metadata = currentPending.metadata,
            fileDisplayName = currentPending.source.displayName,
            confirmButtonLabel = "Bắt đầu xử lý",
            onPickCoverClick = {
                coverPickerForReview = false
                coverPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onConfirm = { edited ->
                val started = viewModel.confirmImportAndStartProcessing(edited)
                if (started) {
                    navController.navigate(ROUTE_PROCESSING) {
                        launchSingleTop = true
                    }
                }
            },
            onDismiss = { viewModel.dismissPendingImport() }
        )
    }

    // Optional Metadata & Cover Editor from Review screen before saving
    val reviewMeta = snapshot.metadata
    val reviewSource = snapshot.sourceFile
    if (showReviewMetadataDialog && reviewMeta != null && reviewSource != null) {
        EpubMetadataEditorDialog(
            metadata = reviewMeta,
            fileDisplayName = reviewSource.displayName,
            confirmButtonLabel = "Áp dụng thông tin",
            onPickCoverClick = {
                coverPickerForReview = true
                coverPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onConfirm = { edited ->
                viewModel.updateReviewMetadata(edited)
                showReviewMetadataDialog = false
            },
            onDismiss = { showReviewMetadataDialog = false }
        )
    }

    // Hộp thoại hiển thị chi tiết stacktrace nếu lần mở trước gặp lỗi chưa bắt được
    val crashLogText = pendingCrashReport
    if (!crashLogText.isNullOrBlank()) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                CrashReportStore.clearCrashReport(context)
                pendingCrashReport = null
            },
            title = {
                androidx.compose.material3.Text(
                    text = "Chi tiết lỗi từ lần chạy trước",
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
            },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .padding(vertical = 4.dp)
                            .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    ) {
                        androidx.compose.material3.Text(
                            text = crashLogText,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as? android.content.ClipboardManager
                        cm?.setPrimaryClip(
                            android.content.ClipData.newPlainText("Cleanbook Crash Log", crashLogText)
                        )
                        Toast.makeText(context, "Đã sao chép nhật ký lỗi.", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    androidx.compose.material3.Text("Sao chép log")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        CrashReportStore.clearCrashReport(context)
                        pendingCrashReport = null
                    }
                ) {
                    androidx.compose.material3.Text("Đóng & xóa log")
                }
            }
        )
    }
}

package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AmbientSoundTrack
import com.example.audio.DetectedCharacter
import com.example.audio.vieneu.VieNeuAudioDecoder
import com.example.audio.vieneu.VieNeuModelDownloadState
import com.example.audio.vieneu.VieNeuNanoModelManager
import com.example.audio.vieneu.VieNeuVoiceCloner
import com.example.audio.vieneu.VieNeuVoiceMeta
import com.example.audio.vieneu.VieNeuVoiceRepository
import com.example.data.BookCollection
import com.example.data.CustomAmbientTrack
import com.example.data.CustomImportedFont
import com.example.data.HorizontalPageEffect
import com.example.data.LibraryBook
import com.example.data.LibraryChapterMeta
import com.example.data.LibraryManager
import com.example.data.ReaderPaperTheme
import com.example.data.ReaderPreferences
import com.example.data.ReaderScrollDirection
import com.example.data.ReaderVoiceProfile
import com.example.data.TtsEngineType
import com.example.pipeline.CleaningOptions
import com.example.pipeline.EpubCleanPipeline
import com.example.pipeline.EpubMetadataEditor
import com.example.pipeline.FilePathResolver
import com.example.pipeline.PreparedWorkspace
import com.example.pipeline.ProcessingPhase
import com.example.pipeline.SourceFileInfo
import com.example.service.AudioPlaybackStateHolder
import com.example.service.BookAudioPlaybackService
import com.example.service.BookAudioPlaybackState
import com.example.ui.theme.ReaderFontRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

data class ActiveBookReaderState(
    val book: LibraryBook? = null,
    val toc: List<LibraryChapterMeta> = emptyList(),
    val currentChapterIndex: Int = 0,
    val currentChapterTitle: String = "",
    val paragraphs: List<String> = emptyList(),
    val targetParagraphIndex: Int = 0,
    val chapterLoadNonce: Long = 0L,
    val isLoadingChapter: Boolean = false,
    val autoContinueAudioOnChapterReady: Boolean = false,
    val isScanningCharacters: Boolean = false,
    val scannedCharacters: List<DetectedCharacter> = emptyList(),
    val showCharacterVoicePicker: Boolean = false,
    val characterVoiceAssignments: Map<String, ReaderVoiceProfile> = emptyMap()
)

data class VieNeuCloneUiState(
    val importedUri: Uri? = null,
    val importedFileName: String? = null,
    val customVoiceName: String = "",
    val isCloning: Boolean = false,
    val cloneProgress: Float = 0f,
    val cloneStatusText: String? = null,
    val draftReady: Boolean = false,
    val draftDurationSec: Float = 0f,
    val errorMessage: String? = null
)

sealed interface LibraryImportFlowState {
    data object Idle : LibraryImportFlowState
    data class AskCleanConfirmation(val uri: Uri, val source: SourceFileInfo) : LibraryImportFlowState
    data class AskBatchCleanConfirmation(val items: List<Pair<Uri, SourceFileInfo>>) : LibraryImportFlowState
    data class ImportingDirect(val fileName: String) : LibraryImportFlowState
    data class CleaningInProgress(val source: SourceFileInfo) : LibraryImportFlowState
    data class FinalizingCleanImport(val bookTitle: String) : LibraryImportFlowState
    data class CleanCompleted(val book: LibraryBook, val totalFixes: Int) : LibraryImportFlowState
    data class BatchProcessing(
        val currentIndex: Int,
        val totalCount: Int,
        val currentBookName: String,
        val currentBookProgress: Float,
        val statusDetail: String,
        val isCleaning: Boolean,
        val successCount: Int,
        val failedCount: Int
    ) : LibraryImportFlowState
    data class BatchCompleted(
        val totalCount: Int,
        val successCount: Int,
        val failedCount: Int,
        val totalFixes: Int,
        val wasCleaned: Boolean,
        val wasCancelled: Boolean
    ) : LibraryImportFlowState
    data class Error(val message: String) : LibraryImportFlowState
}

class BookLibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val libraryManager = LibraryManager(application.applicationContext)

    private val _books = MutableStateFlow<List<LibraryBook>>(emptyList())
    val books: StateFlow<List<LibraryBook>> = _books.asStateFlow()

    private val _collections = MutableStateFlow<List<BookCollection>>(emptyList())
    val collections: StateFlow<List<BookCollection>> = _collections.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _importFlowState = MutableStateFlow<LibraryImportFlowState>(LibraryImportFlowState.Idle)
    val importFlowState: StateFlow<LibraryImportFlowState> = _importFlowState.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _readerPrefs = MutableStateFlow(libraryManager.getReaderPreferences())
    val readerPrefs: StateFlow<ReaderPreferences> = _readerPrefs.asStateFlow()

    private val _customFonts = MutableStateFlow<List<CustomImportedFont>>(emptyList())
    val customFonts: StateFlow<List<CustomImportedFont>> = _customFonts.asStateFlow()

    private val _customAmbientTracks = MutableStateFlow<List<CustomAmbientTrack>>(emptyList())
    val customAmbientTracks: StateFlow<List<CustomAmbientTrack>> = _customAmbientTracks.asStateFlow()

    private val _isImportingAmbient = MutableStateFlow(false)
    val isImportingAmbient: StateFlow<Boolean> = _isImportingAmbient.asStateFlow()

    private val _readerState = MutableStateFlow(ActiveBookReaderState())
    val readerState: StateFlow<ActiveBookReaderState> = _readerState.asStateFlow()

    val audioPlaybackState: StateFlow<BookAudioPlaybackState> = AudioPlaybackStateHolder.state

    val vieNeuModelState: StateFlow<VieNeuModelDownloadState> = VieNeuNanoModelManager.state

    private val _vieNeuVoices = MutableStateFlow<List<VieNeuVoiceMeta>>(emptyList())
    val vieNeuVoices: StateFlow<List<VieNeuVoiceMeta>> = _vieNeuVoices.asStateFlow()

    private val _vieNeuCloneState = MutableStateFlow(VieNeuCloneUiState())
    val vieNeuCloneState: StateFlow<VieNeuCloneUiState> = _vieNeuCloneState.asStateFlow()

    private var batchImportJob: Job? = null
    private var voiceCloneJob: Job? = null

    init {
        refreshLibrary()
        refreshVieNeuAssetsAndStatus()
    }

    fun refreshVieNeuAssetsAndStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val app = getApplication<Application>()
                VieNeuNanoModelManager.refreshStatus(app)
                val catalog = VieNeuVoiceRepository.loadVoiceCatalog(app)
                _vieNeuVoices.value = catalog
            }
        }
    }

    fun refreshLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                libraryManager.ensureSampleBookSeeded()
                val (loadedBooks, loadedCollections) = libraryManager.loadLibraryIndex()
                val loadedFonts = libraryManager.loadCustomImportedFonts()
                val loadedCustomAmbient = libraryManager.loadCustomAmbientTracks()
                _books.value = loadedBooks
                _collections.value = loadedCollections
                _customFonts.value = loadedFonts
                _customAmbientTracks.value = loadedCustomAmbient
            } catch (t: Throwable) {
                android.util.Log.e("BookLibraryViewModel", "refreshLibrary failed safely", t)
            }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    // -------------------------------------------------------------------------
    // Import Flow: Pick File -> Ask Clean (Có / Không) -> Auto-Clean -> Sửa tiếp / OK
    // -------------------------------------------------------------------------

    fun onLibraryFilePicked(uri: Uri) {
        if (_isImporting.value) return
        val inspected = FilePathResolver.inspectSourceFile(getApplication(), uri)
        if (inspected == null) {
            _statusMessage.value = "Chỉ hỗ trợ nhập tệp .epub hoặc .pdf vào Thư viện sách."
            return
        }
        _importFlowState.value = LibraryImportFlowState.AskCleanConfirmation(
            uri = uri,
            source = inspected
        )
    }

    /**
     * Multi-book entry point from Book Library (`OpenMultipleDocuments`):
     * - 1 book -> preserves single-book workflow (Ask Clean -> Sửa tiếp / OK)
     * - 2+ books -> opens batch confirmation (Có, dọn tự động | Không, nhập trực tiếp)
     */
    fun onLibraryFilesPicked(uris: List<Uri>) {
        if (_isImporting.value || uris.isEmpty()) return
        val valid = uris.mapNotNull { uri ->
            FilePathResolver.inspectSourceFile(getApplication(), uri)?.let { source ->
                uri to source
            }
        }
        if (valid.isEmpty()) {
            _statusMessage.value = "Chỉ hỗ trợ nhập tệp .epub hoặc .pdf vào Thư viện sách."
            return
        }
        if (valid.size == 1) {
            _importFlowState.value = LibraryImportFlowState.AskCleanConfirmation(
                uri = valid.first().first,
                source = valid.first().second
            )
        } else {
            _importFlowState.value = LibraryImportFlowState.AskBatchCleanConfirmation(valid)
        }
    }

    fun startBatchImportIntoLibrary(
        cleanBeforeImport: Boolean,
        cleaningOptions: CleaningOptions
    ) {
        val current = _importFlowState.value as? LibraryImportFlowState.AskBatchCleanConfirmation ?: return
        val items = current.items
        val total = items.size
        _isImporting.value = true

        batchImportJob?.cancel()
        batchImportJob = viewModelScope.launch {
            var successCount = 0
            var failedCount = 0
            var totalFixesAccum = 0
            var cancelled = false
            val appCtx = getApplication<Application>()

            try {
                for ((idx, pair) in items.withIndex()) {
                    coroutineContext.ensureActive()
                    val (uri, source) = pair
                    _importFlowState.value = LibraryImportFlowState.BatchProcessing(
                        currentIndex = idx,
                        totalCount = total,
                        currentBookName = source.displayName,
                        currentBookProgress = 0.05f,
                        statusDetail = if (cleanBeforeImport) {
                            "Đang dọn sách ${idx + 1}/$total…"
                        } else {
                            "Đang nhập sách ${idx + 1}/$total…"
                        },
                        isCleaning = cleanBeforeImport,
                        successCount = successCount,
                        failedCount = failedCount
                    )

                    if (!cleanBeforeImport) {
                        val res = libraryManager.importBookFromUri(appCtx, uri)
                        if (res.isSuccess) {
                            successCount++
                            val (loadedBooks, loadedCollections) = withContext(Dispatchers.IO) {
                                libraryManager.loadLibraryIndex()
                            }
                            _books.value = loadedBooks
                            _collections.value = loadedCollections
                        } else {
                            failedCount++
                        }
                    } else {
                        var sessionDirToClean: File? = null
                        try {
                            val pipeline = EpubCleanPipeline(appCtx)
                            val meta = withContext(Dispatchers.IO) {
                                runCatching {
                                    EpubMetadataEditor.readMetadataFromSource(appCtx, source)
                                }.getOrNull()
                            }
                            coroutineContext.ensureActive()

                            val snap = pipeline.run(
                                source = source,
                                metadata = meta,
                                options = cleaningOptions,
                                onUpdate = { update ->
                                    _importFlowState.value = LibraryImportFlowState.BatchProcessing(
                                        currentIndex = idx,
                                        totalCount = total,
                                        currentBookName = source.displayName,
                                        currentBookProgress = update.progressFraction.coerceIn(0.05f, 0.88f),
                                        statusDetail = update.statusDetail.ifBlank { "Đang làm sạch tự động…" },
                                        isCleaning = true,
                                        successCount = successCount,
                                        failedCount = failedCount
                                    )
                                }
                            )
                            coroutineContext.ensureActive()

                            val workspace = snap.workspace
                            if (snap.phase != ProcessingPhase.COMPLETED || workspace == null) {
                                failedCount++
                                continue
                            }
                            sessionDirToClean = File(workspace.sessionDirPath)

                            _importFlowState.value = LibraryImportFlowState.BatchProcessing(
                                currentIndex = idx,
                                totalCount = total,
                                currentBookName = source.displayName,
                                currentBookProgress = 0.94f,
                                statusDetail = "Đang lưu vào Thư viện sách…",
                                isCleaning = true,
                                successCount = successCount,
                                failedCount = failedCount
                            )

                            val finalTempEpub = pipeline.rebuildEpubWithSelectedDiffs(
                                workspace = workspace,
                                diffs = snap.diffs,
                                regenerateToc = snap.regenerateToc
                            )

                            val importRes = libraryManager.importCleanedEpubFromFile(
                                context = appCtx,
                                cleanedEpubFile = finalTempEpub,
                                fallbackTitle = workspace.bookTitle
                            )
                            if (importRes.isSuccess) {
                                successCount++
                                totalFixesAccum += snap.stats.junkLinksRemoved +
                                    snap.stats.whitespaceFixes +
                                    snap.diffs.count { it.accepted } +
                                    snap.stats.mergedParagraphs +
                                    snap.stats.headersFootersRemoved +
                                    snap.stats.footnotesRemoved +
                                    snap.stats.unicodeSanitized +
                                    snap.stats.dialoguesFormatted

                                val (loadedBooks, loadedCollections) = withContext(Dispatchers.IO) {
                                    libraryManager.loadLibraryIndex()
                                }
                                _books.value = loadedBooks
                                _collections.value = loadedCollections
                            } else {
                                failedCount++
                            }
                        } catch (ce: CancellationException) {
                            cancelled = true
                            throw ce
                        } catch (_: Exception) {
                            failedCount++
                        } finally {
                            if (sessionDirToClean != null) {
                                withContext(Dispatchers.IO) {
                                    runCatching { sessionDirToClean.deleteRecursively() }
                                }
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                _isImporting.value = false
                _importFlowState.value = LibraryImportFlowState.BatchCompleted(
                    totalCount = total,
                    successCount = successCount,
                    failedCount = failedCount,
                    totalFixes = totalFixesAccum,
                    wasCleaned = cleanBeforeImport,
                    wasCancelled = cancelled
                )
            }
        }
    }

    fun cancelBatchImport() {
        batchImportJob?.cancel()
    }

    fun confirmDirectImportWithoutCleaning() {
        val current = _importFlowState.value as? LibraryImportFlowState.AskCleanConfirmation ?: return
        _isImporting.value = true
        _importFlowState.value = LibraryImportFlowState.ImportingDirect(current.source.displayName)
        viewModelScope.launch {
            val result = libraryManager.importBookFromUri(getApplication(), current.uri)
            result.onSuccess { imported ->
                val (loadedBooks, loadedCollections) = withContext(Dispatchers.IO) {
                    libraryManager.loadLibraryIndex()
                }
                _books.value = loadedBooks
                _collections.value = loadedCollections
                _importFlowState.value = LibraryImportFlowState.Idle
                _statusMessage.value = "Đã thêm \"${imported.title}\" vào Thư viện sách"
            }.onFailure { err ->
                _importFlowState.value = LibraryImportFlowState.Error(
                    err.message ?: "Không thể nhập tệp sách này."
                )
            }
            _isImporting.value = false
        }
    }

    fun startCleaningFlowForPickedFile(): SourceFileInfo? {
        val current = _importFlowState.value as? LibraryImportFlowState.AskCleanConfirmation ?: return null
        _isImporting.value = true
        _importFlowState.value = LibraryImportFlowState.CleaningInProgress(current.source)
        return current.source
    }

    fun onCleaningCompletedForLibrary(workspace: PreparedWorkspace, totalFixes: Int) {
        if (_importFlowState.value !is LibraryImportFlowState.CleaningInProgress) return
        _importFlowState.value = LibraryImportFlowState.FinalizingCleanImport(workspace.bookTitle)
        viewModelScope.launch {
            val cleanedFile = File(workspace.tempOutputEpubPath)
            val result = libraryManager.importCleanedEpubFromFile(
                context = getApplication(),
                cleanedEpubFile = cleanedFile,
                fallbackTitle = workspace.bookTitle
            )
            result.onSuccess { imported ->
                val (loadedBooks, loadedCollections) = withContext(Dispatchers.IO) {
                    libraryManager.loadLibraryIndex()
                }
                _books.value = loadedBooks
                _collections.value = loadedCollections
                _importFlowState.value = LibraryImportFlowState.CleanCompleted(
                    book = imported,
                    totalFixes = totalFixes
                )
            }.onFailure { err ->
                _importFlowState.value = LibraryImportFlowState.Error(
                    err.message ?: "Đã dọn sách nhưng không thể thêm vào Thư viện."
                )
            }
            _isImporting.value = false
        }
    }

    fun onCleaningFailedOrCancelled(message: String?) {
        if (_importFlowState.value !is LibraryImportFlowState.CleaningInProgress) return
        _isImporting.value = false
        if (message.isNullOrBlank()) {
            _importFlowState.value = LibraryImportFlowState.Idle
        } else {
            _importFlowState.value = LibraryImportFlowState.Error(message)
        }
    }

    fun dismissImportFlow() {
        _isImporting.value = false
        _importFlowState.value = LibraryImportFlowState.Idle
    }

    fun deleteBook(bookId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val (updatedBooks, updatedCols) = libraryManager.deleteBook(bookId)
            _books.value = updatedBooks
            _collections.value = updatedCols
        }
    }

    fun createCollection(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _collections.value = libraryManager.createCollection(clean)
        }
    }

    fun setCollectionBooks(collectionId: String, selectedBookIds: Set<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            _collections.value = libraryManager.setCollectionBooks(collectionId, selectedBookIds)
        }
    }

    fun addBookToCollection(collectionId: String, bookId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _collections.value = libraryManager.addBookToCollection(collectionId, bookId)
            _statusMessage.value = "Đã thêm sách vào bộ sưu tập"
        }
    }

    fun deleteCollection(collectionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _collections.value = libraryManager.deleteCollection(collectionId)
        }
    }

    // -------------------------------------------------------------------------
    // Book Reader Session & On-Demand Chapter Loading
    // -------------------------------------------------------------------------

    fun openBookForReading(book: LibraryBook, onReady: () -> Unit) {
        _readerState.value = ActiveBookReaderState(
            book = book,
            isLoadingChapter = true
        )
        onReady()
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val updated = libraryManager.markBookOpened(book.id)
                val tocList = libraryManager.loadBookToc(book.id)
                val chapIdx = book.lastChapterIndex.coerceIn(0, (tocList.size - 1).coerceAtLeast(0))
                val chapContent = if (tocList.isNotEmpty()) {
                    libraryManager.loadChapterContent(book.id, tocList[chapIdx])
                } else {
                    null
                }
                val paras = chapContent?.paragraphs.orEmpty()
                val paraIdx = book.lastParagraphIndex.coerceIn(0, (paras.size - 1).coerceAtLeast(0))
                val savedCharVoices = libraryManager.loadCharacterVoiceAssignments(book.id)
                val savedScannedChars = libraryManager.loadScannedCharacters(book.id)
                BookOpenBundle(updated, tocList, chapContent, chapIdx, paraIdx, savedCharVoices, savedScannedChars)
            }
            _books.value = loaded.updatedBooks
            _readerState.value = ActiveBookReaderState(
                book = loaded.updatedBooks.firstOrNull { it.id == book.id } ?: book,
                toc = loaded.toc,
                currentChapterIndex = loaded.chapterIndex,
                currentChapterTitle = loaded.content?.title
                    ?: loaded.toc.getOrNull(loaded.chapterIndex)?.title
                    ?: book.title,
                paragraphs = loaded.content?.paragraphs ?: listOf("(Sách chưa có nội dung hiển thị.)"),
                targetParagraphIndex = loaded.paragraphIndex,
                chapterLoadNonce = System.nanoTime(),
                isLoadingChapter = false,
                autoContinueAudioOnChapterReady = false,
                isScanningCharacters = false,
                scannedCharacters = loaded.savedScannedCharacters,
                showCharacterVoicePicker = false,
                characterVoiceAssignments = loaded.savedCharacterVoices
            )
        }
    }

    fun openCurrentlyPlayingBook(onReady: () -> Unit) {
        val active = AudioPlaybackStateHolder.state.value
        val activeBookId = active.bookId ?: return
        val existing = _books.value.firstOrNull { it.id == activeBookId }
        if (existing != null) {
            val syncedBook = existing.copy(
                lastChapterIndex = active.chapterIndex,
                lastParagraphIndex = active.paragraphIndex.coerceAtLeast(0)
            )
            openBookForReading(syncedBook, onReady)
        } else {
            viewModelScope.launch {
                val found = withContext(Dispatchers.IO) {
                    libraryManager.loadLibraryIndex().first.firstOrNull { it.id == activeBookId }
                }
                if (found != null) {
                    val syncedBook = found.copy(
                        lastChapterIndex = active.chapterIndex,
                        lastParagraphIndex = active.paragraphIndex.coerceAtLeast(0)
                    )
                    openBookForReading(syncedBook, onReady)
                }
            }
        }
    }

    fun openBookById(bookId: String, onReady: () -> Unit) {
        val existing = _books.value.firstOrNull { it.id == bookId }
        if (existing != null) {
            openBookForReading(existing, onReady)
        } else {
            viewModelScope.launch {
                val (allBooks, allCollections) = withContext(Dispatchers.IO) {
                    libraryManager.loadLibraryIndex()
                }
                _books.value = allBooks
                _collections.value = allCollections
                val found = allBooks.firstOrNull { it.id == bookId }
                if (found != null) {
                    openBookForReading(found, onReady)
                }
            }
        }
    }

    fun selectChapter(
        chapterIndex: Int,
        startParagraphIndex: Int = 0,
        continueAudio: Boolean = false
    ) {
        val current = _readerState.value
        val book = current.book ?: return
        val toc = current.toc
        if (toc.isEmpty()) return
        val safeIdx = chapterIndex.coerceIn(0, toc.lastIndex)

        _readerState.update {
            it.copy(
                currentChapterIndex = safeIdx,
                isLoadingChapter = true,
                autoContinueAudioOnChapterReady = continueAudio
            )
        }

        viewModelScope.launch {
            val (content, updatedBooks) = withContext(Dispatchers.IO) {
                val loaded = libraryManager.loadChapterContent(book.id, toc[safeIdx])
                val safePara = startParagraphIndex.coerceIn(0, (loaded.paragraphs.size - 1).coerceAtLeast(0))
                val updated = libraryManager.updateReadingProgress(book.id, safeIdx, safePara)
                loaded to updated
            }
            _books.value = updatedBooks
            val safePara = startParagraphIndex.coerceIn(0, (content.paragraphs.size - 1).coerceAtLeast(0))
            _readerState.update { state ->
                state.copy(
                    book = updatedBooks.firstOrNull { it.id == book.id } ?: state.book,
                    currentChapterIndex = safeIdx,
                    currentChapterTitle = content.title,
                    paragraphs = content.paragraphs,
                    targetParagraphIndex = safePara,
                    chapterLoadNonce = System.nanoTime(),
                    isLoadingChapter = false,
                    autoContinueAudioOnChapterReady = continueAudio
                )
            }
        }
    }

    fun consumeAutoContinueAudioFlag() {
        _readerState.update { it.copy(autoContinueAudioOnChapterReady = false) }
    }

    fun saveReadingProgress(chapterIndex: Int, paragraphIndex: Int) {
        val book = _readerState.value.book ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = libraryManager.updateReadingProgress(
                bookId = book.id,
                chapterIndex = chapterIndex,
                paragraphIndex = paragraphIndex
            )
            _books.value = updated
        }
    }

    // -------------------------------------------------------------------------
    // Reader Appearance, Layout & Audio Controls
    // -------------------------------------------------------------------------

    fun setReaderFontSize(newSizeSp: Float) {
        val clamped = newSizeSp.roundToInt().toFloat().coerceIn(
            LibraryManager.MIN_FONT_SIZE_SP,
            LibraryManager.MAX_FONT_SIZE_SP
        )
        val updated = _readerPrefs.value.copy(fontSizeSp = clamped)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun adjustReaderFontSize(delta: Float) {
        setReaderFontSize(_readerPrefs.value.fontSizeSp + delta)
    }

    fun selectReaderPaperTheme(theme: ReaderPaperTheme) {
        val updated = _readerPrefs.value.copy(paperTheme = theme)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun selectScrollDirection(direction: ReaderScrollDirection) {
        val updated = _readerPrefs.value.copy(scrollDirection = direction)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun adjustPageMargin(deltaDp: Float) {
        val next = (_readerPrefs.value.pageMarginDp + deltaDp)
            .coerceIn(LibraryManager.MIN_PAGE_MARGIN_DP, LibraryManager.MAX_PAGE_MARGIN_DP)
        val updated = _readerPrefs.value.copy(pageMarginDp = next)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun adjustLineHeightMultiplier(delta: Float) {
        val raw = _readerPrefs.value.lineHeightMultiplier + delta
        val rounded = (raw * 10f).roundToInt() / 10f
        val next = rounded.coerceIn(
            LibraryManager.MIN_LINE_HEIGHT_MULT,
            LibraryManager.MAX_LINE_HEIGHT_MULT
        )
        val updated = _readerPrefs.value.copy(lineHeightMultiplier = next)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun adjustLetterSpacing(deltaSp: Float) {
        val raw = _readerPrefs.value.letterSpacingSp + deltaSp
        val rounded = (raw * 4f).roundToInt() / 4f
        val next = rounded.coerceIn(
            LibraryManager.MIN_LETTER_SPACING_SP,
            LibraryManager.MAX_LETTER_SPACING_SP
        )
        val updated = _readerPrefs.value.copy(letterSpacingSp = next)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun cycleSpeechRate() {
        val nextRate = LibraryManager.nextSpeechRate(_readerPrefs.value.speechRate)
        val updated = _readerPrefs.value.copy(speechRate = nextRate)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun cycleVoiceProfile() {
        if (_readerPrefs.value.ttsEngineType == TtsEngineType.VIENEU_NANO) {
            cycleVieNeuVoice()
        } else {
            val nextVoice: ReaderVoiceProfile = _readerPrefs.value.voiceProfile.next()
            selectNarratorVoice(nextVoice)
        }
    }

    fun cycleVieNeuVoice() {
        val catalog = _vieNeuVoices.value
        if (catalog.isEmpty()) return
        val current = _readerPrefs.value.vieNeuVoiceName
        val idx = catalog.indexOfFirst { it.name == current }
        val nextName = catalog[(idx + 1).coerceAtLeast(0) % catalog.size].name
        selectVieNeuVoice(nextName)
    }

    fun selectVieNeuVoice(voiceName: String) {
        val clean = voiceName.trim().ifBlank { LibraryManager.DEFAULT_VIENEU_VOICE_NAME }
        BookAudioPlaybackService.stopPreview(getApplication())
        val updated = _readerPrefs.value.copy(vieNeuVoiceName = clean)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun selectVieNeuSteps(steps: Int) {
        val clamped = steps.coerceIn(LibraryManager.MIN_VIENEU_STEPS, LibraryManager.MAX_VIENEU_STEPS)
        val updated = _readerPrefs.value.copy(vieNeuSteps = clamped)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun selectVieNeuCfg(cfg: Float) {
        val clamped = cfg.coerceIn(LibraryManager.MIN_VIENEU_CFG, LibraryManager.MAX_VIENEU_CFG)
        val updated = _readerPrefs.value.copy(vieNeuCfg = clamped)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun setVieNeuClarityBoost(enabled: Boolean) {
        val updated = _readerPrefs.value.copy(vieNeuClarityBoost = enabled)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun downloadVieNeuModels() {
        VieNeuNanoModelManager.startDownload(getApplication())
    }

    fun cancelVieNeuDownload() {
        VieNeuNanoModelManager.cancelDownload(getApplication())
    }

    fun deleteVieNeuModels() {
        val app = getApplication<Application>()
        voiceCloneJob?.cancel()
        voiceCloneJob = null
        BookAudioPlaybackService.releaseVieNeuEngine(app)
        VieNeuNanoModelManager.deleteModels(app)
        _statusMessage.value = "Đã xóa các tệp mô hình VieNeu v3 Nano để giải phóng bộ nhớ"
    }

    fun onImportVieNeuCloneAudio(uri: Uri) {
        val app = getApplication<Application>()
        voiceCloneJob?.cancel()
        voiceCloneJob = null
        BookAudioPlaybackService.stopPreview(app)
        VieNeuVoiceRepository.clearDraftVoice()

        val displayName = VieNeuAudioDecoder.queryDisplayName(app, uri)
        val suggestedVoiceName = displayName
            .substringBeforeLast('.')
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .take(32)
            .ifBlank { "Giọng tự tạo" }

        _vieNeuCloneState.value = VieNeuCloneUiState(
            importedUri = uri,
            importedFileName = displayName,
            customVoiceName = suggestedVoiceName,
            isCloning = false,
            cloneProgress = 0f,
            cloneStatusText = null,
            draftReady = false,
            draftDurationSec = 0f,
            errorMessage = null
        )
    }

    fun onUpdateVieNeuCloneVoiceName(name: String) {
        val clipped = name.take(36)
        _vieNeuCloneState.update { it.copy(customVoiceName = clipped) }
        val existingDraft = VieNeuVoiceRepository.getDraftVoice()
        if (existingDraft != null) {
            val updatedName = clipped.trim().ifBlank { existingDraft.meta.name }
            VieNeuVoiceRepository.setDraftVoice(
                existingDraft.copy(meta = existingDraft.meta.copy(name = updatedName))
            )
        }
    }

    fun createClonedVieNeuVoice() {
        val current = _vieNeuCloneState.value
        val uri = current.importedUri ?: run {
            _vieNeuCloneState.update {
                it.copy(errorMessage = "Vui lòng bấm Import để chọn tệp âm thanh mẫu trước.")
            }
            return
        }
        if (current.isCloning) return

        val app = getApplication<Application>()
        BookAudioPlaybackService.stopPreview(app)
        VieNeuVoiceRepository.clearDraftVoice()

        voiceCloneJob?.cancel()
        voiceCloneJob = viewModelScope.launch(Dispatchers.IO) {
            _vieNeuCloneState.update {
                it.copy(
                    isCloning = true,
                    draftReady = false,
                    cloneProgress = 0.03f,
                    cloneStatusText = "Đang chuẩn bị tạo giọng nhân bản...",
                    errorMessage = null
                )
            }
            try {
                val draft = VieNeuVoiceCloner.cloneFromUri(
                    context = app,
                    audioUri = uri,
                    voiceName = _vieNeuCloneState.value.customVoiceName
                ) { statusText, progress ->
                    _vieNeuCloneState.update {
                        it.copy(
                            cloneStatusText = statusText,
                            cloneProgress = progress.coerceIn(0f, 1f)
                        )
                    }
                }
                ensureActive()
                VieNeuVoiceRepository.setDraftVoice(draft.voiceData)
                val secLabel = String.format(java.util.Locale.US, "%.1f", draft.durationSec)
                _vieNeuCloneState.update {
                    it.copy(
                        isCloning = false,
                        draftReady = true,
                        draftDurationSec = draft.durationSec,
                        cloneProgress = 1f,
                        cloneStatusText = "Đã tạo giọng xong (${secLabel}s). Bấm Nghe thử hoặc Lưu!",
                        errorMessage = null
                    )
                }
            } catch (_: CancellationException) {
                _vieNeuCloneState.update {
                    it.copy(isCloning = false, cloneStatusText = null, cloneProgress = 0f)
                }
            } catch (e: Exception) {
                val friendly = when {
                    e.message?.contains("Unable to resolve host", ignoreCase = true) == true ->
                        "Cần kết nối mạng lần đầu để tải 3 bộ encoder nhân bản giọng từ HuggingFace."
                    e.message?.contains("timeout", ignoreCase = true) == true ->
                        "Quá thời gian tải bộ encoder nhân bản giọng. Vui lòng bấm Tạo lại."
                    else -> e.message ?: "Không thể tạo giọng từ tệp âm thanh này."
                }
                _vieNeuCloneState.update {
                    it.copy(
                        isCloning = false,
                        draftReady = false,
                        cloneProgress = 0f,
                        cloneStatusText = null,
                        errorMessage = friendly
                    )
                }
            }
        }
    }

    fun saveClonedVieNeuVoice() {
        val state = _vieNeuCloneState.value
        val draft = VieNeuVoiceRepository.getDraftVoice()
        if (!state.draftReady || draft == null) {
            _statusMessage.value = "Hãy bấm Tạo giọng trước khi lưu"
            return
        }
        val app = getApplication<Application>()
        BookAudioPlaybackService.stopPreview(app)

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val savedMeta = VieNeuVoiceRepository.saveCustomVoice(
                    context = app,
                    rawName = state.customVoiceName.ifBlank { draft.meta.name },
                    speakerEmb = draft.speakerEmb,
                    styleTokens = draft.styleTokens,
                    refSeconds = state.draftDurationSec.takeIf { it > 0f } ?: draft.meta.refSeconds,
                    sourceFileName = state.importedFileName ?: "audio_sample"
                )
                val refreshedCatalog = VieNeuVoiceRepository.loadVoiceCatalog(app)
                VieNeuVoiceRepository.clearDraftVoice()
                _vieNeuVoices.value = refreshedCatalog
                withContext(Dispatchers.Main) {
                    selectVieNeuVoice(savedMeta.name)
                    _vieNeuCloneState.value = VieNeuCloneUiState()
                    _statusMessage.value = "Đã lưu và chọn giọng đọc \"${savedMeta.name}\""
                }
            }.onFailure { err ->
                _statusMessage.value = "Lỗi lưu giọng đọc: ${err.message}"
            }
        }
    }

    fun deleteCustomVieNeuVoice(voiceName: String) {
        val app = getApplication<Application>()
        BookAudioPlaybackService.stopPreview(app)
        viewModelScope.launch(Dispatchers.IO) {
            val refreshed = VieNeuVoiceRepository.deleteCustomVoice(app, voiceName)
            _vieNeuVoices.value = refreshed
            withContext(Dispatchers.Main) {
                if (_readerPrefs.value.vieNeuVoiceName == voiceName) {
                    selectVieNeuVoice(VieNeuVoiceRepository.DEFAULT_VOICE_NAME)
                }
                _statusMessage.value = "Đã xóa giọng tự tạo \"$voiceName\""
            }
        }
    }

    fun selectNarratorVoice(profile: ReaderVoiceProfile) {
        val updated = _readerPrefs.value.copy(voiceProfile = profile)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun saveCustomVoicePitch(profile: ReaderVoiceProfile, pitch: Float) {
        val clamped = ((pitch * 20f).roundToInt() / 20f)
            .coerceIn(LibraryManager.MIN_VOICE_PITCH, LibraryManager.MAX_VOICE_PITCH)
        val updatedMap = _readerPrefs.value.customVoicePitches.toMutableMap().apply {
            put(profile.storageKey, clamped)
        }
        val updated = _readerPrefs.value.copy(customVoicePitches = updatedMap)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
        _statusMessage.value = "Đã lưu độ cao bổng cho ${profile.shortLabel}"
    }

    fun resetCustomVoicePitch(profile: ReaderVoiceProfile) {
        val updatedMap = _readerPrefs.value.customVoicePitches.toMutableMap().apply {
            remove(profile.storageKey)
        }
        val updated = _readerPrefs.value.copy(customVoicePitches = updatedMap)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
        _statusMessage.value = "Đã đặt lại mặc định cho ${profile.shortLabel}"
    }

    fun selectSystemDeviceVoice(voiceName: String?) {
        val cleanName = voiceName?.takeIf { it.isNotBlank() }
        val updated = _readerPrefs.value.copy(selectedSystemVoiceName = cleanName)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun setAdvancedVoiceCustomEnabled(enabled: Boolean) {
        val current = _readerPrefs.value
        val updated = current.copy(
            advancedCustomEnabled = enabled,
            speechRate = if (enabled) current.customSpeechRate else current.speechRate
        )
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun setAdvancedCustomPitch(pitch: Float) {
        val snapped = LibraryManager.snapFloatStep(
            value = pitch,
            step = LibraryManager.STEP_ADVANCED_PITCH,
            min = LibraryManager.MIN_ADVANCED_PITCH,
            max = LibraryManager.MAX_ADVANCED_PITCH
        )
        val updated = _readerPrefs.value.copy(
            advancedCustomEnabled = true,
            customPitch = snapped
        )
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun setAdvancedCustomSpeechRate(rate: Float) {
        val snapped = LibraryManager.snapFloatStep(
            value = rate,
            step = LibraryManager.STEP_ADVANCED_RATE,
            min = LibraryManager.MIN_ADVANCED_RATE,
            max = LibraryManager.MAX_ADVANCED_RATE
        )
        val updated = _readerPrefs.value.copy(
            advancedCustomEnabled = true,
            customSpeechRate = snapped,
            speechRate = snapped
        )
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun setSentencePauseMs(pauseMs: Int) {
        val snapped = ((pauseMs / LibraryManager.STEP_SENTENCE_PAUSE_MS.toFloat()).roundToInt() *
            LibraryManager.STEP_SENTENCE_PAUSE_MS)
            .coerceIn(LibraryManager.MIN_SENTENCE_PAUSE_MS, LibraryManager.MAX_SENTENCE_PAUSE_MS)
        val updated = _readerPrefs.value.copy(sentencePauseMs = snapped)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun resetAdvancedVoiceSettings() {
        val updated = _readerPrefs.value.copy(
            selectedSystemVoiceName = null,
            advancedCustomEnabled = false,
            customPitch = LibraryManager.DEFAULT_ADVANCED_PITCH,
            customSpeechRate = LibraryManager.DEFAULT_ADVANCED_RATE,
            speechRate = LibraryManager.DEFAULT_ADVANCED_RATE,
            sentencePauseMs = LibraryManager.DEFAULT_SENTENCE_PAUSE_MS
        )
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
        _statusMessage.value = "Đã khôi phục mặc định thông số giọng đọc"
    }

    fun selectReaderFont(fontId: String) {
        val cleanId = fontId.ifBlank { LibraryManager.DEFAULT_FONT_ID }
        val updated = _readerPrefs.value.copy(fontId = cleanId)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun importCustomFont(uri: Uri) {
        viewModelScope.launch {
            val result = libraryManager.importCustomFontFromUri(getApplication(), uri)
            result.onSuccess { imported ->
                val refreshed = withContext(Dispatchers.IO) {
                    libraryManager.loadCustomImportedFonts()
                }
                _customFonts.value = refreshed
                selectReaderFont(imported.id)
                _statusMessage.value = "Đã nhập font \"${imported.displayName}\""
            }.onFailure { err ->
                _statusMessage.value = err.message ?: "Không thể nhập tệp font này (.ttf / .otf)."
            }
        }
    }

    fun deleteCustomFont(fontId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val targetPath = _customFonts.value.firstOrNull { it.id == fontId }?.filePath
            val remaining = libraryManager.deleteCustomImportedFont(fontId)
            if (targetPath != null) {
                ReaderFontRegistry.evictCachedFont(targetPath)
            }
            _customFonts.value = remaining
            if (_readerPrefs.value.fontId == fontId) {
                val updated = _readerPrefs.value.copy(fontId = LibraryManager.DEFAULT_FONT_ID)
                _readerPrefs.value = updated
                libraryManager.saveReaderPreferences(updated)
            }
        }
    }

    fun selectHorizontalPageEffect(effect: HorizontalPageEffect) {
        val updated = _readerPrefs.value.copy(horizontalPageEffect = effect)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
    }

    fun setCharacterVoicesEnabled(enabled: Boolean) {
        val updated = _readerPrefs.value.copy(characterVoicesEnabled = enabled)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun selectTtsEngineType(engineType: TtsEngineType) {
        val app = getApplication<Application>()
        BookAudioPlaybackService.stopPreview(app)
        if (engineType == TtsEngineType.VIENEU_NANO) {
            VieNeuNanoModelManager.refreshStatus(app)
        }
        val updated = _readerPrefs.value.copy(ttsEngineType = engineType)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(app)
    }

    fun setAutoPlayAmbientWithAudio(enabled: Boolean) {
        val updated = _readerPrefs.value.copy(autoPlayAmbientWithAudio = enabled)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun selectAmbientSound(track: AmbientSoundTrack) {
        val updated = _readerPrefs.value.copy(
            ambientSound = track,
            selectedCustomAmbientId = null
        )
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun selectCustomAmbientTrack(trackId: String) {
        val updated = _readerPrefs.value.copy(
            ambientSound = AmbientSoundTrack.NONE,
            selectedCustomAmbientId = trackId
        )
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun importCustomAmbientTrack(uri: Uri) {
        if (_isImportingAmbient.value) return
        _isImportingAmbient.value = true
        viewModelScope.launch {
            try {
                val result = libraryManager.importCustomAmbientFromUri(getApplication(), uri)
                result.onSuccess { imported ->
                    val refreshed = withContext(Dispatchers.IO) {
                        libraryManager.loadCustomAmbientTracks()
                    }
                    _customAmbientTracks.value = refreshed
                    selectCustomAmbientTrack(imported.id)
                    _statusMessage.value = "Đã import nhạc nền \"${imported.displayName}\""
                }.onFailure { err ->
                    _statusMessage.value = err.message ?: "Không thể import tệp nhạc nền này."
                }
            } finally {
                _isImportingAmbient.value = false
            }
        }
    }

    fun deleteCustomAmbientTrack(trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val remaining = libraryManager.deleteCustomAmbientTrack(trackId)
            _customAmbientTracks.value = remaining
            if (_readerPrefs.value.selectedCustomAmbientId == trackId) {
                val updated = _readerPrefs.value.copy(
                    selectedCustomAmbientId = null,
                    ambientSound = AmbientSoundTrack.NONE
                )
                _readerPrefs.value = updated
                libraryManager.saveReaderPreferences(updated)
                BookAudioPlaybackService.syncSettings(getApplication())
            }
        }
    }

    fun setAmbientVolume(volume: Float) {
        val clamped = volume.coerceIn(LibraryManager.MIN_AMBIENT_VOLUME, LibraryManager.MAX_AMBIENT_VOLUME)
        val updated = _readerPrefs.value.copy(ambientVolume = clamped)
        _readerPrefs.value = updated
        libraryManager.saveReaderPreferences(updated)
        BookAudioPlaybackService.syncSettings(getApplication())
    }

    fun scanCharactersForCurrentBook() {
        val book = _readerState.value.book ?: return
        if (_readerState.value.isScanningCharacters) return
        _readerState.update { it.copy(isScanningCharacters = true) }
        viewModelScope.launch {
            val detected = withContext(Dispatchers.IO) {
                libraryManager.scanTopCharactersInBook(book.id, maxCharacters = 7)
            }
            _readerState.update { state ->
                state.copy(
                    isScanningCharacters = false,
                    scannedCharacters = detected,
                    showCharacterVoicePicker = true
                )
            }
            if (detected.isEmpty()) {
                _statusMessage.value = "Chưa nhận diện được nhân vật nổi bật trong truyện này."
            }
        }
    }

    fun confirmCharacterVoiceAssignments(assignments: Map<String, ReaderVoiceProfile>) {
        val book = _readerState.value.book ?: return
        viewModelScope.launch(Dispatchers.IO) {
            libraryManager.saveCharacterVoiceAssignments(book.id, assignments)
            BookAudioPlaybackService.syncSettings(getApplication())
        }
        _readerState.update { state ->
            state.copy(
                characterVoiceAssignments = assignments,
                showCharacterVoicePicker = false
            )
        }
        _statusMessage.value = if (assignments.isNotEmpty()) {
            "Đã áp dụng giọng cho ${assignments.size} nhân vật"
        } else {
            "Tất cả nhân vật dùng giọng người dẫn truyện"
        }
    }

    fun toggleCharacterVoicePicker() {
        _readerState.update { state ->
            if (state.scannedCharacters.isEmpty()) {
                state
            } else {
                state.copy(showCharacterVoicePicker = !state.showCharacterVoicePicker)
            }
        }
    }

    fun hideCharacterVoicePicker() {
        _readerState.update { it.copy(showCharacterVoicePicker = false) }
    }

    override fun onCleared() {
        super.onCleared()
        batchImportJob?.cancel()
    }

    private data class BookOpenBundle(
        val updatedBooks: List<LibraryBook>,
        val toc: List<LibraryChapterMeta>,
        val content: com.example.data.LibraryChapterContent?,
        val chapterIndex: Int,
        val paragraphIndex: Int,
        val savedCharacterVoices: Map<String, ReaderVoiceProfile>,
        val savedScannedCharacters: List<DetectedCharacter>
    )
}

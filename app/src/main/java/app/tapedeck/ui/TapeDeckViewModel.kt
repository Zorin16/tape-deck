package app.tapedeck.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tapedeck.core.RunEngine
import app.tapedeck.core.RunStore
import app.tapedeck.core.TagWriter
import app.tapedeck.data.LogEntry
import app.tapedeck.data.MediaScanner
import app.tapedeck.data.RunState
import app.tapedeck.data.SongFile
import app.tapedeck.net.UpdateCheck
import app.tapedeck.net.UpdateInfo
import app.tapedeck.net.Updater
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TapeTab { LIBRARY, RUN, LOG, PLAYER }

class TapeDeckViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = RunEngine(application)

    val runState: StateFlow<RunState> = engine.state
    val log: StateFlow<List<LogEntry>> = engine.log

    private val _songs = MutableStateFlow<List<SongFile>>(emptyList())
    val songs: StateFlow<List<SongFile>> = _songs.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _hasPermission = MutableStateFlow(false)
    val hasPermission: StateFlow<Boolean> = _hasPermission.asStateFlow()

    private val _tab = MutableStateFlow(TapeTab.LIBRARY)
    val tab: StateFlow<TapeTab> = _tab.asStateFlow()

    private val _selectedSong = MutableStateFlow<SongFile?>(null)
    val selectedSong: StateFlow<SongFile?> = _selectedSong.asStateFlow()

    private val _undoMessage = MutableStateFlow<String?>(null)
    val undoMessage: StateFlow<String?> = _undoMessage.asStateFlow()

    /* ---- OTA updates ---- */

    sealed interface UpdateUiState {
        data object Idle : UpdateUiState
        data object Checking : UpdateUiState
        data object UpToDate : UpdateUiState
        data class Available(val info: UpdateInfo) : UpdateUiState
        data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateUiState
        data class ReadyToInstall(val info: UpdateInfo, val apk: File) : UpdateUiState
        data class Failed(val message: String) : UpdateUiState
    }

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    init {
        // Quiet launch check, at most once a day. Failures stay silent;
        // only a manual "Check for updates" explains itself.
        if (Updater.autoCheckDue(application)) checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        if (_updateState.value is UpdateUiState.Checking ||
            _updateState.value is UpdateUiState.Downloading
        ) return
        _updateState.value = UpdateUiState.Checking
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                Updater.check(getApplication())
            }
            _updateState.value = when (result) {
                is UpdateCheck.Available -> UpdateUiState.Available(result.info)
                UpdateCheck.UpToDate ->
                    if (manual) UpdateUiState.UpToDate else UpdateUiState.Idle
                is UpdateCheck.Failed ->
                    if (manual) UpdateUiState.Failed(result.message)
                    else UpdateUiState.Idle
            }
        }
    }

    fun downloadUpdate(info: UpdateInfo) {
        if (_updateState.value is UpdateUiState.Downloading) return
        _updateState.value = UpdateUiState.Downloading(info, 0f)
        viewModelScope.launch {
            val apk = withContext(Dispatchers.IO) {
                Updater.download(getApplication(), info) { progress ->
                    _updateState.value = UpdateUiState.Downloading(info, progress)
                }
            }
            _updateState.value = if (apk != null) {
                UpdateUiState.ReadyToInstall(info, apk)
            } else {
                UpdateUiState.Failed(
                    "The update download didn't finish. " +
                        "If the GitHub repository is private, OTA needs it " +
                        "public before downloads work.",
                )
            }
        }
    }

    fun dismissUpdate() {
        _updateState.value = UpdateUiState.Idle
    }

    fun setTab(tab: TapeTab) {
        _tab.value = tab
    }

    fun onPermissionResult(granted: Boolean) {
        _hasPermission.value = granted
        if (granted) scan()
    }

    fun scan() {
        if (_scanning.value) return
        _scanning.value = true
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                MediaScanner.scan(getApplication())
            }
            _songs.value = found
            _scanning.value = false
        }
    }

    /** The one big button. Everything after this is automatic. */
    fun pressRun() = pressRun(_songs.value, "Whole library")

    /** Fix one individual song: same pipeline, scoped to that song. */
    fun fixSong(song: SongFile) = pressRun(listOf(song), "Single song")

    /** Run only the songs the user ticked in multi-select mode. */
    fun runSelected(selected: List<SongFile>) =
        pressRun(selected, "Selected songs (${selected.size})")

    /** Run every song in one folder, phone or SD card. */
    fun runFolder(folderLabel: String, folderSongs: List<SongFile>) =
        pressRun(folderSongs, "Folder · $folderLabel")

    fun pressRun(songs: List<SongFile>, scopeLabel: String) {
        if (songs.isEmpty()) return
        _tab.value = TapeTab.RUN
        engine.start(viewModelScope, songs, scopeLabel)
    }

    fun pauseRun() = engine.pause()
    fun resumeRun() = engine.resume()
    fun stopRun() = engine.stop()

    fun undoLastRun() {
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) {
                RunStore.undoLastRun(getApplication())
            }
            _undoMessage.value = if (restored > 0) {
                "Restored $restored original files."
            } else {
                "Nothing to undo, or files could not be restored."
            }
            scan()
        }
    }

    fun clearUndoMessage() {
        _undoMessage.value = null
    }

    fun playSong(song: SongFile) {
        _selectedSong.value = song
        _tab.value = TapeTab.PLAYER
    }

    suspend fun embeddedLyrics(song: SongFile): String? =
        withContext(Dispatchers.IO) {
            TagWriter.readEmbeddedLyrics(getApplication(), song)
        }
}

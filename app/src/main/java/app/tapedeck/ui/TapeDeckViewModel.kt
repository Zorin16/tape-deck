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
    fun pressRun() {
        _tab.value = TapeTab.RUN
        engine.start(viewModelScope, _songs.value)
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

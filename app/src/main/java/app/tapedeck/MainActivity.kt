package app.tapedeck

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tapedeck.data.SongFile
import app.tapedeck.ui.LibraryScreen
import app.tapedeck.ui.LogScreen
import app.tapedeck.ui.PlayerScreen
import app.tapedeck.ui.RunningScreen
import app.tapedeck.ui.TapeColors
import app.tapedeck.ui.TapeDeckTheme
import app.tapedeck.ui.TapeDeckViewModel
import app.tapedeck.ui.TapeTab

class MainActivity : ComponentActivity() {

    private val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TapeDeckTheme {
                val viewModel: TapeDeckViewModel = viewModel()
                val songs by viewModel.songs.collectAsState()
                val scanning by viewModel.scanning.collectAsState()
                val hasPermission by viewModel.hasPermission.collectAsState()
                val runState by viewModel.runState.collectAsState()
                val log by viewModel.log.collectAsState()
                val tab by viewModel.tab.collectAsState()
                val selectedSong by viewModel.selectedSong.collectAsState()
                val undoMessage by viewModel.undoMessage.collectAsState()
                val updateState by viewModel.updateState.collectAsState()

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted -> viewModel.onPermissionResult(granted) }

                // Android 11+: one consent dialog lets TapeDeck write tags
                // back into the library files during a Run. If the user
                // declines, the run still happens and unwritable songs are
                // flagged in the log instead of failing silently.
                // The run waiting on write consent: whole library, a
                // selection, a folder, or one song.
                var pendingRun by remember {
                    mutableStateOf<Pair<List<SongFile>, String>?>(null)
                }

                val writeConsentLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartIntentSenderForResult(),
                ) {
                    // Granted or declined, the run happens; unwritable
                    // songs are flagged in the log instead of failing silently.
                    pendingRun?.let { (runSongs, label) ->
                        viewModel.pressRun(runSongs, label)
                    }
                    pendingRun = null
                }

                fun startRunWithConsent(runSongs: List<SongFile>, label: String) {
                    if (runSongs.isEmpty()) return
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        try {
                            val uris = runSongs.map { Uri.parse(it.uri) }
                            val pendingIntent = MediaStore.createWriteRequest(
                                contentResolver,
                                uris,
                            )
                            pendingRun = runSongs to label
                            writeConsentLauncher.launch(
                                IntentSenderRequest.Builder(pendingIntent.intentSender).build(),
                            )
                            return
                        } catch (e: Exception) {
                            // Fall through and run anyway; failures get logged.
                        }
                    }
                    viewModel.pressRun(runSongs, label)
                }

                LaunchedEffect(Unit) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        audioPermission,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        viewModel.onPermissionResult(true)
                    } else {
                        permissionLauncher.launch(audioPermission)
                    }
                }

                Scaffold(
                    containerColor = TapeColors.Paper,
                    bottomBar = {
                        NavigationBar(containerColor = TapeColors.PaperCard) {
                            val items = listOf(
                                TapeTab.LIBRARY to ("Library" to Icons.Filled.LibraryMusic),
                                TapeTab.RUN to ("Run" to Icons.Filled.RadioButtonChecked),
                                TapeTab.LOG to ("Log" to Icons.Filled.List),
                                TapeTab.PLAYER to ("Player" to Icons.Filled.PlayCircle),
                            )
                            items.forEach { (itemTab, labelIcon) ->
                                NavigationBarItem(
                                    selected = tab == itemTab,
                                    onClick = { viewModel.setTab(itemTab) },
                                    icon = {
                                        Icon(labelIcon.second, contentDescription = labelIcon.first)
                                    },
                                    label = { Text(labelIcon.first) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = TapeColors.Record,
                                        selectedTextColor = TapeColors.Record,
                                        indicatorColor = TapeColors.Line,
                                    ),
                                )
                            }
                        }
                    },
                ) { padding ->
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.padding(padding),
                    ) {
                        when (tab) {
                            TapeTab.LIBRARY -> LibraryScreen(
                                songs = songs,
                                scanning = scanning,
                                hasPermission = hasPermission,
                                updateState = updateState,
                                onRequestPermission = {
                                    permissionLauncher.launch(audioPermission)
                                },
                                onRescan = { viewModel.scan() },
                                onRun = { startRunWithConsent(songs, "Whole library") },
                                onRunSongs = { runSongs, label ->
                                    startRunWithConsent(runSongs, label)
                                },
                                onFixSong = { song ->
                                    startRunWithConsent(listOf(song), "Single song")
                                },
                                onSongClick = { viewModel.playSong(it) },
                                onCheckUpdates = { viewModel.checkForUpdates(manual = true) },
                                onDownloadUpdate = { viewModel.downloadUpdate(it) },
                                onDismissUpdate = { viewModel.dismissUpdate() },
                            )
                            TapeTab.RUN -> RunningScreen(
                                state = runState,
                                songCount = songs.size,
                                onRun = { startRunWithConsent(songs, "Whole library") },
                                onPause = { viewModel.pauseRun() },
                                onResume = { viewModel.resumeRun() },
                                onStop = { viewModel.stopRun() },
                                onViewLog = { viewModel.setTab(TapeTab.LOG) },
                            )
                            TapeTab.LOG -> LogScreen(
                                entries = log,
                                scopeLabel = runState.scopeLabel,
                                undoMessage = undoMessage,
                                onUndo = { viewModel.undoLastRun() },
                                onSongClick = { viewModel.playSong(it) },
                            )
                            TapeTab.PLAYER -> PlayerScreen(
                                song = selectedSong,
                                loadLyrics = { viewModel.embeddedLyrics(it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

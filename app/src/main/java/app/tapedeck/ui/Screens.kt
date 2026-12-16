package app.tapedeck.ui

import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tapedeck.BuildConfig
import app.tapedeck.R
import app.tapedeck.core.Lrc
import app.tapedeck.data.FlagReason
import app.tapedeck.data.LogEntry
import app.tapedeck.data.LogStatus
import app.tapedeck.data.RunPhase
import app.tapedeck.data.RunState
import app.tapedeck.data.SongFile
import kotlinx.coroutines.delay
import java.util.Locale

/* ------------------------------------------------------------------ */
/* Shared bits                                                         */
/* ------------------------------------------------------------------ */

/** The twin-reel cassette mark. Drawn, not an emoji, not a stock icon. */
@Composable
fun CassetteMark(modifier: Modifier = Modifier, reelColor: Color = TapeColors.Record) {
    Canvas(modifier = modifier.size(width = 44.dp, height = 28.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = TapeColors.Ink,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(6f, 6f),
            style = Stroke(width = 3f),
        )
        // Tape window
        drawLine(
            color = TapeColors.Ink,
            start = Offset(w * 0.18f, h * 0.30f),
            end = Offset(w * 0.82f, h * 0.30f),
            strokeWidth = 2.5f,
            cap = StrokeCap.Round,
        )
        listOf(0.30f, 0.70f).forEach { cx ->
            drawCircle(color = reelColor, radius = h * 0.20f, center = Offset(w * cx, h * 0.55f))
            drawCircle(color = TapeColors.Paper, radius = h * 0.08f, center = Offset(w * cx, h * 0.55f))
        }
    }
}

@Composable
fun MonoLabel(text: String, color: Color = TapeColors.InkSoft) {
    Text(
        text = text.uppercase(Locale.ROOT),
        style = MaterialTheme.typography.labelSmall,
        color = color,
    )
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val totalSec = ms / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

fun formatSize(bytes: Long): String =
    if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1_000_000.0)
    else "${bytes / 1000} KB"

/* ------------------------------------------------------------------ */
/* Library — all your music, folders, selection + the RUN button       */
/* ------------------------------------------------------------------ */

private enum class LibraryFilter(val label: String) {
    ALL("All"), PHONE("Phone"), SD_CARD("SD card"), UNKNOWN("Unknown artist"),
}

private enum class LibraryView(val label: String) {
    SONGS("Songs"), FOLDERS("Folders"),
}

@Composable
fun LibraryScreen(
    songs: List<SongFile>,
    scanning: Boolean,
    hasPermission: Boolean,
    updateState: TapeDeckViewModel.UpdateUiState,
    onRequestPermission: () -> Unit,
    onRescan: () -> Unit,
    onRun: () -> Unit,
    onRunSongs: (List<SongFile>, String) -> Unit,
    onFixSong: (SongFile) -> Unit,
    onSongClick: (SongFile) -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: (app.tapedeck.net.UpdateInfo) -> Unit,
    onDismissUpdate: () -> Unit,
) {
    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var view by remember { mutableStateOf(LibraryView.SONGS) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var expandedFolder by remember { mutableStateOf<String?>(null) }

    val visible = remember(songs, filter) {
        when (filter) {
            LibraryFilter.ALL -> songs
            LibraryFilter.PHONE -> songs.filter { !it.onSdCard }
            LibraryFilter.SD_CARD -> songs.filter { it.onSdCard }
            LibraryFilter.UNKNOWN -> songs.filter {
                it.artist.isNullOrBlank() || it.artist.equals("<unknown>", true)
            }
        }
    }
    val folders = remember(visible) {
        visible.groupBy { it.folderKey }
            .map { (_, folderSongs) -> folderSongs.first().folderLabel to folderSongs }
            .sortedByDescending { it.second.size }
    }
    val selectedSongs = remember(songs, selectedIds) {
        songs.filter { it.id in selectedIds }
    }

    fun toggleSelected(song: SongFile) {
        selectedIds = if (song.id in selectedIds) {
            selectedIds - song.id
        } else {
            selectedIds + song.id
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.ic_tapedeck_logo),
                contentDescription = "TapeDeck logo",
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text("TapeDeck", style = MaterialTheme.typography.headlineMedium)
                MonoLabel("v${BuildConfig.VERSION_NAME} · press run")
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("All your music", style = MaterialTheme.typography.headlineLarge)
        Text(
            when {
                !hasPermission -> "TapeDeck needs permission to see your songs."
                scanning -> "Scanning phone + SD card…"
                else -> "${songs.size} songs found · ${songs.count { it.onSdCard }} on SD card · ${folders.size} folders"
            },
            color = TapeColors.InkSoft,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(12.dp))

        if (!hasPermission) {
            Button(
                onClick = onRequestPermission,
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Allow access to my music", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
        }

        // Songs | Folders, plus multi-select toggle.
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibraryView.entries.forEach { v ->
                FilterChip(
                    selected = view == v,
                    onClick = { view = v },
                    label = { Text(v.label) },
                )
            }
            Spacer(Modifier.weight(1f))
            if (view == LibraryView.SONGS && visible.isNotEmpty()) {
                OutlinedButton(onClick = {
                    selecting = !selecting
                    if (!selecting) selectedIds = emptySet()
                }) {
                    Text(if (selecting) "Cancel select" else "Select songs")
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryFilter.entries.forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text(f.label) },
                )
            }
        }

        if (selecting) {
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${selectedSongs.size} selected",
                    style = MaterialTheme.typography.titleMedium,
                    color = TapeColors.Record,
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { selectedIds = visible.map { it.id }.toSet() }) {
                    Text("Select all")
                }
                OutlinedButton(onClick = { selectedIds = emptySet() }) {
                    Text("None")
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        Box(modifier = Modifier.weight(1f)) {
            when {
                scanning -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = TapeColors.Record,
                )
                visible.isEmpty() -> Text(
                    if (hasPermission) {
                        "No songs here yet. Tap Rescan after adding music."
                    } else {
                        "Your scattered library will appear here — phone and SD card together."
                    },
                    color = TapeColors.InkSoft,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
                view == LibraryView.FOLDERS -> LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(folders, key = { it.first }) { (label, folderSongs) ->
                        FolderCard(
                            label = label,
                            folderSongs = folderSongs,
                            expanded = expandedFolder == label,
                            onToggle = {
                                expandedFolder = if (expandedFolder == label) null else label
                            },
                            onRunFolder = {
                                onRunSongs(folderSongs, "Folder · $label")
                            },
                            onSongClick = onSongClick,
                            onFixSong = onFixSong,
                        )
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(visible, key = { it.id }) { song ->
                        SongRow(
                            song = song,
                            selecting = selecting,
                            selected = song.id in selectedIds,
                            onClick = {
                                if (selecting) toggleSelected(song) else onSongClick(song)
                            },
                            onLongClick = {
                                if (!selecting) {
                                    selecting = true
                                    selectedIds = setOf(song.id)
                                }
                            },
                            onToggleSelect = { toggleSelected(song) },
                            onFixSong = { onFixSong(song) },
                            onPlay = { onSongClick(song) },
                        )
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
            }
        }

        // The one big honest button — scoped to the selection when selecting.
        if (selecting) {
            Button(
                onClick = {
                    onRunSongs(
                        selectedSongs,
                        "Selected songs (${selectedSongs.size})",
                    )
                },
                enabled = selectedSongs.isNotEmpty() && !scanning,
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                modifier = Modifier.fillMaxWidth().height(62.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    "RUN selected (${selectedSongs.size})",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp,
                )
            }
        } else {
            Button(
                onClick = onRun,
                enabled = hasPermission && songs.isNotEmpty() && !scanning,
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                modifier = Modifier.fillMaxWidth().height(62.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("RUN — Arrange my library", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
            }
        }
        Text(
            "Whole library, one song, selected songs, or a whole folder — " +
                "art · lyrics · tags · embed, automatic",
            style = MaterialTheme.typography.labelSmall,
            color = TapeColors.InkSoft,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onRescan, modifier = Modifier.weight(1f)) {
                Text("Rescan")
            }
            OutlinedButton(
                onClick = onCheckUpdates,
                enabled = updateState !is TapeDeckViewModel.UpdateUiState.Checking &&
                    updateState !is TapeDeckViewModel.UpdateUiState.Downloading,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    if (updateState is TapeDeckViewModel.UpdateUiState.Checking) {
                        "Checking…"
                    } else {
                        "Check for updates"
                    },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    UpdateDialog(
        state = updateState,
        onDownload = onDownloadUpdate,
        onDismiss = onDismissUpdate,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongRow(
    song: SongFile,
    selecting: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onToggleSelect: () -> Unit = {},
    onFixSong: () -> Unit = {},
    onPlay: () -> Unit = onClick,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) TapeColors.Record else TapeColors.Line,
                RoundedCornerShape(14.dp),
            ),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = TapeColors.PaperCard),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
                    colors = CheckboxDefaults.colors(checkedColor = TapeColors.Record),
                )
            }
            // Blank cassette label where a cover should be.
            Box(
                modifier = Modifier.size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFF0E6D2))
                    .border(1.dp, TapeColors.Line, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.LibraryMusic,
                    contentDescription = null,
                    tint = TapeColors.InkSoft,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    song.label,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        song.artist?.takeIf { !it.equals("<unknown>", true) } ?: "Unknown artist",
                        formatDuration(song.durationMs),
                        formatSize(song.sizeBytes),
                        if (song.onSdCard) "SD card" else "Phone",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = TapeColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    song.displayName,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = TapeColors.InkSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selecting) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Song options")
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Fix this song") },
                            onClick = {
                                menuOpen = false
                                onFixSong()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Play") },
                            onClick = {
                                menuOpen = false
                                onPlay()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderCard(
    label: String,
    folderSongs: List<SongFile>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRunFolder: () -> Unit,
    onSongClick: (SongFile) -> Unit,
    onFixSong: (SongFile) -> Unit,
) {
    val first = folderSongs.first()
    Card(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, TapeColors.Line, RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = TapeColors.PaperCard),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { onToggle() },
            ) {
                Icon(
                    Icons.Filled.Folder,
                    contentDescription = null,
                    tint = TapeColors.Record,
                    modifier = Modifier.size(34.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        first.folderName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$label · ${folderSongs.size} songs",
                        style = MaterialTheme.typography.bodySmall,
                        color = TapeColors.InkSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse folder" else "Show songs",
                    tint = TapeColors.InkSoft,
                )
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onRunFolder,
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(
                    "Run folder (${folderSongs.size} songs)",
                    fontWeight = FontWeight.Bold,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(10.dp))
                folderSongs.forEach { song ->
                    SongRow(
                        song = song,
                        onClick = { onSongClick(song) },
                        onFixSong = { onFixSong(song) },
                        onPlay = { onSongClick(song) },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

/* ------------------------------------------------------------------ */
/* OTA update dialog — same J-card, no nagging                         */
/* ------------------------------------------------------------------ */

@Composable
fun UpdateDialog(
    state: TapeDeckViewModel.UpdateUiState,
    onDownload: (app.tapedeck.net.UpdateInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    when (state) {
        is TapeDeckViewModel.UpdateUiState.Available -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = TapeColors.PaperCard,
                title = { Text("TapeDeck ${state.info.version} is ready") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MonoLabel("You're on v${BuildConfig.VERSION_NAME}")
                        if (state.info.sizeBytes > 0) {
                            Text(
                                "Download ${formatSize(state.info.sizeBytes)} from GitHub Releases.",
                                color = TapeColors.InkSoft,
                            )
                        }
                        if (state.info.notes.isNotBlank()) {
                            Text(
                                state.info.notes.take(600),
                                style = MaterialTheme.typography.bodySmall,
                                color = TapeColors.InkSoft,
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onDownload(state.info) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TapeColors.Record,
                        ),
                    ) { Text("Download update") }
                },
                dismissButton = {
                    OutlinedButton(onClick = onDismiss) { Text("Later") }
                },
            )
        }
        is TapeDeckViewModel.UpdateUiState.Downloading -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = TapeColors.PaperCard,
                title = { Text("Downloading TapeDeck ${state.info.version}…") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = TapeColors.Record,
                            trackColor = TapeColors.Line,
                        )
                        Text(
                            "${(state.progress * 100).toInt()}% — keep TapeDeck open.",
                            color = TapeColors.InkSoft,
                        )
                    }
                },
                confirmButton = {},
            )
        }
        is TapeDeckViewModel.UpdateUiState.ReadyToInstall -> {
            val canInstall = app.tapedeck.net.Updater.canInstall(context)
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = TapeColors.PaperCard,
                title = { Text("Update downloaded") },
                text = {
                    Text(
                        if (canInstall) {
                            "TapeDeck ${state.info.version} is ready. Android will " +
                                "ask you to confirm the install — your library and " +
                                "backups stay exactly where they are."
                        } else {
                            "TapeDeck ${state.info.version} is downloaded, but Android " +
                                "needs your permission to install updates from TapeDeck. " +
                                "Allow it on the next screen, then tap Install again."
                        },
                        color = TapeColors.InkSoft,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (canInstall) {
                                app.tapedeck.net.Updater.install(context, state.apk)
                            } else {
                                app.tapedeck.net.Updater.requestInstallPermission(context)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TapeColors.Record,
                        ),
                    ) { Text(if (canInstall) "Install update" else "Allow installs") }
                },
                dismissButton = {
                    OutlinedButton(onClick = onDismiss) { Text("Later") }
                },
            )
        }
        TapeDeckViewModel.UpdateUiState.UpToDate -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = TapeColors.PaperCard,
                title = { Text("You're up to date") },
                text = {
                    Text(
                        "TapeDeck v${BuildConfig.VERSION_NAME} is the latest release.",
                        color = TapeColors.InkSoft,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TapeColors.Record,
                        ),
                    ) { Text("Good") }
                },
            )
        }
        is TapeDeckViewModel.UpdateUiState.Failed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = TapeColors.PaperCard,
                title = { Text("Update check") },
                text = { Text(state.message, color = TapeColors.InkSoft) },
                confirmButton = {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TapeColors.Record,
                        ),
                    ) { Text("OK") }
                },
            )
        }
        else -> Unit
    }
}

/* ------------------------------------------------------------------ */
/* Running — song X of N, live checklist, Pause/Stop                   */
/* ------------------------------------------------------------------ */

@Composable
fun RunningScreen(
    state: RunState,
    songCount: Int,
    onRun: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onViewLog: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        MonoLabel("TapeDeck · Run · ${state.scopeLabel}")
        Text(
            when (state.phase) {
                RunPhase.IDLE -> "Press Run.\nIt does the rest."
                RunPhase.RUNNING -> "Running"
                RunPhase.PAUSED -> "Paused"
                RunPhase.DONE -> "Done"
                RunPhase.STOPPED -> "Stopped"
            },
            style = MaterialTheme.typography.headlineLarge,
        )

        if (state.phase == RunPhase.IDLE) {
            Text(
                "Whole library, selected songs, one folder, or a single song — " +
                    "TapeDeck takes each song one by one: identifies it, finds a " +
                    "verified high-resolution cover, embeds word-synced lyrics " +
                    "(or line-synced, or plain), and writes proper tags. " +
                    "Anything it is not confident about is skipped and " +
                    "explained in the log — no wrong lyrics, no wrong poster.",
                color = TapeColors.InkSoft,
            )
            Button(
                onClick = onRun,
                enabled = songCount > 0,
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                modifier = Modifier.fillMaxWidth().height(62.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("RUN — Arrange $songCount songs", fontWeight = FontWeight.ExtraBold)
            }
            return@Column
        }

        Text(
            "song ${state.index} of ${state.total}",
            style = MaterialTheme.typography.labelSmall,
            color = TapeColors.Record,
        )
        LinearProgressIndicator(
            progress = { if (state.total == 0) 0f else state.index.toFloat() / state.total },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = TapeColors.Record,
            trackColor = TapeColors.Line,
        )

        state.current?.let { song ->
            Card(
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, TapeColors.Line, RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = TapeColors.PaperCard),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(song.label, style = MaterialTheme.typography.titleMedium)
                    Text(
                        song.displayName,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = TapeColors.InkSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    CassetteMark(modifier = Modifier.size(width = 120.dp, height = 76.dp))
                    ChecklistRow("Identified", state.checklist.identified)
                    ChecklistRow("Cover found (high-res)", state.checklist.cover)
                    ChecklistRow("Lyrics embedded", state.checklist.lyrics)
                    ChecklistRow("Tags written", state.checklist.tags)
                    ChecklistRow("Embedded in file", state.checklist.embedded)
                    if (state.currentNote.isNotBlank()) {
                        Text(state.currentNote, color = TapeColors.Teal)
                    }
                }
            }
        }

        Text(
            "${state.fixed} fixed · ${state.partial} partial · ${state.flagged} flagged",
            style = MaterialTheme.typography.labelSmall,
            color = TapeColors.InkSoft,
        )

        when (state.phase) {
            RunPhase.RUNNING -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f).height(52.dp)) {
                    Icon(Icons.Filled.Pause, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Pause")
                }
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Ink),
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Stop")
                }
            }
            RunPhase.PAUSED -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onResume,
                    colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Resume")
                }
                OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f).height(52.dp)) {
                    Text("Stop")
                }
            }
            RunPhase.DONE, RunPhase.STOPPED -> Button(
                onClick = onViewLog,
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                modifier = Modifier.fillMaxWidth().height(58.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("View result log", fontWeight = FontWeight.ExtraBold)
            }
            RunPhase.IDLE -> Unit
        }
    }
}

@Composable
private fun ChecklistRow(label: String, done: Boolean?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (done == true) Icons.Filled.CheckCircle
            else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint = when (done) {
                true -> TapeColors.Teal
                false -> TapeColors.Record
                null -> TapeColors.Line
            },
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = if (done == null) TapeColors.InkSoft else TapeColors.Ink,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (done == false) {
            Spacer(Modifier.width(8.dp))
            Text("— logged", color = TapeColors.Record, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/* ------------------------------------------------------------------ */
/* Log — the honesty                                                   */
/* ------------------------------------------------------------------ */

@Composable
fun LogScreen(
    entries: List<LogEntry>,
    scopeLabel: String = "Whole library",
    undoMessage: String?,
    onUndo: () -> Unit,
    onSongClick: (SongFile) -> Unit,
) {
    val fixed = entries.count { it.status == LogStatus.FIXED }
    val partial = entries.count { it.status == LogStatus.PARTIAL }
    val flagged = entries.count { it.status == LogStatus.FLAGGED }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(16.dp))
        MonoLabel("TapeDeck · Result log · $scopeLabel")
        Text(if (entries.size == 1) "Song result" else "Done — result log", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(8.dp))

        if (entries.isEmpty()) {
            Text(
                "Nothing here yet. Press RUN and TapeDeck will report back " +
                    "honestly: what it fixed, and what it deliberately left alone.",
                color = TapeColors.InkSoft,
            )
            return@Column
        }

        Card(
            modifier = Modifier.fillMaxWidth()
                .border(1.dp, TapeColors.Line, RoundedCornerShape(16.dp)),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = TapeColors.PaperCard),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SummaryStat("$fixed", "fixed", TapeColors.Teal)
                SummaryStat("$partial", "partial", TapeColors.Amber)
                SummaryStat("$flagged", "need a look", TapeColors.Record)
            }
        }
        Spacer(Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Flagged/partial first, grouped by reason — that is the point
            // of the log. Fixed songs sit quietly at the bottom.
            FlagReason.entries.forEach { reason ->
                val group = entries.filter { reason in it.reasons }
                if (group.isNotEmpty()) {
                    item(key = "header-${reason.name}") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(reason.label, style = MaterialTheme.typography.titleMedium)
                            Box(
                                modifier = Modifier.clip(CircleShape)
                                    .background(TapeColors.Record)
                                    .padding(horizontal = 9.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    "${group.size}",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    items(group, key = { "${reason.name}-${it.song.id}" }) { entry ->
                        LogRow(entry) { onSongClick(entry.song) }
                    }
                }
            }
            val fixedEntries = entries.filter { it.status == LogStatus.FIXED }
            if (fixedEntries.isNotEmpty()) {
                item(key = "header-fixed") {
                    Text(
                        "Fixed songs",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                items(fixedEntries, key = { "fixed-${it.song.id}" }) { entry ->
                    LogRow(entry) { onSongClick(entry.song) }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }

        undoMessage?.let {
            Text(it, color = TapeColors.Teal, modifier = Modifier.padding(vertical = 6.dp))
        }
        OutlinedButton(onClick = onUndo, modifier = Modifier.fillMaxWidth().height(50.dp)) {
            Text("Undo run — restore originals")
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SummaryStat(value: String, label: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = color)
        MonoLabel(label)
    }
}

@Composable
private fun LogRow(entry: LogEntry, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
            .border(1.dp, TapeColors.Line, RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = TapeColors.PaperCard),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                entry.matchedTitle?.let { title ->
                    entry.matchedArtist?.let { "$title — $it" } ?: title
                } ?: entry.song.label,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                entry.song.displayName,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = TapeColors.InkSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(entry.detail, style = MaterialTheme.typography.bodySmall)
            val meta = listOfNotNull(
                entry.confidence?.let { "$it% confident" },
                entry.lyricsTier?.let { tier ->
                    when (tier.name) {
                        "WORD_SYNCED" -> "word-synced"
                        "LINE_SYNCED" -> "line-synced"
                        else -> "plain"
                    } + (entry.lyricsSource?.let { " · $it" } ?: "")
                },
                entry.coverSize?.let { "cover $it" },
            ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, style = MaterialTheme.typography.labelSmall, color = TapeColors.Teal)
            }
        }
    }
}

/* ------------------------------------------------------------------ */
/* Player — word by word, from the embedded lyrics                     */
/* ------------------------------------------------------------------ */

@Composable
fun PlayerScreen(
    song: SongFile?,
    loadLyrics: suspend (SongFile) -> String?,
) {
    val context = LocalContext.current
    var positionMs by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var lyricsText by remember(song?.id) { mutableStateOf<String?>(null) }
    var lyricsLoaded by remember(song?.id) { mutableStateOf(false) }

    val player = remember(song?.id) {
        song?.let {
            try {
                MediaPlayer().apply {
                    setDataSource(context, Uri.parse(it.uri))
                    prepare()
                }
            } catch (e: Exception) {
                null
            }
        }
    }
    DisposableEffect(player) {
        onDispose {
            try {
                player?.stop()
            } catch (e: Exception) {
                // Already stopped.
            }
            player?.release()
        }
    }
    LaunchedEffect(song?.id) {
        playing = false
        positionMs = 0L
        lyricsLoaded = false
        lyricsText = song?.let { loadLyrics(it) }
        lyricsLoaded = true
    }
    LaunchedEffect(playing) {
        while (playing) {
            positionMs = try {
                player?.currentPosition?.toLong() ?: 0L
            } catch (e: Exception) {
                0L
            }
            delay(120)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
            .background(TapeColors.TapeDark)
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        MonoLabel("Now playing · embedded lyrics", color = Color(0xFFB8AC97))
        if (song == null) {
            Spacer(Modifier.height(24.dp))
            Text(
                "Pick a song from the library.\nAfter a Run, its lyrics live inside the file — word by word.",
                color = Color(0xFFF6EFE3),
                style = MaterialTheme.typography.headlineMedium,
            )
            return@Column
        }
        Spacer(Modifier.height(10.dp))
        Text(
            song.label,
            color = Color(0xFFF6EFE3),
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            song.artist?.takeIf { !it.equals("<unknown>", true) } ?: song.displayName,
            color = Color(0xFFB8AC97),
        )
        Spacer(Modifier.height(18.dp))

        val timedLines = remember(lyricsText) {
            lyricsText?.let { Lrc.parse(it) } ?: emptyList()
        }
        Box(modifier = Modifier.weight(1f)) {
            when {
                !lyricsLoaded -> CircularProgressIndicator(
                    color = TapeColors.Record,
                    modifier = Modifier.align(Alignment.Center),
                )
                timedLines.isNotEmpty() -> {
                    val currentIndex = timedLines.indexOfLast { it.startMs <= positionMs }
                    val listState = rememberLazyListState()
                    LaunchedEffect(currentIndex) {
                        if (currentIndex >= 0) {
                            listState.animateScrollToItem(
                                (currentIndex - 2).coerceAtLeast(0),
                            )
                        }
                    }
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(timedLines.size) { index ->
                            val line = timedLines[index]
                            val isCurrent = index == currentIndex
                            if (isCurrent && line.words.size > 1) {
                                // Word-by-word: sung words burn orange.
                                Text(
                                    buildAnnotatedString {
                                        line.words.forEachIndexed { wi, word ->
                                            val sung = word.startMs <= positionMs
                                            withStyle(
                                                SpanStyle(
                                                    color = if (sung) TapeColors.Record
                                                    else Color(0xFFF6EFE3),
                                                    fontWeight = FontWeight.ExtraBold,
                                                ),
                                            ) { append(word.text) }
                                            if (wi < line.words.lastIndex) append(" ")
                                        }
                                    },
                                    fontSize = 27.sp,
                                    lineHeight = 34.sp,
                                    modifier = Modifier.clickable {
                                        player?.seekTo(line.startMs.toInt())
                                        positionMs = line.startMs
                                    },
                                )
                            } else {
                                Text(
                                    line.text,
                                    fontSize = if (isCurrent) 27.sp else 20.sp,
                                    lineHeight = 32.sp,
                                    fontWeight = if (isCurrent) FontWeight.ExtraBold
                                    else FontWeight.Medium,
                                    color = if (isCurrent) Color(0xFFF6EFE3)
                                    else Color(0xFF8A7F6D),
                                    modifier = Modifier.clickable {
                                        player?.seekTo(line.startMs.toInt())
                                        positionMs = line.startMs
                                    },
                                )
                            }
                        }
                    }
                }
                !lyricsText.isNullOrBlank() -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item {
                        Text(
                            lyricsText.orEmpty(),
                            color = Color(0xFFF6EFE3),
                            fontSize = 19.sp,
                            lineHeight = 29.sp,
                        )
                    }
                }
                else -> Text(
                    "No embedded lyrics in this file yet.\nPress RUN and TapeDeck will put them there.",
                    color = Color(0xFFB8AC97),
                    fontSize = 18.sp,
                    lineHeight = 27.sp,
                )
            }
        }

        LinearProgressIndicator(
            progress = {
                if (song.durationMs > 0) {
                    (positionMs.toFloat() / song.durationMs).coerceIn(0f, 1f)
                } else 0f
            },
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
            color = TapeColors.Record,
            trackColor = Color(0xFF3A352D),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatDuration(positionMs), color = Color(0xFFB8AC97))
            Text("-${formatDuration((song.durationMs - positionMs).coerceAtLeast(0))}",
                color = Color(0xFFB8AC97))
        }
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Button(
                onClick = {
                    if (playing) {
                        player?.pause()
                        playing = false
                    } else {
                        player?.start()
                        playing = true
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = TapeColors.Record),
                shape = CircleShape,
                modifier = Modifier.size(68.dp),
            ) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play",
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

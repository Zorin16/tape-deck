package app.tapedeck.core

import android.content.Context
import app.tapedeck.data.FlagReason
import app.tapedeck.data.LogEntry
import app.tapedeck.data.LogStatus
import app.tapedeck.data.LyricsTier
import app.tapedeck.data.RunPhase
import app.tapedeck.data.RunState
import app.tapedeck.data.SongChecklist
import app.tapedeck.data.SongFile
import app.tapedeck.net.CoverProviders
import app.tapedeck.net.IdentifyProviders
import app.tapedeck.net.LyricsProviders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The heart of TapeDeck: press RUN, and songs are arranged one by one.
 *
 * Per song: identify -> confidence gate -> cover -> lyrics -> tags -> embed.
 *  - Identity below 90%: nothing is written. The song goes to the log as
 *    "not confident" — no wrong lyrics, no wrong poster, ever.
 *  - Identity sure but cover/lyrics missing: the rest is still applied and
 *    the missing piece is logged (partial success, honestly reported).
 *  - Pause/Stop are honoured between songs; a song is never half-written.
 */
class RunEngine(private val context: Context) {

    private val _state = MutableStateFlow(RunState())
    val state: StateFlow<RunState> = _state.asStateFlow()

    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log.asStateFlow()

    private var job: Job? = null
    @Volatile private var pauseRequested = false
    @Volatile private var stopRequested = false

    val isRunning: Boolean get() = job?.isActive == true

    /**
     * Runs the pipeline over [songs] one by one. The same engine serves the
     * whole library, a single song, a user selection, and a whole folder —
     * [scopeLabel] just says which, for the Running/Log screens.
     */
    fun start(
        scope: CoroutineScope,
        songs: List<SongFile>,
        scopeLabel: String = "Whole library",
    ) {
        if (isRunning || songs.isEmpty()) return
        pauseRequested = false
        stopRequested = false
        _log.value = emptyList()
        val runId = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        _state.value = RunState(
            phase = RunPhase.RUNNING,
            scopeLabel = scopeLabel,
            total = songs.size,
        )

        job = scope.launch(Dispatchers.Default) {
            val backups = mutableListOf<RunStore.BackupRecord>()
            var fixed = 0
            var partial = 0
            var flagged = 0

            for ((index, song) in songs.withIndex()) {
                if (stopRequested || !isActive) break
                while (pauseRequested && !stopRequested) {
                    _state.update { it.copy(phase = RunPhase.PAUSED) }
                    delay(300)
                }
                if (stopRequested) break
                _state.update {
                    it.copy(
                        phase = RunPhase.RUNNING,
                        index = index + 1,
                        current = song,
                        checklist = SongChecklist(),
                        currentNote = "Identifying…",
                        fixed = fixed, partial = partial, flagged = flagged,
                    )
                }

                val entry = processSong(song, runId, backups)
                _log.update { it + entry }
                when (entry.status) {
                    LogStatus.FIXED -> fixed++
                    LogStatus.PARTIAL -> partial++
                    LogStatus.FLAGGED -> flagged++
                }
                _state.update {
                    it.copy(fixed = fixed, partial = partial, flagged = flagged)
                }
                // Be polite to free providers; also keeps the UI readable.
                delay(250)
            }

            withContext(Dispatchers.IO) {
                RunStore.saveManifest(context, runId, backups)
            }
            _state.update {
                it.copy(
                    phase = if (stopRequested) RunPhase.STOPPED else RunPhase.DONE,
                    current = null,
                    currentNote = "",
                    fixed = fixed, partial = partial, flagged = flagged,
                )
            }
        }
    }

    fun pause() {
        pauseRequested = true
    }

    fun resume() {
        pauseRequested = false
        _state.update { if (it.phase == RunPhase.PAUSED) it.copy(phase = RunPhase.RUNNING) else it }
    }

    fun stop() {
        stopRequested = true
        pauseRequested = false
    }

    private fun checklist(update: SongChecklist.() -> SongChecklist, note: String) {
        _state.update { it.copy(checklist = it.checklist.update(), currentNote = note) }
    }

    private suspend fun processSong(
        song: SongFile,
        runId: String,
        backups: MutableList<RunStore.BackupRecord>,
    ): LogEntry {
        // 1. Identify.
        val candidates = try {
            IdentifyProviders.identify(song)
        } catch (e: Exception) {
            emptyList()
        }
        val best = candidates.firstOrNull()
        if (best == null) {
            checklist({ copy(identified = false) }, "No catalogue match")
            return LogEntry(
                song = song,
                status = LogStatus.FLAGGED,
                reasons = listOf(FlagReason.NO_MATCH),
                detail = "No match in iTunes, Deezer or MusicBrainz. Left untouched.",
            )
        }

        // 2. Confidence gate. Below 90 we do not guess.
        val durationDiff = Matcher.durationDiffSeconds(song, best)
        if (best.score < Matcher.AUTO_APPLY_THRESHOLD) {
            checklist({ copy(identified = false) }, "Only ${best.score}% confident — skipping")
            val reasons = mutableListOf(FlagReason.LOW_CONFIDENCE)
            if (durationDiff != null && durationDiff > 10) reasons += FlagReason.DURATION_MISMATCH
            return LogEntry(
                song = song,
                status = LogStatus.FLAGGED,
                reasons = reasons,
                detail = "Best guess was \"${best.title}\" by ${best.artist} " +
                    "(${best.score}% confident). Not applied — could be the wrong recording.",
                matchedTitle = best.title,
                matchedArtist = best.artist,
                confidence = best.score,
            )
        }
        checklist(
            { copy(identified = true) },
            "${best.title} — ${best.artist} (${best.score}% confident)",
        )

        val reasons = mutableListOf<FlagReason>()

        // 3. High-resolution cover, verified.
        val cover = try {
            CoverProviders.fetch(best)
        } catch (e: Exception) {
            null
        }
        when {
            cover == null -> {
                reasons += FlagReason.NO_COVER
                checklist({ copy(cover = false) }, "No cover found")
            }
            cover.width < CoverProviders.HIGH_RES_TARGET -> {
                reasons += FlagReason.LOW_RES_COVER
                checklist(
                    { copy(cover = true) },
                    "Cover ${cover.width}×${cover.height} (below high-res target)",
                )
            }
            else -> checklist(
                { copy(cover = true) },
                "Cover ${cover.width}×${cover.height} verified",
            )
        }

        // 4. Lyrics waterfall: word-synced -> line-synced -> plain.
        val lyrics = try {
            LyricsProviders.fetch(best, song.durationMs)
        } catch (e: Exception) {
            null
        }
        when {
            lyrics == null -> {
                reasons += FlagReason.NO_LYRICS
                checklist({ copy(lyrics = false) }, "No lyrics found")
            }
            lyrics.tier == LyricsTier.PLAIN -> {
                reasons += FlagReason.PLAIN_ONLY
                checklist({ copy(lyrics = true) }, "Plain lyrics from ${lyrics.source}")
            }
            lyrics.tier == LyricsTier.WORD_SYNCED ->
                checklist({ copy(lyrics = true) }, "Word-synced lyrics from ${lyrics.source}")
            else ->
                checklist({ copy(lyrics = true) }, "Line-synced lyrics from ${lyrics.source}")
        }

        // 5. Write tags + cover + lyrics into the file (backup first).
        if (!song.isMp3) {
            checklist({ copy(tags = false, embedded = false) }, "Format not writable yet")
            return LogEntry(
                song = song,
                status = LogStatus.FLAGGED,
                reasons = reasons + FlagReason.UNSUPPORTED_FORMAT,
                detail = "Identified as \"${best.title}\" by ${best.artist}, but " +
                    "${song.displayName.substringAfterLast('.', "this format").uppercase()} " +
                    "writing is not supported in v1. Left untouched.",
                matchedTitle = best.title,
                matchedArtist = best.artist,
                confidence = best.score,
                lyricsSource = lyrics?.source,
                lyricsTier = lyrics?.tier,
                coverSize = cover?.let { "${it.width}×${it.height}" },
            )
        }

        val outcome = withContext(Dispatchers.IO) {
            TagWriter.write(context, song, best, lyrics, cover, runId)
        }
        return when (outcome) {
            is TagWriter.WriteOutcome.Success -> {
                backups += RunStore.BackupRecord(song.uri, outcome.backupPath, song.displayName)
                checklist({ copy(tags = true, embedded = true) }, "Embedded in file")
                LogEntry(
                    song = song,
                    status = if (reasons.isEmpty()) LogStatus.FIXED else LogStatus.PARTIAL,
                    reasons = reasons,
                    detail = buildDetail(best.title, best.artist, lyrics?.source, cover?.width),
                    matchedTitle = best.title,
                    matchedArtist = best.artist,
                    confidence = best.score,
                    lyricsSource = lyrics?.source,
                    lyricsTier = lyrics?.tier,
                    coverSize = cover?.let { "${it.width}×${it.height}" },
                )
            }
            is TagWriter.WriteOutcome.Failure -> {
                checklist({ copy(tags = false, embedded = false) }, outcome.reason)
                LogEntry(
                    song = song,
                    status = LogStatus.FLAGGED,
                    reasons = reasons + FlagReason.WRITE_FAILED,
                    detail = "Identified as \"${best.title}\" by ${best.artist}, " +
                        "but writing failed: ${outcome.reason}. Original kept safe.",
                    matchedTitle = best.title,
                    matchedArtist = best.artist,
                    confidence = best.score,
                )
            }
        }
    }

    private fun buildDetail(title: String, artist: String, lyricsSource: String?, coverWidth: Int?): String {
        val parts = mutableListOf("\"$title\" by $artist")
        lyricsSource?.let { parts += "lyrics from $it" }
        coverWidth?.let { parts += "${it}px cover" }
        return parts.joinToString(" · ")
    }
}

package app.tapedeck.data

/** One audio file found on the phone or SD card through MediaStore. */
data class SongFile(
    val id: Long,
    val uri: String,
    val displayName: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val sizeBytes: Long,
    val relativePath: String?,
    val mimeType: String?,
    /** true when MediaStore says the file lives on a removable volume. */
    val onSdCard: Boolean,
) {
    val isMp3: Boolean
        get() = mimeType?.contains("mpeg") == true ||
            displayName.endsWith(".mp3", ignoreCase = true)

    /** Best human label we have before identification. */
    val label: String
        get() = title?.takeIf { it.isNotBlank() }
            ?: displayName.substringBeforeLast('.')

    /**
     * Folder this song lives in, for the Folders view / "Run folder".
     * Derived from MediaStore RELATIVE_PATH (e.g. "Music/Old Songs/"),
     * prefixed with the volume so phone and SD-card folders with the same
     * path stay separate. Null/blank paths (old Android) group together.
     */
    val folderKey: String
        get() = (if (onSdCard) "sd:" else "phone:") +
            (relativePath?.trim('/')?.takeIf { it.isNotBlank() } ?: "")

    /** Human folder label, e.g. "SD card · Music/Old Songs". */
    val folderLabel: String
        get() {
            val path = relativePath?.trim('/')?.takeIf { it.isNotBlank() }
            val volume = if (onSdCard) "SD card" else "Phone"
            return if (path == null) "$volume · (root / unknown folder)"
            else "$volume · $path"
        }

    /** Just the folder's own name, e.g. "Old Songs". */
    val folderName: String
        get() = relativePath?.trim('/')?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() } ?: "Unknown folder"
}

/** A catalogue match for a [SongFile], scored 0..100 by [app.tapedeck.core.Matcher]. */
data class Candidate(
    val title: String,
    val artist: String,
    val album: String?,
    val year: String?,
    val trackNumber: Int?,
    val durationMs: Long?,
    val isrc: String?,
    val appleId: Long?,
    val musicBrainzReleaseId: String?,
    val artworkUrl: String?,
    val source: String,
    var score: Int = 0,
)

enum class LyricsTier { WORD_SYNCED, LINE_SYNCED, PLAIN }

data class LyricsResult(
    /** Enhanced LRC (word timings), line LRC, or plain text, ready to embed. */
    val embedText: String,
    /** Original TTML when the source provided it; kept for the player/log. */
    val ttml: String?,
    val tier: LyricsTier,
    val source: String,
    /** e.g. "Lyrics from Unison · submitted by name" — required attribution. */
    val credit: String?,
)

data class CoverResult(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val source: String,
    val mimeType: String,
) {
    override fun equals(other: Any?): Boolean =
        other is CoverResult && width == other.width && height == other.height &&
            source == other.source && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * width + height
}

enum class LogStatus { FIXED, PARTIAL, FLAGGED }

enum class FlagReason(val label: String) {
    NO_COVER("No cover found"),
    LOW_RES_COVER("Cover below high-res target"),
    NO_LYRICS("No lyrics found"),
    PLAIN_ONLY("Plain lyrics only"),
    LOW_CONFIDENCE("Not confident — left untouched"),
    NO_MATCH("No catalogue match"),
    UNSUPPORTED_FORMAT("Format not writable yet"),
    WRITE_FAILED("Could not write file"),
    DURATION_MISMATCH("Duration mismatch"),
}

/** One row of the end-of-run result log. */
data class LogEntry(
    val song: SongFile,
    val status: LogStatus,
    val reasons: List<FlagReason>,
    val detail: String,
    val matchedTitle: String? = null,
    val matchedArtist: String? = null,
    val confidence: Int? = null,
    val lyricsSource: String? = null,
    val lyricsTier: LyricsTier? = null,
    val coverSize: String? = null,
)

/** Live checklist shown on the Running screen for the current song. */
data class SongChecklist(
    val identified: Boolean? = null,
    val cover: Boolean? = null,
    val lyrics: Boolean? = null,
    val tags: Boolean? = null,
    val embedded: Boolean? = null,
)

enum class RunPhase { IDLE, RUNNING, PAUSED, DONE, STOPPED }

data class RunState(
    val phase: RunPhase = RunPhase.IDLE,
    /** What this run covers: "Whole library", "Selected songs", a folder, one song. */
    val scopeLabel: String = "Whole library",
    val index: Int = 0,
    val total: Int = 0,
    val current: SongFile? = null,
    val checklist: SongChecklist = SongChecklist(),
    val currentNote: String = "",
    val fixed: Int = 0,
    val partial: Int = 0,
    val flagged: Int = 0,
)

package app.tapedeck.core

import android.content.Context
import android.net.Uri
import app.tapedeck.data.Candidate
import app.tapedeck.data.CoverResult
import app.tapedeck.data.LyricsResult
import app.tapedeck.data.SongFile
import com.mpatric.mp3agic.ID3v24Tag
import com.mpatric.mp3agic.Mp3File
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Writes tags + lyrics + cover into the actual audio file.
 *
 * Safety model:
 *  - The original bytes are backed up before anything is touched.
 *  - Editing happens on a temp copy; the library file is replaced only
 *    after the edited copy parses cleanly.
 *  - v1 writes MP3 (ID3v2.4 via mp3agic). Other formats are flagged in
 *    the log as "not writable yet" rather than risking corruption.
 *  - Writes go through MediaStore; on Android 11+ the UI first asks for
 *    write consent with MediaStore.createWriteRequest. If consent is
 *    missing, the write fails cleanly and the song is flagged.
 */
object TagWriter {

    sealed class WriteOutcome {
        data class Success(val backupPath: String) : WriteOutcome()
        data class Failure(val reason: String) : WriteOutcome()
    }

    private fun backupDir(context: Context, runId: String): File =
        File(context.getExternalFilesDir(null), "backups/$runId").apply { mkdirs() }

    fun write(
        context: Context,
        song: SongFile,
        candidate: Candidate,
        lyrics: LyricsResult?,
        cover: CoverResult?,
        runId: String,
    ): WriteOutcome {
        if (!song.isMp3) {
            return WriteOutcome.Failure("Only MP3 writing is supported in v1")
        }
        val resolver = context.contentResolver
        val uri = Uri.parse(song.uri)
        val workDir = File(context.cacheDir, "tapedeck-work").apply { mkdirs() }
        val originalCopy = File(workDir, "orig-${song.id}.mp3")
        val editedCopy = File(workDir, "edit-${song.id}.mp3")

        return try {
            // 1. Copy the library file out; this copy is also the backup.
            resolver.openInputStream(uri)?.use { input ->
                originalCopy.outputStream().use { input.copyTo(it) }
            } ?: return WriteOutcome.Failure("Could not read file")

            val backup = File(backupDir(context, runId), "${song.id}-${song.displayName}")
            originalCopy.copyTo(backup, overwrite = true)

            // 2. Edit tags on the copy.
            val mp3 = Mp3File(originalCopy.absolutePath)
            val tag: ID3v24Tag = if (mp3.hasId3v2Tag() && mp3.id3v2Tag is ID3v24Tag) {
                mp3.id3v2Tag as ID3v24Tag
            } else {
                ID3v24Tag().also { fresh -> mp3.id3v2Tag = fresh }
            }
            tag.title = candidate.title
            tag.artist = candidate.artist
            candidate.album?.let { tag.album = it }
            candidate.year?.let { tag.year = it }
            candidate.trackNumber?.let { tag.track = it.toString() }
            lyrics?.let { tag.lyrics = it.embedText }
            cover?.let { tag.setAlbumImage(it.bytes, it.mimeType) }
            val credit = listOfNotNull(
                lyrics?.credit,
                cover?.let { "Cover: ${it.source} ${it.width}×${it.height}" },
                "Organized by TapeDeck",
            ).joinToString(" · ")
            tag.comment = credit

            if (editedCopy.exists()) editedCopy.delete()
            mp3.save(editedCopy.absolutePath)

            // 3. Verify the edited file parses before replacing the original.
            Mp3File(editedCopy.absolutePath)

            // 4. Replace the library file in place.
            resolver.openOutputStream(uri, "wt")?.use { output ->
                editedCopy.inputStream().use { it.copyTo(output) }
            } ?: return WriteOutcome.Failure("Could not open file for writing")

            WriteOutcome.Success(backup.absolutePath)
        } catch (e: SecurityException) {
            WriteOutcome.Failure("Write permission not granted for this file")
        } catch (e: Exception) {
            WriteOutcome.Failure(e.message ?: "Unknown write error")
        } finally {
            originalCopy.delete()
            editedCopy.delete()
        }
    }

    /** Reads embedded USLT lyrics back (player screen). MP3 only in v1. */
    fun readEmbeddedLyrics(context: Context, song: SongFile): String? {
        if (!song.isMp3) return null
        val temp = File(context.cacheDir, "read-${song.id}.mp3")
        return try {
            context.contentResolver.openInputStream(Uri.parse(song.uri))?.use { input ->
                temp.outputStream().use { input.copyTo(it) }
            } ?: return null
            val mp3 = Mp3File(temp.absolutePath)
            if (mp3.hasId3v2Tag()) mp3.id3v2Tag.lyrics else null
        } catch (e: Exception) {
            null
        } finally {
            temp.delete()
        }
    }
}

/**
 * Persists the last run's backup manifest so "Undo run" can restore every
 * original file byte-for-byte.
 */
object RunStore {

    data class BackupRecord(val songUri: String, val backupPath: String, val displayName: String)

    private fun manifestFile(context: Context): File =
        File(context.filesDir, "last-run-manifest.json")

    fun saveManifest(context: Context, runId: String, records: List<BackupRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(
                JSONObject()
                    .put("uri", record.songUri)
                    .put("backup", record.backupPath)
                    .put("name", record.displayName),
            )
        }
        manifestFile(context).writeText(
            JSONObject().put("runId", runId).put("records", array).toString(),
        )
    }

    fun loadManifest(context: Context): List<BackupRecord> {
        val file = manifestFile(context)
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONObject(file.readText()).optJSONArray("records") ?: return emptyList()
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                BackupRecord(
                    songUri = obj.optString("uri"),
                    backupPath = obj.optString("backup"),
                    displayName = obj.optString("name"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Restores originals. Returns how many files were put back. */
    fun undoLastRun(context: Context): Int {
        var restored = 0
        for (record in loadManifest(context)) {
            val backup = File(record.backupPath)
            if (!backup.exists()) continue
            try {
                context.contentResolver.openOutputStream(Uri.parse(record.songUri), "wt")
                    ?.use { output -> backup.inputStream().use { it.copyTo(output) } }
                    ?: continue
                restored++
            } catch (e: Exception) {
                // Keep going; one locked file must not block the rest.
            }
        }
        if (restored > 0) manifestFile(context).delete()
        return restored
    }
}

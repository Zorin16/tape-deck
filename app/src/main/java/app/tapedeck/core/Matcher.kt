package app.tapedeck.core

import app.tapedeck.data.Candidate
import app.tapedeck.data.SongFile
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max

/**
 * Decides whether a catalogue candidate really is the file on disk.
 *
 * The rule above all rules: no wrong lyrics, no wrong poster. A candidate
 * must score >= [AUTO_APPLY_THRESHOLD] before TapeDeck writes anything.
 * Below that the song is skipped and explained in the result log.
 */
object Matcher {

    const val AUTO_APPLY_THRESHOLD = 90

    /** Words that mean "a different recording", not decoration. */
    private val versionWords = listOf(
        "remix", "live", "acoustic", "reprise", "instrumental", "karaoke",
        "slowed", "sped up", "nightcore", "cover", "unplugged", "demo",
        "remaster", "radio edit", "extended", "lofi", "lo-fi", "reverb",
    )

    /** Filename junk that carries no identity. */
    private val junkWords = setOf(
        "final", "copy", "new", "old", "song", "songs", "mp3", "m4a", "flac",
        "128kbps", "192kbps", "256kbps", "320kbps", "kbps", "www", "com",
        "download", "downloaded", "lyrics", "lyric", "official", "video",
        "audio", "full", "hd", "hq", "best", "of", "the", "a", "an",
    )

    /** Lowercase, strip accents/diacritics, drop punctuation. Keeps other scripts intact. */
    fun normalize(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        val noMarks = decomposed.replace(Regex("\\p{Mn}+"), "")
        return noMarks
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Turn a messy filename into search terms:
     * "01 - tum_hi_ho_final2 [320kbps].mp3" -> "tum hi ho"
     */
    fun cleanFilename(displayName: String): String {
        var name = displayName.substringBeforeLast('.')
        name = name.replace(Regex("[_\\-]+"), " ")
        name = name.replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
        name = name.replace(Regex("^\\s*\\d{1,3}\\s+"), " ")
        val tokens = normalize(name).split(' ')
            .filter { it.isNotBlank() && it !in junkWords && !it.all { c -> c.isDigit() } }
        return tokens.joinToString(" ")
    }

    /** Search query for catalogues: prefer real tags, fall back to filename. */
    fun searchQuery(song: SongFile): String {
        val artist = song.artist?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
        val title = song.title?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
        return when {
            title != null && artist != null -> "$artist $title"
            title != null -> title
            else -> cleanFilename(song.displayName)
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }

    /** 0..1 similarity: max of edit-distance ratio and token overlap. */
    fun similarity(aRaw: String?, bRaw: String?): Double {
        val a = normalize(aRaw)
        val b = normalize(bRaw)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (a.contains(b) || b.contains(a)) return 0.92
        val editRatio = 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)
        val aTokens = a.split(' ').toSet()
        val bTokens = b.split(' ').toSet()
        val jaccard = aTokens.intersect(bTokens).size.toDouble() /
            aTokens.union(bTokens).size.coerceAtLeast(1)
        return max(editRatio, jaccard)
    }

    private fun hasVersionWord(text: String): String? {
        val n = " ${normalize(text)} "
        return versionWords.firstOrNull { n.contains(" $it ") || n.contains(" $it") }
    }

    /**
     * Score a candidate 0..100 against the file.
     * Weights renormalize over the fields we actually know, so a file with
     * only a filename can still reach 90 on an exact title + duration match,
     * but a wrong-version recording (live/remix/…) is heavily penalized.
     */
    fun score(song: SongFile, candidate: Candidate): Int {
        val fileTitle = song.title?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
            ?: cleanFilename(song.displayName)
        val fileArtist = song.artist?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
        val fileAlbum = song.album?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }

        var weighted = 0.0
        var totalWeight = 0.0

        // Title: the strongest signal we have.
        weighted += similarity(fileTitle, candidate.title) * 45
        totalWeight += 45

        if (fileArtist != null) {
            weighted += similarity(fileArtist, candidate.artist) * 25
            totalWeight += 25
        } else {
            // No artist tag: does the filename mention the candidate artist?
            val inName = similarity(cleanFilename(song.displayName), candidate.artist)
            if (inName > 0.5) {
                weighted += inName * 15
                totalWeight += 15
            }
        }

        if (fileAlbum != null && candidate.album != null) {
            weighted += similarity(fileAlbum, candidate.album) * 10
            totalWeight += 10
        }

        // Duration: lyrics timing is only trustworthy for the same recording.
        val candDuration = candidate.durationMs
        if (candDuration != null && candDuration > 0 && song.durationMs > 0) {
            val diffSec = abs(song.durationMs - candDuration) / 1000.0
            val durationScore = when {
                diffSec <= 2 -> 1.0
                diffSec <= 5 -> 0.85
                diffSec <= 10 -> 0.55
                diffSec <= 20 -> 0.25
                else -> 0.0
            }
            weighted += durationScore * 20
            totalWeight += 20
        }

        var score = if (totalWeight == 0.0) 0 else (weighted / totalWeight * 100).toInt()

        // Wrong-version guard: "Tum Hi Ho (Live)" must not fix "Tum Hi Ho".
        val fileVersion = hasVersionWord(fileTitle + " " + song.displayName)
        val candVersion = hasVersionWord(candidate.title)
        if (fileVersion != candVersion) score -= 25

        return score.coerceIn(0, 100)
    }

    fun durationDiffSeconds(song: SongFile, candidate: Candidate): Long? {
        val d = candidate.durationMs ?: return null
        if (d <= 0 || song.durationMs <= 0) return null
        return abs(song.durationMs - d) / 1000
    }
}

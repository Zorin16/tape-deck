package app.tapedeck.net

import app.tapedeck.core.Matcher
import app.tapedeck.data.Candidate
import app.tapedeck.data.SongFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * "Name that song": three free catalogues, asked in parallel.
 *
 * - iTunes Search (regional storefronts, because a Hindi/Urdu/Arabic/Spanish
 *   catalogue is not the US catalogue) — also gives the Apple ID and the
 *   3000px artwork URL.
 * - Deezer public API — no key, good ISRC/duration data, 1000px cover fallback.
 * - MusicBrainz — open data, release IDs for Cover Art Archive originals.
 *
 * Candidates are merged, de-duplicated and scored by [Matcher]. Only a
 * score >= 90 is ever auto-applied.
 */
object IdentifyProviders {

    private val storefronts = listOf("IN", "PK", "AE", "ES", "US")

    suspend fun identify(song: SongFile): List<Candidate> = coroutineScope {
        val query = Matcher.searchQuery(song)
        if (query.isBlank()) return@coroutineScope emptyList()

        val itunes = async(Dispatchers.IO) { searchItunes(query) }
        val deezer = async(Dispatchers.IO) { searchDeezer(query) }
        val musicBrainz = async(Dispatchers.IO) { searchMusicBrainz(song, query) }

        val all = itunes.await() + deezer.await() + musicBrainz.await()
        all.forEach { it.score = Matcher.score(song, it) }

        // De-duplicate the same recording coming back from several sources,
        // keeping the richest record (ISRC / artwork / Apple ID wins).
        val byKey = LinkedHashMap<String, Candidate>()
        for (c in all.sortedByDescending { it.score }) {
            val key = listOf(
                Matcher.normalize(c.title),
                Matcher.normalize(c.artist),
                Matcher.normalize(c.album),
            ).joinToString("|")
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = c
            } else {
                byKey[key] = existing.copy(
                    isrc = existing.isrc ?: c.isrc,
                    appleId = existing.appleId ?: c.appleId,
                    musicBrainzReleaseId = existing.musicBrainzReleaseId ?: c.musicBrainzReleaseId,
                    artworkUrl = existing.artworkUrl ?: c.artworkUrl,
                    durationMs = existing.durationMs ?: c.durationMs,
                    year = existing.year ?: c.year,
                    trackNumber = existing.trackNumber ?: c.trackNumber,
                    score = maxOf(existing.score, c.score),
                )
            }
        }
        byKey.values.sortedByDescending { it.score }
    }

    private fun searchItunes(query: String): List<Candidate> {
        // Try regional storefronts in order; stop at the first with results
        // to stay polite to Apple's ~20 req/min soft limit.
        for (country in storefronts) {
            val json = Http.getJson(
                "https://itunes.apple.com/search",
                mapOf(
                    "term" to query,
                    "media" to "music",
                    "entity" to "song",
                    "limit" to "8",
                    "country" to country,
                ),
            ) ?: continue
            val results = json.optJSONArray("results") ?: continue
            if (results.length() == 0) continue
            val out = mutableListOf<Candidate>()
            for (i in 0 until results.length()) {
                val r = results.optJSONObject(i) ?: continue
                val title = r.optString("trackName")
            if (title.isBlank()) continue
                out += Candidate(
                    title = title,
                    artist = r.optString("artistName"),
                    album = r.optString("collectionName").ifBlank { null },
                    year = r.optString("releaseDate").take(4).ifBlank { null },
                    trackNumber = r.optInt("trackNumber").takeIf { it > 0 },
                    durationMs = r.optLong("trackTimeMillis").takeIf { it > 0 },
                    isrc = null,
                    appleId = r.optLong("trackId").takeIf { it > 0 },
                    musicBrainzReleaseId = null,
                    artworkUrl = r.optString("artworkUrl100").ifBlank { null },
                    source = "iTunes ($country)",
                )
            }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    private fun searchDeezer(query: String): List<Candidate> {
        val json = Http.getJson(
            "https://api.deezer.com/search",
            mapOf("q" to query, "limit" to "8"),
        ) ?: return emptyList()
        val data = json.optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<Candidate>()
        for (i in 0 until data.length()) {
            val r = data.optJSONObject(i) ?: continue
            val title = r.optString("title")
            if (title.isBlank()) continue
            val album = r.optJSONObject("album")
            out += Candidate(
                title = title,
                artist = r.optJSONObject("artist")?.optString("name") ?: "",
                album = album?.optString("title")?.ifBlank { null },
                year = null,
                trackNumber = null,
                durationMs = r.optLong("duration").takeIf { it > 0 }?.times(1000),
                isrc = r.optString("isrc").ifBlank { null },
                appleId = null,
                musicBrainzReleaseId = null,
                artworkUrl = album?.optString("cover_xl")?.ifBlank { null },
                source = "Deezer",
            )
        }
        return out
    }

    private fun searchMusicBrainz(song: SongFile, query: String): List<Candidate> {
        // Fielded search when we have tags, free text otherwise.
        val title = song.title?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
        val artist = song.artist?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
        val mbQuery = if (title != null && artist != null) {
            "recording:\"$title\" AND artist:\"$artist\""
        } else {
            query
        }
        val json = Http.getJson(
            "https://musicbrainz.org/ws/2/recording",
            mapOf("query" to mbQuery, "fmt" to "json", "limit" to "8"),
        ) ?: return emptyList()
        val recordings = json.optJSONArray("recordings") ?: return emptyList()
        val out = mutableListOf<Candidate>()
        for (i in 0 until recordings.length()) {
            val r = recordings.optJSONObject(i) ?: continue
            val titleText = r.optString("title")
            if (titleText.isBlank()) continue
            val credits = r.optJSONArray("artist-credit")
            val artistText = buildString {
                if (credits != null) {
                    for (j in 0 until credits.length()) {
                        val credit = credits.optJSONObject(j) ?: continue
                        append(credit.optString("name"))
                        append(credit.optString("joinphrase"))
                    }
                }
            }.trim()
            val release = r.optJSONArray("releases")?.optJSONObject(0)
            val isrcs = r.optJSONArray("isrcs")
            out += Candidate(
                title = titleText,
                artist = artistText,
                album = release?.optString("title")?.ifBlank { null },
                year = release?.optString("date")?.take(4)?.ifBlank { null },
                trackNumber = release?.optJSONArray("media")
                    ?.optJSONObject(0)?.optJSONArray("track")
                    ?.optJSONObject(0)?.optInt("number")?.takeIf { it > 0 },
                durationMs = r.optLong("length").takeIf { it > 0 },
                isrc = isrcs?.optString(0)?.ifBlank { null },
                appleId = null,
                musicBrainzReleaseId = release?.optString("id")?.ifBlank { null },
                artworkUrl = null,
                source = "MusicBrainz",
            )
        }
        return out
    }

    /** Cover Art Archive original for a MusicBrainz release, if one exists. */
    suspend fun coverArtArchiveUrl(releaseId: String): String? = withContext(Dispatchers.IO) {
        // /front redirects to the full-resolution front cover.
        "https://coverartarchive.org/release/$releaseId/front"
    }
}

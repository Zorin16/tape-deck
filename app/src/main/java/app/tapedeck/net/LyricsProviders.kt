package app.tapedeck.net

import app.tapedeck.core.Ttml
import app.tapedeck.data.Candidate
import app.tapedeck.data.LyricsResult
import app.tapedeck.data.LyricsTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Lyrics waterfall, in the user's exact priority order:
 *
 *  1. Apple-style word-synced TTML — Unison richsync, lrc.red (by ISRC),
 *     BetterLyrics cached TTML.
 *  2. Line-synced LRC — Unison linesync/LRC, LRCLIB synced.
 *  3. Plain lyrics — Unison plain, LRCLIB plain.
 *
 * All of these are free to read. Unison requires crediting Unison and the
 * submitter, so the credit travels with the result into the file comment
 * and the result log. A provider that is down or has no match simply
 * yields null and the waterfall continues.
 */
object LyricsProviders {

    suspend fun fetch(candidate: Candidate, fileDurationMs: Long): LyricsResult? =
        withContext(Dispatchers.IO) {
            val durationSec = ((candidate.durationMs ?: fileDurationMs) / 1000).toInt()

            // Tier 1: word-synced.
            unison(candidate, durationSec)?.takeIf { it.tier == LyricsTier.WORD_SYNCED }
                ?.let { return@withContext it }
            candidate.isrc?.let { isrc ->
                lrcRed(isrc)?.let { return@withContext it }
            }
            betterLyrics(candidate, durationSec)?.let { return@withContext it }

            // Tier 2 + 3: line-synced, then plain. Unison may already have
            // answered with a lower tier above; ask again and accept it now.
            unison(candidate, durationSec)?.let { return@withContext it }
            lrclib(candidate, durationSec)
        }

    private fun unison(candidate: Candidate, durationSec: Int): LyricsResult? {
        // ISRC is the exact-recording key; song+artist is the fallback.
        val attempts = mutableListOf<Map<String, String>>()
        candidate.isrc?.let { attempts += mapOf("isrc" to it) }
        candidate.appleId?.let { attempts += mapOf("apple_music" to it.toString()) }
        attempts += buildMap {
            put("song", candidate.title)
            put("artist", candidate.artist)
            candidate.album?.let { put("album", it) }
            if (durationSec > 0) put("duration", durationSec.toString())
        }

        for (params in attempts) {
            val json = Http.getJson("https://unison.betterlyrics.org/lyrics", params)
                ?: continue
            if (!json.optBoolean("success")) continue
            val data = json.optJSONObject("data") ?: continue
            val body = data.optString("lyrics")
            if (body.isBlank()) continue
            val format = data.optString("format")
            val syncType = data.optString("syncType")
            val submitter = data.optJSONObject("submitter")?.optString("displayName")
            val credit = buildString {
                append("Lyrics from Unison")
                if (!submitter.isNullOrBlank()) append(" · submitted by $submitter")
            }
            return when {
                format == "ttml" -> {
                    val lines = Ttml.parse(body)
                    if (lines.isEmpty()) continue
                    val word = syncType == "richsync" || Ttml.hasWordTiming(lines)
                    LyricsResult(
                        embedText = if (word) Ttml.toEnhancedLrc(lines) else Ttml.toLineLrc(lines),
                        ttml = body,
                        tier = if (word) LyricsTier.WORD_SYNCED else LyricsTier.LINE_SYNCED,
                        source = "Unison",
                        credit = credit,
                    )
                }
                format == "lrc" -> LyricsResult(
                    embedText = body,
                    ttml = null,
                    tier = LyricsTier.LINE_SYNCED,
                    source = "Unison",
                    credit = credit,
                )
                else -> LyricsResult(
                    embedText = body,
                    ttml = null,
                    tier = LyricsTier.PLAIN,
                    source = "Unison",
                    credit = credit,
                )
            }
        }
        return null
    }

    private fun lrcRed(isrc: String): LyricsResult? {
        // Word/line TTML filed under the recording's ISRC. Their terms ask
        // for an identifying User-Agent (Http sends one) and a credit.
        val body = Http.getString("https://lrc.red/s/$isrc.ttml") ?: return null
        if (!body.contains("<tt")) return null
        val lines = Ttml.parse(body)
        if (lines.isEmpty()) return null
        val word = Ttml.hasWordTiming(lines)
        return LyricsResult(
            embedText = if (word) Ttml.toEnhancedLrc(lines) else Ttml.toLineLrc(lines),
            ttml = body,
            tier = if (word) LyricsTier.WORD_SYNCED else LyricsTier.LINE_SYNCED,
            source = "lrc.red",
            credit = "Lyrics from lrc.red",
        )
    }

    private fun betterLyrics(candidate: Candidate, durationSec: Int): LyricsResult? {
        // Cached responses are free and keyless; a cache miss may 401, which
        // Http turns into null and the waterfall moves on. Never the only
        // word-synced source — by design.
        val params = buildMap {
            put("song", candidate.title)
            put("artist", candidate.artist)
            candidate.album?.let { put("album", it) }
            if (durationSec > 0) put("duration", durationSec.toString())
        }
        val body = Http.getString("https://api.betterlyrics.org/getLyrics", params)
            ?: return null
        val ttml = when {
            body.trimStart().startsWith("<") -> body
            else -> try {
                val json = JSONObject(body)
                json.optString("ttml").ifBlank { json.optString("lyrics") }
            } catch (e: Exception) {
                ""
            }
        }
        if (!ttml.contains("<tt")) return null
        val lines = Ttml.parse(ttml)
        if (lines.isEmpty()) return null
        val word = Ttml.hasWordTiming(lines)
        return LyricsResult(
            embedText = if (word) Ttml.toEnhancedLrc(lines) else Ttml.toLineLrc(lines),
            ttml = ttml,
            tier = if (word) LyricsTier.WORD_SYNCED else LyricsTier.LINE_SYNCED,
            source = "BetterLyrics",
            credit = "Lyrics from BetterLyrics",
        )
    }

    private fun lrclib(candidate: Candidate, durationSec: Int): LyricsResult? {
        val exact = Http.getJson(
            "https://lrclib.net/api/get",
            buildMap {
                put("track_name", candidate.title)
                put("artist_name", candidate.artist)
                candidate.album?.let { put("album_name", it) }
                if (durationSec > 0) put("duration", durationSec.toString())
            },
        )
        val record = exact ?: run {
            val searchBody = Http.getString(
                "https://lrclib.net/api/search",
                mapOf("track_name" to candidate.title, "artist_name" to candidate.artist),
            ) ?: return null
            try {
                org.json.JSONArray(searchBody).optJSONObject(0)
            } catch (e: Exception) {
                null
            }
        } ?: return null

        val synced = record.optString("syncedLyrics")
        if (synced.isNotBlank()) {
            return LyricsResult(synced, null, LyricsTier.LINE_SYNCED, "LRCLIB", "Lyrics from LRCLIB")
        }
        val plain = record.optString("plainLyrics")
        if (plain.isNotBlank()) {
            return LyricsResult(plain, null, LyricsTier.PLAIN, "LRCLIB", "Lyrics from LRCLIB")
        }
        return null
    }
}

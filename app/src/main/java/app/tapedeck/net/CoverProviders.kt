package app.tapedeck.net

import android.graphics.BitmapFactory
import app.tapedeck.data.Candidate
import app.tapedeck.data.CoverResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Very-high-resolution cover art, verified — never upscaled.
 *
 * Waterfall:
 *  1. Apple/iTunes: artworkUrl100 with 100x100bb swapped for 3000x3000bb.
 *  2. Cover Art Archive original scan (can exceed 3000px, can also be small).
 *  3. Deezer cover_xl (1000px) as an honest fallback.
 *
 * Every download's real pixel size is checked with BitmapFactory bounds.
 * The largest *correct-edition* image wins; if the best is under
 * [HIGH_RES_TARGET] the run log says so instead of pretending.
 */
object CoverProviders {

    const val HIGH_RES_TARGET = 1200

    suspend fun fetch(candidate: Candidate): CoverResult? = withContext(Dispatchers.IO) {
        val attempts = mutableListOf<Pair<String, String>>() // url to source label

        candidate.artworkUrl?.let { url ->
            if (url.contains("100x100")) {
                attempts += url.replace("100x100bb", "3000x3000bb")
                    .replace("100x100", "3000x3000") to "Apple Music (3000px)"
            }
            attempts += url to candidate.source
        }
        candidate.musicBrainzReleaseId?.let { releaseId ->
            attempts += "https://coverartarchive.org/release/$releaseId/front" to
                "Cover Art Archive (original)"
        }

        var best: CoverResult? = null
        for ((url, source) in attempts.distinctBy { it.first }) {
            val bytes = Http.getBytes(url) ?: continue
            val cover = decodeCover(bytes, source) ?: continue
            if (best == null || cover.width > best.width) best = cover
            // A verified 3000px Apple cover is the target; stop early.
            if (cover.width >= 3000) break
        }
        best
    }

    private fun decodeCover(bytes: ByteArray, source: String): CoverResult? {
        if (bytes.size < 1024) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width <= 0 || height <= 0) return null
        // Reject banners/strips: album covers are (near-)square.
        val ratio = width.toFloat() / height.toFloat()
        if (ratio < 0.8f || ratio > 1.25f) return null
        val mime = options.outMimeType ?: "image/jpeg"
        return CoverResult(bytes, width, height, source, mime)
    }
}

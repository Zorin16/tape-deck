package app.tapedeck.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Tiny shared HTTP layer. Every provider identifies itself with the same
 * User-Agent (LRCLIB and lrc.red both require/ask for that) and every call
 * is allowed to fail quietly — a dead provider must never stall a run.
 */
object Http {

    const val USER_AGENT = "TapeDeck/0.1.0 (Android; personal music library organizer)"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun getString(url: String, params: Map<String, String> = emptyMap()): String? {
        return try {
            val httpUrl = url.toHttpUrlOrNull()?.newBuilder()?.apply {
                params.forEach { (k, v) -> addQueryParameter(k, v) }
            }?.build() ?: return null
            val request = Request.Builder()
                .url(httpUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()
            }
        } catch (e: Exception) {
            null
        }
    }

    fun getJson(url: String, params: Map<String, String> = emptyMap()): JSONObject? {
        val body = getString(url, params) ?: return null
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            null
        }
    }

    fun getBytes(url: String): ByteArray? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.bytes()
            }
        } catch (e: Exception) {
            null
        }
    }
}

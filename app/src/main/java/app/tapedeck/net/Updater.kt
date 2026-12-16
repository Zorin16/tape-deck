package app.tapedeck.net

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import app.tapedeck.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A newer TapeDeck release found on GitHub. */
data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val assetName: String,
    val sizeBytes: Long,
)

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data object UpToDate : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

/**
 * OTA updates from GitHub Releases.
 *
 * Convention (kept in sync with .github/workflows/build.yml): every build
 * publishes a release tagged `v<versionName>` with an asset named
 * `TapeDeck-v<versionName>.apk`. This checker reads the latest release,
 * compares its tag with [BuildConfig.VERSION_NAME], and — only when the
 * user taps — downloads the APK and hands it to the system installer.
 *
 * The repository was made public on 2026-12-16 so these unauthenticated
 * checks/downloads work. If it ever goes private again the API returns
 * 404; every failure is reported plainly, never a crash.
 */
object Updater {

    private const val REPO = "Zorin16/tape-deck"
    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "tapedeck_updates"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000 // once a day

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** True when the automatic (launch) check is due. Manual checks ignore this. */
    fun autoCheckDue(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last >= CHECK_INTERVAL_MS
    }

    private fun markChecked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    /** Blocking network call — run on IO. Never throws. */
    fun check(context: Context): UpdateCheck {
        markChecked(context)
        return try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("User-Agent", Http.USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(request).execute().use { response ->
                when {
                    response.code == 404 -> UpdateCheck.Failed(
                        "Couldn't reach TapeDeck releases on GitHub. " +
                            "If the repository is private, OTA needs it public " +
                            "(or a token) before updates can download.",
                    )
                    !response.isSuccessful -> UpdateCheck.Failed(
                        "Update check failed (GitHub said ${response.code}). " +
                            "Your music is untouched — try again later.",
                    )
                    else -> parseRelease(response.body?.string())
                }
            }
        } catch (e: Exception) {
            UpdateCheck.Failed(
                "Update check failed — no connection? Your music is untouched.",
            )
        }
    }

    private fun parseRelease(body: String?): UpdateCheck {
        if (body.isNullOrBlank()) {
            return UpdateCheck.Failed("GitHub sent an empty release. Try again later.")
        }
        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            return UpdateCheck.Failed("Couldn't read the latest release. Try again later.")
        }
        val tag = json.optString("tag_name").trim()
        val version = tag.removePrefix("v").removePrefix("V")
        if (version.isBlank() || compareVersions(version, BuildConfig.VERSION_NAME) <= 0) {
            return UpdateCheck.UpToDate
        }
        val assets = json.optJSONArray("assets")
        var apkUrl: String? = null
        var assetName = "TapeDeck-v$version.apk"
        var size = 0L
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (!name.endsWith(".apk", ignoreCase = true)) continue
                // Prefer the canonical TapeDeck-v<version>.apk asset.
                if (apkUrl == null || name == assetName) {
                    apkUrl = asset.optString("browser_download_url")
                    assetName = name
                    size = asset.optLong("size")
                }
                if (name == "TapeDeck-v$version.apk") break
            }
        }
        if (apkUrl.isNullOrBlank()) {
            return UpdateCheck.Failed(
                "TapeDeck $version exists, but its release has no APK attached yet.",
            )
        }
        return UpdateCheck.Available(
            UpdateInfo(
                version = version,
                notes = json.optString("body").trim(),
                apkUrl = apkUrl,
                assetName = assetName,
                sizeBytes = size,
            ),
        )
    }

    /** Semver-ish compare: "1.10.0" > "1.9.9". Missing parts count as 0. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.substringBefore('-').split('.')
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val diff = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    /**
     * Downloads the update APK into cache/updates with progress 0f..1f.
     * Blocking — run on IO. Returns the file, or null on any failure
     * (partial downloads are deleted, never installed).
     */
    fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit,
    ): File? {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, info.assetName)
        val partial = File(dir, info.assetName + ".part")
        return try {
            val request = Request.Builder()
                .url(info.apkUrl)
                .header("User-Agent", Http.USER_AGENT)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                val total = body.contentLength().takeIf { it > 0 } ?: info.sizeBytes
                var done = 0L
                body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (total > 0) {
                                onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            if (partial.length() == 0L) {
                partial.delete()
                null
            } else {
                if (target.exists()) target.delete()
                if (partial.renameTo(target)) target else null
            }
        } catch (e: Exception) {
            partial.delete()
            null
        }
    }

    /** True when Android will let TapeDeck start an install. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    /** Opens the system screen where the user allows installs from TapeDeck. */
    fun requestInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                // Some OEM builds hide this screen; the dialog explains instead.
            }
        }
    }

    /** Hands the downloaded APK to the system installer. User confirms there. */
    fun install(context: Context, apk: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apk,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }
}

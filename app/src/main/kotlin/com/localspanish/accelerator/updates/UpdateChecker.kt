package com.localspanish.accelerator.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val latestVersion: String,
    val currentVersion: String,
    val releaseUrl: String,
    val notes: String,
    val publishedAt: String?
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val info: UpdateInfo) : UpdateCheckResult()
    object UpToDate : UpdateCheckResult()
    data class Failed(val message: String) : UpdateCheckResult()
}

/**
 * Checks the public GitHub releases of this project for a newer version.
 *
 * Network use is limited to this explicit HTTPS request (and opening the
 * release page in the browser); inference and learning stay offline.
 */
object UpdateChecker {
    const val REPO = "zackarykim/Local-Spanish"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases"

    /** Current app versionName, read from the installed package. */
    fun currentVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().ifBlank { "0.0.0" }
    } catch (_: Throwable) {
        "0.0.0"
    }

    suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val connection = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "LocalSpanish-Android")
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    return@withContext UpdateCheckResult.Failed("GitHub returned HTTP ${connection.responseCode}")
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val latest = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
                if (latest.isBlank()) return@withContext UpdateCheckResult.Failed("Latest release has no version tag")
                if (!isNewer(latest, currentVersion)) return@withContext UpdateCheckResult.UpToDate
                UpdateCheckResult.UpdateAvailable(
                    UpdateInfo(
                        latestVersion = latest,
                        currentVersion = currentVersion,
                        releaseUrl = json.optString("html_url").ifBlank { RELEASES_PAGE },
                        notes = json.optString("body").trim().take(800),
                        publishedAt = json.optString("published_at").trim().takeIf { it.isNotEmpty() }
                    )
                )
            } finally {
                connection.disconnect()
            }
        } catch (t: Throwable) {
            UpdateCheckResult.Failed(t.message ?: "Could not reach GitHub")
        }
    }

    /** True when [latest] is a strictly higher semantic-ish version than [current]. */
    fun isNewer(latest: String, current: String): Boolean {
        val a = parseVersion(latest)
        val b = parseVersion(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun parseVersion(version: String): List<Int> =
        version.trim().removePrefix("v").removePrefix("V")
            .split('.', '-', '+', '_', ' ')
            .mapNotNull { part -> Regex("^\\d+").find(part)?.value?.toIntOrNull() }

    /** Opens the release page in the user's browser. */
    fun openReleasePage(context: Context, url: String = RELEASES_PAGE) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.ifBlank { RELEASES_PAGE }))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Throwable) {
            // No browser installed: nothing to open, the dialog still shows the URL text.
        }
    }
}

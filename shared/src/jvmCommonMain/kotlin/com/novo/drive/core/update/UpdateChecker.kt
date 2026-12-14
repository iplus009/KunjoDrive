package com.novo.drive.core.update

import com.novo.drive.core.common.SafeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: AppRelease) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Failed(val reason: String) : UpdateCheckResult
}

/**
 * An anonymous read of a public endpoint, so a check reveals no more than visiting the releases
 * page.
 */
class UpdateChecker(
    private val currentVersion: String
) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun newerRelease(): AppRelease? =
        (checkForUpdate() as? UpdateCheckResult.UpdateAvailable)?.release

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val payload = runCatching { fetchLatest() }
            .onFailure { SafeLog.w(TAG, "Update check failed", it) }
            .getOrElse { err ->
                return@withContext UpdateCheckResult.Failed(
                    err.message ?: err::class.simpleName ?: "Update check failed"
                )
            }

        val release = runCatching {
            json.decodeFromString(GitHubRelease.serializer(), payload)
        }.getOrElse { err ->
            return@withContext UpdateCheckResult.Failed(
                err.message ?: "Invalid release metadata"
            )
        }

        if (release.draft || release.preRelease) return@withContext UpdateCheckResult.UpToDate
        val latest = release.tag.removePrefix("v").trim()
        if (!isNewer(latest, currentVersion)) return@withContext UpdateCheckResult.UpToDate

        val apkAsset = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
        val apkUrl = apkAsset?.downloadUrl ?: release.pageUrl

        UpdateCheckResult.UpdateAvailable(
            AppRelease(
                version = latest,
                notes = release.body.orEmpty().trim(),
                pageUrl = release.pageUrl,
                apkUrl = apkUrl
            )
        )
    }

    private fun fetchLatest(): String {
        val connection = (URL(RELEASES_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                error("HTTP ${connection.responseCode}")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** Compares dotted numbers so 1.10 counts as newer than 1.9. */
    private fun isNewer(candidate: String, current: String): Boolean {
        val left = candidate.numbers()
        val right = current.removePrefix("v").numbers()
        if (left.isEmpty()) return false
        for (index in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun String.numbers(): List<Int> = split('.', '-', '_')
        .mapNotNull { part -> part.takeWhile(Char::isDigit).toIntOrNull() }

    private companion object {
        const val TAG = "UpdateChecker"
        const val RELEASES_URL = AppLinks.RELEASES_API
        const val USER_AGENT = "KunjoDrive"
        const val TIMEOUT_MS = 15_000
    }
}

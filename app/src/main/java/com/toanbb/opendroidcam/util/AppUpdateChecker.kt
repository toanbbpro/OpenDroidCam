package com.toanbb.opendroidcam.util

import com.toanbb.opendroidcam.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val latestVersion: String,
    val apkDownloadUrl: String?,
    val releaseUrl: String,
    val playStoreUrl: String
)

object AppUpdateChecker {
    private const val RELEASES_API =
        "https://api.github.com/repos/toanbbpro/OpenDroidCam/releases/latest"
    private val TAG_REGEX = Regex(""""tag_name"\s*:\s*"([^"]+)"""")
    private val HTML_URL_REGEX = Regex(""""html_url"\s*:\s*"([^"]+)"""")
    private val APK_URL_REGEX = Regex(""""browser_download_url"\s*:\s*"(https?://[^"]+\.apk)"""", RegexOption.IGNORE_CASE)

    fun parseSemver(version: String): Triple<Int, Int, Int>? {
        val clean = version.trim().removePrefix("v").removePrefix("V")
        val core = clean.split('-', '+').firstOrNull() ?: return null
        val parts = core.split('.')
        if (parts.size < 3) return null
        val major = parts[0].toIntOrNull() ?: return null
        val minor = parts[1].toIntOrNull() ?: return null
        val patch = parts[2].toIntOrNull() ?: return null
        return Triple(major, minor, patch)
    }

    fun isNewerVersion(latest: String, current: String): Boolean {
        val l = parseSemver(latest) ?: return false
        val c = parseSemver(current) ?: return false
        if (l.first != c.first) return l.first > c.first
        if (l.second != c.second) return l.second > c.second
        return l.third > c.third
    }

    fun parseReleaseJson(
        jsonText: String,
        currentVersion: String = BuildConfig.VERSION_NAME,
        packageName: String = BuildConfig.APPLICATION_ID
    ): AppUpdateInfo? {
        val tag = TAG_REGEX.find(jsonText)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (tag.isEmpty() || !isNewerVersion(tag, currentVersion)) return null

        val htmlUrl = HTML_URL_REGEX.find(jsonText)?.groupValues?.getOrNull(1)?.trim()
            ?: "https://github.com/toanbbpro/OpenDroidCam/releases/latest"
        val apkUrl = APK_URL_REGEX.find(jsonText)?.groupValues?.getOrNull(1)?.trim()

        return AppUpdateInfo(
            latestVersion = tag,
            apkDownloadUrl = apkUrl,
            releaseUrl = htmlUrl,
            playStoreUrl = "https://play.google.com/store/apps/details?id=$packageName"
        )
    }

    suspend fun checkLatestRelease(): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "OpenDroidCam-Android")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("HTTP $code")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                parseReleaseJson(body)
            } finally {
                conn.disconnect()
            }
        }
    }
}

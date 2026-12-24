package io.github.brunoalumn.pinpoint.net

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import io.github.brunoalumn.pinpoint.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseUpdate(
    val version: String,
    val tag: String,
    val apkUrl: String,
    val apkName: String,
    val apkSize: Long,
    val releaseUrl: String,
    val notes: String,
)

/** Checks GitHub Releases for newer signed Pinpoint APKs and downloads them for Android's installer. */
object AppUpdater {
    const val REPO = "Bruno-Alumn/Pinpoint"
    const val LATEST_API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_URL = "https://github.com/$REPO/releases"
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchLatest(currentVersion: String = BuildConfig.VERSION_NAME): ReleaseUpdate? {
        val raw = Http.get(
            LATEST_API_URL,
            headers = mapOf("Accept" to "application/vnd.github+json"),
            timeoutMs = 10_000,
        ).decodeToString()
        return parseLatest(raw, currentVersion)
    }

    /** Pure JSON + version check, unit-tested without Android or network. */
    fun parseLatest(body: String, currentVersion: String): ReleaseUpdate? {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
        if (obj["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return null

        val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val version = normalizeVersion(tag)
        if (version.isEmpty() || !isNewer(version, currentVersion)) return null

        val rawAssets = runCatching { obj["assets"]?.jsonArray }.getOrNull().orEmpty()
        val assets = rawAssets.mapNotNull { el ->
            val a = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val name = a["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = a["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val size = a["size"]?.jsonPrimitive?.longOrNull ?: -1L
            if (name.endsWith(".apk", ignoreCase = true) && isTrustedReleaseUrl(url)) {
                Triple(name, url, size)
            } else {
                null
            }
        }
        val chosen = assets.firstOrNull { it.first.startsWith("Pinpoint", ignoreCase = true) }
            ?: assets.firstOrNull()
            ?: return null

        val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf(::isTrustedReleaseUrl)
            ?: RELEASES_URL
        val notes = obj["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        return ReleaseUpdate(
            version = version,
            tag = tag,
            apkUrl = chosen.second,
            apkName = chosen.first,
            apkSize = chosen.third,
            releaseUrl = htmlUrl,
            notes = notes,
        )
    }

    internal fun isTrustedReleaseUrl(raw: String): Boolean {
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase()
        return host == "github.com" || host.endsWith(".githubusercontent.com")
    }

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parseParts(candidate) ?: return false
        val b = parseParts(current) ?: return false
        val count = maxOf(a.size, b.size)
        for (i in 0 until count) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    private fun parseParts(version: String): List<Int>? {
        val clean = normalizeVersion(version)
        if (clean.isEmpty()) return null
        val parts = clean.split('.')
        val out = ArrayList<Int>(parts.size)
        for (p in parts) {
            val n = p.toIntOrNull() ?: return null
            if (n < 0) return null
            out += n
        }
        return out
    }

    suspend fun downloadApk(
        context: Context,
        update: ReleaseUpdate,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        if (!isTrustedReleaseUrl(update.apkUrl)) {
            throw IOException("Untrusted release download URL")
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { old -> if (old.name.endsWith(".apk") || old.name.endsWith(".tmp")) old.delete() }
        val tmp = File(dir, "pinpoint-${update.version}.apk.tmp")
        val target = File(dir, "pinpoint-${update.version}.apk")

        val conn = (URL(update.apkUrl).openConnection() as? HttpURLConnection
            ?: throw IOException("Unsupported download connection")).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", Http.USER_AGENT)
        }
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion {
            try {
                conn.disconnect()
            } catch (_: Exception) {
                // Best-effort abort on coroutine cancellation.
            }
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                conn.errorStream?.use { stream ->
                    val skip = ByteArray(1024)
                    while (stream.read(skip) >= 0) {}
                }
                throw HttpStatusException(code)
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: update.apkSize
            var downloaded = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        onProgress(downloaded, total)
                    }
                }
            }
            if (downloaded <= 0L || (total > 0L && downloaded != total)) {
                throw IOException("Incomplete APK download ($downloaded of $total bytes)")
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target
        } catch (e: CancellationException) {
            tmp.delete()
            throw e
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            cancelHandle?.dispose()
            conn.disconnect()
        }
    }

    /** Hands a downloaded APK off to Android's package installer, or opens unknown-sources settings if needed. */
    fun installApk(context: Context, apk: File): Boolean {
        if (!apk.isFile || apk.length() <= 0L) return false
        if (!context.packageManager.canRequestPackageInstalls()) {
            val perm = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(perm)
            } catch (_: ActivityNotFoundException) {
                // Restricted profile without unknown-sources settings.
            }
            return false
        }
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(install)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

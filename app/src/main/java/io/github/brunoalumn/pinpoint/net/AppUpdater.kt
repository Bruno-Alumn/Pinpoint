package io.github.brunoalumn.pinpoint.net

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import io.github.brunoalumn.pinpoint.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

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
    internal const val MAX_APK_BYTES = 100L * 1024L * 1024L
    internal const val MAX_REDIRECTS = 5
    private const val MAX_ERROR_DRAIN_BYTES = 16 * 1024

    private val json = Json { ignoreUnknownKeys = true }
    private val downloadMutex = Mutex()

    suspend fun fetchLatest(currentVersion: String = BuildConfig.VERSION_NAME): ReleaseUpdate? {
        val raw = Http.get(
            LATEST_API_URL,
            headers = mapOf("Accept" to "application/vnd.github+json"),
            timeoutMs = 10_000,
            maxBytes = 1024 * 1024,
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
        val trimmed = raw.trim()
        if ('\\' in trimmed) return false
        val parsed = runCatching { URL(trimmed) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        if (parsed.userInfo != null) return false
        val host = parsed.host.lowercase(Locale.ROOT)
        return host == "github.com" || host.endsWith(".githubusercontent.com")
    }

    /** Resolves a redirect hop and validates trust before opening any connection to the next host. */
    internal fun resolveTrustedRedirect(currentUrl: String, rawLocation: String?): String? {
        val resolved = Http.resolveRedirectLocation(currentUrl, rawLocation) ?: return null
        return resolved.takeIf(::isTrustedReleaseUrl)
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

    internal fun safeFileVersion(version: String): String {
        val cleaned = normalizeVersion(version)
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("\\.{2,}"), ".")
            .trim('.', '_', '-')
        return cleaned.ifEmpty { "latest" }.take(40)
    }

    /** Verifies the standard ZIP local-file-header magic (`PK\x03\x04`) required by all Android APKs. */
    internal fun isValidApkHeader(header: ByteArray, length: Int = header.size): Boolean =
        length >= 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()

    internal suspend fun streamToFile(
        input: InputStream,
        total: Long,
        tmp: File,
        target: File,
        maxBytes: Long = MAX_APK_BYTES,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
        rename: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
        copy: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) },
    ): File {
        val limit = maxBytes.coerceAtLeast(1L)
        if (total > limit) {
            throw IOException("Release APK exceeds ${limit / (1024 * 1024)} MB limit")
        }
        var targetTouched = false
        var committed = false
        try {
            var downloaded = 0L
            val header = ByteArray(4)
            var headerLen = 0
            tmp.outputStream().use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (headerLen < header.size && n > 0) {
                        val take = minOf(header.size - headerLen, n)
                        System.arraycopy(buf, 0, header, headerLen, take)
                        headerLen += take
                    }
                    downloaded += n
                    if (downloaded > limit) {
                        throw IOException("Release APK exceeds ${limit / (1024 * 1024)} MB limit")
                    }
                    output.write(buf, 0, n)
                    onProgress(downloaded, total)
                }
                output.flush()
            }
            if (downloaded <= 0L || (total > 0L && downloaded != total)) {
                throw IOException("Incomplete APK download ($downloaded of $total bytes)")
            }
            if (!isValidApkHeader(header, headerLen)) {
                throw IOException("Downloaded file is not a valid APK")
            }
            targetTouched = true
            if (!rename(tmp, target)) {
                copy(tmp, target)
                tmp.delete()
            }
            committed = true
            return target
        } catch (e: IOException) {
            kotlin.coroutines.coroutineContext.ensureActive()
            throw e
        } finally {
            if (!committed) {
                tmp.delete()
                if (targetTouched) target.delete()
            }
        }
    }

    suspend fun downloadApk(
        context: Context,
        update: ReleaseUpdate,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            coroutineContext.ensureActive()
            if (!isTrustedReleaseUrl(update.apkUrl)) {
                throw IOException("Untrusted release download URL")
            }
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { old -> if (old.name.endsWith(".apk") || old.name.endsWith(".tmp")) old.delete() }
            val safeVer = safeFileVersion(update.version)
            val tmp = File(dir, "pinpoint-$safeVer.apk.tmp")
            val target = File(dir, "pinpoint-$safeVer.apk")

            var currentUrl = update.apkUrl
            val visited = hashSetOf(currentUrl)
            var activeConn: HttpURLConnection? = null
            var cancelHandle: kotlinx.coroutines.DisposableHandle? = null
            try {
                for (hop in 0..MAX_REDIRECTS) {
                    coroutineContext.ensureActive()
                    if (!isTrustedReleaseUrl(currentUrl)) {
                        throw IOException("Untrusted release download URL")
                    }
                    val conn = (URL(currentUrl).openConnection() as? HttpURLConnection
                        ?: throw IOException("Unsupported download connection")).apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", Http.USER_AGENT)
                    }
                    activeConn = conn
                    cancelHandle = coroutineContext[Job]?.invokeOnCompletion {
                        try {
                            conn.disconnect()
                        } catch (_: Exception) {
                            // Best-effort abort on coroutine cancellation.
                        }
                    }
                    val code = conn.responseCode
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        val nextUrl = resolveTrustedRedirect(currentUrl, conn.getHeaderField("Location"))
                            ?: throw IOException("Untrusted release redirect host")
                        try {
                            conn.inputStream?.close()
                        } catch (_: IOException) {
                            // Ignore close errors while following a redirect.
                        }
                        cancelHandle?.dispose()
                        cancelHandle = null
                        conn.disconnect()
                        activeConn = null
                        if (hop == MAX_REDIRECTS) {
                            throw IOException("Too many release redirects")
                        }
                        if (!visited.add(nextUrl)) {
                            throw IOException("Release redirect loop")
                        }
                        currentUrl = nextUrl
                        continue
                    }
                    if (code != HttpURLConnection.HTTP_OK) {
                        val retryAfterMs = Http.parseRetryAfterMs(conn.getHeaderField("Retry-After"))
                        try {
                            conn.errorStream?.use { stream ->
                                val skip = ByteArray(1024)
                                var drained = 0
                                while (drained < MAX_ERROR_DRAIN_BYTES) {
                                    val read = stream.read(skip)
                                    if (read < 0) break
                                    drained += read
                                }
                            }
                        } catch (_: IOException) {
                            // Keep the original HTTP status code even if error draining aborts.
                        }
                        throw HttpStatusException(code, retryAfterMs)
                    }
                    val total = conn.contentLengthLong.takeIf { it > 0 } ?: update.apkSize
                    return@withLock conn.inputStream.use { input ->
                        streamToFile(input, total, tmp, target, MAX_APK_BYTES, onProgress)
                    }
                }
                throw IOException("Too many release redirects")
            } catch (e: IOException) {
                tmp.delete()
                coroutineContext.ensureActive()
                throw e
            } finally {
                cancelHandle?.dispose()
                activeConn?.disconnect()
            }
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

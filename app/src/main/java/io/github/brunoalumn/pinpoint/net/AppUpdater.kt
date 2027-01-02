package io.github.brunoalumn.pinpoint.net

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import io.github.brunoalumn.pinpoint.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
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
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.Locale

data class ReleaseUpdate(
    val version: String,
    val tag: String,
    val apkUrl: String,
    val apkName: String,
    val apkSize: Long,
    val releaseUrl: String,
    val notes: String,
    /** Lower-case hex SHA-256 of the APK as GitHub states it, if it does. */
    val apkSha256: String? = null,
)

/** A newer version is announced, but its APK cannot be downloaded yet. */
class ReleaseNotReadyException(val version: String) : IOException("Pinpoint $version has no APK yet")

/** The APK is the released one, but this phone cannot read it, most likely because its Android is too old. */
class ReleaseUnsupportedException : IOException("Not supported on this phone")

/** The published APK itself is broken or belongs to something else, so another download would not help. */
class ReleaseDamagedException : IOException("The published APK is unusable")

enum class InstallStart { OPENED, NEEDS_PERMISSION, FAILED }

/** Checks GitHub Releases for newer signed Pinpoint APKs and downloads them for Android's installer. */
object AppUpdater {
    const val REPO = "Bruno-Alumn/Pinpoint"
    const val LATEST_API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_URL = "https://github.com/$REPO/releases"
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
    internal const val MAX_APK_BYTES = 100L * 1024L * 1024L
    internal const val MAX_REDIRECTS = 5
    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    private val json = Json { ignoreUnknownKeys = true }
    private val downloadMutex = Mutex()

    suspend fun fetchLatest(currentVersion: String = BuildConfig.VERSION_NAME): ReleaseUpdate? {
        val raw = Http.get(
            LATEST_API_URL,
            headers = mapOf("Accept" to "application/vnd.github+json"),
            timeoutMs = 10_000,
            maxBytes = 1024 * 1024,
        ).decodeToString()
        return latestOrThrow(raw, currentVersion)
    }

    /** Null only when there really is nothing newer. */
    internal fun latestOrThrow(body: String, currentVersion: String): ReleaseUpdate? {
        parseLatest(body, currentVersion)?.let { return it }
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val tag = (obj?.get("tag_name") as? JsonPrimitive)?.contentOrNull ?: throw IOException("Unreadable release")
        val withheld = listOf("draft", "prerelease").any { (obj[it] as? JsonPrimitive)?.booleanOrNull == true }
        val version = normalizeVersion(tag)
        if (!withheld && isNewer(version, currentVersion)) throw ReleaseNotReadyException(version)
        return null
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
            val digest = (a["digest"] as? JsonPrimitive)?.contentOrNull
            if (name.endsWith(".apk", ignoreCase = true) && isTrustedReleaseUrl(url)) {
                Asset(name, url, size, sha256Of(digest))
            } else {
                null
            }
        }
        val chosen = assets.firstOrNull { it.name.startsWith("Pinpoint", ignoreCase = true) }
            ?: assets.firstOrNull()
            ?: return null

        val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf(::isTrustedReleaseUrl)
            ?: RELEASES_URL
        val notes = obj["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        return ReleaseUpdate(
            version = version,
            tag = tag,
            apkUrl = chosen.url,
            apkName = chosen.name,
            apkSize = chosen.size,
            releaseUrl = htmlUrl,
            notes = notes,
            apkSha256 = chosen.sha256,
        )
    }

    private class Asset(val name: String, val url: String, val size: Long, val sha256: String?)

    /** Reads GitHub's `sha256:<hex>`. */
    internal fun sha256Of(digest: String?): String? = digest?.trim()?.lowercase(Locale.ROOT)
        ?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(Locale.ROOT, it) }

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
        sha256: String? = null,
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
            val sha = MessageDigest.getInstance("SHA-256")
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
                    sha.update(buf, 0, n)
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
            if (sha256 != null && sha.digest().toHex() != sha256) {
                throw IOException("Downloaded APK does not match the release")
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
    ): File = downloadApk(
        dir = File(context.cacheDir, "updates"),
        update = update,
        onProgress = onProgress,
        verify = { apk ->
            if (!replacesThisApp(context, apk)) {
                throw if (update.apkSha256 != null) ReleaseDamagedException() else IOException("Downloaded APK is not an update of this app")
            }
        },
    )

    /** Leaves the APK of [update] in [dir]. One that is already there and intact is not downloaded again. */
    internal suspend fun downloadApk(
        dir: File,
        update: ReleaseUpdate,
        open: (String) -> HttpURLConnection = ::connect,
        verify: (File) -> Unit = {},
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            coroutineContext.ensureActive()
            if (!isTrustedReleaseUrl(update.apkUrl)) {
                throw IOException("Untrusted release download URL")
            }
            dir.mkdirs()
            val safeVer = safeFileVersion(update.version)
            val tmp = File(dir, "pinpoint-$safeVer.apk.tmp")
            val target = File(dir, "pinpoint-$safeVer.apk")
            if (update.apkSha256 != null && target.isFile && sha256Of(target) == update.apkSha256) {
                try {
                    verify(target)
                    return@withLock target
                } catch (e: IOException) {
                    target.delete()
                    throw e
                }
            }
            dir.listFiles()?.forEach { old -> if (old.name.endsWith(".apk") || old.name.endsWith(".tmp")) old.delete() }

            var currentUrl = update.apkUrl
            val visited = hashSetOf(currentUrl)
            for (hop in 0..MAX_REDIRECTS) {
                coroutineContext.ensureActive()
                val conn = open(currentUrl)
                val nextUrl = try {
                    Http.abortingOnCancel(conn) {
                        val code = conn.responseCode
                        if (code in REDIRECTS) {
                            resolveTrustedRedirect(currentUrl, conn.getHeaderField("Location"))
                                ?: throw IOException("Untrusted release redirect host")
                        } else {
                            if (code != HttpURLConnection.HTTP_OK) {
                                throw HttpStatusException(code, Http.parseRetryAfterMs(conn.getHeaderField("Retry-After")))
                            }
                            receive(conn, update, tmp, target, onProgress)
                            null
                        }
                    }
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    throw e
                } finally {
                    conn.disconnect()
                }
                if (nextUrl == null) {
                    try {
                        verify(target)
                        return@withLock target
                    } catch (e: IOException) {
                        target.delete()
                        throw e
                    }
                }
                if (!visited.add(nextUrl)) throw IOException("Release redirect loop")
                currentUrl = nextUrl
            }
            throw IOException("Too many release redirects")
        }
    }

    private suspend fun receive(
        conn: HttpURLConnection,
        update: ReleaseUpdate,
        tmp: File,
        target: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        val stated = conn.contentLengthLong
        if (stated > 0 && update.apkSize > 0 && stated != update.apkSize) {
            throw IOException("Release APK has $stated bytes instead of ${update.apkSize}")
        }
        val total = if (update.apkSize > 0) update.apkSize else stated
        conn.inputStream.use { streamToFile(it, total, tmp, target, MAX_APK_BYTES, update.apkSha256, onProgress) }
    }

    private fun connect(url: String): HttpURLConnection =
        (URL(url).openConnection() as? HttpURLConnection ?: throw IOException("Unsupported download connection")).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", Http.USER_AGENT)
        }

    private fun sha256Of(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                sha.update(buf, 0, n)
            }
        }
        return sha.digest().toHex()
    }

    /** Android would install an APK with another package name as a new app, so that is ruled out here. */
    private fun replacesThisApp(context: Context, apk: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
        return try {
            val found = pm.getPackageArchiveInfo(apk.path, flags) ?: throw unreadable(apk)
            val own = pm.getPackageInfo(context.packageName, flags)
            isUpdateOf(
                candidate = found.packageName, candidateCode = PackageInfoCompat.getLongVersionCode(found), candidateSigners = signers(found, past = true),
                own = own.packageName, ownCode = PackageInfoCompat.getLongVersionCode(own), ownSigners = signers(own, past = false),
            )
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /** Android does not say why it cannot read an APK. Only one that is whole can be meant for other phones. */
    internal fun unreadable(apk: File): IOException = try {
        val whole = ZipFile(apk).use { zip ->
            val manifest = zip.getEntry("AndroidManifest.xml")
            manifest != null && zip.getInputStream(manifest).use { it.readBytes().isNotEmpty() }
        }
        if (whole) ReleaseUnsupportedException() else ReleaseDamagedException()
    } catch (_: IOException) {
        ReleaseDamagedException()
    }

    private fun signers(info: PackageInfo, past: Boolean): Set<String> {
        if (Build.VERSION.SDK_INT < 28) return emptySet()
        val signing = info.signingInfo ?: return emptySet()
        val certificates = if (past && !signing.hasMultipleSigners()) signing.signingCertificateHistory else signing.apkContentsSigners
        return certificates.orEmpty().mapTo(HashSet()) { it.toCharsString() }
    }

    /**
     * [candidateSigners] includes earlier ones, so that a release may move on to a new key. Signers that Android
     * did not report are left for its installer to check.
     */
    internal fun isUpdateOf(
        candidate: String,
        candidateCode: Long,
        candidateSigners: Set<String>,
        own: String,
        ownCode: Long,
        ownSigners: Set<String>,
    ): Boolean = candidate == own && candidateCode > ownCode &&
        (candidateSigners.isEmpty() || ownSigners.isEmpty() || candidateSigners.containsAll(ownSigners))

    /** Hands a downloaded APK off to Android's package installer, or opens unknown-sources settings if needed. */
    fun installApk(context: Context, apk: File): InstallStart {
        if (!apk.isFile || apk.length() <= 0L) return InstallStart.FAILED
        if (!context.packageManager.canRequestPackageInstalls()) {
            val perm = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(perm)
            } catch (_: RuntimeException) {
                // Restricted profile without unknown-sources settings.
                return InstallStart.FAILED
            }
            return InstallStart.NEEDS_PERMISSION
        }
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        } catch (_: IllegalArgumentException) {
            return InstallStart.FAILED
        }
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(install)
            InstallStart.OPENED
        } catch (_: RuntimeException) {
            // No installer, or a device policy that forbids it.
            InstallStart.FAILED
        }
    }
}

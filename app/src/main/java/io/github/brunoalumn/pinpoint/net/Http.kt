package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

class HttpStatusException(val code: Int, val retryAfterMs: Long? = null) : IOException("HTTP $code")

/** The few plain GET requests Pinpoint makes. OpenStreetMap services require a named client. */
object Http {
    const val USER_AGENT = "Pinpoint/${BuildConfig.VERSION_NAME} (https://github.com/Bruno-Alumn/Pinpoint)"
    const val DEFAULT_MAX_BYTES = 16 * 1024 * 1024
    private const val MAX_ERROR_DRAIN_BYTES = 16 * 1024
    internal const val MAX_RETRY_DELAY_MS = 5_000L
    internal const val MAX_RETRY_AFTER_MS = 15_000L
    private val RETRY_BACKOFF_MS = longArrayOf(400L, 1_000L, 2_500L)

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10_000,
        maxBytes: Int = DEFAULT_MAX_BYTES,
        maxAttempts: Int = 3,
    ): ByteArray = withContext(Dispatchers.IO) {
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 0 until attempts) {
            coroutineContext.ensureActive()
            try {
                return@withContext getCancellable(url, headers, timeoutMs, maxBytes)
            } catch (e: HttpStatusException) {
                val waitMs = if (attempt + 1 < attempts) retryDelayMs(e.code, attempt, e.retryAfterMs) else null
                if (waitMs == null) throw e
                delay(waitMs)
            }
        }
        throw IOException("Request failed")
    }

    internal fun parseRetryAfterMs(raw: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { seconds ->
            return if (seconds < 0L) null else seconds.coerceAtMost(86_400L) * 1_000L
        }
        return try {
            val targetMs = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            (targetMs - nowMs).coerceAtLeast(0L)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    internal fun retryDelayMs(code: Int, attempt: Int, retryAfterMs: Long? = null): Long? {
        val retryable = code == 429 || code == 500 || code == 502 || code == 503 || code == 504
        if (!retryable) return null
        if (retryAfterMs != null) {
            if (retryAfterMs > MAX_RETRY_AFTER_MS) return null
            return retryAfterMs.coerceIn(0L, MAX_RETRY_DELAY_MS)
        }
        val index = attempt.coerceIn(0, RETRY_BACKOFF_MS.lastIndex)
        return RETRY_BACKOFF_MS[index]
    }

    /** Runs a blocking GET on the caller's dispatcher while immediately aborting the socket on coroutine cancel. */
    suspend fun getCancellable(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10_000,
        maxBytes: Int = DEFAULT_MAX_BYTES,
    ): ByteArray {
        kotlin.coroutines.coroutineContext.ensureActive()
        val connection = open(url, timeoutMs)
        return try {
            abortingOnCancel(connection) { read(connection, headers, maxBytes) }
        } catch (e: IOException) {
            kotlin.coroutines.coroutineContext.ensureActive()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Runs [block], which blocks on [connection], and drops the connection as soon as the caller is cancelled.
     * A job only completes once its blocking read has returned, so waiting for completion would be too late.
     */
    internal suspend fun <T> abortingOnCancel(connection: HttpURLConnection, block: suspend () -> T): T = coroutineScope {
        // Not on the IO threads, which may all be busy with the very reads that have to be interrupted.
        val watch = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                disconnectQuietly(connection)
            }
        }
        try {
            block()
        } finally {
            watch.cancel()
        }
    }

    /** Where [url] redirects to, or null if it does not. */
    suspend fun redirectOf(url: String): String? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val connection = open(url, 8_000)
        connection.instanceFollowRedirects = false
        try {
            abortingOnCancel(connection) {
                val code = connection.responseCode
                val stream = if (code in 200..399) connection.inputStream else connection.errorStream
                try {
                    stream?.close()
                } catch (_: IOException) {
                    // Ignore close errors while reading redirect headers.
                }
                if (code in 300..399) resolveRedirectLocation(url, connection.getHeaderField("Location")) else null
            }
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    internal fun resolveRedirectLocation(baseUrl: String, rawLocation: String?): String? {
        val location = rawLocation?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (location.startsWith("geo:", ignoreCase = true)) return location
        val base = try {
            URL(baseUrl)
        } catch (_: MalformedURLException) {
            return null
        }
        val resolved = try {
            URL(base, location)
        } catch (_: MalformedURLException) {
            return null
        }
        val targetHttp = resolved.protocol.equals("http", ignoreCase = true)
        val targetHttps = resolved.protocol.equals("https", ignoreCase = true)
        if (!targetHttp && !targetHttps) return null
        // Never allow an HTTPS request to downgrade silently to plaintext HTTP.
        if (base.protocol.equals("https", ignoreCase = true) && targetHttp) return null
        return resolved.toString()
    }

    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun read(connection: HttpURLConnection, headers: Map<String, String>, maxBytes: Int): ByteArray {
        headers.forEach(connection::setRequestProperty)
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            val retryAfterMs = parseRetryAfterMs(connection.getHeaderField("Retry-After"))
            // Draining a bounded error body lets healthy connections return to the pool without stalling on huge error pages.
            try {
                connection.errorStream?.use { stream ->
                    val skip = ByteArray(1024)
                    var drained = 0
                    while (drained < MAX_ERROR_DRAIN_BYTES) {
                        val read = stream.read(skip)
                        if (read < 0) break
                        drained += read
                    }
                }
            } catch (_: IOException) {
                // Keep the original HTTP status code even if the error stream aborts.
            }
            throw HttpStatusException(code, retryAfterMs)
        }
        checkContentLength(connection.contentLengthLong, maxBytes)
        return connection.inputStream.use { readBounded(it, maxBytes) }
    }

    internal fun checkContentLength(contentLength: Long, maxBytes: Int) {
        val limit = maxBytes.coerceAtLeast(1).toLong()
        if (contentLength > limit) throw IOException("Response exceeded $limit bytes")
    }

    internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val limit = maxBytes.coerceAtLeast(1)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw IOException("Response exceeded $limit bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun disconnectQuietly(connection: HttpURLConnection) {
        try {
            connection.disconnect()
        } catch (_: Exception) {
            // Best-effort abort on coroutine cancellation.
        }
    }

    private fun open(url: String, timeoutMs: Int): HttpURLConnection {
        val parsed = URL(url)
        if (!parsed.protocol.equals("http", ignoreCase = true) && !parsed.protocol.equals("https", ignoreCase = true)) {
            throw IOException("Unsupported URL scheme: ${parsed.protocol}")
        }
        val conn = parsed.openConnection() as? HttpURLConnection
            ?: throw IOException("Unsupported connection for $url")
        val safeTimeout = timeoutMs.coerceAtLeast(1)
        return conn.apply {
            connectTimeout = safeTimeout
            readTimeout = safeTimeout
            setRequestProperty("User-Agent", USER_AGENT)
        }
    }
}

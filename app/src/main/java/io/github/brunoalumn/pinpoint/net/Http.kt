package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class HttpStatusException(val code: Int) : IOException("HTTP $code")

/** The few plain GET requests Pinpoint makes. OpenStreetMap services require a named client. */
object Http {
    const val USER_AGENT = "Pinpoint/${BuildConfig.VERSION_NAME} (https://github.com/Bruno-Alumn/Pinpoint)"

    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 10_000): ByteArray =
        withContext(Dispatchers.IO) { getCancellable(url, headers, timeoutMs) }

    /** Runs a blocking GET on the caller's dispatcher while immediately aborting the socket on coroutine cancel. */
    suspend fun getCancellable(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 10_000): ByteArray {
        kotlin.coroutines.coroutineContext.ensureActive()
        val connection = open(url, timeoutMs)
        val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion {
            disconnectQuietly(connection)
        }
        return try {
            read(connection, headers)
        } finally {
            cancelHandle?.dispose()
            connection.disconnect()
        }
    }

    fun getBlocking(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 10_000): ByteArray {
        val connection = open(url, timeoutMs)
        return try {
            read(connection, headers)
        } finally {
            connection.disconnect()
        }
    }

    /** Where [url] redirects to, or null if it does not. */
    suspend fun redirectOf(url: String): String? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val connection = open(url, 8_000)
        connection.instanceFollowRedirects = false
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion {
            disconnectQuietly(connection)
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..399) connection.inputStream else connection.errorStream
            try {
                stream?.close()
            } catch (_: IOException) {
                // Ignore close errors while reading redirect headers.
            }
            if (code !in 300..399) return@withContext null
            val location = connection.getHeaderField("Location")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@withContext null
            if (location.startsWith("geo:", ignoreCase = true)) return@withContext location
            val resolved = URL(URL(url), location)
            if (resolved.protocol.equals("http", ignoreCase = true) || resolved.protocol.equals("https", ignoreCase = true)) {
                resolved.toString()
            } else {
                null
            }
        } finally {
            cancelHandle?.dispose()
            connection.disconnect()
        }
    }

    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun read(connection: HttpURLConnection, headers: Map<String, String>): ByteArray {
        headers.forEach(connection::setRequestProperty)
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            // Draining the error body lets the connection go back to the pool.
            connection.errorStream?.use { stream ->
                val skip = ByteArray(1024)
                while (stream.read(skip) >= 0) {}
            }
            throw HttpStatusException(code)
        }
        return connection.inputStream.use { it.readBytes() }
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
        return conn.apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
        }
    }
}

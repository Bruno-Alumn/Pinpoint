package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.BuildConfig
import kotlinx.coroutines.Dispatchers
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
        withContext(Dispatchers.IO) { getBlocking(url, headers, timeoutMs) }

    fun getBlocking(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 10_000): ByteArray {
        val connection = open(url, timeoutMs)
        headers.forEach(connection::setRequestProperty)
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            // Draining the error body lets the connection go back to the pool.
            connection.errorStream?.use { it.readBytes() }.let { }
            throw HttpStatusException(code)
        }
        return connection.inputStream.use { it.readBytes() }
    }

    /** Where [url] redirects to, or null if it does not. */
    suspend fun redirectOf(url: String): String? = withContext(Dispatchers.IO) {
        val connection = open(url, 8_000)
        connection.instanceFollowRedirects = false
        try {
            if (connection.responseCode !in 300..399) return@withContext null
            connection.getHeaderField("Location")?.let { URL(URL(url), it).toString() }
        } finally {
            connection.disconnect()
        }
    }

    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun open(url: String, timeoutMs: Int) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        setRequestProperty("User-Agent", USER_AGENT)
    }
}

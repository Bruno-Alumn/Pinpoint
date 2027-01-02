package io.github.brunoalumn.pinpoint.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AppUpdaterTest {

    private val apk = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(40_000) { (it * 7).toByte() }
    private val apkSha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val apkUrl = "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v9.0.0/Pinpoint-v9.0.0.apk"
    private val cdnUrl = "https://release-assets.githubusercontent.com/pinpoint.apk"

    private fun update(size: Long = apk.size.toLong(), sha: String? = apkSha, url: String = apkUrl) =
        ReleaseUpdate("9.0.0", "v9.0.0", url, "Pinpoint-v9.0.0.apk", size, AppUpdater.RELEASES_URL, "", sha)

    private class FakeConnection(
        private val code: Int,
        private val body: InputStream = ByteArrayInputStream(ByteArray(0)),
        private val length: Long = -1,
        private val location: String? = null,
    ) : HttpURLConnection(URL("https://github.com/")) {
        val dropped = CountDownLatch(1)
        override fun connect() = Unit
        override fun disconnect() = dropped.countDown()
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getInputStream() = body
        override fun getContentLengthLong() = length
        override fun getHeaderField(name: String?) = location.takeIf { name == "Location" }
    }

    /** Runs [body] with a fresh folder. */
    private fun inFolder(body: suspend (File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("pinpoint-updater-test").toFile()
        try {
            body(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun fails(dir: File, update: ReleaseUpdate, open: (String) -> HttpURLConnection): String {
        try {
            AppUpdater.downloadApk(dir, update, open)
        } catch (e: IOException) {
            assertTrue("leaves nothing behind", dir.listFiles().orEmpty().isEmpty())
            return e.message.orEmpty()
        }
        fail("should not have been accepted")
        return ""
    }

    @Test
    fun downloadsAcrossARedirectAndKeepsWhatIsIntact() = inFolder { dir ->
        File(dir, "pinpoint-8.0.0.apk").writeText("old")
        val asked = ArrayList<String>()
        val open = { url: String ->
            asked += url
            if (url == apkUrl) FakeConnection(302, location = cdnUrl) else FakeConnection(200, ByteArrayInputStream(apk), apk.size.toLong())
        }
        val progress = ArrayList<Long>()
        val file = AppUpdater.downloadApk(dir, update(), open) { done, _ -> progress += done }
        assertArrayEquals(apk, file.readBytes())
        assertEquals(listOf(apkUrl, cdnUrl), asked)
        assertEquals(apk.size.toLong(), progress.last())
        assertEquals("the old version is gone", listOf(file.name), dir.list()!!.toList())

        assertEquals(file, AppUpdater.downloadApk(dir, update(), open))
        assertEquals("not downloaded twice", 2, asked.size)

        file.writeBytes(apk.copyOf(100))
        assertArrayEquals(apk, AppUpdater.downloadApk(dir, update(), open).readBytes())
        assertEquals("a damaged file is replaced", 4, asked.size)
    }

    @Test
    fun rejectsAnythingButTheReleasedApk() = inFolder { dir ->
        fun ok(body: ByteArray, length: Long = body.size.toLong()) = { _: String -> FakeConnection(200, ByteArrayInputStream(body), length) }
        val altered = apk.copyOf().also { it[30_000] = (it[30_000] + 1).toByte() }
        assertTrue(fails(dir, update(), ok(altered)).contains("does not match"))
        assertTrue(fails(dir, update(), ok(apk.copyOf(500))).contains("instead of"))
        assertTrue("without a stated length", fails(dir, update(), ok(apk.copyOf(500), -1)).contains("Incomplete"))
        assertTrue(fails(dir, update()) { FakeConnection(404) }.contains("404"))
        assertTrue(fails(dir, update()) { FakeConnection(302, location = "https://example.com/a.apk") }.contains("Untrusted"))
        assertTrue(fails(dir, update()) { FakeConnection(302, location = apkUrl) }.contains("loop"))
        var hop = 0
        assertTrue(fails(dir, update()) { FakeConnection(302, location = "$cdnUrl?${hop++}") }.contains("Too many"))
        assertTrue(fails(dir, update(url = "https://example.com/a.apk")) { error("must not connect") }.contains("Untrusted"))
    }

    @Test
    fun cancellingInterruptsAReadThatIsStuck() = inFolder { dir ->
        val reading = CountDownLatch(1)
        lateinit var connection: FakeConnection
        connection = FakeConnection(200, object : InputStream() {
            override fun read() = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.countDown()
                if (!connection.dropped.await(20, TimeUnit.SECONDS)) return -1
                throw IOException("Socket closed")
            }
        }, apk.size.toLong())
        coroutineScope {
            val job = launch(Dispatchers.IO) { AppUpdater.downloadApk(dir, update(), { connection }) }
            assertTrue(reading.await(10, TimeUnit.SECONDS))
            val since = System.nanoTime()
            job.cancelAndJoin()
            assertTrue("took too long", System.nanoTime() - since < 5_000_000_000L)
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
        val open = { _: String -> FakeConnection(200, ByteArrayInputStream(apk), apk.size.toLong()) }
        assertArrayEquals("can start over", apk, AppUpdater.downloadApk(dir, update(), open).readBytes())
    }

    @Test
    fun readsTheDigestAndTellsAnUnfinishedReleaseFromNoRelease() {
        assertEquals(apkSha, AppUpdater.sha256Of(" SHA256:${apkSha.uppercase(Locale.ROOT)}"))
        listOf(null, "", apkSha, "sha256:12", "md5:$apkSha", "sha256:" + "g".repeat(64)).forEach { assertNull(AppUpdater.sha256Of(it)) }

        fun release(assets: String, extra: String = "") = """{"tag_name":"v9.0.0"$extra,"assets":[$assets]}"""
        val asset = """{"name":"Pinpoint-v9.0.0.apk","browser_download_url":"$apkUrl","size":5,"digest":"sha256:$apkSha"}"""
        assertEquals(apkSha, AppUpdater.latestOrThrow(release(asset), "1.0.0")?.apkSha256)
        assertNull(AppUpdater.latestOrThrow(release(""), "9.0.0"))
        assertNull(AppUpdater.latestOrThrow(release("", ""","draft":true"""), "1.0.0"))
        try {
            AppUpdater.latestOrThrow(release(""), "1.0.0")
            fail("an APK is missing")
        } catch (e: ReleaseNotReadyException) {
            assertEquals("9.0.0", e.version)
        }
        listOf("", "<html>", "[]", "{}").forEach { body ->
            try {
                AppUpdater.latestOrThrow(body, "1.0.0")
                fail("unreadable: $body")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun onlyANewerBuildOfThisAppBySameSignerIsAnUpdate() {
        fun check(name: String = "a", code: Long = 2, signers: Set<String> = setOf("s")) =
            AppUpdater.isUpdateOf(name, code, signers, own = "a", ownCode = 1, ownSigners = setOf("s"))
        assertTrue(check())
        assertTrue("not reported, so left to Android", check(signers = emptySet()))
        assertFalse(check(name = "b"))
        assertFalse(check(code = 1))
        assertFalse(check(signers = setOf("t")))
        assertTrue("moved on to a new key", check(signers = setOf("s", "t")))
    }

    @Test
    fun comparesSemanticVersionsNumerically() {
        assertTrue(AppUpdater.isNewer("1.0.1", "1.0.0"))
        assertTrue(AppUpdater.isNewer("v1.2.0", "1.1.9"))
        assertTrue(AppUpdater.isNewer("V1.4", "1.3.0"))
        assertTrue(AppUpdater.isNewer("1.10.0", "1.2.0"))
        assertTrue(AppUpdater.isNewer("2.0.0", "1.99.99"))
        assertFalse(AppUpdater.isNewer("1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewer("v1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewer("0.9.9", "1.0.0"))
        assertFalse(AppUpdater.isNewer("-1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewer("not-a-version", "1.0.0"))
        assertFalse(AppUpdater.isNewer("", "1.0.0"))
    }

    @Test
    fun parsesNewerReleaseAndPrefersPinpointApk() {
        val json = """
            {
              "tag_name": "v1.1.0",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/tag/v1.1.0",
              "body": "Bug fixes and route polish",
              "assets": [
                {
                  "name": "checksums.txt",
                  "size": 120,
                  "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v1.1.0/checksums.txt"
                },
                {
                  "name": "Pinpoint-v1.1.0.apk",
                  "size": 1840000,
                  "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v1.1.0/Pinpoint-v1.1.0.apk"
                }
              ]
            }
        """.trimIndent()

        val update = AppUpdater.parseLatest(json, "1.0.0")
        assertNotNull(update)
        assertEquals("1.1.0", update!!.version)
        assertEquals("v1.1.0", update.tag)
        assertEquals("Pinpoint-v1.1.0.apk", update.apkName)
        assertEquals(1840000L, update.apkSize)
        assertEquals("https://github.com/Bruno-Alumn/Pinpoint/releases/download/v1.1.0/Pinpoint-v1.1.0.apk", update.apkUrl)
    }

    @Test
    fun ignoresSameVersionDraftPrereleaseNonHttpsAndUntrustedHosts() {
        val same = """
            {
              "tag_name": "v1.0.0",
              "draft": false,
              "prerelease": false,
              "assets": [{"name": "Pinpoint-v1.0.0.apk", "size": 100, "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v1.0.0/Pinpoint-v1.0.0.apk"}]
            }
        """.trimIndent()
        assertNull(AppUpdater.parseLatest(same, "1.0.0"))

        val draft = same.replace("v1.0.0", "v1.2.0").replace("\"draft\": false", "\"draft\": true")
        assertNull(AppUpdater.parseLatest(draft, "1.0.0"))

        val pre = same.replace("v1.0.0", "v1.2.0").replace("\"prerelease\": false", "\"prerelease\": true")
        assertNull(AppUpdater.parseLatest(pre, "1.0.0"))

        val httpOnly = same.replace("v1.0.0", "v1.2.0").replace("https://", "http://")
        assertNull(AppUpdater.parseLatest(httpOnly, "1.0.0"))

        val untrusted = same.replace("v1.0.0", "v1.2.0").replace("github.com", "evil.example")
        assertNull(AppUpdater.parseLatest(untrusted, "1.0.0"))

        assertNull(AppUpdater.parseLatest("{bad json", "1.0.0"))
    }

    @Test
    fun handlesNullJsonFieldsMalformedAssetsAndGithubUserContentHost() {
        val json = """
            {
              "tag_name": "v2.0.0",
              "draft": false,
              "prerelease": false,
              "html_url": null,
              "body": null,
              "assets": [
                "not-an-object",
                123,
                {
                  "name": "Pinpoint-v2.0.0.apk",
                  "size": 2000000,
                  "browser_download_url": "https://objects.githubusercontent.com/github-production-release-asset/Pinpoint-v2.0.0.apk"
                }
              ]
            }
        """.trimIndent()

        val update = AppUpdater.parseLatest(json, "1.3.0")
        assertNotNull(update)
        assertEquals("", update!!.notes)
        assertEquals(AppUpdater.RELEASES_URL, update.releaseUrl)
        assertEquals("Pinpoint-v2.0.0.apk", update.apkName)
    }

    @Test
    fun validatesTrustedReleaseUrls() {
        assertTrue(AppUpdater.isTrustedReleaseUrl("https://github.com/Bruno-Alumn/Pinpoint/releases/download/v1.3.0/Pinpoint.apk"))
        assertTrue(AppUpdater.isTrustedReleaseUrl("https://objects.githubusercontent.com/asset.apk"))
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertTrue(AppUpdater.isTrustedReleaseUrl("https://GITHUB.COM/Bruno-Alumn/Pinpoint/releases/download/v1.3.0/Pinpoint.apk"))
            assertTrue(AppUpdater.isTrustedReleaseUrl("https://OBJECTS.GITHUBUSERCONTENT.COM/asset.apk"))
        } finally {
            Locale.setDefault(original)
        }
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://evilgithub.com/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://github.com.evil.example/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("http://github.com/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("file:///sdcard/app.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://evil.example\\@github.com/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://user:pass@github.com/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://github.com@evil.example/asset.apk"))
        assertEquals(100L * 1024L * 1024L, AppUpdater.MAX_APK_BYTES)
    }

    @Test
    fun resolvesTrustedRedirectsAndBlocksUntrustedOrDowngradedHops() {
        val release = "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v1.14.0/Pinpoint.apk"
        assertEquals(
            "https://objects.githubusercontent.com/github-production-release-asset/Pinpoint.apk",
            AppUpdater.resolveTrustedRedirect(
                release,
                "https://objects.githubusercontent.com/github-production-release-asset/Pinpoint.apk",
            ),
        )
        assertEquals(
            "https://github.com/other/path.apk",
            AppUpdater.resolveTrustedRedirect(release, "/other/path.apk"),
        )
        assertNull(AppUpdater.resolveTrustedRedirect(release, "http://objects.githubusercontent.com/Pinpoint.apk"))
        assertNull(AppUpdater.resolveTrustedRedirect(release, "https://evil.example/Pinpoint.apk"))
        assertNull(AppUpdater.resolveTrustedRedirect(release, "https://user:pass@github.com/Pinpoint.apk"))
        assertNull(AppUpdater.resolveTrustedRedirect(release, "file:///sdcard/Pinpoint.apk"))
        assertNull(AppUpdater.resolveTrustedRedirect(release, ""))
    }

    @Test
    fun safeFileVersionAndApkHeaderValidateInputs() {
        assertEquals("1.14.0", AppUpdater.safeFileVersion("v1.14.0"))
        assertEquals("etc_passwd", AppUpdater.safeFileVersion("../../etc/passwd"))
        assertEquals("1.2.3", AppUpdater.safeFileVersion("1..2..3"))
        assertEquals("latest", AppUpdater.safeFileVersion("...///"))

        assertTrue(AppUpdater.isValidApkHeader(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertFalse(AppUpdater.isValidApkHeader("<html>not apk</html>".toByteArray()))
        assertFalse(AppUpdater.isValidApkHeader(byteArrayOf(0x50, 0x4B, 0x03)))
        assertFalse(AppUpdater.isValidApkHeader(ByteArray(0)))
    }

    @Test
    fun streamToFileFinalizesValidApkAndCleansUpOnEnospcCancellationTruncationOversizeAndBadHeader() = runTest {
        val dir = Files.createTempDirectory("pinpoint-updater-test").toFile()
        try {
            val validApk = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64) { (it + 1).toByte() }

            // 1. Happy path: valid ZIP/APK header + exact size commits target and removes tmp.
            val tmpOk = File(dir, "ok.apk.tmp")
            val targetOk = File(dir, "ok.apk")
            var lastProgress = 0L
            val result = AppUpdater.streamToFile(
                input = ByteArrayInputStream(validApk),
                total = validApk.size.toLong(),
                tmp = tmpOk,
                target = targetOk,
                onProgress = { dl, _ -> lastProgress = dl },
            )
            assertEquals(targetOk, result)
            assertTrue(targetOk.isFile)
            assertFalse(tmpOk.exists())
            assertEquals(validApk.size.toLong(), lastProgress)
            assertArrayEquals(validApk, targetOk.readBytes())

            // 2. ENOSPC during fallback copy deletes BOTH tmp and partial target so no corrupt APK remains.
            val tmpEnospc = File(dir, "enospc.apk.tmp")
            val targetEnospc = File(dir, "enospc.apk")
            var caughtEnospc = false
            try {
                AppUpdater.streamToFile(
                    input = ByteArrayInputStream(validApk),
                    total = validApk.size.toLong(),
                    tmp = tmpEnospc,
                    target = targetEnospc,
                    rename = { _, _ -> false },
                    copy = { _, dst ->
                        dst.writeBytes(validApk.copyOf(16))
                        throw IOException("No space left on device")
                    },
                )
            } catch (_: IOException) {
                caughtEnospc = true
            }
            assertTrue(caughtEnospc)
            assertFalse(tmpEnospc.exists())
            assertFalse(targetEnospc.exists())

            // 3. Truncated download (downloaded != total) rejects and deletes tmp.
            val tmpTrunc = File(dir, "trunc.apk.tmp")
            val targetTrunc = File(dir, "trunc.apk")
            var caughtTrunc = false
            try {
                AppUpdater.streamToFile(
                    input = ByteArrayInputStream(validApk),
                    total = validApk.size.toLong() + 100L,
                    tmp = tmpTrunc,
                    target = targetTrunc,
                )
            } catch (_: IOException) {
                caughtTrunc = true
            }
            assertTrue(caughtTrunc)
            assertFalse(tmpTrunc.exists())
            assertFalse(targetTrunc.exists())

            // 4. Oversized payload (stream exceeds maxBytes) aborts and cleans up tmp.
            val tmpBig = File(dir, "big.apk.tmp")
            val targetBig = File(dir, "big.apk")
            var caughtBig = false
            try {
                AppUpdater.streamToFile(
                    input = ByteArrayInputStream(validApk),
                    total = -1L,
                    tmp = tmpBig,
                    target = targetBig,
                    maxBytes = 32L,
                )
            } catch (_: IOException) {
                caughtBig = true
            }
            assertTrue(caughtBig)
            assertFalse(tmpBig.exists())
            assertFalse(targetBig.exists())

            // 5. Non-APK 200 OK HTML body is rejected by ZIP magic check and cleaned up.
            val tmpHtml = File(dir, "html.apk.tmp")
            val targetHtml = File(dir, "html.apk")
            val html = "<html><body>Captive portal</body></html>".toByteArray()
            var caughtBadHeader = false
            try {
                AppUpdater.streamToFile(
                    input = ByteArrayInputStream(html),
                    total = html.size.toLong(),
                    tmp = tmpHtml,
                    target = targetHtml,
                )
            } catch (_: IOException) {
                caughtBadHeader = true
            }
            assertTrue(caughtBadHeader)
            assertFalse(tmpHtml.exists())
            assertFalse(targetHtml.exists())

            // 6. Mid-stream cancellation rethrows CancellationException and removes tmp cleanly.
            val tmpCancel = File(dir, "cancel.apk.tmp")
            val targetCancel = File(dir, "cancel.apk")
            var caughtCancel = false
            val job = launch {
                var reads = 0
                val cancellingStream = object : InputStream() {
                    override fun read(): Int = -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (++reads == 1) {
                            System.arraycopy(validApk, 0, b, off, 4)
                            return 4
                        }
                        this@launch.cancel()
                        return 4
                    }
                }
                try {
                    AppUpdater.streamToFile(
                        input = cancellingStream,
                        total = validApk.size.toLong(),
                        tmp = tmpCancel,
                        target = targetCancel,
                    )
                } catch (e: CancellationException) {
                    caughtCancel = true
                    throw e
                }
            }
            job.join()
            assertTrue(caughtCancel)
            assertFalse(tmpCancel.exists())
            assertFalse(targetCancel.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an unreadable APK is only blamed on the phone when it is whole`() {
        val dir = Files.createTempDirectory("unreadable").toFile()
        try {
            fun apk(name: String, vararg entries: Pair<String, ByteArray>) = File(dir, name).also { file ->
                ZipOutputStream(file.outputStream()).use { zip ->
                    for ((path, bytes) in entries) {
                        zip.putNextEntry(ZipEntry(path))
                        zip.write(bytes)
                    }
                }
            }
            val whole = apk("whole.apk", "AndroidManifest.xml" to ByteArray(5_000) { (it * 31).toByte() })
            assertTrue(AppUpdater.unreadable(whole) is ReleaseUnsupportedException)
            val cut = File(dir, "cut.apk").apply { writeBytes(whole.readBytes().copyOf(whole.length().toInt() / 2)) }
            assertTrue(AppUpdater.unreadable(cut) is ReleaseDamagedException)
            assertTrue(AppUpdater.unreadable(apk("other.zip", "readme.txt" to byteArrayOf(1))) is ReleaseDamagedException)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun streamToFileCopyFallbackAndPreReadLimitsPlusParseLatestAndSignerEdges() = runTest {
        val dir = Files.createTempDirectory("pinpoint-updater-edges").toFile()
        try {
            val validApk = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64) { (it + 3).toByte() }

            // 1. Successful copy fallback when rename returns false.
            val tmpCopy = File(dir, "copy.apk.tmp")
            val targetCopy = File(dir, "copy.apk")
            val copied = AppUpdater.streamToFile(
                input = ByteArrayInputStream(validApk),
                total = validApk.size.toLong(),
                tmp = tmpCopy,
                target = targetCopy,
                rename = { _, _ -> false },
            )
            assertEquals(targetCopy, copied)
            assertTrue(targetCopy.isFile)
            assertFalse(tmpCopy.exists())
            assertArrayEquals(validApk, targetCopy.readBytes())

            // 2. Pre-read total > maxBytes rejects before reading a single byte.
            val tmpPre = File(dir, "pre.apk.tmp")
            val targetPre = File(dir, "pre.apk")
            var threwPre = false
            try {
                AppUpdater.streamToFile(
                    input = object : InputStream() {
                        override fun read(): Int = throw AssertionError("must not read")
                        override fun read(b: ByteArray, off: Int, len: Int): Int = throw AssertionError("must not read")
                    },
                    total = 1025L,
                    tmp = tmpPre,
                    target = targetPre,
                    maxBytes = 1024L,
                )
            } catch (_: IOException) {
                threwPre = true
            }
            assertTrue(threwPre)
            assertFalse(tmpPre.exists())
            assertFalse(targetPre.exists())

            // 3. Empty 0-byte stream with unknown length rejects as incomplete and cleans up.
            val tmpEmpty = File(dir, "empty.apk.tmp")
            val targetEmpty = File(dir, "empty.apk")
            var emptyMsg = ""
            try {
                AppUpdater.streamToFile(
                    input = ByteArrayInputStream(ByteArray(0)),
                    total = -1L,
                    tmp = tmpEmpty,
                    target = targetEmpty,
                )
            } catch (e: IOException) {
                emptyMsg = e.message.orEmpty()
            }
            assertTrue("Expected Incomplete message, got: $emptyMsg", emptyMsg.contains("Incomplete"))
            assertFalse(tmpEmpty.exists())
            assertFalse(targetEmpty.exists())
        } finally {
            dir.deleteRecursively()
        }

        // 4. parseLatest prioritizes Pinpoint-*.apk regardless of order, falls back to any .apk, sanitizes html_url.
        val priorityJson = """
            {
              "tag_name": "v2.0.0",
              "html_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/tag/v2.0.0",
              "assets": [
                {"name": "other.apk", "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v2.0.0/other.apk", "size": 100},
                {"name": "Pinpoint-v2.0.0.apk", "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v2.0.0/Pinpoint-v2.0.0.apk", "size": 200}
              ]
            }
        """.trimIndent()
        val chosen = requireNotNull(AppUpdater.parseLatest(priorityJson, "1.0.0"))
        assertEquals("Pinpoint-v2.0.0.apk", chosen.apkName)

        val fallbackJson = """
            {
              "tag_name": "v2.0.0",
              "html_url": "https://evil.example/rel",
              "assets": [
                {"name": "checksums.txt", "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v2.0.0/checksums.txt", "size": 10},
                {"name": "app-release.apk", "browser_download_url": "https://github.com/Bruno-Alumn/Pinpoint/releases/download/v2.0.0/app-release.apk", "size": 200}
              ]
            }
        """.trimIndent()
        val fallback = requireNotNull(AppUpdater.parseLatest(fallbackJson, "1.0.0"))
        assertEquals("app-release.apk", fallback.apkName)
        assertEquals(AppUpdater.RELEASES_URL, fallback.releaseUrl)

        // 5. latestOrThrow returns null (not ReleaseNotReadyException) for prereleases.
        assertNull(AppUpdater.latestOrThrow("""{"tag_name":"v9.0.0","prerelease":true,"assets":[]}""", "1.0.0"))

        // 6. isUpdateOf empty ownSigners and multi-signer superset/subset behavior.
        assertTrue(AppUpdater.isUpdateOf("a", 2, setOf("s1"), "a", 1, emptySet()))
        assertFalse(AppUpdater.isUpdateOf("a", 2, setOf("s1"), "a", 1, setOf("s1", "s2")))
        assertTrue(AppUpdater.isUpdateOf("a", 2, setOf("s1", "s2", "s3"), "a", 1, setOf("s1", "s2")))
    }

    @Test
    fun downloadApkDeletesAnApkThatVerifyRejects() = inFolder { dir ->
        var verifiedFile: File? = null
        var threwDamaged = false
        try {
            AppUpdater.downloadApk(
                dir = dir,
                update = update(),
                open = { FakeConnection(200, ByteArrayInputStream(apk), apk.size.toLong()) },
                verify = { file ->
                    verifiedFile = file
                    assertTrue(file.isFile)
                    throw ReleaseDamagedException()
                },
            )
        } catch (_: ReleaseDamagedException) {
            threwDamaged = true
        }
        assertTrue(threwDamaged)
        assertNotNull(verifiedFile)
        assertFalse("rejected APK must be deleted", verifiedFile!!.exists())
        assertTrue("download directory must be left clean", dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun downloadsNeverVerifyAtTheSameTime() = inFolder { dir ->
        val inside = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        kotlinx.coroutines.coroutineScope {
            repeat(3) {
                launch(kotlinx.coroutines.Dispatchers.IO) {
                    AppUpdater.downloadApk(
                        dir = dir,
                        update = update(),
                        open = { FakeConnection(200, ByteArrayInputStream(apk), apk.size.toLong()) },
                        verify = { file ->
                            val now = inside.incrementAndGet()
                            most.updateAndGet { maxOf(it, now) }
                            Thread.sleep(40)
                            assertTrue("no other download removes it meanwhile", file.isFile)
                            inside.decrementAndGet()
                            calls.incrementAndGet()
                        },
                    )
                }
            }
        }
        assertEquals(3, calls.get())
        assertEquals(1, most.get())
    }
}

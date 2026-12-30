package io.github.brunoalumn.pinpoint.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Locale

class AppUpdaterTest {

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
}

package io.github.brunoalumn.pinpoint.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://evilgithub.com/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("https://github.com.evil.example/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("http://github.com/asset.apk"))
        assertFalse(AppUpdater.isTrustedReleaseUrl("file:///sdcard/app.apk"))
    }
}

package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.net.AppUpdater
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import io.github.brunoalumn.pinpoint.net.InstallStart
import io.github.brunoalumn.pinpoint.net.ReleaseDamagedException
import io.github.brunoalumn.pinpoint.net.ReleaseNotReadyException
import io.github.brunoalumn.pinpoint.net.ReleaseUnsupportedException
import io.github.brunoalumn.pinpoint.net.ReleaseUpdate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdatesTest {
    @get:Rule val folder = TemporaryFolder()

    private val update = ReleaseUpdate("9.0.0", "v9.0.0", "", "", 5, "", "")
    private val day = AppUpdater.AUTO_CHECK_INTERVAL_MS

    private inner class Host : UpdateHost {
        override var lastCheck = 0L
        override var mocking = false
        var time = 10 * day
        var latest: () -> ReleaseUpdate? = { update }
        var checks = 0
        var downloads = 0
        var apk = CompletableDeferred<File>()
        lateinit var progress: (Long, Long) -> Unit
        var allowed = true
        val installed = ArrayList<File>()
        val said = ArrayList<String>()
        val actions = ArrayList<Pair<String?, () -> Unit>>()
        val opened = ArrayList<SettingsSection>()
        override fun now() = time
        override suspend fun fetchLatest(): ReleaseUpdate? {
            checks++
            return latest()
        }
        override suspend fun download(update: ReleaseUpdate, onProgress: (Long, Long) -> Unit): File {
            downloads++
            progress = onProgress
            return apk.await()
        }
        override fun canInstall() = allowed
        override fun install(apk: File): InstallStart {
            if (!allowed) return InstallStart.NEEDS_PERMISSION
            installed += apk
            return InstallStart.OPENED
        }
        override fun say(text: String, action: String?, onAction: () -> Unit) {
            said += text
            actions += action to onAction
        }
        override fun openSettings(section: SettingsSection) { opened += section }
    }

    private fun test(body: suspend TestScope.(Host, AppUpdates) -> Unit) = runTest {
        val host = Host()
        body(host, AppUpdates(host, backgroundScope))
    }

    @Test fun `checks, downloads and installs`() = test { host, updates ->
        updates.check()
        runCurrent()
        assertEquals(UpdateState.Available(update), updates.state)
        updates.download(update)
        updates.download(update)
        runCurrent()
        assertEquals("only one at a time", 1, host.downloads)
        assertEquals(UpdateState.Downloading(update, null), updates.state)
        host.progress(1, 4)
        runCurrent()
        assertEquals(UpdateState.Downloading(update, 25), updates.state)
        val apk = folder.newFile()
        host.apk.complete(apk)
        runCurrent()
        host.progress(2, 4)
        runCurrent()
        assertEquals("late progress is ignored", UpdateState.ReadyToInstall(update, apk), updates.state)
        assertEquals(listOf(apk), host.installed)
    }

    @Test fun `does not end a session unasked`() = test { host, updates ->
        host.mocking = true
        val apk = folder.newFile()
        host.apk.complete(apk)
        updates.download(update)
        runCurrent()
        assertEquals(UpdateState.ReadyToInstall(update, apk), updates.state)
        assertTrue(host.installed.isEmpty())
        updates.install(apk)
        assertEquals(listOf(apk), host.installed)
    }

    @Test fun `a cancelled download can be started again`() = test { host, updates ->
        updates.download(update)
        runCurrent()
        val late = host.progress
        updates.cancelDownload()
        runCurrent()
        assertEquals(UpdateState.Available(update), updates.state)
        updates.download(update)
        runCurrent()
        late(3, 4)
        runCurrent()
        assertEquals("not mixed up with the first", UpdateState.Downloading(update, null), updates.state)
        assertEquals(2, host.downloads)
    }

    @Test fun `a failed download is retried directly`() = test { host, updates ->
        host.apk.completeExceptionally(IOException())
        updates.download(update)
        runCurrent()
        assertEquals(UpdateState.Error("Download failed", update), updates.state)
    }

    @Test fun `a release for newer phones is not downloaded over and over`() = test { host, updates ->
        host.apk.completeExceptionally(ReleaseUnsupportedException())
        updates.download(update)
        runCurrent()
        assertEquals(UpdateState.Error("Pinpoint 9.0.0 does not support this phone"), updates.state)
    }

    @Test fun `a damaged release is not blamed on the phone or the connection`() = test { host, updates ->
        host.apk.completeExceptionally(ReleaseDamagedException())
        updates.download(update)
        runCurrent()
        assertEquals(UpdateState.Error("The file published for 9.0.0 is damaged. Try again later"), updates.state)
    }

    @Test fun `the update message leads to the update`() = test { host, updates ->
        updates.onResume(autoCheck = true)
        runCurrent()
        val (label, open) = host.actions.single()
        assertEquals("Update", label)
        assertTrue("only when tapped", host.opened.isEmpty())
        open()
        assertEquals(listOf(SettingsSection.ABOUT), host.opened)
    }

    @Test fun `installs after the permission was given`() = test { host, updates ->
        host.allowed = false
        host.lastCheck = host.time
        val apk = folder.newFile()
        updates.install(apk)
        updates.onResume(autoCheck = true)
        assertTrue(host.installed.isEmpty())
        host.allowed = true
        updates.onResume(autoCheck = true)
        updates.onResume(autoCheck = true)
        assertEquals("once", listOf(apk), host.installed)
    }

    @Test fun `looks again when the file is gone`() = test { host, updates ->
        updates.install(File(folder.root, "gone.apk"))
        runCurrent()
        assertEquals(1, host.checks)
        assertEquals(UpdateState.Available(update), updates.state)
    }

    @Test fun `checks by itself once a day`() = test { host, updates ->
        host.latest = { null }
        updates.onResume(autoCheck = false)
        runCurrent()
        assertEquals(0, host.checks)
        updates.onResume(autoCheck = true)
        runCurrent()
        updates.onResume(autoCheck = true)
        runCurrent()
        assertEquals(1, host.checks)
        assertTrue("quietly", host.said.isEmpty())
        host.time += day
        host.latest = { update }
        updates.onResume(autoCheck = true)
        runCurrent()
        assertEquals("also after being up to date", 2, host.checks)
        assertEquals(listOf("Pinpoint 9.0.0 is available"), host.said)
        host.time += day
        updates.onResume(autoCheck = true)
        runCurrent()
        assertEquals("not over an update on offer", 2, host.checks)
    }

    @Test fun `a clock set back does not stop the checks`() = test { host, updates ->
        host.lastCheck = host.time + 100 * day
        updates.onResume(autoCheck = true)
        runCurrent()
        assertEquals(1, host.checks)
    }

    @Test fun `a failed check says why and does not count`() = test { host, updates ->
        host.latest = { throw IOException() }
        updates.onResume(autoCheck = true)
        runCurrent()
        assertEquals("quiet when nobody asked", UpdateState.Idle, updates.state)
        val expected = mapOf(
            IOException() to "Could not reach GitHub",
            HttpStatusException(403) to "GitHub allows no more checks right now. Try again later",
            ReleaseNotReadyException("9.0.0") to "Pinpoint 9.0.0 is about to be released",
        )
        expected.forEach { (error, text) ->
            host.latest = { throw error }
            updates.check()
            runCurrent()
            val state = updates.state as UpdateState.Error
            assertEquals(text, state.message)
            assertNull(state.update)
        }
        assertEquals(0L, host.lastCheck)
    }

    @Test fun `handles manual up to date, rate limit 429, unknown size progress, install failed and evicted waiting apk`() = test { host, updates ->
        // 1. Manual check when already on latest emits up-to-date notice.
        host.latest = { null }
        updates.check(manual = true)
        runCurrent()
        assertEquals(UpdateState.UpToDate, updates.state)
        assertEquals(listOf("Pinpoint is up to date"), host.said)

        // 2. HTTP 429 maps to the rate-limit error message.
        host.latest = { throw HttpStatusException(429) }
        updates.check(manual = true)
        runCurrent()
        assertEquals(UpdateState.Error("GitHub allows no more checks right now. Try again later"), updates.state)

        // 3. onResume(autoCheck = true) retries quietly from UpdateState.Error when due.
        host.lastCheck = 0L
        host.latest = { update }
        updates.onResume(autoCheck = true)
        runCurrent()
        assertEquals(UpdateState.Available(update), updates.state)

        // 4. cancelDownload() outside Downloading is a no-op.
        updates.cancelDownload()
        assertEquals(UpdateState.Available(update), updates.state)

        // 5. Unknown total size (<= 0) keeps progress percent null.
        updates.download(update)
        runCurrent()
        host.progress(50L, -1L)
        assertEquals(UpdateState.Downloading(update, null), updates.state)
        host.progress(100L, 0L)
        assertEquals(UpdateState.Downloading(update, null), updates.state)

        // 6. Evicted waiting APK clears waiting without installing even if recreated later.
        val apkFile = folder.newFile("Pinpoint-evicted.apk")
        host.allowed = false
        host.apk.complete(apkFile)
        runCurrent()
        assertTrue(host.installed.isEmpty())

        assertTrue(apkFile.delete())
        host.allowed = true
        updates.onResume(autoCheck = false)
        assertTrue("deleted waiting APK must not install", host.installed.isEmpty())

        apkFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        updates.onResume(autoCheck = false)
        assertTrue("cleared waiting state must not install recreated file", host.installed.isEmpty())

        // 7. InstallStart.FAILED emits error notice and does not arm waiting.
        val failedSaid = ArrayList<String>()
        var failedInstallCalls = 0
        val failingHost = object : UpdateHost {
            override var lastCheck = 0L
            override val mocking = false
            override fun now() = host.time
            override suspend fun fetchLatest(): ReleaseUpdate? = null
            override suspend fun download(update: ReleaseUpdate, onProgress: (Long, Long) -> Unit): File = apkFile
            override fun canInstall() = true
            override fun install(apk: File): InstallStart {
                failedInstallCalls++
                return InstallStart.FAILED
            }
            override fun say(text: String, action: String?, onAction: () -> Unit) {
                failedSaid += text
            }
            override fun openSettings(section: SettingsSection) = Unit
        }
        val failingUpdates = AppUpdates(failingHost, backgroundScope)
        failingUpdates.install(apkFile)
        assertEquals(1, failedInstallCalls)
        assertEquals(listOf("Could not open Android's installer"), failedSaid)
        failingUpdates.onResume(autoCheck = false)
        assertEquals("FAILED must not arm waiting retry", 1, failedInstallCalls)
    }
}

package io.github.brunoalumn.pinpoint.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.brunoalumn.pinpoint.net.AppUpdater
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import io.github.brunoalumn.pinpoint.net.InstallStart
import io.github.brunoalumn.pinpoint.net.ReleaseDamagedException
import io.github.brunoalumn.pinpoint.net.ReleaseNotReadyException
import io.github.brunoalumn.pinpoint.net.ReleaseUnsupportedException
import io.github.brunoalumn.pinpoint.net.ReleaseUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Immutable
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val update: ReleaseUpdate) : UpdateState

    /** [percent] is null while the size is unknown. */
    data class Downloading(val update: ReleaseUpdate, val percent: Int?) : UpdateState
    data class ReadyToInstall(val update: ReleaseUpdate, val apk: File) : UpdateState

    /** [update] is set if it is the download that failed. */
    data class Error(val message: String, val update: ReleaseUpdate? = null) : UpdateState
}

/** What updating needs from the rest of the app. */
interface UpdateHost {
    var lastCheck: Long
    /** Installing ends the app, and with it the mock location. */
    val mocking: Boolean
    fun now(): Long
    suspend fun fetchLatest(): ReleaseUpdate?
    suspend fun download(update: ReleaseUpdate, onProgress: (Long, Long) -> Unit): File
    fun canInstall(): Boolean
    fun install(apk: File): InstallStart
    fun say(text: String, action: String? = null, onAction: () -> Unit = {})
    fun openSettings(section: SettingsSection)
}

/** Finds, downloads and hands over new versions. Only to be used from the main thread. */
class AppUpdates(private val host: UpdateHost, private val scope: CoroutineScope) {
    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    private var job: Job? = null

    /** Waits for the user to come back from allowing installs. */
    private var waiting: File? = null

    fun onResume(autoCheck: Boolean) {
        val apk = waiting
        if (apk != null && host.canInstall()) {
            waiting = null
            if (apk.isFile) install(apk)
        }
        val settled = state is UpdateState.Idle || state is UpdateState.UpToDate || state is UpdateState.Error
        // A clock that was set back must not hold checks up.
        val due = host.now() - host.lastCheck !in 0 until AppUpdater.AUTO_CHECK_INTERVAL_MS
        if (autoCheck && settled && due) check(manual = false)
    }

    fun check(manual: Boolean = true) {
        if (job?.isActive == true) return
        val before = state
        state = UpdateState.Checking
        job = scope.launch {
            try {
                val found = host.fetchLatest()
                host.lastCheck = host.now()
                if (found != null) {
                    state = UpdateState.Available(found)
                    if (!manual) {
                        host.say("Pinpoint ${found.version} is available", "Update") { host.openSettings(SettingsSection.ABOUT) }
                    }
                } else {
                    state = UpdateState.UpToDate
                    if (manual) host.say("Pinpoint is up to date")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = if (manual) UpdateState.Error(reason(e)) else before
            }
        }
    }

    fun download(update: ReleaseUpdate) {
        if (job?.isActive == true) return
        state = UpdateState.Downloading(update, null)
        job = scope.launch {
            val me = coroutineContext[Job]
            var shown = -1
            try {
                val apk = host.download(update) { done, total ->
                    val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
                    // Called for every few kilobytes.
                    if (percent != shown) {
                        shown = percent
                        scope.launch {
                            if (job === me && state is UpdateState.Downloading) state = UpdateState.Downloading(update, percent)
                        }
                    }
                }
                state = UpdateState.ReadyToInstall(update, apk)
                // Android's installer comes up by itself unless that would end a session unasked.
                if (!host.mocking) install(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (_: ReleaseUnsupportedException) {
                state = UpdateState.Error("Pinpoint ${update.version} does not support this phone")
            } catch (_: ReleaseDamagedException) {
                state = UpdateState.Error("The file published for ${update.version} is damaged. Try again later")
            } catch (_: Exception) {
                state = UpdateState.Error("Download failed", update)
            }
        }
    }

    fun cancelDownload() {
        val downloading = state as? UpdateState.Downloading ?: return
        job?.cancel()
        job = null
        state = UpdateState.Available(downloading.update)
    }

    fun install(apk: File) {
        if (!apk.isFile) {
            state = UpdateState.Idle
            check()
            return
        }
        when (host.install(apk)) {
            InstallStart.OPENED -> Unit
            InstallStart.NEEDS_PERMISSION -> {
                waiting = apk
                host.say("Allow Pinpoint to install updates, then return")
            }
            InstallStart.FAILED -> host.say("Could not open Android's installer")
        }
    }

    private fun reason(e: Exception) = when {
        e is ReleaseNotReadyException -> "Pinpoint ${e.version} is about to be released"
        e is HttpStatusException && (e.code == 403 || e.code == 429) -> "GitHub allows no more checks right now. Try again later"
        else -> "Could not reach GitHub"
    }
}

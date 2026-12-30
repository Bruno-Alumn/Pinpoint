package io.github.brunoalumn.pinpoint.mock

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.brunoalumn.pinpoint.app

internal enum class NotificationActionOutcome {
    HANDLED,
    DISMISSED_STALE,
    IGNORED,
}

/**
 * Non-exported receiver for active mock-location notification buttons (Pause / Resume / Stop).
 * Handling notification taps via broadcast avoids starting a foreground service from the
 * background on Android 12–16+ just to stop a session or dismiss a lingering notification.
 */
class MockActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.app
        val pending = goAsync()
        val work: () -> Unit = {
            try {
                dispatchAction(
                    action = action,
                    sessionActive = app.session.state.value.active,
                    hasMockAccess = { app.access.refresh() },
                    pauseSession = { app.session.pause() },
                    resumeSession = { app.session.resume() },
                    startLast = { app.controller.startLast() },
                    stopSession = { app.controller.stop() },
                    cancelNotification = { cancelActiveNotification(context) },
                )
            } finally {
                pending?.finish()
            }
        }
        if (pending != null) app.runInBackground(work) else work()
    }

    private fun cancelActiveNotification(context: Context) {
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(MockLocationService.NOTIFICATION_ID)
        } catch (_: RuntimeException) {
            // Best-effort cleanup if notification service is unavailable.
        }
    }

    internal companion object {
        internal fun dispatchAction(
            action: String?,
            sessionActive: Boolean,
            hasMockAccess: () -> Boolean,
            pauseSession: () -> Unit,
            resumeSession: () -> Unit,
            startLast: () -> Boolean,
            stopSession: () -> Unit,
            cancelNotification: () -> Unit,
        ): NotificationActionOutcome = when (action) {
            MockLocationService.ACTION_STOP -> {
                stopSession()
                cancelNotification()
                NotificationActionOutcome.HANDLED
            }
            MockLocationService.ACTION_PAUSE -> {
                if (sessionActive) {
                    pauseSession()
                    NotificationActionOutcome.HANDLED
                } else {
                    cancelNotification()
                    NotificationActionOutcome.DISMISSED_STALE
                }
            }
            MockLocationService.ACTION_RESUME -> {
                if (!hasMockAccess()) {
                    stopSession()
                    cancelNotification()
                    NotificationActionOutcome.DISMISSED_STALE
                } else if (sessionActive) {
                    resumeSession()
                    NotificationActionOutcome.HANDLED
                } else if (startLast()) {
                    NotificationActionOutcome.HANDLED
                } else {
                    cancelNotification()
                    NotificationActionOutcome.DISMISSED_STALE
                }
            }
            else -> NotificationActionOutcome.IGNORED
        }
    }
}

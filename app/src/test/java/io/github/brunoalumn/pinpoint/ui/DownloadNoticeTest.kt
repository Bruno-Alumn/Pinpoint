package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.map.OfflineDownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNoticeTest {
    private val tenMb = Format.bytes(10 * 1024L * 1024L)

    private fun notice(
        downloaded: Int,
        skipped: Int = 0,
        failed: Int = 0,
        missing: Int = 0,
        lost: Boolean = false,
        recorded: Boolean = true,
        update: Boolean = false,
    ) = downloadNotice(
        "Paris",
        OfflineDownloadProgress(
            MapLayer.STANDARD, OfflineDetail.STREETS, "Paris", total = 10, completed = 10, downloaded = downloaded, skipped = skipped,
            failed = failed, bytesDownloaded = downloaded * 1024L * 1024L, active = false, offlineAbort = lost,
        ),
        missing, recorded, update,
    )

    @Test
    fun aNewAreaSaysWhatWasSaved() {
        assertEquals("Saved Paris offline ($tenMb)", notice(downloaded = 10))
        assertEquals("Saved Paris offline", notice(downloaded = 0, skipped = 10))
        assertEquals("Saved Paris, but some parts are missing", notice(downloaded = 8, failed = 2, missing = 2))
        assertEquals("Some parts of Paris could not be updated", notice(downloaded = 8, failed = 2))
        assertEquals("Connection lost. Saved Paris, but some parts are missing.", notice(downloaded = 2, failed = 6, missing = 8, lost = true))
    }

    @Test
    fun anUpdateOnlyClaimsWhatItDid() {
        assertEquals("Paris is up to date", notice(downloaded = 0, skipped = 10, update = true))
        assertEquals("Updated Paris ($tenMb)", notice(downloaded = 10, update = true))
        assertEquals("The missing parts of Paris could not be downloaded", notice(downloaded = 0, skipped = 8, failed = 2, missing = 2, update = true))
        assertEquals("Some parts of Paris are still missing", notice(downloaded = 1, skipped = 8, failed = 1, missing = 1, update = true))
        assertEquals("Some parts of Paris could not be updated", notice(downloaded = 0, skipped = 8, failed = 2, update = true))
        assertEquals("Connection lost. Some parts of Paris are still missing.", notice(downloaded = 1, failed = 6, missing = 7, lost = true, update = true))
        assertEquals("Connection lost. Some parts of Paris are not up to date.", notice(downloaded = 1, failed = 6, lost = true, update = true))
    }

    @Test
    fun anAreaThatCouldNotBeKeptIsNotCalledSaved() {
        assertEquals("Connection lost. What was downloaded is kept.", notice(downloaded = 2, failed = 6, missing = 8, lost = true, recorded = false))
        assertEquals("Some parts of Paris could not be downloaded", notice(downloaded = 8, failed = 2, missing = 2, recorded = false))
    }
}

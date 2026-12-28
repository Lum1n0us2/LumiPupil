package xyz.quaver.pupil.util

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateDownloadTest {
    private fun action(status: Int?, reason: Int? = null, apk: Boolean = false, current: Long = 12L) =
        updateDownloadAction(12L, current, status, reason, apk)

    @Test
    fun anOldBroadcastCannotReplaceANewerDownloadOrUndoCancellation() {
        assertEquals(UpdateDownloadAction.IGNORE, action(DownloadManager.STATUS_FAILED, current = 13L))
        assertEquals(UpdateDownloadAction.IGNORE, action(DownloadManager.STATUS_SUCCESSFUL, apk = true, current = -1L))
    }

    @Test
    fun pendingRunningAndPausedDownloadsNeverRequestAnotherCopy() {
        listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)
            .forEach { assertEquals(UpdateDownloadAction.WAIT, action(it)) }
    }

    @Test
    fun manualChecksCanReplaceOnlyTheCurrentUnfinishedRequest() {
        for (status in listOf(DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING)) {
            assertEquals(UpdateDownloadAction.MANAGE, updateDownloadAction(12, 12, status, null, false, manual = true))
            assertEquals(UpdateDownloadAction.IGNORE, updateDownloadAction(12, 13, status, null, false, manual = true))
        }
        assertEquals(UpdateDownloadAction.INSTALL,
            updateDownloadAction(12, 12, DownloadManager.STATUS_SUCCESSFUL, null, true, manual = true))
    }

    @Test
    fun onlyACompletedReadableApkCanBeInstalled() {
        assertEquals(UpdateDownloadAction.INSTALL, action(DownloadManager.STATUS_SUCCESSFUL, apk = true))
        assertEquals(UpdateDownloadAction.RETRY, action(DownloadManager.STATUS_SUCCESSFUL))
        assertEquals(UpdateDownloadAction.RETRY, action(null))
        assertEquals(UpdateDownloadAction.RETRY, action(DownloadManager.STATUS_FAILED, 404, apk = true))
    }

    @Test
    fun distinguishesInsufficientSpaceFromOtherFailures() {
        assertEquals(UpdateDownloadAction.NO_SPACE,
            action(DownloadManager.STATUS_FAILED, DownloadManager.ERROR_INSUFFICIENT_SPACE))
        assertEquals(UpdateDownloadAction.RETRY,
            action(DownloadManager.STATUS_FAILED, DownloadManager.ERROR_CANNOT_RESUME))
    }

    @Test
    fun retryUsesTheOriginalRepositoryAndVersionEvenAfterRestart() {
        val repo = "https://github.com/Lum1n0us2/LumiPupil"
        val tagged = "$repo/releases/download/v1.2.3/LumiPupil-v1.2.3.apk"
        val unprefixed = "$repo/releases/download/1.2.3/LumiPupil-v1.2.3.apk"
        assertEquals(tagged, retryApkUrl(repo, "1.2.3", ""))
        assertEquals(tagged, retryApkUrl(repo, "1.2.3", tagged))
        assertEquals(unprefixed, retryApkUrl(repo, "1.2.3", unprefixed))
        assertEquals(tagged, retryApkUrl(repo, "1.2.3", unprefixed.replace("1.2.3", "1.2.4")))
        assertEquals(tagged, retryApkUrl(repo, "1.2.3", unprefixed.replace("github.com", "example.com")))
    }
}

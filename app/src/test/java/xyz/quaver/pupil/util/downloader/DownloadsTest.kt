package xyz.quaver.pupil.util.downloader

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadsTest {
    private val id = 8742352

    @After
    fun reset() = Downloads.forget(id)

    @Test
    fun recordsOnlyAttemptedFailuresInPageOrderAcrossWorkers() {
        Downloads.begin(id, total = 6)
        Downloads.fail(id, 5, DownloadFailure.NETWORK)
        Downloads.complete(id, 1)
        Downloads.fail(id, 5, DownloadFailure.NETWORK)
        Downloads.fail(id, 0, DownloadFailure.NETWORK)
        Downloads.fail(id, 3, DownloadFailure.NETWORK, attempted = false)
        Downloads.fail(id, 2, DownloadFailure.OUT_OF_SPACE)
        assertEquals(DownloadState.Downloading(1, 6), Downloads.state(id))
        Downloads.fail(id, 4, DownloadFailure.OUT_OF_SPACE, attempted = false)
        val result = Downloads.state(id) as DownloadState.Failed
        assertEquals(DownloadFailure.OUT_OF_SPACE, result.reason)
        assertEquals(1, result.completed)
        assertEquals(6, result.total)
        assertEquals(listOf(1, 3, 6), result.failedPages)
        assertEquals(mapOf(1 to DownloadFailure.NETWORK, 6 to DownloadFailure.NETWORK), result.otherPageReasons)
        assertEquals(ImageProgress.Failed(DownloadFailure.OUT_OF_SPACE), Downloads.imageProgress(id, 4))
    }

    @Test
    fun interruptedAndRetriedAttemptsDoNotCarryOldPageNumbersForward() {
        Downloads.begin(id, total = 2)
        Downloads.fail(id, 0, DownloadFailure.STORAGE)
        Downloads.paused(id)
        Downloads.begin(id, total = 2)
        Downloads.complete(id, 0)
        Downloads.fail(id, 1, DownloadFailure.NETWORK)
        assertEquals(DownloadState.Failed(DownloadFailure.NETWORK, 1, 2, listOf(2)), Downloads.state(id))

        Downloads.preparing(id)
        Downloads.failed(id, DownloadFailure.SOURCE_MISSING)
        assertEquals(DownloadState.Failed(DownloadFailure.SOURCE_MISSING, 0, 0), Downloads.state(id))
    }

    @Test
    fun insufficientSpaceBeforeFirstRequestHasNoFailedPage() {
        Downloads.begin(id, total = 5, verifyDestination = true)
        Downloads.complete(id, 2)
        Downloads.verificationFailed(id, DownloadFailure.OUT_OF_SPACE)
        assertEquals(DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 1, 5), Downloads.state(id))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 2))
    }

    @Test
    fun readingDuringFailedRepairPreservesTheAttemptEvenIfTheZipCannotReopen() {
        val task = PendingDownload(TransferStatus.FAILED, reason = DownloadFailure.STORAGE, verifying = true)
        Downloads.preparing(id)
        Downloads.restoreStopped(id, task, failedRepairIndex = 3)
        assertEquals(DownloadState.Failed(DownloadFailure.STORAGE, 0, 0, listOf(4)), Downloads.state(id))
    }

    @Test
    fun offlineRepairKeepsCheckedPagesAndStopsOnlyUnavailablePages() {
        val queue = DownloadQueue("") {}
        queue.start(id, verifying = true)
        Downloads.begin(id, total = 4, verifyDestination = true)
        Downloads.complete(id, 0)
        Downloads.complete(id, 3)
        Downloads.advance(id, 1, 0.5f)
        Downloads.verificationFailed(id, DownloadFailure.NETWORK, failedRepairIndex = 1)

        assertEquals(DownloadState.Failed(DownloadFailure.NETWORK, 2, 4, listOf(2)), Downloads.state(id))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 0))
        assertEquals(ImageProgress.Failed(DownloadFailure.NETWORK), Downloads.imageProgress(id, 1))
        assertEquals(ImageProgress.Failed(DownloadFailure.NETWORK), Downloads.imageProgress(id, 2))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 3))
        queue.finish(id, Downloads.state(id))
        assertEquals(
            PendingDownload(TransferStatus.FAILED, 2, 4, DownloadFailure.NETWORK, verifying = true,
                failureId = queue.failureHistory.entries.single().attemptId),
            queue.items[id],
        )
    }

    @Test
    fun localReopenUsesActualFilesAndKeepsRetryAvailable() {
        val task = PendingDownload(TransferStatus.FAILED, 0, 0, DownloadFailure.NETWORK, verifying = true)
        Downloads.begin(id, total = 3, verifyDestination = true)
        Downloads.complete(id, 2)
        Downloads.restoreStopped(id, task)
        assertEquals(DownloadState.Failed(DownloadFailure.NETWORK, 1, 3), Downloads.state(id))
        assertEquals(ImageProgress.Failed(DownloadFailure.NETWORK), Downloads.imageProgress(id, 0))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 2))

        Downloads.begin(id, total = 3, verifyDestination = true)
        repeat(3) { Downloads.complete(id, it) }
        Downloads.finishFolder(id, verified = true)
        assertEquals(DownloadState.Complete(3), Downloads.state(id))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 0))
    }

    @Test
    fun allPagesReadableDoesNotCompleteAFailedArchiveReplacement() {
        Downloads.begin(id, total = 2, verifyDestination = true)
        repeat(2) { Downloads.complete(id, it) }
        Downloads.verificationFailed(id, DownloadFailure.OUT_OF_SPACE)
        assertEquals(DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 2, 2), Downloads.state(id))
        repeat(2) { assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, it)) }
    }

    @Test
    fun unreadableManifestDoesNotInheritAnEarlierSuccessfulDownload() {
        Downloads.begin(id, total = 1)
        Downloads.complete(id, 0)
        Downloads.preparing(id)
        Downloads.verificationFailed(id, DownloadFailure.INTEGRITY)
        assertEquals(DownloadState.Failed(DownloadFailure.INTEGRITY, 0, 0), Downloads.state(id))
        assertNull(Downloads.imageProgress(id, 0))
    }

    @Test
    fun readingPausedVerificationDoesNotResumeOrCompleteIt() {
        Downloads.begin(id, total = 2, verifyDestination = true)
        Downloads.complete(id, 1)
        Downloads.restoreStopped(id, PendingDownload(TransferStatus.PAUSED, verifying = true))
        assertEquals(DownloadState.Paused, Downloads.state(id))
        assertEquals(ImageProgress.Failed(DownloadFailure.INTEGRITY), Downloads.imageProgress(id, 0))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 1))
    }
}

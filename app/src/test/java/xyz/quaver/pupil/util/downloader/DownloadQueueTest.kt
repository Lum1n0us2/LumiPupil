package xyz.quaver.pupil.util.downloader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadQueueTest {
    private var saved = ""
    private fun load() = DownloadQueue(saved) { saved = it }

    @Test fun downloadAgainReplacesAFailedCheckEvenAfterRestart() {
        val queue = load()
        queue.start(10, verifying = true)
        queue.finish(10, DownloadState.Failed(DownloadFailure.NETWORK, 2, 5))
        val restarted = load()
        val task = restarted.items.getValue(10)
        assertTrue(TransferRequest.RESUME.verifies(task))
        assertFalse(TransferRequest.SAVE.verifies(task))
        assertFalse(TransferRequest.READ.verifies(task))

        restarted.start(10, verifying = TransferRequest.SAVE.verifies(task))
        restarted.finish(10, DownloadState.Failed(DownloadFailure.SOURCE_MISSING, 0, 0))
        val retry = load().items.getValue(10)
        assertFalse(retry.verifying)
        assertFalse(retry.canStartVerification(saved = true))
        assertFalse(TransferRequest.RESUME.verifies(retry))
    }

    @Test fun queueRetryEscapesAnInvalidManifestButKeepsTemporaryChecksSelective() {
        val queue = load()
        val failures = listOf(DownloadFailure.INTEGRITY, DownloadFailure.OUT_OF_SPACE, DownloadFailure.STORAGE)
        failures.forEachIndexed { index, reason ->
            queue.start(index + 1, verifying = true)
            queue.finish(index + 1, DownloadState.Failed(reason, 0, 0))
        }
        val failed = load().items
        assertFalse(TransferRequest.RESUME.verifies(failed.getValue(1)))
        assertTrue(TransferRequest.VERIFY.verifies(failed.getValue(1)))
        assertTrue(TransferRequest.RESUME.verifies(failed.getValue(2)))
        assertTrue(TransferRequest.RESUME.verifies(failed.getValue(3)))
    }

    @Test fun bothCardAndQueueResumeAPausedVerificationWithoutRestartingACancelledOne() {
        val queue = load()
        queue.start(10, verifying = true)
        queue.pause(10, DownloadState.Downloading(1, 3))
        val task = load().items.getValue(10)
        assertTrue(TransferRequest.SAVE.verifies(task))
        assertTrue(TransferRequest.RESUME.verifies(task))
        assertFalse(task.canStartVerification(saved = true))
        queue.remove(10)
        assertFalse(TransferRequest.SAVE.verifies(load().items[10]))
    }

    @Test fun pausePreservesProgressAndLateFailuresCannotResumeIt() {
        val queue = load()
        queue.start(10)
        assertTrue(queue.pause(10, DownloadState.Downloading(4, 9)))
        queue.finish(10, DownloadState.Failed(DownloadFailure.NETWORK, 4, 9))
        assertEquals(PendingDownload(TransferStatus.PAUSED, 4, 9), load().items[10])
        assertTrue(queue.ids(TransferStatus.FAILED).isEmpty())
        queue.start(10)
        queue.finish(10, DownloadState.Complete(9))
        assertTrue(load().items.isEmpty())
    }

    @Test fun retrySelectionExcludesPausedFinishedAndReaderOnlyGalleries() {
        val queue = load()
        (1..5).forEach { queue.start(it) }
        queue.pause(1, DownloadState.Preparing)
        queue.finish(2, DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 10, 10))
        queue.finish(3, DownloadState.Failed(DownloadFailure.STORAGE, 0, 0))
        queue.finish(4, DownloadState.Complete(1))
        queue.finish(6, DownloadState.Failed(DownloadFailure.NETWORK, 0, 0))
        assertEquals(setOf(2, 3), queue.ids(TransferStatus.FAILED))
        assertEquals(setOf(2, 3), load().ids(TransferStatus.FAILED))
        queue.ids(TransferStatus.FAILED).forEach(queue::start)
        assertEquals(setOf(2, 3, 5), queue.ids(TransferStatus.ACTIVE))
        assertEquals(setOf(1), queue.ids(TransferStatus.PAUSED))
    }

    @Test fun processRestartLeavesInterruptedWorkResumableWithoutStartingIt() {
        val queue = load()
        queue.start(1)
        queue.start(2)
        queue.pause(2, DownloadState.Packing(5))
        val restarted = load()
        assertEquals(setOf(1, 2), restarted.ids(TransferStatus.PAUSED))
        assertEquals(5, restarted.items[2]?.completed)
        restarted.remove(1)
        assertEquals(setOf(2), load().items.keys)
    }

    @Test fun latePauseCannotReviveCompletedOrFailedSave() {
        val queue = load()
        queue.start(1)
        assertFalse(queue.pause(1, DownloadState.Complete(3)))
        queue.finish(1, DownloadState.Complete(3))
        assertFalse(queue.pause(1, DownloadState.Preparing))
        assertTrue(queue.items.isEmpty())
    }

    @Test fun readingACompletedArchiveNeverCreatesAResumableTransfer() {
        val queue = load()
        queue.finish(8, DownloadState.Preparing)
        queue.finish(9, DownloadState.Downloading(1, 20))
        queue.finish(10, DownloadState.Complete(20))
        assertTrue(load().items.isEmpty())
    }

    @Test fun verifiedArchiveRetiresInterruptedLegacyEntryOnly() {
        val original = load()
        original.start(11)
        original.start(12)
        original.finish(12, DownloadState.Failed(DownloadFailure.STORAGE, 2, 4))
        val queue = load()
        assertTrue(queue.retireVerifiedArchive(11, queue.items.getValue(11)))
        assertFalse(queue.retireVerifiedArchive(12, queue.items.getValue(12)))
        assertEquals(setOf(12), load().items.keys)
    }

    @Test fun lateArchiveCheckCannotRetireNewWorkEvenIfPausedAgain() {
        val queue = load()
        queue.start(13)
        queue.pause(13, DownloadState.Preparing)
        val previous = queue.items.getValue(13)
        queue.start(13)
        assertFalse(queue.retireVerifiedArchive(13, previous))
        queue.pause(13, DownloadState.Preparing)
        assertFalse(queue.retireVerifiedArchive(13, previous))
        assertEquals(setOf(13), load().ids(TransferStatus.PAUSED))
    }

    @Test fun lastPageAloneCannotCompleteASaveWhoseReservationIsGone() {
        val id = 717
        try {
            Downloads.begin(id, total = 1, verifyDestination = true)
            Downloads.complete(id, 0)
            assertEquals(DownloadState.Downloading(1, 1), Downloads.state(id))
            Downloads.finishFolder(id, verified = false)
            assertEquals(DownloadState.Failed(DownloadFailure.STORAGE, 1, 1), Downloads.state(id))
            assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 0))

            Downloads.begin(id, total = 1, verifyDestination = true)
            Downloads.complete(id, 0)
            Downloads.finishFolder(id, verified = true)
            assertEquals(DownloadState.Complete(1), Downloads.state(id))
        } finally {
            Downloads.forget(id)
        }
    }

    @Test fun crossDestinationReadCanShowExistingPagesWithoutCreatingASave() {
        val id = 718
        val queue = load()
        try {
            Downloads.begin(id, total = 2, verifyDestination = true)
            Downloads.complete(id, 0)
            Downloads.restoreStopped(id, PendingDownload(
                TransferStatus.FAILED, reason = DownloadFailure.OTHER_DESTINATION
            ))
            assertEquals(DownloadState.Failed(DownloadFailure.OTHER_DESTINATION, 0, 0), Downloads.state(id))
            assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 0))
            queue.finish(id, Downloads.state(id))
            assertTrue(load().items.isEmpty())
        } finally {
            Downloads.forget(id)
        }
    }

    @Test fun cacheDeletionAndResumeCannotRaceInflightWrites() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val writes = mutableListOf<Int>()
        val old = launch {
            GalleryAccess.run(1) {
                started.complete(Unit)
                released.await()
                writes += 1
            }
        }
        started.await()
        val next = launch { GalleryAccess.run(1) { writes += 2 } }
        assertFalse(GalleryAccess.tryRun(1) { error("still busy") })
        assertTrue(GalleryAccess.tryRun(2) { true })
        released.complete(Unit)
        old.join()
        next.join()
        assertEquals(listOf(1, 2), writes)
        assertTrue(GalleryAccess.tryRun(1) { true })
    }
}

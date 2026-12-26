package xyz.quaver.pupil.util.downloader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadQueueTest {
    private var saved = ""
    private fun load() = DownloadQueue(saved) { saved = it }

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

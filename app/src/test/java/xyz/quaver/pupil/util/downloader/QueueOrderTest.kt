package xyz.quaver.pupil.util.downloader

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class QueueOrderTest {
    private var saved = ""
    private var writes = 0
    private val queue = DownloadQueue(saved) { saved = it; writes++ }

    private fun order() = queue.items.keys.toList()
    private fun running() = queue.items.filterValues { it.running }.keys.toList()
    private fun move(id: Int, move: QueueMove) = queue.move(id, queue.items.getValue(id), move)

    @Test fun orderControlsWorkerAdmissionEvenWhenCoroutinesStartBackwards() = runTest {
        (1..5).forEach(queue::start)
        val admitted = mutableListOf<Int>()
        for (id in 5 downTo 1) launch(start = CoroutineStart.UNDISPATCHED) {
            queue.awaitSlot(id)
            admitted += id
        }
        assertEquals(setOf(1, 2), admitted.toSet())
        move(5, QueueMove.UP)
        assertEquals(listOf(1, 2, 3, 5, 4), order())
        move(3, QueueMove.DOWN)
        assertEquals(listOf(1, 2, 5, 3, 4), order())
        move(4, QueueMove.FIRST)
        assertEquals(listOf(1, 2, 4, 5, 3), order())
        assertEquals(listOf(1, 2), running())
        for (id in listOf(1, 2, 4)) {
            queue.finish(id, DownloadState.Complete(5))
            yield()
        }
        assertEquals(listOf(4, 5, 3), admitted.drop(2))
    }

    @Test fun pauseAllIsOneWriteAndPreservesChecksAndFailuresAcrossRestart() {
        queue.start(8)
        queue.finish(8, DownloadState.Failed(DownloadFailure.STORAGE, 0, 0))
        queue.start(1, verifying = true)
        (2..5).forEach(queue::start)
        move(5, QueueMove.FIRST)
        val before = writes
        val paused = queue.pauseAll { id ->
            when (id) {
                1 -> DownloadState.Downloading(4, 7)
                2 -> DownloadState.Packing(9)
                else -> DownloadState.Preparing
            }
        }
        assertEquals(before + 1, writes)
        assertEquals(listOf(1, 2, 5, 3, 4), paused)
        assertTrue(running().isEmpty())
        move(4, QueueMove.UP)
        val restarted = DownloadQueue(saved) {}
        assertEquals(listOf(1, 2, 5, 4, 3), restarted.ids(TransferStatus.PAUSED).toList())
        assertEquals(setOf(8), restarted.ids(TransferStatus.FAILED))
        assertEquals(PendingDownload(TransferStatus.PAUSED, 4, 7, verifying = true), restarted.items[1])
        assertEquals(PendingDownload(TransferStatus.PAUSED, 9, 9), restarted.items[2])
        restarted.ids(TransferStatus.PAUSED).forEach { id ->
            restarted.start(id, TransferRequest.RESUME.verifies(restarted.items[id]))
        }
        assertEquals(listOf(1, 2), restarted.items.filterValues { it.running }.keys.toList())
        assertTrue(restarted.items.getValue(1).verifying)
        assertEquals(listOf(5, 4, 3), restarted.items.filterValues { it.waiting }.keys.toList())
        assertEquals(DownloadFailure.STORAGE, restarted.items[8]?.reason)
        val interrupted = DownloadQueue(saved) {}
        assertEquals(listOf(1, 2, 5, 4, 3), interrupted.ids(TransferStatus.PAUSED).toList())
        assertTrue(interrupted.items.values.none { it.running || it.waiting })
    }

    @Test fun pausingOrRemovingPromotesOnlyTheNextItemAndIgnoresStaleMoves() {
        (1..5).forEach(queue::start)
        val stale = queue.items.getValue(3)
        queue.pause(1, DownloadState.Downloading(2, 8))
        assertEquals(listOf(2, 3), running())
        queue.move(3, stale, QueueMove.DOWN)
        move(4, QueueMove.UP)
        move(5, QueueMove.DOWN)
        assertEquals(listOf(2, 3, 4, 5, 1), order())
        queue.start(1, first = true)
        assertEquals(listOf(2, 3, 1, 4, 5), order())
        assertEquals(2, queue.items[1]?.completed)
        queue.remove(2)
        assertEquals(listOf(3, 1), running())
        queue.pauseAll { if (it == 5) DownloadState.Complete(9) else DownloadState.Preparing }
        assertEquals(2, queue.items[1]?.completed)
        assertEquals(TransferStatus.PAUSED, queue.items[5]?.status)
    }

    @Test fun aFinalResultRacingPauseAllTakesPrecedence() {
        (1..3).forEach(queue::start)
        val failed = DownloadState.Failed(DownloadFailure.NETWORK, 1, 2)
        val complete = DownloadState.Complete(2)
        assertEquals(listOf(3), queue.pauseAll { when (it) {
            1 -> complete
            2 -> failed
            else -> DownloadState.Preparing
        } })
        queue.finish(1, complete)
        queue.finish(2, failed)
        assertEquals(setOf(2), queue.ids(TransferStatus.FAILED))
        assertEquals(setOf(3), queue.ids(TransferStatus.PAUSED))
        assertTrue(queue.ids(TransferStatus.ACTIVE).isEmpty())
    }

    @Test fun pauseAllCannotInterruptAMoveToTrash() {
        (1..3).forEach(queue::start)
        assertEquals(listOf(2, 3), queue.pauseAll(exclude = setOf(1)) { DownloadState.Preparing })
        assertEquals(listOf(1), running())
        queue.remove(1)
        assertTrue(running().isEmpty())
        assertEquals(setOf(2, 3), queue.ids(TransferStatus.PAUSED))
    }

    @Test fun trashRestoreWaitsForExplicitResumeAndNeverReplacesANewerTask() {
        queue.restorePaused(1, PendingDownload(TransferStatus.ACTIVE, 4, 6, verifying = true, running = true))
        val restored = PendingDownload(TransferStatus.PAUSED, 4, 6, verifying = true)
        assertEquals(restored, DownloadQueue(saved) {}.items[1])
        queue.start(1)
        queue.restorePaused(1, restored)
        assertTrue(queue.items.getValue(1).running)
        assertFalse(queue.items.getValue(1).verifying)
    }
}

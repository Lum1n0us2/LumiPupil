package xyz.quaver.pupil.util.downloader

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import xyz.quaver.pupil.hitomi.HitomiResponseException

class FailureHistoryTest {
    private var savedQueue = "{}"
    private var savedHistory: String? = null
    private var time = 1_800_000_000_000L

    private fun open() = DownloadQueue(savedQueue, DownloadFailureHistory(
        load = { savedHistory },
        titleOf = { if (it == 1) "작품 A" else null },
        now = { time },
        persist = { savedHistory = it },
        erase = { savedHistory = null; true },
    )) { savedQueue = it }

    @Test fun restartedHistoryDistinguishesMixedFailuresAndOlderSummaries() {
        savedHistory = """[{"galleryId":8,"title":null,"reason":"NETWORK","failedPages":[2,4],
            "attemptedAt":16,"verifying":false,"completed":2,"total":4}]"""
        val queue = open()
        queue.start(1)
        queue.finish(1, DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 1, 6, listOf(1, 3, 6),
            mapOf(1 to DownloadFailure.NETWORK, 6 to DownloadFailure.NETWORK)))
        val rows = open().failureHistory.entries
        assertEquals(2, rows.size)
        assertEquals(mapOf(DownloadFailure.OUT_OF_SPACE to listOf(3), DownloadFailure.NETWORK to listOf(1, 6)),
            rows.first().pagesByReason())
        assertNull(rows.last().otherPageReasons)
        assertEquals(listOf(2, 4), rows.last().failedPages)
    }

    @Test fun retriesRetainEveryFailedAttemptAcrossSuccessAndRestart() {
        val queue = open()
        val first = time
        queue.start(1)
        queue.finish(1, DownloadState.Failed(DownloadFailure.NETWORK, 7, 9, listOf(1, 4)))
        time += 60_000
        queue.start(1, verifying = true)
        queue.finish(1, DownloadState.Failed(DownloadFailure.STORAGE, 8, 9, listOf(4)))
        queue.start(1)
        queue.finish(1, DownloadState.Complete(9))

        val restarted = open()
        assertTrue(restarted.items.isEmpty())
        assertEquals(listOf(
            DownloadFailureRecord(1, "작품 A", DownloadFailure.STORAGE, listOf(4), time, true, 8, 9, emptyMap(),
                attemptId = queue.failureHistory.entries[0].attemptId),
            DownloadFailureRecord(1, "작품 A", DownloadFailure.NETWORK, listOf(1, 4), first, false, 7, 9, emptyMap(),
                attemptId = queue.failureHistory.entries[1].attemptId, resolved = true),
        ), restarted.failureHistory.entries)
    }

    @Test fun cachedReadsCancelledPausedAndDuplicateCallbacksDoNotAddFailures() {
        val queue = open()
        val failure = DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 2, 2)
        queue.finish(11, failure)
        queue.start(12)
        queue.remove(12)
        queue.finish(12, failure)
        queue.start(13)
        queue.pause(13, DownloadState.Preparing)
        queue.finish(13, failure)
        queue.start(14)
        queue.finish(14, failure)
        queue.finish(14, failure)
        assertEquals(listOf(
            DownloadFailureRecord(14, null, DownloadFailure.OUT_OF_SPACE, emptyList(), time, false, 2, 2,
                attemptId = queue.items.getValue(14).failureId)
        ), open().failureHistory.entries)
    }

    @Test fun metadataLookupOnlyReportsMissingForAnExplicitNotFoundResponse() {
        assertEquals(DownloadFailure.SOURCE_MISSING, GalleryLookupFailure(HitomiResponseException(404)).reason)
        assertEquals(DownloadFailure.NETWORK, GalleryLookupFailure(HitomiResponseException(503)).reason)
        assertEquals(DownloadFailure.NETWORK, GalleryLookupFailure(IOException("timeout")).reason)
    }

    @Test fun missingSourceIsVisibleEvenWhenTheReservationIsRemoved() {
        val queue = open()
        queue.start(2)
        queue.finish(2, DownloadState.NotFound)
        queue.finish(3, DownloadState.NotFound)
        assertTrue(queue.items.isEmpty())
        val entry = open().failureHistory.entries.single()
        assertEquals(2, entry.galleryId)
        assertEquals(DownloadFailure.SOURCE_MISSING, entry.reason)
        assertTrue(entry.failedPages.isEmpty())
    }

    @Test fun clearingTheLogNeverChangesTasksOrSchedulesRetries() {
        val queue = open()
        queue.start(1)
        queue.finish(1, DownloadState.Failed(DownloadFailure.NETWORK, 1, 3, listOf(2, 3)))
        queue.start(2)
        queue.pause(2, DownloadState.Preparing)
        val before = savedQueue
        assertTrue(queue.failureHistory.clear())
        assertNull(savedHistory)
        assertEquals(before, savedQueue)
        assertTrue(open().failureHistory.entries.isEmpty())
        assertEquals(setOf(1), open().ids(TransferStatus.FAILED))
        assertEquals(setOf(2), open().ids(TransferStatus.PAUSED))
    }

    @Test fun retryBelongsToTheLatestExactFailureEvenAtTheSameTime() {
        val queue = open()
        val state = DownloadState.Failed(DownloadFailure.NETWORK, 2, 3, listOf(3))
        queue.start(4)
        queue.finish(4, state)
        val first = requireNotNull(queue.retryableFailure(4))
        queue.start(4)
        assertNull(queue.retryableFailure(4))
        queue.finish(4, state)
        val second = requireNotNull(queue.retryableFailure(4))
        assertNotEquals(first.retryKey, second.retryKey)
        assertEquals(second, open().retryableFailure(4))
        assertSame(queue.failureHistory.entries.first(), second)
        queue.start(4)
        queue.pause(4, DownloadState.Preparing)
        assertNull(queue.retryableFailure(4))
        queue.start(4)
        queue.finish(4, DownloadState.Complete(3))
        assertTrue(open().failureHistory.entries.all { it.resolved })
        assertNull(open().retryableFailure(4))
    }

    @Test fun unrelatedOrStaleLogsCannotRetryEvenAfterRestart() {
        val queue = open()
        val failure = DownloadState.Failed(DownloadFailure.NETWORK, 1, 4)
        queue.start(6)
        queue.finish(6, failure)
        val old = savedHistory
        queue.start(6)
        queue.finish(6, failure)
        savedHistory = old
        assertNull(open().retryableFailure(6))
        val previous = DownloadQueue(savedQueue, DownloadFailureHistory()) {}
        assertNull(previous.retryableFailure(6))
        queue.failureHistory.clear()
        assertNull(queue.retryableFailure(6))
        assertEquals(TransferStatus.FAILED, queue.items[6]?.status)
    }

    @Test fun oldFailureCanOnlyResumeTheSameOperationAndProgress() {
        savedQueue = """{"7":{"status":"FAILED","reason":"STORAGE","completed":2,"total":6}}"""
        savedHistory = """[{"galleryId":7,"title":null,"reason":"STORAGE","failedPages":[4],
            "attemptedAt":1,"verifying":false,"completed":2,"total":6}]"""
        assertNotNull(open().retryableFailure(7))
        savedHistory = savedHistory!!.replace("false", "true")
        assertNull(open().retryableFailure(7))
        savedHistory = savedHistory!!.replace("true", "false").replace("6", "9")
        assertNull(open().retryableFailure(7))
    }

    @Test fun integrityFallbackOnlyResolvesAfterTheReplacementSaveFinishes() {
        var queue = open()
        queue.start(12, verifying = true)
        queue.finish(12, DownloadState.Failed(DownloadFailure.INTEGRITY, 0, 9))
        queue.start(12)
        queue.pause(12, DownloadState.Preparing)
        queue = open()
        assertFalse(queue.failureHistory.entries.single().resolved)
        queue.start(12)
        queue.finish(12, DownloadState.Complete(9))
        assertTrue(open().failureHistory.entries.single().resolved)
    }

    @Test fun newestHundredAttemptsAreKeptEvenWithIdenticalTimestamps() {
        val queue = open()
        for (id in 1..105) {
            queue.start(id)
            queue.finish(id, DownloadState.NotFound)
        }
        assertEquals((105 downTo 6).toList(), open().failureHistory.entries.map { it.galleryId })
    }

    @Test fun aDamagedHistoryDoesNotResetTheQueueOrBlockNewEntries() {
        val original = open()
        original.start(10)
        original.finish(10, DownloadState.Failed(DownloadFailure.STORAGE, 0, 0))
        savedHistory = "[{"
        val queue = open()
        assertEquals(setOf(10), queue.ids(TransferStatus.FAILED))
        assertTrue(queue.failureHistory.entries.isEmpty())
        queue.start(11)
        queue.finish(11, DownloadState.NotFound)
        assertEquals(11, open().failureHistory.entries.single().galleryId)
    }

    @Test fun failedClearKeepsEntriesVisibleForRetry() {
        var available = false
        val history = DownloadFailureHistory(erase = { available })
        history.record(17, DownloadState.Failed(DownloadFailure.STORAGE, 0, 0), verifying = false)
        assertFalse(history.clear())
        assertEquals(17, history.entries.single().galleryId)
        available = true
        assertTrue(history.clear())
        assertTrue(history.entries.isEmpty())
    }

    @Test fun logWriteFailureCannotBlockTheNextDownload() {
        val history = DownloadFailureHistory(persist = { throw IOException("out of space") })
        val queue = DownloadQueue("{}", history) {}
        for (id in 1..3) queue.start(id)
        queue.finish(1, DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 0, 0))
        assertTrue(queue.items.getValue(3).running)
        assertEquals(1, history.entries.single().galleryId)
    }
}

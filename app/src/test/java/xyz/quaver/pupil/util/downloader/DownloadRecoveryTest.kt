package xyz.quaver.pupil.util.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryTest {
    @Test fun stoppedTasksKeepTheirArchiveNamesAcrossFailuresAndRestart() {
        var saved = ""
        fun load() = DownloadQueue(saved) { saved = it }
        val queue = load()
        queue.start(1)
        queue.rememberArchive(1, "waiting.zip")
        queue.pause(1, DownloadState.Downloading(2, 4))
        queue.start(2)
        queue.rememberArchive(2, "retry.zip")
        queue.finish(2, DownloadState.Failed(DownloadFailure.NETWORK, 1, 3))
        queue.start(3)
        queue.pause(3, DownloadState.Preparing)

        val restarted = load()
        val recovered = mapOf(4 to "folder")
        assertEquals(
            recovered + mapOf(1 to "waiting.zip", 2 to "retry.zip"),
            recovered.withUnpublishedArchives(restarted.items, setOf("folder")),
        )
        assertEquals(TransferStatus.PAUSED, restarted.items.getValue(3).status)
        assertEquals(2, restarted.items.getValue(1).completed)
        restarted.start(2)
        assertEquals("retry.zip", load().items.getValue(2).reservedArchive)
        restarted.finish(2, DownloadState.Complete(3))
        assertFalse(2 in load().items)
    }

    @Test fun queueHintsCannotClaimUnverifiedFilesOrOverrideRecoveredNames() {
        fun task(name: String) = PendingDownload(TransferStatus.PAUSED, reservedArchive = name)
        val tasks = mapOf(
            1 to task("wrong.zip"), 2 to task("in use.zip"), 3 to task("another.zip"),
            4 to task("duplicate.zip"), 5 to task("DUPLICATE.ZIP"), 6 to task("../bad.zip"),
            7 to task("folder"), 8 to task("check.zip").copy(verifying = true),
            9 to task("new.zip"),
        )
        val scanned = mapOf(1 to "correct", 10 to "ANOTHER.zip")
        assertEquals(scanned + (9 to "new.zip"), scanned.withUnpublishedArchives(tasks, setOf("In Use.zip")))
    }

    @Test fun partialRecoveryCannotDropRegisteredTitlesEvenAfterRepeatedScans() {
        val before = mapOf(1 to "a", 2 to "b.zip")
        val partial = mapOf(1 to "a", 3 to "c")
        val missing = runCatching {
            requireRecoveredTitles(before, mergeRecoveredFolders(before, partial, emptySet()))
        }
        assertTrue(missing.exceptionOrNull() is java.io.IOException)
        requireRecoveredTitles(before, mergeRecoveredFolders(before, partial, setOf(2)))
        requireRecoveredTitles(before, partial + (2 to "renamed.zip"))
    }

    @Test fun recoveryKeepsReservationsEvenWhenNoZipHasBeenCreated() {
        val current = mapOf(42 to "paused.zip", 43 to "failed.zip", 44 to "removed")
        val scanned = mapOf(45 to "recovered", 46 to "PAUSED.zip", 43 to "unrelated")
        assertEquals(
            mapOf(45 to "recovered", 42 to "paused.zip", 43 to "failed.zip"),
            mergeRecoveredFolders(current, scanned, setOf(42, 43)),
        )
    }

    @Test fun invalidNamesAndDuplicatedTargetsCannotBeRestored() {
        val scanned = mapOf(1 to "", 2 to "../unsafe", 3 to "duplicate", 4 to "DUPLICATE", 5 to "valid.zip")
        assertEquals(mapOf(5 to "valid.zip"), mergeRecoveredFolders(emptyMap(), scanned, emptySet()))
    }

    @Test fun damagedMetadataCannotAuthorizeChangesToAnotherGallery() {
        val text = """{"galleryInfo":{"id":"12","title":"test","type":"gallery","date":""}}"""
        val record = requireNotNull(decodeMetadata(text))
        assertTrue(record.belongsTo(12))
        assertFalse(record.belongsTo(13))
        assertFalse(Metadata().belongsTo(12))
        assertNull(decodeMetadata(text.dropLast(3)))
    }
}

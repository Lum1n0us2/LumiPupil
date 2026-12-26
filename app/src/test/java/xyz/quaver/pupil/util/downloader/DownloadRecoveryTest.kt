package xyz.quaver.pupil.util.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryTest {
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

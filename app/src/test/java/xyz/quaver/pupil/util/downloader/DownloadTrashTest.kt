package xyz.quaver.pupil.util.downloader

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DownloadTrashTest {
    private val item = TrashedDownload("file:///disk", 12, "Book", "Title", 1_000, "example")

    @Test fun recordsAreScopedToOneFolderAndSafeChildrenOnly() {
        assertTrue(item.isValidFor(item.root))
        assertFalse(item.isValidFor("file:///other"))
        for (name in listOf("", " ", ".download", ".", "..", "../Book", "a/b", "a\\b")) {
            assertFalse(item.copy(name = name).isValidFor(item.root))
        }
        assertFalse(item.copy(id = 0).isValidFor(item.root))
        assertFalse(item.copy(removedAt = Long.MAX_VALUE).isValidFor(item.root))
        assertFalse(item.copy(stamp = "").isValidFor(item.root))
    }

    @Test fun aLiveDownloadOrAliasAlwaysPreventsRestore() {
        assertTrue(item.conflictsWith(mapOf(12 to "Other.zip")))
        assertTrue(item.conflictsWith(mapOf(11 to "book. ")))
        assertFalse(item.conflictsWith(mapOf(11 to "Book (11)")))
    }

    @Test fun retentionIsThirtyWholeDays() {
        assertEquals(1_000L + 30 * 86_400_000L, item.expiresAt)
    }

    @Test fun restoredTransfersKeepProgressButDoNotAutoStart() {
        val task = PendingDownload(TransferStatus.ACTIVE, 4, 12, running = true)
        val serialized = Json.encodeToString(item.copy(pending = task))
        val restored = Json.decodeFromString<TrashedDownload>(serialized)
        val queue = DownloadQueue("{}") {}
        queue.restorePaused(item.id, checkNotNull(restored.pending))
        assertEquals(PendingDownload(TransferStatus.PAUSED, 4, 12), queue.items[item.id])
        queue.start(item.id)
        queue.restorePaused(item.id, task)
        assertTrue(queue.items.getValue(item.id).running)
    }
}

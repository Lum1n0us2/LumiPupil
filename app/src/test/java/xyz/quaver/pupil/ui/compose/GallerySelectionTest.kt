package xyz.quaver.pupil.ui.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.util.downloader.PendingDownload
import xyz.quaver.pupil.util.downloader.TransferStatus

class GallerySelectionTest {
    @Test fun togglingOneCardLeavesTheOtherChoicesAlone() {
        val selected = setOf(41, 42)
        assertEquals(setOf(42), selected.toggleItem(41))
        assertEquals(setOf(41, 42, 43), selected.toggleItem(43))
        assertEquals(selected, selected.toggleItem(41).toggleItem(41))
    }

    @Test fun aMixedPageKeepsSavedPagesAndPausedWorkOutOfNewDownloads() {
        val targets = SelectionTargets(
            selected = setOf(1, 2, 3, 4, 5, 6, 7, 8),
            saved = setOf(1, 2, 3, 4, 9),
            queue = mapOf(
                2 to PendingDownload(TransferStatus.ACTIVE),
                3 to PendingDownload(TransferStatus.PAUSED),
                4 to PendingDownload(TransferStatus.FAILED),
                5 to PendingDownload(TransferStatus.ACTIVE),
                6 to PendingDownload(TransferStatus.PAUSED),
                7 to PendingDownload(TransferStatus.FAILED),
            ),
            starred = setOf(1, 7, 9),
        )
        assertEquals(listOf(4, 7, 8), targets.download)
        assertEquals(listOf(1), targets.verify)
        assertEquals((1..7).toList(), targets.delete)
        assertEquals(listOf(2, 3, 4, 5, 6, 8), targets.addFavorites)
        assertEquals(listOf(1, 7), targets.removeFavorites)
    }

    @Test fun failedChecksCanBeRetriedOrDownloadedAgainButUnfinishedSavesCanOnlyDownload() {
        val targets = SelectionTargets(
            selected = setOf(1, 2, 3, 4, 5),
            saved = setOf(1, 2, 3, 4),
            queue = mapOf(
                1 to PendingDownload(TransferStatus.FAILED, verifying = true),
                2 to PendingDownload(TransferStatus.PAUSED, verifying = true),
                3 to PendingDownload(TransferStatus.ACTIVE, verifying = true),
                4 to PendingDownload(TransferStatus.FAILED),
                5 to PendingDownload(TransferStatus.FAILED, verifying = true),
            ),
            starred = emptySet(),
        )
        assertEquals(listOf(1, 4, 5), targets.download)
        assertEquals(listOf(1), targets.verify)
    }

    @Test fun noSelectionCannotAffectOtherItemsOrPages() {
        val targets = SelectionTargets(
            selected = emptySet(),
            saved = setOf(2),
            queue = mapOf(3 to PendingDownload(TransferStatus.ACTIVE)),
            starred = setOf(4),
        )
        assertTrue(targets.download.isEmpty() && targets.verify.isEmpty() && targets.delete.isEmpty())
        assertTrue(targets.addFavorites.isEmpty() && targets.removeFavorites.isEmpty())
    }
}

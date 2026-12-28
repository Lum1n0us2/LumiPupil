package xyz.quaver.pupil.util.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.GalleryFiles
import xyz.quaver.pupil.hitomi.GalleryInfo

class RestoredFolderTest {
    private val card = GalleryBlock(51, "", emptyList(), "Test", emptyList(), emptyList(), "", "", emptyList())
    private val saved = Metadata(
        galleryBlock = card,
        galleryInfo = GalleryInfo("51", "Test", type = "", date = "",
            files = listOf(GalleryFiles(8, "hash", name = "0.png", height = 10))),
        imageList = mutableListOf("0.png"),
        galleryBlockFetchedAt = 20L,
        pageChecksums = mutableMapOf(0 to 42L),
    )

    @Test fun aNewerCardPreservesTheRestoredPagesAndTheirChecksums() {
        val cached = Metadata(galleryBlock = card.copy(title = "Updated"), galleryBlockFetchedAt = 30L)
        val restored = cached.withSavedPages(51) { saved.copy() }
        assertEquals(saved.copy(galleryBlock = cached.galleryBlock, galleryBlockFetchedAt = 30L), restored)
    }

    @Test fun aStaleCardOrFailedLookupCannotReplaceExistingData() {
        val stale = Metadata(galleryBlock = card.copy(title = "Old"), galleryBlockFetchedAt = 10L)
        assertEquals(saved, stale.withSavedPages(51) { saved.copy() })
        assertEquals(saved, Metadata(galleryBlockFetchedAt = 30L).withSavedPages(51) { saved.copy() })
    }

    @Test fun unfinishedPagesAndForeignFoldersAreNotMerged() {
        val partial = Metadata(galleryBlock = card, imageList = mutableListOf("1.png", null))
        assertSame(partial, partial.withSavedPages(51) { error("pending pages must survive") })
        val cached = Metadata(galleryBlock = card)
        assertSame(cached, cached.withSavedPages(51) { saved.copy(galleryBlock = card.copy(id = 52)) })
    }
}

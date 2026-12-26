package xyz.quaver.pupil.util.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.hitomi.GalleryFiles

class StorageCheckTest {
    private fun shortage(block: () -> Unit): SpaceShortage =
        runCatching { block() }.exceptionOrNull() as SpaceShortage

    @Test fun onlyCountLoosePagesAndZipTogetherWhenTheyShareAVolume() {
        val local = DiskSpace(100, 12)
        checkDownloadSpace(local, DiskSpace(80, 13), 60, 75)
        val failed = shortage { checkDownloadSpace(local, local, 60, 75) }
        assertEquals(135L, failed.required)
        assertEquals(100L, failed.available)
        assertTrue(failed.packing)
    }

    @Test fun checkSeparateCacheAndDestinationEvenIfOneIsUnknown() {
        checkDownloadSpace(null, null, 100, 200)
        assertFalse(shortage { checkDownloadSpace(DiskSpace(99), null, 100, 200) }.packing)
        assertTrue(shortage { checkDownloadSpace(null, DiskSpace(99), 90, 100) }.packing)
        assertFalse(shortage { checkDownloadSpace(null, DiskSpace(0), 1) }.packing)
        checkDownloadSpace(null, DiskSpace(100), 100)
    }

    @Test fun estimatesScaleWithDimensionsAndZipIncludesDirectoryOverhead() {
        val image = GalleryFiles(1200, "hash", name = "0.webp", height = 2400)
        assertTrue(estimatedPageBytes(image) < estimatedPageBytes(image.copy(height = 4200)))
        assertTrue(estimatedPageBytes(image, 0.25) < estimatedPageBytes(image, 0.50))
        val bytes = 5L * 1024 * 1024 * 1024
        assertTrue(zipSpace(bytes, 3000) > bytes)
        assertTrue(shortage { checkSpace(DiskSpace(bytes), zipSpace(bytes, 3000), true) }.packing)
    }
}

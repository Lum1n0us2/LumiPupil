package xyz.quaver.pupil.util.downloader

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.quaver.pupil.util.trimImageCache

class ImageCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private fun file(name: String, bytes: Int = 1): File = File(temp.root, name).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(bytes))
    }

    @Test fun listOnlyNonEmptyWorksLargestFirst() {
        assertTrue(imageCacheUsage(temp.root).isEmpty())
        file("imageCache/1/.metadata", 50)
        file("imageCache/1/1.webp", 12)
        file("imageCache/2/spread-1-2.webp", 1024)
        file("imageCache/01/1.webp")
        file("imageCache/0/1.webp")
        file("imageCache/-3/1.webp")
        file("imageCache/3/empty", 0)
        file("imageCache/tmp/data")
        file("other/4/1.webp")
        assertEquals(listOf(CacheUsage(2, 1024), CacheUsage(1, 62)), imageCacheUsage(temp.root))
    }

    @Test fun clearingHistoryDoesNotExemptCacheFromTheLimit() {
        file("imageCache/1/1.webp", 65)
        val small = file("imageCache/2/1.webp", 30)
        trimImageCache(imageCacheUsage(temp.root), emptyList(), 90) { deleteCachedFiles(temp.root, it) }
        assertTrue(small.exists())
        assertEquals(listOf(CacheUsage(2, 30)), imageCacheUsage(temp.root))
    }

    @Test fun unlistedWorksGoFirstAndProtectedFilesDoNotCountAsFreed() {
        val usage = listOf(CacheUsage(3, 50), CacheUsage(1, 40), CacheUsage(2, 35), CacheUsage(4, 5))
        val tried = mutableListOf<Int>()
        trimImageCache(usage, listOf(9, 2, 2, 1), 100) {
            tried += it
            it != 3
        }
        assertEquals(listOf(3, 4, 2, 1), tried)
    }

    @Test fun unlimitedOrAtLimitLeavesUnlistedWorksAlone() {
        for (limit in listOf(0L, 42L, 43L)) {
            trimImageCache(listOf(CacheUsage(1, 42)), emptyList(), limit) { error("Unexpected eviction") }
        }
    }

    @Test fun clearOneWorkKeepsDownloadsAndNeighbours() {
        val target = file("imageCache/20/.metadata")
        val other = file("imageCache/200/1.webp")
        val saved = file("downloads/20/1.webp")
        val zip = file("downloads/20.zip")
        assertTrue(deleteCachedFiles(temp.root, 20))
        assertTrue(deleteCachedFiles(temp.root, 20))
        assertFalse(target.exists())
        assertTrue(listOf(other, saved, zip).all { it.exists() })
        assertEquals(listOf(CacheUsage(200, 1)), imageCacheUsage(temp.root))
    }

    @Test fun refuseInvalidIdsAndUnexpectedSubdirectories() {
        val nested = file("imageCache/2/unrelated/document")
        val original = file("imageCache/2/1.webp")
        assertFalse(deleteCachedFiles(temp.root, 0))
        assertFalse(deleteCachedFiles(temp.root, -1))
        assertFalse(deleteCachedFiles(temp.root, 2))
        assertTrue(nested.exists() && original.exists())
    }

    @Test fun neverFollowLinkedGalleryToDownloads() {
        val saved = file("downloads/3/1.webp")
        val link = temp.newFolder("imageCache").resolve("3").toPath()
        assumeTrue(runCatching { Files.createSymbolicLink(link, saved.parentFile!!.toPath()) }.isSuccess)
        assertTrue(imageCacheUsage(temp.root).isEmpty())
        assertFalse(deleteCachedFiles(temp.root, 3))
        assertTrue(saved.exists())
    }
}

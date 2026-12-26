package xyz.quaver.pupil.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.util.downloader.safeDownloadEntries

class DownloadFolderNameTest {

    private fun block(japaneseTitle: String?) = GalleryBlock(
        id = 4336089,
        galleryUrl = "",
        thumbnails = emptyList(),
        title = "Kiwata Yuuki",
        artists = listOf("kiwata"),
        series = emptyList(),
        type = "imageset",
        language = "japanese",
        relatedTags = emptyList(),
        groups = emptyList(),
        japaneseTitle = japaneseTitle,
    )

    @Test
    fun `jtitle uses the Japanese title when there is one`() {
        assertEquals(
            "[kiwata] 遊烏氣 ゆ～き (4336089)",
            block("遊烏氣 ゆ～き").formatDownloadFolderTest("[-artist-] -jtitle- (-id-)"),
        )
    }

    @Test
    fun `jtitle falls back to the title`() {
        assertEquals(
            "[kiwata] Kiwata Yuuki (4336089)",
            block(null).formatDownloadFolderTest("[-artist-] -jtitle- (-id-)"),
        )
    }

    @Test
    fun `title stays the romaji title`() {
        assertEquals(
            "Kiwata Yuuki",
            block("遊烏氣 ゆ～き").formatDownloadFolderTest("-title-"),
        )
    }

    @Test
    fun `empty or reserved names fall back to the gallery ID after substitution`() {
        for (title in listOf("", "  ", "\t", "\u0000", "?|*", "/", "..", ".", ".DOWNLOAD", ".metadata", ".zip")) {
            assertEquals("[4336089]", block(title).formatDownloadFolderTest("-jtitle-"))
        }
        assertEquals("[4336089]", block(null).formatDownloadFolderTest(""))
        assertEquals("120%42", block(" 120%42 ").formatDownloadFolderTest("-jtitle-"))
    }

    @Test
    fun `settings disallow paths and blank or reserved names`() {
        for (name in listOf("", "  ", ".", ".. ", "...", "/foo", "..\\foo", ".download.", ".nomedia", "a:b", "a\u0000b")) {
            assertFalse(name, isSafeDownloadName(name))
        }
        assertTrue(isSafeDownloadName("[-id-] -title-"))
    }

    @Test
    fun `legacy indexes keep only safe and unique direct children in download order`() {
        val original = linkedMapOf(
            9 to "first",
            3 to "",
            2 to ".",
            1 to "../other",
            4 to "SHARED",
            5 to "shared. ",
            8 to ".download",
            7 to "other/child",
            6 to "100%41.zip",
        )
        assertEquals(listOf(9 to "first", 6 to "100%41.zip"), original.safeDownloadEntries().toList())
    }
}

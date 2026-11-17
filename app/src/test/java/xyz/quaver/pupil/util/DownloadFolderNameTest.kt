package xyz.quaver.pupil.util

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.quaver.pupil.hitomi.GalleryBlock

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
}

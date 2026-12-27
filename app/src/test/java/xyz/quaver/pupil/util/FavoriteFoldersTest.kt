package xyz.quaver.pupil.util

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteFoldersTest {
    private val starred = listOf(4, 3, 2, 1)
    private val folders = listOf(
        FavoriteFolder("웹툰", setOf(1, 2, 4, 10)),
        FavoriteFolder("Short", setOf(2)),
        FavoriteFolder("Empty"),
    )

    @Test fun allAndUnfiledRespectFavoriteOrderAndNeverIntroduceAHiddenGallery() {
        assertEquals(starred, starred.inFavoriteFolder(null, folders))
        assertEquals(starred, starred.inFavoriteFolder("gone", folders))
        assertEquals(listOf(4, 2, 1), starred.inFavoriteFolder("웹툰", folders))
        assertEquals(listOf(3), starred.inFavoriteFolder("", folders))
        assertTrue(starred.inFavoriteFolder("Empty", folders).isEmpty())
        assertEquals(listOf(4, 3, 1), starred.inFavoriteFolder("", folders.drop(1)))
    }

    @Test fun changingOnlyOneCheckboxLeavesAMixedFolderAsItWas() {
        val changed = folders.editMembership(setOf(1, 3), mapOf("Short" to true))
        assertEquals(folders[0], changed[0])
        assertEquals(setOf(1, 2, 3), changed[1].galleries)
        val removed = changed.editMembership(setOf(1, 3), mapOf("Short" to false, "웹툰" to false))
        assertEquals(folders[1], removed[1])
        assertEquals(setOf(2, 4, 10), removed[0].galleries)
        assertEquals(starred, starred.inFavoriteFolder(null, removed))
    }

    @Test fun namesAreTrimmedUniqueAndUnicodeAware() {
        assertTrue(folders.canNameFolder("🌸".repeat(60)))
        assertFalse(folders.canNameFolder("🌸".repeat(61)))
        assertFalse(folders.canNameFolder("a\nb"))
        assertFalse(folders.canNameFolder(" "))
        assertFalse(folders.canNameFolder(" short  "))
        assertTrue(folders.canNameFolder("SHORT", "Short"))
        assertFalse(folders.canNameFolder("웹툰"))
    }

    @Test fun exportKeepsEmptyFoldersAndOnlyIncludesCurrentFavorites() {
        val filtered = folders.onlyFavorites(starred)
        assertEquals(3, filtered.size)
        assertEquals(setOf(1, 2, 4), filtered.first().galleries)
        assertEquals(filtered, Json.decodeFromString<List<FavoriteFolder>>(Json.encodeToString(filtered)))
        assertTrue(runCatching { validateFavoriteFolders(filtered + FavoriteFolder("SHORT")) }.isFailure)
        assertTrue(runCatching { validateFavoriteFolders(listOf(FavoriteFolder("Bad", setOf(-1)))) }.isFailure)
    }

    @Test fun mergeReusesExistingFolderSpellingAndAppendsNewFoldersOnlyOnce() {
        val incoming = listOf(FavoriteFolder("short", setOf(3)), FavoriteFolder("Another", setOf(10)))
        val merged = mergeFavoriteFolders(folders, incoming)
        assertEquals(listOf("웹툰", "Short", "Empty", "Another"), merged.map { it.name })
        assertEquals(setOf(2, 3), merged[1].galleries)
        assertEquals(merged, mergeFavoriteFolders(merged, incoming))
        assertEquals(merged, mergeFavoriteFolders(merged, emptyList()))
    }
}

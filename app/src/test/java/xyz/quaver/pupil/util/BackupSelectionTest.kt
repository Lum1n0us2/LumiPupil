package xyz.quaver.pupil.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import xyz.quaver.pupil.types.Tag

class BackupSelectionTest {
    private val manual = ReadProgress(0, 0, 0, manuallyFinished = true)
    private val layout = ReaderOverride(Settings(readerLayout = ReaderLayout.DOUBLE), scrollSeconds = 12)
    private val local = FullBackup.create(
        listOf(2, 3), listOf(Tag(null, "stored")), listOf(2, 3), mapOf(2 to ReadProgress(9, 12, 8)),
        listOf(9), Settings(), NightMode.SYSTEM, ListStyle.THIN, emptyList(),
        listOf(FavoriteFolder("My folder", setOf(2))), mapOf(2 to layout),
    )
    private val incoming = local.copy(
        favorites = listOf(2, 7),
        favoriteTags = listOf(Tag("tag", "new_tag")),
        history = listOf(7),
        progress = mapOf(2 to ReadProgress(4, 5), 7 to manual),
        readerOverrides = mapOf(2 to layout.copy(scrollSeconds = 20), 7 to layout),
        favoriteFolders = listOf(FavoriteFolder("MY FOLDER", setOf(7)), FavoriteFolder("New")),
        settings = Settings(perPage = 60).portableSettings(),
        nightMode = NightMode.ON,
    )

    private fun preview(data: FullBackup) = readBackup(data.encode().inputStream())

    @Test fun comparesChangesUsingTheSameMergeRulesAsRestore() {
        val review = BackupReview(local, preview(incoming))
        val groups = review.groups.associateBy { it.part }
        assertEquals(BackupCount(BackupPart.FAVORITES, 2, 2, 1), groups[BackupPart.FAVORITES])
        assertEquals(BackupCount(BackupPart.FOLDERS, 1, 2, 1, 1), groups[BackupPart.FOLDERS])
        assertEquals(BackupCount(BackupPart.PROGRESS, 1, 2, 1), groups[BackupPart.PROGRESS])
        assertEquals(BackupCount(BackupPart.READERS, 1, 2, 1, 1), groups[BackupPart.READERS])
        assertEquals(2, groups[BackupPart.SETTINGS]?.changed)
        assertEquals(listOf("perPage", "nightMode"), review.optionOrder.take(2).map(review.options::get))
        assertEquals(incoming, review.source.full)
        assertEquals(local, review.current)
    }

    @Test fun sparseSelectionsControlEachCategoryAndEachRow() {
        val all = BackupSelection()
        val subset = all.choose(BackupPart.FAVORITES, BackupPick().toggle(1))
            .choose(BackupPart.READERS, BackupPick(false).toggle(1))
            .choose(BackupPart.HISTORY, BackupPick(false))
        assertEquals(listOf(2, 7), all[BackupPart.FAVORITES].filter(incoming.favorites))
        assertEquals(listOf(2), subset[BackupPart.FAVORITES].filter(incoming.favorites))
        assertEquals(mapOf(7 to layout), subset[BackupPart.READERS].filter(incoming.readerOverrides))
        assertTrue(subset[BackupPart.HISTORY].filter(incoming.history).isEmpty())
        assertEquals(incoming.progress, subset[BackupPart.PROGRESS].filter(incoming.progress))
        assertEquals(1, subset[BackupPart.FAVORITES].count(incoming.favorites.size))
        assertEquals(0, BackupSelection(false)[BackupPart.SETTINGS].count(28))
    }

    @Test fun manualCompletionDoesNotInventAReadingPositionOrEraseAPage() {
        val point = ReadProgress(9, 14, 5, 0.625)
        assertEquals(manual, mergeReadingPosition(null, manual))
        assertEquals(manual, mergeReadingPosition(manual, manual))
        assertEquals(point.copy(manuallyFinished = true), mergeReadingPosition(point, manual))
        assertEquals(point.copy(manuallyFinished = true), mergeReadingPosition(manual, point))
        assertNull(lastReadingPosition(listOf(7), incoming.progress))
        listOf(manual.copy(manuallyFinished = false), manual.copy(lastPage = 1),
            manual.copy(verticalOffset = 0.3), manual.copy(pageCount = 1)).forEach { invalid ->
            assertTrue(runCatching { incoming.copy(progress = mapOf(7 to invalid)).encode() }.isFailure)
        }
    }

    @Test fun oldBackupsHaveNoControlsForMissingSections() {
        val v2 = Json.parseToJsonElement(local.encode().decodeToString()).jsonObject
        val legacy = JsonObject(v2 - "readerOverrides" - "favoriteFolders" + ("version" to JsonPrimitive(1)))
        val v1 = BackupReview(local, readBackup(legacy.toString().byteInputStream()))
        assertTrue(v1.groups.none { it.part in setOf(BackupPart.FOLDERS, BackupPart.READERS) })
        assertEquals(local.progress, v1.source.full?.progress)
        val old = BackupReview(local, readBackup("[2,9,9]".byteInputStream()))
        assertEquals(listOf(BackupPart.FAVORITES, BackupPart.TAGS), old.groups.map { it.part })
        assertEquals(1, old.groups.first().added)
    }

    @Test fun invalidNewSectionsFailBeforeAnyRestore() {
        val valid = incoming.encode().decodeToString()
        for (bad in listOf(
            valid.replace("\"scrollSeconds\":20", "\"scrollSeconds\":0"),
            valid.replace("\"MY FOLDER\"", "\"   \""),
            valid.replace("\"New\"", "\"my folder\""),
            valid.replace("\"readerOverrides\":{\"2\"", "\"readerOverrides\":{\"0\""),
            JsonObject(Json.parseToJsonElement(valid).jsonObject - "favoriteFolders").toString(),
        )) {
            assertNotEquals(valid, bad)
            assertTrue(runCatching { readBackup(bad.byteInputStream()) }.isFailure)
        }
    }
}

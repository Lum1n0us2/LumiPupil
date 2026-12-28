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

    @Test fun aSingleExistingWorkCanMoveHomeEvenWithoutAddingHistory() {
        val current = local.copy(history = listOf(5, 6), progress = mapOf(
            5 to ReadProgress(3, 10), 6 to ReadProgress(4, 10),
        ))
        val review = BackupReview(current, preview(current.copy(history = listOf(5))))
        val result = requireNotNull(review.reading)
        assertEquals(BackupCount(BackupPart.HISTORY, 2, 1, 0, 1), result.history)
        assertEquals(result.history, review.groups.single { it.part == BackupPart.HISTORY })
        assertEquals(setOf(5), result.moved)
        assertEquals(ReadingPosition(6, 4, 10), result.before)
        assertEquals(ReadingPosition(5, 3, 10), result.after)
        val keep = review.previewReading(BackupSelection(keepHistoryOrder = true))
        assertEquals(0, keep.history.changed)
        assertEquals(keep.before, keep.after)
        assertEquals(listOf(9, 5, 6), mergeBackupHistory(current.history, listOf(5, 9), true))
    }

    @Test fun previewFollowsOnlySelectedHistoryAndMergedProgress() {
        val current = local.copy(history = listOf(5, 6), progress = mapOf(
            5 to ReadProgress(10, 12, 7), 6 to ReadProgress(4, 10),
        ))
        val review = BackupReview(current, preview(current.copy(
            history = listOf(5, 6, 7), progress = mapOf(5 to ReadProgress(6, 6), 7 to ReadProgress(2, 8)),
        )))
        val subset = BackupSelection(false).choose(BackupPart.HISTORY, BackupPick(false, setOf(0, 2)))
        val historyOnly = review.previewReading(subset)
        assertEquals(BackupCount(BackupPart.HISTORY, 2, 3, 1, 1), historyOnly.history)
        assertEquals(ReadingPosition(5, 7, 12), historyOnly.after)
        assertEquals(0, historyOnly.progress.added)
        val withProgress = review.previewReading(subset.choose(BackupPart.PROGRESS, BackupPick()))
        assertEquals(ReadingPosition(7, 2, 8), withProgress.after)
        assertEquals(BackupCount(BackupPart.PROGRESS, 2, 2, 1, 0), withProgress.progress)
        val nothing = review.previewReading(BackupSelection(false))
        assertEquals(nothing.before, nothing.after)
        assertEquals(0, nothing.history.added + nothing.history.changed)
        assertEquals(0, requireNotNull(review.reading).history.changed)
    }

    @Test fun commonSpeedIsValidatedAndCanBePickedSeparatelyFromWorkSettings() {
        val data = local.copy(webtoonSeconds = 21)
        val review = BackupReview(local, preview(data))
        assertEquals(data, review.source.full)
        assertEquals("webtoonSeconds", review.options[review.optionOrder.first()])
        assertEquals(1, review.groups.single { it.part == BackupPart.SETTINGS }.changed)
        val pick = BackupPick(false).toggle(review.options.indexOf("webtoonSeconds"))
        assertEquals(listOf("webtoonSeconds"), pick.filter(review.options))
        assertTrue(BackupSelection(false)[BackupPart.READERS].filter(data.readerOverrides).isEmpty())
        val fields = Json.parseToJsonElement(data.encode().decodeToString()).jsonObject
        val old = JsonObject(fields - "webtoonSeconds" + ("version" to JsonPrimitive(2)))
        for (invalid in listOf(
            JsonObject(fields - "webtoonSeconds"),
            JsonObject(fields + ("webtoonSeconds" to JsonPrimitive(1))),
            JsonObject(fields + ("webtoonSeconds" to JsonPrimitive(31))),
            JsonObject(fields + ("version" to JsonPrimitive(2))),
            JsonObject(old - "readerOverrides"),
        )) {
            assertTrue(runCatching { readBackup(invalid.toString().byteInputStream()) }.isFailure)
        }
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
        val v3 = Json.parseToJsonElement(local.encode().decodeToString()).jsonObject
        val v2 = JsonObject(v3 - "webtoonSeconds" + ("version" to JsonPrimitive(2)))
        val older = BackupReview(local, readBackup(v2.toString().byteInputStream()))
        assertFalse("webtoonSeconds" in older.options)
        assertTrue(older.groups.any { it.part == BackupPart.READERS })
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

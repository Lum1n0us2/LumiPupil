package xyz.quaver.pupil.util

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.types.Tag
import java.io.IOException
import java.net.Proxy

class FullBackupTest {
    private val source = Settings(
        perPage = 50, readerLayout = ReaderLayout.DOUBLE, readerReverse = true,
        readerPaperTurn = true, cacheLimitGigabytes = 16, downloadArchive = true,
        maxConcurrentDownload = 8, tagTranslation = "ko", lockTimeoutMinutes = 90,
        lockFingerprint = true, securityMode = true, downloadFolder = "content://private/folder",
        proxy = ProxyInfo(Proxy.Type.HTTP, "private-host", 8000, "private-user", "private-password"),
    )

    private fun backup() = FullBackup.create(
        favorites = listOf(2, 9),
        favoriteTags = listOf(Tag("artist", "blue_sky"), Tag(null, "구름")),
        history = listOf(9, 6, 2),
        progress = mapOf(2 to ReadProgress(15, 23, 4), 6 to ReadProgress(7, 7)),
        readLater = listOf(6, 9),
        settings = source,
        nightMode = NightMode.ON,
        listStyle = ListStyle.GRID,
        defaultQuery = listOf("language:korean", "-artist:blue sky"),
    )

    @Test
    fun roundTripRestoresTheHomePositionAndPortableSettings() {
        val original = backup()
        val decoded = requireNotNull(readBackup(original.encode().inputStream()).full)
        assertEquals(original, decoded)
        assertEquals(ReadingPosition(2, 4, 23), lastReadingPosition(decoded.history, decoded.progress))
        val local = Settings(downloadFolder = "local", lockTimeoutMinutes = 3)
        assertEquals(
            source.copy(
                proxy = local.proxy, downloadFolder = local.downloadFolder, lockTimeoutMinutes = 3,
                lockFingerprint = false, securityMode = false,
            ),
            local.withBackupSettings(decoded.settings),
        )
    }

    @Test
    fun verticalPositionFollowsTheRestoredPageAndRejectsOutOfBoundsValues() {
        assertFalse("verticalOffset" in backup().encode().decodeToString())
        val position = ReadProgress(15, 23, 4, 0.625)
        val source = backup().copy(progress = mapOf(2 to position))
        val restored = requireNotNull(readBackup(source.encode().inputStream()).full)
        assertEquals(position, restored.progress[2])
        val current = ReadProgress(18, 23, 8, 0.25)
        assertEquals(position.copy(page = 18), mergeBackupProgress(mapOf(2 to current), restored.progress)[2])
        val shorter = mapOf(2 to ReadProgress(4, 5, 4, 0.125))
        assertEquals(current, mergeBackupProgress(mapOf(2 to current), shorter)[2])
        val json = source.encode().decodeToString()
        val legacy = json.replace(""","verticalOffset":0.625""", "")
        assertNull(readBackup(legacy.byteInputStream()).full?.progress?.get(2)?.verticalOffset)
        for (value in listOf("-0.01", "1.01")) {
            assertTrue(runCatching { readBackup(json.replace("0.625", value).byteInputStream()) }.isFailure)
        }
    }

    @Test
    fun privateDeviceStateNeverLeavesTheDevice() {
        val saved = backup().encode().decodeToString()
        for (forbidden in listOf("private", "proxy", "lockFingerprint", "lockTimeout", "securityMode")) {
            assertFalse(saved.contains(forbidden))
        }
        val local = source.copy(securityMode = true)
        assertEquals(local, local.withBackupSettings(backup().settings))
    }

    @Test
    fun aFullBackupCanStillBeRestoredAsFavoritesOnly() {
        val original = backup()
        val data = original.encode()
        val expected = FavoritesBackup(original.favorites, original.favoriteTags)
        assertEquals(expected, decodeFavoritesBackup(Json.parseToJsonElement(data.decodeToString())))
        assertEquals(BackupPreview(expected, null), readBackup(data.inputStream(), favoritesOnly = true))
    }

    @Test
    fun anOldBackupCannotResetSettingsOrHistory() {
        val old = readBackup("""{"favorites":[2,9],"favorite_tags":["artist:blue_sky"]}""".byteInputStream())
        assertNull(old.full)
        assertEquals(listOf(Tag("artist", "blue_sky")), old.entries.tags)
        assertEquals(listOf(9, 3), readBackup("[9,3]".byteInputStream()).entries.galleries)
    }

    @Test
    fun mergeIsStableAndPreservesLocalOnlyEntriesAndFurthestRead() {
        val current = listOf(1, 2, 3)
        val merged = mergeBackupItems(current, backup().history)
        assertEquals(listOf(1, 3, 9, 6, 2), merged)
        assertEquals(merged, mergeBackupItems(merged, backup().history))
        val progress = mergeBackupProgress(
            mapOf(1 to ReadProgress(3, 12), 2 to ReadProgress(18, 23)),
            backup().progress,
        )
        assertEquals(ReadProgress(3, 12), progress[1])
        assertEquals(ReadProgress(18, 23, 4), progress[2])
    }

    @Test
    fun aShorterBackupDoesNotDiscardLocalProgressOrMoveTheResumePoint() {
        val local = ReadProgress(18, 23, 16)
        val saved = ReadProgress(10, 10)
        val merged = mergeBackupProgress(mapOf(2 to local), mapOf(2 to saved))
        assertEquals(local, merged[2])
        assertEquals(ReadingPosition(2, 16, 23), lastReadingPosition(listOf(2), merged))
        assertEquals(merged, mergeBackupProgress(merged, mapOf(2 to saved)))
    }

    @Test
    fun mergeUsesFurthestReadAcrossEditionsAndResumePointFromTheLongerOne() {
        val early = ReadProgress(10, 10, 7)
        val expanded = ReadProgress(6, 23, 4)
        val expected = ReadProgress(10, 23, 4)
        assertEquals(expected, mergeBackupProgress(mapOf(2 to early), mapOf(2 to expanded))[2])
        assertEquals(expected, mergeBackupProgress(mapOf(2 to expanded), mapOf(2 to early))[2])
    }

    @Test
    fun fullAndFavoritesOnlyRestoreAgreeOnOldImplicitTags() {
        val bytes = backup().copy(
            favoriteTags = listOf(Tag(null, "a_b"), Tag("tag", "a_b"), Tag("artist", "a_b")),
        ).encode()
        val expected = listOf(Tag("tag", "a_b"), Tag("artist", "a_b"))
        val preview = readBackup(bytes.inputStream())
        assertEquals(expected, preview.full?.favoriteTags)
        assertEquals(expected, preview.entries.tags)
        assertEquals(expected, readBackup(bytes.inputStream(), favoritesOnly = true).entries.tags)
    }

    @Test
    fun unsupportedAndIncompleteBackupsAreNotTreatedAsFavorites() {
        val valid = backup().encode().decodeToString()
        val bad = listOf(
            valid.replace("\"version\":2", "\"version\":3"),
            valid.replace("\"lastPage\":4", "\"lastPage\":24"),
            valid.replace("\"pageCount\":23", "\"pageCount\":0"),
            valid.replace("\"history\":[9,6,2]", "\"history\":[-1]"),
            """{"format":"LumiPupil","favorites":[2,9]}""",
            valid.dropLast(1),
        )
        bad.forEach {
            assertTrue(runCatching { readBackup(it.byteInputStream()) }.isFailure)
        }
    }

    @Test
    fun editedSettingsCannotImportPathsCredentialsOrInvalidValues() {
        val valid = backup().settings
        for ((key, value) in mapOf(
            "downloadFolder" to JsonPrimitive("content://elsewhere"),
            "downloadFolderName" to JsonPrimitive("../folder"),
            "proxy" to JsonObject(emptyMap()),
            "lockFingerprint" to JsonPrimitive(false),
            "perPage" to JsonPrimitive(0),
            "tagTranslation" to JsonPrimitive("../../other"),
            "cacheLimitGigabytes" to JsonPrimitive(-1),
            "maxConcurrentDownload" to JsonPrimitive(Int.MAX_VALUE),
        )) {
            val modified = JsonObject(valid + (key to value))
            assertTrue(runCatching { source.withBackupSettings(modified) }.isFailure)
        }
    }

    @Test
    fun aWriteFailureRestoresPreviousStoresAndReportsFailure() = runTest {
        var first = 1
        var second = 2
        val failure = runCatching {
            BackupWrites().commit {
                replace(first, 3) { first = it }
                replace(second, 4) {
                    second = it
                    if (it == 4) throw IOException("Out of space")
                }
            }
        }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(1, first)
        assertEquals(2, second)
    }
}

package xyz.quaver.pupil.util

import androidx.datastore.core.CorruptionException
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import xyz.quaver.pupil.ui.viewmodel.usesWebtoonPosition

class ReaderOverrideTest {
    private val manga = Settings(
        readerLayout = ReaderLayout.DOUBLE, readerReverse = true, readerPaperTurn = true,
        multipageCover = false, multipageOrder = MultipageOrder.RTL,
        readerPresetsIntroduced = true,
    )
    private val webtoon = Settings(
        readerOrientation = ReaderOrientation.VERTICAL, readerLayout = ReaderLayout.SINGLE,
        readerSnap = false, readerPadding = false, readerDirectionFromFirstTap = true,
        readerPagedOnTap = true, readerPresetsIntroduced = true,
    )

    @Test fun profilesKeepTheirReadingModeRegardlessOfTheDefault() {
        assertEquals(manga, ReaderOverride(manga).applyTo(webtoon))
        assertEquals(webtoon, ReaderOverride(webtoon).applyTo(manga))
        assertTrue(ReaderOverride(webtoon).applyTo(manga).usesWebtoonPosition)
        assertFalse(ReaderOverride(manga).applyTo(webtoon).usesWebtoonPosition)
    }

    @Test fun unrelatedPreferencesNeverEnterTheOverrideOrReplaceCurrentValues() {
        val entry = ReaderOverride(manga.copy(downloadFolder = "private", securityMode = true, perPage = 5))
        val raw = Json.encodeToString(entry)
        for (key in listOf("private", "securityMode", "downloadFolder", "perPage", "proxy"))
            assertFalse(raw.contains(key))
        val changed = webtoon.copy(downloadFolder = "new", perPage = 50)
        assertEquals(manga.copy(downloadFolder = "new", perPage = 50), entry.applyTo(changed))
    }

    @Test fun independentProfilesAndSpeedsSurviveDiskAndBackupRoundTrips() = runTest {
        val original = mapOf(11 to ReaderOverride(manga, 2), 22 to ReaderOverride(webtoon, 30))
        val out = ByteArrayOutputStream()
        ReaderOverrideSerializer.writeTo(original, out)
        assertEquals(original, ReaderOverrideSerializer.readFrom(out.toByteArray().inputStream()))
        val backup = FullBackup.create(
            emptyList(), emptyList(), emptyList(), emptyMap(), emptyList(), Settings(),
            NightMode.SYSTEM, ListStyle.DETAILED, emptyList(), readerOverrides = original,
        )
        assertEquals(original, readBackup(backup.encode().inputStream()).full?.readerOverrides)
    }

    @Test fun rejectInvalidGalleryIdsAndUnsafeScrollSpeeds() = runTest {
        val valid = Json.encodeToString(mapOf(1 to ReaderOverride(webtoon, 2)))
        val invalid = listOf(
            Json.encodeToString(mapOf(0 to ReaderOverride(manga))),
            valid.replace("\"scrollSeconds\":2", "\"scrollSeconds\":0"),
            valid.replace("\"scrollSeconds\":2", "\"scrollSeconds\":31"),
        )
        for (input in invalid) {
            val error = runCatching { ReaderOverrideSerializer.readFrom(input.byteInputStream()) }.exceptionOrNull()
            assertTrue(error is CorruptionException)
        }
    }
}

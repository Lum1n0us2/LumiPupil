/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.util

import androidx.datastore.core.CorruptionException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ReadProgressTest {

    private suspend fun read(stored: String) =
        ReadProgressSerializer.readFrom(ByteArrayInputStream(stored.encodeToByteArray()))

    private suspend fun write(progress: Map<Int, ReadProgress>) = ByteArrayOutputStream()
        .also { ReadProgressSerializer.writeTo(progress, it) }
        .toString(Charsets.UTF_8.name())

    @Test
    fun `round trips every gallery`() = runTest {
        val progress = mapOf(
            1234 to ReadProgress(page = 3, pageCount = 20),
            5678 to ReadProgress(page = 41, pageCount = 41),
        )

        assertEquals(progress, read(write(progress)))
    }

    @Test
    fun `pre 1_1_4 progress can be resumed without a lastPage field`() = runTest {
        val old = read("""{"10":{"page":5,"pageCount":20}}""")
        assertEquals(ReadingPosition(10, 5, 20), lastReadingPosition(listOf(10), old))
    }

    @Test
    fun `moving back to a previous spread persists the exact position and retains the furthest page`() = runTest {
        val moved = ReadProgress(18, 20).advancedTo(page = 10, pageCount = 20, lastPage = 9)
        val stored = read(write(mapOf(7 to moved)))
        assertEquals(18, stored[7]?.page)
        assertEquals(ReadingPosition(7, 9, 20), lastReadingPosition(listOf(7), stored))
    }

    @Test
    fun `home reopens even the last page while a normal open starts a finished work again`() {
        val entry = ReadProgress(14, 14)
        assertEquals(ReadingPosition(5, 14, 14), lastReadingPosition(listOf(5), mapOf(5 to entry)))
        assertEquals(1, entry.resumePage(14))
    }

    @Test
    fun `restoring keeps the activity checkpoint ahead of a pending progress write`() {
        val progress = ReadProgress(18, 23, lastPage = 15)
        assertEquals(7, progress.openingPage(23, requested = 7, restoring = true))
        assertEquals(7, null.openingPage(23, requested = 7, restoring = true))
        assertEquals(15, progress.openingPage(23, requested = 0, restoring = true))
        assertEquals(18, progress.openingPage(23, requested = 0, restoring = false))
    }

    @Test
    fun `a restored final spread does not restart the gallery`() {
        val progress = ReadProgress(20, 20, lastPage = 19)
        assertEquals(19, progress.openingPage(20, requested = 0, restoring = true))
        assertEquals(20, ReadProgress(20, 20).openingPage(20, requested = 0, restoring = true))
        assertEquals(1, progress.openingPage(20, requested = 0, restoring = false))
        assertEquals(19, progress.openingPage(20, requested = 19, restoring = false))
    }

    @Test
    fun `an invalid saved position never sends the reader past the end`() {
        assertEquals(7, ReadProgress(18, 20, 7).openingPage(12, requested = 19, restoring = true))
        assertEquals(1, ReadProgress(18, 20, 17).openingPage(12, requested = 19, restoring = true))
        assertEquals(8, ReadProgress(8, 20, 14).openingPage(20, requested = 0, restoring = true))
    }

    @Test
    fun `most recent displayed work wins regardless of map order or failed opens`() {
        val progress = mapOf(3 to ReadProgress(8, 20), 4 to ReadProgress(1, 2))
        assertEquals(ReadingPosition(3, 8, 20), lastReadingPosition(listOf(4, 3, 5), progress))
        assertEquals(ReadingPosition(4, 1, 2), lastReadingPosition(listOf(3, 4), progress))
    }

    @Test
    fun `no continue action after clearing history or when only invalid positions remain`() {
        assertNull(lastReadingPosition(emptyList(), mapOf(3 to ReadProgress(2, 10))))
        assertNull(lastReadingPosition(listOf(3), emptyMap()))
        assertNull(lastReadingPosition(listOf(3), mapOf(3 to ReadProgress(5, 10, 0))))
        assertNull(lastReadingPosition(listOf(3), mapOf(3 to ReadProgress(15, 10))))
    }

    @Test
    fun `unreadable progress is corruption, for the handler to replace`() = runTest {
        assertEquals(
            CorruptionException::class.java,
            runCatching { read("not json") }.exceptionOrNull()?.javaClass,
        )
    }

    @Test
    fun verticalResumeTracksTheTopPageEvenWhenMorePagesWereRead() = runTest {
        val progress = ReadProgress(20, 20).advancedTo(9, 20, 8, 0.375)
        assertEquals(ReadProgress(20, 20, 8, 0.375), read(write(mapOf(1 to progress)))[1])
        assertEquals(8, progress.openingPage(20, 0, restoring = false, webtoon = true))
        assertEquals(1, progress.openingPage(20, 0, restoring = false, webtoon = false))
        assertEquals(12, progress.openingPage(20, 12, restoring = false, webtoon = true))
        assertEquals(1, progress.openingPage(6, 0, restoring = true, webtoon = true))
    }

    @Test
    fun legacyProgressAndNewHorizontalReadsHaveNoVerticalOffset() = runTest {
        val old = read("""{"1":{"page":12,"pageCount":15,"lastPage":10}}""").getValue(1)
        assertNull(old.verticalOffset)
        assertEquals(12, old.openingPage(15, 0, false, webtoon = true))
        val scroll = old.advancedTo(11, 15, 11, 0.25)
        assertNull(scroll.advancedTo(13, 15, 13).verticalOffset)
        assertNull(scroll.advancedTo(12, 15, 20, 0.7).verticalOffset)
        assertNull(scroll.advancedTo(12, 15, 11, Double.NaN).verticalOffset)
    }

    @Test
    fun `the first read starts the progress`() {
        assertEquals(ReadProgress(5, 20), null.advancedTo(5, 20))
    }

    @Test
    fun `reading further moves the progress on`() {
        assertEquals(ReadProgress(12, 20), ReadProgress(5, 20).advancedTo(12, 20))
    }

    @Test
    fun `going back to an earlier page keeps the furthest one`() {
        assertEquals(ReadProgress(12, 20), ReadProgress(12, 20).advancedTo(1, 20))
    }

    @Test
    fun `a gallery that lost pages caps the progress at its end`() {
        assertEquals(ReadProgress(15, 15), ReadProgress(18, 20).advancedTo(2, 15))
    }

    @Test
    fun `a gallery opens where it was left`() {
        assertEquals(12, ReadProgress(12, 20).resumePage(20))
    }

    @Test
    fun `a gallery never read opens at the first page`() {
        assertEquals(1, null.resumePage(20))
    }

    @Test
    fun `a gallery read to the end opens at the first page again`() {
        assertEquals(1, ReadProgress(20, 20).resumePage(20))
    }

    @Test
    fun `a gallery that lost the page it was left on opens at the first page`() {
        assertEquals(1, ReadProgress(18, 20).resumePage(15))
    }

    @Test
    fun `a gallery that gained pages still opens where it was left`() {
        assertEquals(20, ReadProgress(20, 20).resumePage(25))
    }

    @Test
    fun `the bar fills to the fraction read`() {
        assertEquals(0.25f, ReadProgress(5, 20).fraction)
        assertEquals(0f, ReadProgress(0, 0).fraction)
    }
}

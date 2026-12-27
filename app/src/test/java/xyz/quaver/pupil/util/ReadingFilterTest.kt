package xyz.quaver.pupil.util

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ReadingFilterTest {
    private val partial = ReadProgress(8, 30, 5, .625)
    private val initial = mapOf(2 to partial, 3 to ReadProgress(4, 4))

    @Test fun markingNeverInventsHistoryOrChangesARealScrollPosition() {
        val marked = initial.markFinished(setOf(1, 2, 3), true)
        assertEquals(ReadProgress(0, 0, manuallyFinished = true), marked[1])
        assertEquals(partial.copy(manuallyFinished = true), marked[2])
        assertSame(initial[3], marked[3])
        assertEquals(ReadingPosition(2, 5, 30), lastReadingPosition(listOf(2, 1), marked))
        assertEquals(5, marked[2].openingPage(30, 0, restoring = false, webtoon = true))
        assertEquals(initial, marked.markFinished(setOf(1, 2, 3), false))
    }

    @Test fun aManualMarkSurvivesReopeningAndUndoPreservesNewProgress() = runTest {
        val marked = initial.markFinished(setOf(2), true)
        val advanced = marked[2].advancedTo(12, 30, 11, .7)
        assertEquals(1f, advanced.fraction, 0f)
        val bytes = ByteArrayOutputStream()
        ReadProgressSerializer.writeTo(mapOf(2 to advanced), bytes)
        val saved = ReadProgressSerializer.readFrom(bytes.toByteArray().inputStream())
        assertEquals(advanced, saved[2])
        assertEquals(ReadProgress(12, 30, 11, .7), saved.markFinished(setOf(2), false)[2])
    }

    @Test fun filtersKeepSourceOrderAcrossPageBoundaries() {
        val source = intArrayOf(7, 3, 2, 8, 1, 6)
        val marked = initial.markFinished(setOf(1), true)
        assertSame(source, source.filterReading(ReadingFilter.ALL, marked))
        assertArrayEquals(intArrayOf(7, 8, 6), source.filterReading(ReadingFilter.UNREAD, marked))
        assertArrayEquals(intArrayOf(2), source.filterReading(ReadingFilter.READING, marked))
        assertArrayEquals(intArrayOf(3, 1), source.filterReading(ReadingFilter.FINISHED, marked))
        assertTrue(intArrayOf().filterReading(ReadingFilter.FINISHED, marked).isEmpty())
    }

    @Test fun onlyTransitionsAcrossAFilterRequireReloading() {
        val marked = initial.markFinished(setOf(2), true)
        assertTrue(ReadingFilter.READING.membershipChanged(initial, marked))
        assertTrue(ReadingFilter.FINISHED.membershipChanged(marked, initial))
        assertFalse(ReadingFilter.UNREAD.membershipChanged(initial, marked))
        assertTrue(ReadingFilter.UNREAD.membershipChanged(emptyMap(), initial))
        assertTrue(ReadingFilter.UNREAD.membershipChanged(initial, emptyMap()))
        assertFalse(ReadingFilter.READING.membershipChanged(initial, initial + (2 to ReadProgress(9, 30))))
        assertFalse(ReadingFilter.ALL.membershipChanged(initial, marked))
    }
}

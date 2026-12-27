package xyz.quaver.pupil.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FavoriteRowsTest {
    private val stored = listOf(1, 2, 3, 4, 5)
    private val initial = FavoriteRows().update(stored, 0)

    @Test fun singleTapKeepsTheCardInPlaceForUndo() {
        val unstarred = initial.update(stored - 3, 0)
        assertSame(initial, unstarred)
        assertSame(initial, unstarred.update(stored - 3 + 3, 0))
        assertEquals(listOf(6, 5, 4, 3, 2, 1), unstarred.update(stored - 3 + 6, 0).ids)
    }

    @Test fun removingTheLastPageFromAnyScreenUpdatesTheCountAndPageLimit() {
        assertEquals(3, galleryPageCount(initial.ids.size, 2))
        val removed = initial.update(stored - 1, 1)
        assertEquals(listOf(5, 4, 3, 2), removed.ids)
        assertEquals(2, galleryPageCount(removed.ids.size, 2))
        val next = removed.update(listOf(4, 5), 2)
        assertEquals(listOf(5, 4), next.ids)
        assertEquals(1, galleryPageCount(next.ids.size, 2))
        val cleared = next.update(emptyList(), 3)
        assertEquals(emptyList<Int>(), cleared.ids)
        assertEquals(0, galleryPageCount(cleared.ids.size, 2))
    }

    @Test fun failedRemovalRestoresOriginalOrderAndPageCount() {
        val pending = initial.update(listOf(2, 4, 5), 1)
        assertEquals(listOf(5, 4, 2), pending.ids)
        val restored = pending.update(stored, 1)
        assertEquals(initial.ids, restored.ids)
        assertEquals(3, galleryPageCount(restored.ids.size, 2))
    }

    @Test fun anExplicitBatchEndsAnEarlierSingleCardUndoWindow() {
        val unstarred = initial.update(stored - 4, 0)
        assertEquals(listOf(5, 3), unstarred.update(listOf(3, 5), 1).ids)
    }
}

package xyz.quaver.pupil.ui.compose.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderSpreadTest {
    @Test
    fun splitTapsUseTheWholeSpread() {
        assertEquals(0.25f, spreadTap(0, 200f, 800), 0.001f)
        assertEquals(0.75f, spreadTap(1, 200f, 800), 0.001f)
        assertEquals(0.75f, spreadTap(0, 600f, 800), 0.001f)
    }

    @Test
    fun neitherHalfAloneAdvancesProgress() {
        val pages = listOf(1, 2)
        assertNull(displayedSpreadEnd(pages, 2..3, listOf(true, false)))
        assertNull(displayedSpreadEnd(pages, 2..3, listOf(false, true)))
        assertNull(displayedSpreadEnd(pages, 2..3, listOf(false)))
        assertEquals(3, displayedSpreadEnd(pages, 2..3, listOf(true, true)))
        assertEquals(3, displayedSpreadEnd(pages.reversed(), 2..3, listOf(true)))
        assertEquals(3, displayedSpreadEnd(pages.reversed(), 2..3, listOf(true, true)))
    }

    @Test
    fun prefetchedAndPartlyVisibleSpreadsDoNotCount() {
        val pages = listOf(2, 3)
        assertNull(displayedSpreadEnd(pages, 1..2, listOf(true)))
        assertNull(displayedSpreadEnd(pages, 1..3, listOf(true, true)))
        assertEquals(4, displayedSpreadEnd(pages, 1..4, listOf(true)))
        assertEquals(1, displayedSpreadEnd(listOf(0), 1..1, listOf(true)))
    }
}

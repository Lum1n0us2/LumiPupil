package xyz.quaver.pupil.ui.compose.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTurnTimerTest {
    private val spreads = listOf(listOf(0), listOf(1, 2), listOf(3, 4))

    @Test
    fun prefetchedNeighborsCannotStartTheCurrentTimer() {
        val neighbors = setOf(spreads[0], spreads[2])
        assertFalse(visibleSpreadsReady(spreads, 1, 2..3, neighbors))
        assertTrue(visibleSpreadsReady(spreads, 1, 2..3, setOf(spreads[1])))
    }

    @Test
    fun waitForAllVisibleSpreadsAndIgnoreOffscreenOnes() {
        val displayed = setOf(spreads[0], spreads[1])
        assertTrue(visibleSpreadsReady(spreads, 0, 1..3, displayed))
        assertFalse(visibleSpreadsReady(spreads, 0, 1..5, displayed))
        assertFalse(visibleSpreadsReady(spreads, 1, 1..3, displayed))
    }

    @Test
    fun newLayoutAndInitialPlacementRequireFreshDisplay() {
        assertFalse(visibleSpreadsReady(spreads, -1, 0..0, emptySet()))
        assertFalse(visibleSpreadsReady(spreads, 0, 0..0, spreads.toSet()))
        assertFalse(visibleSpreadsReady(spreads, 1, 2..3, setOf(listOf(1), listOf(2))))
    }

    @Test
    fun neverTurnIntoAnIncompletePair() {
        val next = spreads[1]
        assertFalse(spreadDownloaded(next, emptyList()))
        assertFalse(spreadDownloaded(next, listOf(true, true, false)))
        assertFalse(spreadDownloaded(next, listOf(true, false, true)))
        assertTrue(spreadDownloaded(next, listOf(true, true, true)))
        assertFalse(spreadDownloaded(null, listOf(true)))
    }
}

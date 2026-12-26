package xyz.quaver.pupil.ui.compose.reader

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperTurnTest {
    @Test
    fun shortDragsReturnAndFlicksCanFinishEarly() {
        fun commit(px: Float, speed: Float) = commitsTurn(px, speed, width = 1000f, slop = 16f, density = 2f)

        assertFalse(commit(299f, 0f))
        assertTrue(commit(300f, 0f))
        assertFalse(commit(45f, 2400f))
        assertTrue(commit(50f, 1400f))
        assertFalse(commit(450f, -1500f))
        assertFalse(commit(-50f, 2400f))
    }

    @Test
    fun theSheetCatchesTheFingerWithoutJumping() {
        fun position(distance: Float) = paperProgress(distance, gap = 0.2f, minimumGrip = 0.1f)

        assertEquals(0f, position(-0.2f), 0f)
        assertEquals(0f, position(0f), 0f)
        assertTrue(position(0.05f) in 0.05f..0.2f)
        assertEquals(0.6f, position(0.4f), 0.0001f)
        assertEquals(1f, position(1f), 0f)
    }

    @Test
    fun pairedAndSingleTurnsLandAtRestWithoutOvershoot() {
        assertEquals(360, PaperMotion(false, 1f, 0f).duration)
        assertEquals(420, PaperMotion(true, 1f, 0f).duration)
        assertEquals(180, PaperMotion(false, 0.25f, 0f).duration)
        for (velocity in listOf(-2f, 0f, 2f, 8f, 90f)) {
            val motion = PaperMotion(false, 0.55f, velocity)
            assertTrue(motion.duration in 64..267)
            val positions = (0..100).map { motion.transform(it / 100f) }
            assertEquals(0f, positions.first(), 0f)
            assertEquals(1f, positions.last(), 0f)
            assertTrue(positions.zipWithNext().all { (a, b) -> a <= b })
            assertTrue(1f - positions[99] < 0.001f)
        }
    }

    @Test
    fun mirroredFoldsKeepTheImageUprightAndWithinTheViewport() {
        for (paired in listOf(false, true)) {
            for (step in 0..100) {
                val right = PaperFold(900f, step / 100f, false, paired)
                val left = PaperFold(900f, step / 100f, true, paired)
                var previous = right.edge
                for (strip in 0..32) {
                    val t = strip / 32f
                    val x = right.position(t)
                    assertTrue(x in -0.001f..previous + 0.001f)
                    assertEquals(900f, x + left.position(t), 0.001f)
                    assertEquals(900f, right.source(t) + left.source(t), 0.001f)
                    assertTrue(right.source(t) in -0.001f..900.001f)
                    previous = x
                }
                assertTrue(previous <= if (paired) 450.001f else 0.001f)
            }
        }
    }

    @Test
    fun repeatedTurnsRespectThePendingDestinationAndAnExplicitJumpWins() = runTest {
        val seen = mutableListOf<Int>()
        val state = PaperPagerState(List(5) { listOf(it) }, this) { page, _ -> seen.add(page) }
        state.jump(0)
        state.turn(1)
        state.turn(1)
        assertEquals(1, state.current)
        assertEquals(2, state.target)
        state.jump(4)
        assertEquals(-1, state.target)
        assertFalse(state.turn(1))
        assertEquals(listOf(1, 2, 5), seen)
    }

    @Test
    fun previewAndCancellationDoNotAdvanceReadingHistory() = runTest {
        val shown = mutableListOf<Pair<Int, Int>>()
        val state = PaperPagerState(listOf(listOf(0), listOf(1, 2), listOf(3, 4)), this) { start, end ->
            shown.add(start to end)
        }

        state.jump(0)
        assertFalse(state.begin(-1))
        assertTrue(state.begin(1))
        assertFalse(state.paired)
        state.drag(0.85f)
        state.cancelDrag()
        assertEquals(0, state.current)
        assertEquals(listOf(1 to 1), shown)
        state.jump(1)
        assertTrue(state.begin(1))
        assertTrue(state.paired)
        state.drag(1f)
        state.settle(true, 2f)
        assertEquals(2, state.current)
        assertFalse(state.begin(1))
        assertEquals(listOf(1 to 1, 2 to 3, 4 to 5), shown)
    }
}

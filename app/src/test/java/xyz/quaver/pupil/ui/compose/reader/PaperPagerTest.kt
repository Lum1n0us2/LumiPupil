package xyz.quaver.pupil.ui.compose.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperPagerTest {
    private fun move(dx: Float) = PointerInputChange(
        id = PointerId(1L),
        uptimeMillis = 80L,
        position = Offset(500f - dx, 100f),
        pressed = true,
        previousUptimeMillis = 0L,
        previousPosition = Offset(500f, 100f),
        previousPressed = true,
        isInitiallyConsumed = false,
    )

    @Test
    fun outwardDragsCancelTapsAtBothEndsInEitherDirection() = runTest {
        for (reversed in listOf(false, true)) {
            for (edge in listOf(0, 2)) {
                val seen = mutableListOf<Int>()
                val state = PaperPagerState(List(3) { listOf(it) }, this) { page, _ -> seen.add(page) }
                state.jump(edge)
                for (distance in listOf(40f, 450f)) {
                    val dx = if ((edge == 0) != reversed) -distance else distance
                    val change = move(dx)
                    assertEquals(0, state.beginDrag(change, dx, reversed))
                    assertTrue(change.isConsumed)
                    assertEquals(edge, state.current)
                    assertEquals(-1, state.target)
                    assertEquals(0f, state.progress, 0f)
                }
                assertEquals(listOf(edge + 1), seen)
            }
        }
    }

    @Test
    fun validDragsRetainThePhysicalDirectionOfTheFold() = runTest {
        for (reversed in listOf(false, true)) {
            for (side in listOf(-1, 1)) {
                val state = PaperPagerState(List(3) { listOf(it) }, this) { _, _ -> }
                state.jump(1)
                val dx = side * 400f
                val change = move(dx)
                assertEquals(side, state.beginDrag(change, dx, reversed))
                assertTrue(change.isConsumed)
                assertEquals(1 + if (reversed) -side else side, state.target)
                state.cancelDrag()
            }
        }
    }
}

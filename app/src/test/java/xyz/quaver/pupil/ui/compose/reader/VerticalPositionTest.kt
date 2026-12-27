package xyz.quaver.pupil.ui.compose.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerticalPositionTest {
    @Test fun turningPastEitherEndLeavesTheCurrentScrollPositionAlone() {
        assertNull(spreadAfterTurn(6, 1, 7))
        assertNull(spreadAfterTurn(0, -1, 7))
        assertNull(spreadAfterTurn(0, 1, 1))
        assertNull(spreadAfterTurn(0, -1, 1))
        assertNull(spreadAfterTurn(3, 0, 7))
    }

    @Test fun validTurnsStillReachBothEndsEvenWithRepeatedInput() {
        val last = requireNotNull(spreadAfterTurn(5, 1, 7))
        assertEquals(6, last)
        assertNull(spreadAfterTurn(last, 1, 7))
        assertEquals(5, spreadAfterTurn(last, -1, 7))
        assertEquals(0, spreadAfterTurn(1, -1, 7))
    }

    @Test fun offsetScalesWithTheMeasuredImageAndRoundTripsToThePixel() {
        val offset = verticalFraction(2013, 8123)
        assertEquals(2013, verticalPixels(offset, 8123))
        assertEquals(4026, verticalPixels(offset, 16246))
        assertEquals(400, verticalPixels(verticalFraction(600, 1200), 800))
    }

    @Test fun emptyAndInvalidMeasurementsCannotJumpToAnotherPage() {
        assertNull(verticalFraction(1, 0))
        assertEquals(0, verticalPixels(null, 200))
        assertEquals(0, verticalPixels(Double.NaN, 200))
        assertEquals(0, verticalPixels(-0.1, 200))
        assertEquals(0, verticalPixels(1.1, 200))
        assertEquals(0, verticalPixels(0.5, 0))
        assertEquals(0, verticalPixels(verticalFraction(-3, 200), 200))
        assertEquals(200, verticalPixels(verticalFraction(205, 200), 200))
    }
}

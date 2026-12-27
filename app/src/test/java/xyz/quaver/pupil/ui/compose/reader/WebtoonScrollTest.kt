package xyz.quaver.pupil.ui.compose.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonScrollTest {
    @Test fun elapsedTimeKeepsTheSameSpeedAcrossRefreshRatesAndScreenSizes() {
        for (hz in listOf(60, 90, 120)) {
            for (height in listOf(720, 2160)) {
                val distance = webtoonStep(height, 10, 1_000_000_000L / hz) * hz
                assertEquals(height / 10f, distance, 0.01f)
            }
        }
    }

    @Test fun longOrReversedFrameIntervalsCannotJumpPastUnreadImages() {
        assertEquals(0f, webtoonStep(2000, 2, -1L), 0f)
        assertEquals(50f, webtoonStep(2000, 2, 6_000_000_000L), 0.01f)
    }

    @Test fun speedIsBoundedAndOpeningAnotherWorkDoesNotStartPlayback() {
        assertEquals(2, WebtoonScroll(0).seconds)
        val scroll = WebtoonScroll(Int.MAX_VALUE)
        assertEquals(30, scroll.seconds)
        assertFalse(scroll.playing)
        assertTrue(webtoonStep(1000, 30, 8_000_000L) in 0.26f..0.27f)
    }

    @Test fun pauseTouchOverlayBackgroundAndSliderEachBlockMotion() {
        val scroll = WebtoonScroll(10)
        val slider = ReaderPageSlider()
        fun running() = scroll.canRun(true, false, false, slider)
        assertFalse(running())
        scroll.playing = true
        assertTrue(running())
        assertFalse(scroll.canRun(false, false, false, slider))
        assertFalse(scroll.canRun(true, true, false, slider))
        assertFalse(scroll.canRun(true, false, true, slider))
        scroll.touching = true
        assertFalse(running())
        scroll.touching = false
        slider.press()
        assertFalse(running())
        slider.release()
        assertTrue(running())
        scroll.playing = false
        assertFalse(running())
    }
}

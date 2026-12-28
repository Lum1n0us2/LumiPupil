package xyz.quaver.pupil.ui.compose.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.DownloadState

class ReaderTurnTimerTest {
    private val spreads = listOf(listOf(0), listOf(1, 2), listOf(3, 4))

    @Test
    fun controlsAndBackgroundOverrideEvenAReadyTimer() {
        val saved = DownloadState.Complete(5)
        assertFalse(playbackCanKeepScreenOn(interrupted = true, ready = true, download = saved))
        assertFalse(playbackCanKeepScreenOn(interrupted = true, ready = false, download = null))
        assertTrue(playbackCanKeepScreenOn(interrupted = false, ready = true, download = saved))
    }

    @Test
    fun onlyRecoverableWaitsGetLoadingTimeAndOtherFailuresDoNotBlockReadablePages() {
        val failure = DownloadState.Failed(DownloadFailure.NETWORK, 2, 5)
        for (state in listOf(failure, DownloadState.Paused, DownloadState.NotFound)) {
            assertFalse(playbackCanKeepScreenOn(interrupted = false, ready = false, download = state))
        }
        assertTrue(playbackCanKeepScreenOn(false, true, failure))
        assertTrue(playbackCanKeepScreenOn(false, false, DownloadState.Downloading(2, 5)))
    }

    @Test
    fun holdingTheThumbBlocksTurnsBeforeAndAfterAValueChange() {
        val slider = ReaderPageSlider()
        slider.press()
        val held = slider.revision
        assertFalse(slider.allowsTurn(held))
        slider.change(2.2f)
        slider.finishChange()
        assertFalse(slider.allowsTurn(held))
        slider.release()
        assertTrue(slider.allowsTurn(slider.revision))
    }

    @Test
    fun samePageTapInvalidatesTheOldCountdownEvenBetweenFrames() {
        val slider = ReaderPageSlider()
        val before = slider.revision
        slider.press()
        slider.release()
        assertFalse(slider.allowsTurn(before))
        assertTrue(slider.allowsTurn(slider.revision))
    }

    @Test
    fun cancelledDragClearsPreviewAndDiscardsThePendingTurn() {
        val slider = ReaderPageSlider()
        val before = slider.revision
        slider.press()
        slider.change(3.4f)
        slider.release()
        assertNull(slider.preview)
        assertFalse(slider.allowsTurn(before))
        assertTrue(slider.allowsTurn(slider.revision))
    }

    @Test
    fun keyboardAdjustmentsAlsoInvalidateThePreviousTimer() {
        val slider = ReaderPageSlider()
        val before = slider.revision
        slider.change(2f)
        slider.change(3f)
        assertFalse(slider.allowsTurn(slider.revision))
        slider.finishChange()
        assertFalse(slider.allowsTurn(before))
        assertTrue(slider.allowsTurn(slider.revision))
    }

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

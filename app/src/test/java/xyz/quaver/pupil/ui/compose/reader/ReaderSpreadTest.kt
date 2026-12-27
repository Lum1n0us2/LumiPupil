package xyz.quaver.pupil.ui.compose.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.ImageProgress
import xyz.quaver.pupil.util.spreadLayout

class ReaderSpreadTest {
    private val pages = listOf(8, 9)
    private val sizes = listOf(IntSize(200, 400), IntSize(400, 400))
    private val layout = spreadLayout(sizes)

    @Test
    fun unequalPagesUseTheirRenderedDividerInBothDirections() {
        val bounds = Rect(0f, 0f, 720f, 480f)
        assertEquals(8, pressedPage(pages, 0, layout, bounds, Offset(239f, 200f)))
        assertEquals(9, pressedPage(pages, 0, layout, bounds, Offset(240f, 200f)))
        assertEquals(9, pressedPage(pages, 0, layout, bounds, Offset(300f, 200f)))

        val rtl = spreadLayout(sizes.reversed())
        assertEquals(9, pressedPage(pages.reversed(), 0, rtl, bounds, Offset(420f, 200f)))
        assertEquals(8, pressedPage(pages.reversed(), 0, rtl, bounds, Offset(480f, 200f)))
    }

    @Test
    fun panAndZoomUseTheUnclippedImageBounds() {
        val zoomed = Rect(-100f, -300f, 1700f, 900f)
        val panned = zoomed.translate(Offset(-450f, 0f))
        val press = Offset(400f, 200f)
        assertEquals(8, pressedPage(pages, 0, layout, zoomed, press))
        assertEquals(9, pressedPage(pages, 0, layout, panned, press))
        assertEquals(9, pressedPage(pages, 0, layout, panned, Offset(55f, 200f)))
    }

    @Test
    fun blankMarginsAndPaddingAroundShorterPagesDoNotSelectAnImage() {
        val fitted = Rect(100f, 50f, 700f, 450f)
        val shortLeft = spreadLayout(listOf(IntSize(200, 300), IntSize(400, 400)))
        assertNull(pressedPage(pages, 0, shortLeft, fitted, Offset(99f, 200f)))
        assertNull(pressedPage(pages, 0, shortLeft, fitted, Offset(200f, 90f)))
        assertNull(pressedPage(pages, 0, shortLeft, fitted, Offset(200f, 400f)))
        assertEquals(8, pressedPage(pages, 0, shortLeft, fitted, Offset(200f, 100f)))
        assertEquals(9, pressedPage(pages, 0, shortLeft, fitted, Offset(300f, 90f)))
        assertNull(pressedPage(pages, 0, layout, Rect.Zero, Offset.Zero))
    }

    @Test
    fun separateOriginalsStayBoundToTheirOwnPageAtAnyZoom() {
        val bounds = Rect(-80f, 0f, 540f, 640f)
        assertEquals(8, pressedPage(pages, 0, null, bounds, Offset(340f, 300f)))
        assertEquals(9, pressedPage(pages, 1, null, bounds, Offset(20f, 50f)))
        assertEquals(8, pressedPage(pages.reversed(), 1, null, bounds, Offset(20f, 50f)))
        assertEquals(8, pressedPage(listOf(8), 0, null, bounds, Offset(500f, 300f)))
    }

    @Test
    fun splitTapsUseTheWholeSpread() {
        assertEquals(0.25f, spreadTap(0, 200f, 800), 0.001f)
        assertEquals(0.75f, spreadTap(1, 200f, 800), 0.001f)
        assertEquals(0.75f, spreadTap(0, 600f, 800), 0.001f)
    }

    @Test
    fun failedNeighborLeavesEitherPhysicalHalfReadableWithoutCountingBothPages() {
        val good = ImageProgress.Complete
        val failed = ImageProgress.Failed(DownloadFailure.NETWORK)
        for (pair in listOf(pages, pages.reversed())) {
            assertTrue(hasReadableHalf(pair.map { if (it == 8) good else failed }))
            assertEquals(9, displayedSpreadEnd(listOf(8), 9..10, listOf(true)))
            assertNull(displayedSpreadEnd(listOf(9), 9..10, listOf(false)))
        }
        assertFalse(hasReadableHalf(listOf(good, ImageProgress.Downloading(0.5f))))
        assertFalse(hasReadableHalf(listOf(good, good)))
        assertFalse(hasReadableHalf(listOf(failed, failed)))
        assertFalse(hasReadableHalf(listOf(good)))
        assertFalse(hasReadableHalf(listOf(failed)))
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

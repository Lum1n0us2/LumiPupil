package xyz.quaver.pupil.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.util.ReadProgress
import xyz.quaver.pupil.util.ReaderLayout
import xyz.quaver.pupil.util.ReaderOrientation
import xyz.quaver.pupil.util.Settings

class ReaderPositionTest {
    private val scrolled = ReaderPosition(7, 0.625)
    private val progress = ReadProgress(20, 20, 7, 0.375)

    @Test
    fun temporaryPagerDoesNotConfuseMissingMeasurementsWithTheTop() {
        val paged = scrolled.inSpread(7, 7, null)
        assertEquals(scrolled, paged)
        assertEquals(scrolled, paged.inSpread(7, 7, null))
        assertEquals(ReaderPosition(7, 0.0), paged.inSpread(7, 7, 0.0))
        assertEquals(ReaderPosition(7, 0.25), paged.inSpread(7, 8, 0.25))
    }

    @Test
    fun autoLayoutPreservesTheSecondPageAcrossRotationAndActivityRestore() {
        val sideways = scrolled.inSpread(6, 7, null)
        assertEquals(scrolled, sideways)
        val restored = sideways.opening(progress, 20, restoring = true, webtoon = false, directJump = false)
        assertEquals(scrolled, restored.inSpread(6, 7, null).inSpread(7, 7, null))
        // A page offset cannot be reused for a shorter edition of the work.
        assertEquals(ReaderPosition(1), restored.opening(progress, 6, true, true, false))
    }

    @Test
    fun changingPagesDiscardsThePreviousFractionEvenIfTheUserTurnsBack() {
        val next = scrolled.inSpread(8, 8, null)
        assertEquals(ReaderPosition(8), next)
        assertEquals(ReaderPosition(7), next.inSpread(7, 7, null))
        assertEquals(ReaderPosition(8), scrolled.inSpread(8, 9, null))
        assertEquals(ReaderPosition(6, 0.1), scrolled.inSpread(6, 7, 0.1))
    }

    @Test
    fun homeAndNormalWebtoonOpenResumeButDirectThumbnailJumpsStartAtTheTop() {
        val target = ReaderPosition(7)
        val saved = ReaderPosition(7, 0.375)
        assertEquals(saved, target.opening(progress, 20, false, true, directJump = false))
        assertEquals(saved, ReaderPosition(0).opening(progress, 20, false, true, directJump = false))
        val jump = target.opening(progress, 20, false, true, directJump = true)
        assertNull(jump.offset)
        assertEquals(target, jump.opening(progress, 20, true, true, directJump = false))
        assertEquals(ReaderPosition(1), ReaderPosition(0).opening(progress, 20, false, false, false))
    }

    @Test
    fun classicWebtoonRetainsItsPositionAcrossTemporaryPagingAndAutoLayout() {
        val classic = Settings(
            readerOrientation = ReaderOrientation.VERTICAL, readerPadding = false,
            readerPagedOnTap = true, readerLayout = ReaderLayout.AUTO,
        )
        assertTrue(classic.usesWebtoonPosition)
        assertTrue(classic.copy(readerLayout = ReaderLayout.SINGLE).usesWebtoonPosition)
        assertFalse(classic.copy(readerLayout = ReaderLayout.DOUBLE).usesWebtoonPosition)
        assertFalse(classic.copy(readerOrientation = ReaderOrientation.HORIZONTAL).usesWebtoonPosition)
        assertFalse(classic.copy(readerPadding = true).usesWebtoonPosition)
    }
}

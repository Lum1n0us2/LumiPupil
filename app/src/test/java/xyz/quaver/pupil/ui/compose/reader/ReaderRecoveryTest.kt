package xyz.quaver.pupil.ui.compose.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.hitomi.GalleryFiles
import xyz.quaver.pupil.util.buildSpreads

class ReaderRecoveryTest {
    @Test fun autoLandscapeUsesActualPagesForWebtoonControlsAndOffsets() {
        val strips = List(4) { GalleryFiles(64, "strip$it", 1, "$it.png", 640) }
        val pages = buildSpreads(strips, multipage = true, coverAlone = true)
        assertTrue(canScrollWebtoon(webtoonSession = true, paged = false, spreads = pages))
        assertFalse(canScrollWebtoon(false, false, pages))
        assertFalse(canScrollWebtoon(true, true, pages))
        assertFalse(canScrollWebtoon(true, false, emptyList()))

        val paired = List(2) { GalleryFiles(640, "short$it", 1, "$it.png", 960) }
        val mixed = buildSpreads(strips + paired, multipage = true, coverAlone = true)
        assertFalse(canScrollWebtoon(true, false, mixed))
    }

    @Test fun cameraRationaleCanProceedToTheSystemPrompt() {
        assertEquals(CameraStep.REQUEST, CameraStep.IDLE.next(false, false))
        assertEquals(CameraStep.EXPLAIN, CameraStep.REQUEST.next(false, true))
        assertEquals(CameraStep.EXPLAIN, CameraStep.IDLE.next(false, true))
        assertEquals(CameraStep.REQUEST, CameraStep.EXPLAIN.next(false, true))
        assertEquals(CameraStep.IDLE, CameraStep.REQUEST.next(true, false))
    }

    @Test fun blockedPermissionRequiresExplicitConfirmationAndRechecksOnReturn() {
        assertEquals(CameraStep.OFFER_SETTINGS, CameraStep.REQUEST.next(false, false))
        assertEquals(CameraStep.SETTINGS, CameraStep.OFFER_SETTINGS.next(false, false))
        assertEquals(CameraStep.IDLE, CameraStep.SETTINGS.next(false, false))
        for (step in CameraStep.entries) assertEquals(CameraStep.IDLE, step.next(true, false))
    }
}

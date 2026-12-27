package xyz.quaver.pupil.util.downloader

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadArchiveStateTest {
    private val id = 8742351

    @After
    fun reset() = Downloads.forget(id)

    @Test
    fun waitsForArchiveAndKeepsCachedPagesOnFailure() {
        Downloads.begin(id, 2, needsArchive = true)
        Downloads.complete(id, 1)
        assertEquals(DownloadState.Downloading(1, 2), Downloads.state(id))
        Downloads.complete(id, 0)
        assertEquals(DownloadState.Packing(2), Downloads.state(id))
        Downloads.finishArchive(id, DownloadFailure.OUT_OF_SPACE)
        assertEquals(DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 2, 2), Downloads.state(id))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 0))
        assertEquals(ImageProgress.Complete, Downloads.imageProgress(id, 1))

        Downloads.begin(id, 2, needsArchive = true)
        repeat(2) { Downloads.complete(id, it) }
        Downloads.finishArchive(id)
        assertEquals(DownloadState.Complete(2), Downloads.state(id))
    }

    @Test
    fun neverMarksFailedImageAsPacked() {
        Downloads.begin(id, 2, needsArchive = true)
        Downloads.complete(id, 0)
        Downloads.fail(id, 1, DownloadFailure.NETWORK)
        Downloads.finishArchive(id)
        assertEquals(DownloadState.Failed(DownloadFailure.NETWORK, 1, 2, listOf(2)), Downloads.state(id))
    }

    @Test
    fun ordinaryDownloadNeedsNoArchive() {
        Downloads.begin(id, 1)
        Downloads.complete(id, 0)
        assertEquals(DownloadState.Complete(1), Downloads.state(id))
    }
}

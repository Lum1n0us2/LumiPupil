package xyz.quaver.pupil.util.downloader

import java.io.IOException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.quaver.pupil.hitomi.GalleryFiles

class StorageCheckTest {
    private fun shortage(block: () -> Unit): SpaceShortage =
        runCatching { block() }.exceptionOrNull() as SpaceShortage

    @Test fun onlyCountLoosePagesAndZipTogetherWhenTheyShareAVolume() {
        val local = DiskSpace(100, 12)
        checkDownloadSpace(local, DiskSpace(80, 13), 60, 75)
        val failed = shortage { checkDownloadSpace(local, local, 60, 75) }
        assertEquals(135L, failed.required)
        assertEquals(100L, failed.available)
        assertTrue(failed.packing)
    }

    @Test fun checkSeparateCacheAndDestinationEvenIfOneIsUnknown() {
        checkDownloadSpace(null, null, 100, 200)
        assertFalse(shortage { checkDownloadSpace(DiskSpace(99), null, 100, 200) }.packing)
        assertTrue(shortage { checkDownloadSpace(null, DiskSpace(99), 90, 100) }.packing)
        assertFalse(shortage { checkDownloadSpace(null, DiskSpace(0), 1) }.packing)
        checkDownloadSpace(null, DiskSpace(100), 100)
    }

    @Test fun estimatesScaleWithDimensionsAndZipIncludesDirectoryOverhead() {
        val image = GalleryFiles(1200, "hash", name = "0.webp", height = 2400)
        assertTrue(estimatedPageBytes(image) < estimatedPageBytes(image.copy(height = 4200)))
        assertTrue(estimatedPageBytes(image, 0.25) < estimatedPageBytes(image, 0.50))
        val bytes = 5L * 1024 * 1024 * 1024
        assertTrue(zipSpace(bytes, 3000) > bytes)
        assertTrue(shortage { checkSpace(DiskSpace(bytes), zipSpace(bytes, 3000), true) }.packing)
    }

    @Test fun simultaneousStartsCannotBothClaimTheSameBytes() {
        val disk = DiskSpace(100, 91)
        val workers = Executors.newFixedThreadPool(2)
        val start = CyclicBarrier(2)
        val claims = List(2) { SpaceReservation() }
        try {
            val attempts = claims.map { claim ->
                workers.submit<SpaceShortage?> {
                    start.await(5, TimeUnit.SECONDS)
                    try {
                        claim.reserve(longArrayOf(60)) { null to disk }
                        null
                    } catch (error: SpaceShortage) {
                        error
                    }
                }
            }
            val blocked = attempts.mapNotNull { it.get(10, TimeUnit.SECONDS) }.single()
            assertEquals(60L, blocked.required)
            assertEquals(40L, blocked.available)
            assertFalse(blocked.packing)
        } finally {
            workers.shutdownNow()
            claims.forEach { it.close() }
        }
    }

    @Test fun countOnlyOutstandingPagesAndReplaceTheEstimateAtPacking() {
        val shared = DiskSpace(200, 92)
        SpaceReservation().use { first ->
            first.reserve(longArrayOf(20, 40), 80) { shared to shared }
            SpaceReservation().use { second ->
                assertEquals(60L, shortage {
                    second.reserve(longArrayOf(61)) { null to shared }
                }.available)
                first.pageSaved(0, 15)
                val afterPage = shared.copy(available = 185)
                second.reserve(longArrayOf(70)) { null to afterPage }
                first.pageSaved(1, 40)
                val afterBoth = shared.copy(available = 145)
                assertTrue(shortage {
                    first.reserve(longArrayOf(), 76) { null to afterBoth }
                }.packing)
                first.reserve(longArrayOf(), 75) { null to afterBoth }
                first.packed(45)
                val duringZip = shared.copy(available = 100)
                second.reserve(longArrayOf(70)) { null to duringZip }
                assertEquals(70L, shortage {
                    second.reserve(longArrayOf(71)) { null to duringZip }
                }.available)
            }
        }
    }

    @Test fun separateCacheAndProviderQuotasAndReleaseOnFailure() {
        val cache = DiskSpace(100, 93)
        val provider = DiskSpace(80, root = "cloud:account-1")
        val other = DiskSpace(80, root = "cloud:account-2")
        val failure = runCatching {
            SpaceReservation().use { first ->
                first.reserve(longArrayOf(60), 70) { cache to provider }
                SpaceReservation().use { second ->
                    assertEquals(40L, shortage {
                        second.reserve(longArrayOf(50), 10) { cache to other }
                    }.available)
                    assertEquals(10L, shortage {
                        second.reserve(longArrayOf(12)) { null to provider }
                    }.available)
                    second.reserve(longArrayOf(40), 80) { cache to other }
                }
                throw IOException("Interrupted")
            }
        }
        assertEquals("Interrupted", failure.exceptionOrNull()?.message)
        SpaceReservation().use { next ->
            next.reserve(longArrayOf(100), 80) { cache to provider }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun cancellationFreesSpaceEvenWhenTheOtherVolumeHasNoQuota() = runTest {
        val disk = DiskSpace(100, 94)
        val job = launch {
            SpaceReservation().use { claim ->
                claim.reserve(longArrayOf(60), 120) { disk to null }
                awaitCancellation()
            }
        }
        runCurrent()
        SpaceReservation().use { other ->
            assertEquals(40L, shortage {
                other.reserve(longArrayOf(100)) { null to disk }
            }.available)
            job.cancelAndJoin()
            other.reserve(longArrayOf(100)) { null to disk }
        }
    }
}

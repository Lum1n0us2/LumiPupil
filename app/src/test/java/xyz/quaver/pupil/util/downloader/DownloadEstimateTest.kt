package xyz.quaver.pupil.util.downloader

import org.junit.Assert.*
import org.junit.Test

class DownloadEstimateTest {
    private val device = DiskSpace(1_000_000, device = 1)
    private val card = device.copy(device = 2)
    private val zip = downloadFootprint(600_000, 5, archive = true)

    @Test fun combinedSelectionCanBeTooLargeEvenIfEachWorkFits() {
        val work = downloadFootprint(600_000, 6, archive = false)
        assertEquals(StorageVerdict.FITS, selectionEstimate(listOf(work), null, card, true).verdict)
        val total = selectionEstimate(listOf(work, work), null, card, true)
        assertEquals(1_200_000L, total.bytes)
        assertEquals(StorageVerdict.SHORT, total.verdict)
    }

    @Test fun zipPeakRespectsSharedStorageAndChecksBothSeparateVolumes() {
        val shared = selectionEstimate(listOf(zip), device, device, true)
        assertEquals(zipSpace(600_000, 6) + 600_000, shared.required)
        assertEquals(StorageVerdict.SHORT, shared.verdict)
        val separate = selectionEstimate(listOf(zip), device, card, true)
        assertEquals(600_000L, separate.temporary)
        assertEquals(StorageVerdict.FITS, separate.verdict)
        assertEquals(StorageVerdict.SHORT,
            selectionEstimate(listOf(zip), device.copy(available = 599_999), card, true).verdict)
    }

    @Test fun unknownSizesAndProviderQuotasNeverProduceFalseAssurances() {
        val estimate = selectionEstimate(listOf(null, zip), device, card, true)
        assertEquals(StorageVerdict.UNKNOWN, estimate.verdict)
        assertEquals(1, estimate.unknownWorks)
        assertEquals(600_000L, estimate.bytes)
        assertEquals(StorageVerdict.UNKNOWN, selectionEstimate(listOf(zip), null, card, true).verdict)
        assertEquals(StorageVerdict.UNKNOWN, selectionEstimate(listOf(zip), device, null, true).verdict)
        assertEquals(StorageVerdict.UNAVAILABLE, selectionEstimate(listOf(zip), device, card, false).verdict)
    }

    @Test fun existingFilesOnlyReduceTheBytesThatTheyActuallyReplace() {
        val work = downloadFootprint(800_000, 5, false, cached = 200_000, saved = 300_000)
        assertEquals(300_000L, work.transfer)
        assertEquals(500_000L, work.saved)
        val cachedZip = downloadFootprint(800_000, 5, true, cached = 200_000)
        assertEquals(600_000L, cachedZip.temporary)
        assertEquals(zipSpace(800_000, 6), cachedZip.saved)
    }

    @Test fun estimatesRespectActiveReservationsWithoutClaimingSpace() {
        val preview = SpaceReservation()
        SpaceReservation().use { active ->
            active.reserve(longArrayOf(400_000)) { null to card }
            val (cache, available) = preview.remaining(device, card)
            assertEquals(device, cache)
            assertEquals(600_000L, available?.available)
            assertEquals(StorageVerdict.SHORT, selectionEstimate(listOf(zip), cache, available, true).verdict)
        }
        assertEquals(card, preview.remaining(device, card).second)
    }
}

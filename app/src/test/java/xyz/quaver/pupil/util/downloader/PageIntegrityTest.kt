package xyz.quaver.pupil.util.downloader

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PageIntegrityTest {
    @Test fun detectsTruncationAndSameLengthDamageWithoutDecoding() {
        val bytes = ByteArray(101237) { (it % 127).toByte() }
        val crc = bytes.pageChecksum()
        fun inspect() = inspectPage(bytes.size.toLong(), crc, {}) { bytes.inputStream() }
        assertEquals(PageDigest(bytes.size.toLong(), crc), inspect())
        assertNull(inspectPage(bytes.size + 10L, crc, {}) { bytes.inputStream() })
        assertNull(inspectPage(0, crc, {}) { bytes.inputStream() })
        bytes[4096] = (-1).toByte()
        assertNull(inspect())
    }

    @Test fun aCancelledScanStopsBeforeOpeningTheNextPage() {
        val result = runCatching {
            inspectPage(40000, 0, { throw CancellationException() }) { ByteArray(40000).inputStream() }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    @Test fun detectsIncompleteLegacyContainersEvenWhenADecoderMightAcceptThem() {
        val header = "RIFFxxxxWEBP".encodeToByteArray()
        for (i in 4..7) header[i] = 0
        header[4] = 92
        assertTrue(completeContainer(header, ByteArray(8), 100))
        assertFalse(completeContainer(header, ByteArray(8), 97))
        val png = "_PNG12345678".encodeToByteArray()
        assertTrue(completeContainer(png, "IEND....".encodeToByteArray(), 320))
        assertFalse(completeContainer(png, ByteArray(8), 320))
    }

    @Test fun pausedAndFailedRepairsKeepTheirModeAfterRestart() {
        var snapshot = "{}"
        val queue = DownloadQueue(snapshot) { snapshot = it }
        queue.start(8, verifying = true)
        queue.pause(8, DownloadState.Downloading(2, 5))
        queue.start(9, verifying = true)
        queue.finish(9, DownloadState.Failed(DownloadFailure.OUT_OF_SPACE, 1, 5))
        queue.start(10, verifying = true)
        val reopened = DownloadQueue(snapshot) {}
        assertTrue(reopened.items.values.all { it.verifying })
        assertFalse(reopened.retireVerifiedArchive(8, reopened.items.getValue(8)))
        assertEquals(setOf(8, 10), reopened.ids(TransferStatus.PAUSED))
        assertEquals(setOf(9), reopened.ids(TransferStatus.FAILED))
    }
}

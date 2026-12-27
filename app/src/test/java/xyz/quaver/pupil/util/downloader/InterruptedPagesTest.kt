package xyz.quaver.pupil.util.downloader

import org.junit.Assert.assertEquals
import org.junit.Test

class InterruptedPagesTest {
    @Test fun namesMatchTheOriginalDownloaderAtDecimalBoundaries() {
        assertEquals("0.webp", defaultPageName(0, 1))
        assertEquals("9.webp", defaultPageName(9, 10))
        assertEquals("01.webp", defaultPageName(1, 11))
        assertEquals("09.png", defaultPageName(9, 100, "png"))
        assertEquals("010.webp", defaultPageName(10, 101))
    }
}

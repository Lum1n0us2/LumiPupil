package xyz.quaver.pupil.ui.compose

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadFailureHistoryTest {
    @Test fun missingPageInformationStaysEmpty() {
        assertEquals(emptyList<String>(), failedPageRanges(emptyList()))
    }

    @Test fun onlyConsecutivePagesAreCombined() {
        assertEquals(listOf("1–3", "5", "8–9", "13"), failedPageRanges(listOf(1, 2, 3, 5, 8, 9, 13)))
        assertEquals(listOf("7"), failedPageRanges(listOf(7)))
    }

    @Test fun aLongRunFitsInOneRangeAndGapsStayVisible() {
        assertEquals(listOf("1–5000", "5002–5003"), failedPageRanges((1..5000).toList() + listOf(5002, 5003)))
    }
}

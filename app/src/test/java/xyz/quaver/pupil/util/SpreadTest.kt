package xyz.quaver.pupil.util

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream

class SpreadTest {
    @get:Rule val cache = TemporaryFolder()

    @Test
    fun sampledPageFramesMatchTheCanvasWithoutRoundingGaps() {
        val layout = spreadLayout(listOf(IntSize(2001, 3501), IntSize(3301, 4001)))
        assertEquals(2, layout.sample)
        assertEquals(IntRect(0, 125, 1000, 1875), layout.pages[0])
        assertEquals(IntRect(1000, 0, 2650, 2000), layout.pages[1])
        assertEquals(2650, layout.width)
        assertEquals(2000, layout.height)
    }

    @Test(expected = IOException::class)
    fun invalidImageBoundsAbortTheMerge() {
        spreadLayout(listOf(IntSize(600, 800), IntSize.Zero))
    }

    @Test
    fun singlePagesBypassTheMerger() {
        assertEquals(listOf("cover"), mergeOrOriginals(listOf("cover")) { throw AssertionError("unexpected merge") })
    }

    @Test
    fun failedMergesKeepBothPagesInDrawingOrder() {
        val rtl = listOf("second", "first")
        assertEquals(rtl, mergeOrOriginals(rtl) { throw IOException("decode failed") })
        assertEquals(rtl, mergeOrOriginals(rtl) { throw OutOfMemoryError() })
    }

    @Test(expected = CancellationException::class)
    fun cancellationStopsTheLoad() {
        mergeOrOriginals(listOf(1, 2)) { throw CancellationException() }
    }

    @Test
    fun incompleteWritesLeaveNoCachedSpreadOrTemporaryFile() {
        val originals = listOf("first", "second")
        val file = cache.root.resolve("spread-0-1.webp")
        val failures = listOf<(OutputStream) -> Boolean>(
            { output ->
                output.write(123)
                false
            },
            { true },
            { throw IOException("disk full") },
        )
        for (encode in failures) {
            val images = mergeOrOriginals(originals) {
                writeSpread(file, encode)
                file.name
            }
            assertEquals(originals, images)
            assertTrue(cache.root.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun successfulMergePublishesOneCompleteImage() {
        val file = cache.root.resolve("spread-0-1.webp")
        val images = mergeOrOriginals(listOf("first", "second")) {
            writeSpread(file) { output ->
                output.write("encoded".toByteArray())
                assertFalse(file.exists())
                true
            }
            file.name
        }
        assertEquals(listOf(file.name), images)
        assertEquals("encoded", file.readText())
    }
}

package xyz.quaver.pupil.util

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

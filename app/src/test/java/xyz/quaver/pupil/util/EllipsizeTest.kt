package xyz.quaver.pupil.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EllipsizeTest {

    private val String.utf8Size get() = toByteArray(Charsets.UTF_8).size

    @Test
    fun `a string that fits comes back unchanged`() {
        assertEquals("[1234] Title", "[1234] Title".ellipsize(127))
    }

    @Test
    fun `a string exactly at the budget is not cut`() {
        val exact = "a".repeat(127)

        assertEquals(exact, exact.ellipsize(127))
    }

    @Test
    fun `a long string is cut to the budget with an ellipsis`() {
        val cut = "a".repeat(200).ellipsize(32)

        assertEquals("a".repeat(29) + "…", cut)
        assertEquals(32, cut.utf8Size)
    }

    @Test
    fun `characters outside the BMP survive`() {
        assertEquals("a😀b", "a😀b".ellipsize(127))
    }

    @Test
    fun `characters outside the BMP before the cut survive`() {
        val cut = ("😀".repeat(10) + "a".repeat(200)).ellipsize(127)

        assertTrue(cut.startsWith("😀".repeat(10) + "a"))
        assertTrue(cut.utf8Size <= 127)
    }

    @Test
    fun `a multibyte character is never split at the cut`() {
        val cut = "あ".repeat(100).ellipsize(127)

        assertEquals("あ".repeat(41) + "…", cut)
        assertTrue(cut.utf8Size <= 127)
    }
}

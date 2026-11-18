package xyz.quaver.pupil.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class UpdateCheckDueTest {

    private val now = 1_800_000_000_000L
    private val day = TimeUnit.DAYS.toMillis(1)

    @Test
    fun `checks when it has never checked`() {
        assertTrue(isUpdateCheckDue(lastCheck = 0L, now = now))
        assertTrue(isUpdateCheckDue(lastCheck = -1L, now = now))
    }

    @Test
    fun `waits three days after a check`() {
        assertFalse(isUpdateCheckDue(lastCheck = now, now = now))
        assertFalse(isUpdateCheckDue(lastCheck = now - 2 * day, now = now))
        assertFalse(isUpdateCheckDue(lastCheck = now - 3 * day + 1, now = now))
    }

    @Test
    fun `checks again once three days have passed`() {
        assertTrue(isUpdateCheckDue(lastCheck = now - 3 * day, now = now))
        assertTrue(isUpdateCheckDue(lastCheck = now - 30 * day, now = now))
    }

    @Test
    fun `checks when the last check is in the future`() {
        assertTrue(isUpdateCheckDue(lastCheck = now + day, now = now))
    }
}

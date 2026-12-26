package xyz.quaver.pupil.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class UpdateCheckDueTest {

    private val now = 1_800_000_000_000L
    private val day = TimeUnit.DAYS.toMillis(1)

    private fun due(lastCheck: Long = 0L, ignoredAt: Long = 0L) =
        isUpdateCheckDue(lastCheck = lastCheck, ignoredAt = ignoredAt, now = now)

    @Test
    fun `checks when it has never checked`() {
        assertTrue(due(lastCheck = 0L))
        assertTrue(due(lastCheck = -1L, ignoredAt = -1L))
    }

    @Test
    fun `waits three days after a check`() {
        assertFalse(due(lastCheck = now))
        assertFalse(due(lastCheck = now - 2 * day))
        assertFalse(due(lastCheck = now - 3 * day + 1))
    }

    @Test
    fun `checks again once three days have passed`() {
        assertTrue(due(lastCheck = now - 3 * day))
        assertTrue(due(lastCheck = now - 30 * day))
    }

    @Test
    fun failedChecksRetryAfterFifteenMinutes() {
        val retry = TimeUnit.MINUTES.toMillis(15)
        assertFalse(isUpdateCheckDue(0L, 0L, now, now - retry + 1))
        assertTrue(isUpdateCheckDue(0L, 0L, now, now - retry))
        assertFalse(isUpdateCheckDue(now - day, 0L, now, now - retry))
    }

    @Test
    fun `waits a week after an update is ignored`() {
        assertFalse(due(lastCheck = now - 3 * day, ignoredAt = now - 3 * day))
        assertFalse(due(lastCheck = now - 7 * day, ignoredAt = now - 7 * day + 1))
    }

    @Test
    fun `checks again a week after an update is ignored`() {
        assertTrue(due(lastCheck = now - 7 * day, ignoredAt = now - 7 * day))
    }

    @Test
    fun `checks when a timestamp is in the future`() {
        assertTrue(due(lastCheck = now + day))
        assertTrue(due(lastCheck = now - 3 * day, ignoredAt = now + day))
    }
}

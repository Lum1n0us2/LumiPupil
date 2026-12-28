package xyz.quaver.pupil.services

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import xyz.quaver.pupil.hitomi.HitomiHttpException

@OptIn(ExperimentalCoroutinesApi::class)
class ImageRetryTest {
    private val page = byteArrayOf(1, 2, 3)

    private suspend fun exhaustPage(retry: ImageRetry) {
        var calls = 0
        val failure = runCatching {
            retry.fetch {
                check(++calls <= 5)
                throw HitomiHttpException(503)
            }
        }.exceptionOrNull()
        assertEquals(503, (failure as? HitomiHttpException)?.status)
        assertEquals(5, calls)
    }

    @Test fun repeatedSocketStallsLeaveTheRestOfTheQueueRunnable() = runTest {
        val retry = ImageRetry()
        var attempts = 0
        repeat(2) { page ->
            val error = runCatching { retry.fetch {
                attempts++
                throw IOException("response body", SocketTimeoutException())
            } }.exceptionOrNull()
            assertTrue(error?.cause is SocketTimeoutException)
            assertEquals(2 * (page + 1), attempts)
            assertEquals(page == 1, retry.unavailable)
        }
        var first = true
        assertArrayEquals(page, ImageRetry().fetch {
            if (first) {
                first = false
                throw SocketTimeoutException()
            }
            page
        })
    }

    @Test fun transient503CanRecoverOnTheLastAttempt() = runTest {
        val times = mutableListOf<Long>()
        val retry = ImageRetry()
        val image = retry.fetch {
            times += testScheduler.currentTime
            if (times.size < 5) throw HitomiHttpException(503)
            page
        }
        assertArrayEquals(page, image)
        assertEquals(listOf(0L, 200L, 600L, 1400L, 3000L), times)
        assertFalse(retry.unavailable)
    }

    @Test fun twoStalledGalleriesReleaseBothSaveSlotsForLaterWork() = runTest {
        val slots = Semaphore(2)
        val started = mutableListOf<Long>()
        (1..3).map { id ->
            launch {
                slots.withPermit {
                    started += testScheduler.currentTime
                    val retry = ImageRetry()
                    if (id == 3) {
                        assertArrayEquals(page, retry.fetch { page })
                    } else {
                        exhaustPage(retry)
                        assertFalse(retry.unavailable)
                        exhaustPage(retry)
                        assertTrue(retry.unavailable)
                    }
                }
            }
        }.joinAll()
        assertEquals(listOf(0L, 0L, 6000L), started)
        assertEquals(2, slots.availablePermits)
    }

    @Test fun isolatedFailuresDoNotStopHealthyPagesAndResumeStartsFresh() = runTest {
        val retry = ImageRetry()
        exhaustPage(retry)
        assertArrayEquals(page, retry.fetch { page })
        exhaustPage(retry)
        assertFalse(retry.unavailable)
        exhaustPage(retry)
        assertTrue(retry.unavailable)
        val resumed = ImageRetry()
        assertFalse(resumed.unavailable)
        assertArrayEquals(page, resumed.fetch { page })
    }

    @Test fun mixedIoAnd503FailuresShareTheExistingRetryLimit() = runTest {
        var calls = 0
        val failure = runCatching {
            ImageRetry().fetch {
                check(++calls <= 11)
                if (calls % 3 == 0) throw HitomiHttpException(503)
                throw IOException("Network down")
            }
        }.exceptionOrNull()
        assertEquals("Network down", failure?.message)
        assertEquals(11, calls)
    }

    @Test fun pauseDuringBackoffMakesNoFurtherRequests() = runTest {
        val retry = ImageRetry()
        var calls = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            retry.fetch {
                calls++
                throw HitomiHttpException(503)
            }
        }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(1, calls)
        assertFalse(retry.unavailable)
    }
}

package xyz.quaver.pupil.services

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import xyz.quaver.pupil.hitomi.HitomiHttpException

private const val MAX_RETRIES = 10
private const val SERVICE_UNAVAILABLE = 503
private const val MAX_BUSY_RETRIES = 4
private const val FIRST_DELAY_MS = 200L

/** One gallery attempt, shared by its workers. A resume starts with a fresh budget. */
internal class ImageRetry {
    private val exhaustedPages = AtomicInteger()

    @Volatile
    var unavailable = false
        private set

    suspend fun fetch(request: suspend () -> ByteArray): ByteArray {
        var retries = 0
        var busyRetries = 0
        var timeouts = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return request().also { exhaustedPages.set(0) }
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                val busy = failure is HitomiHttpException && failure.status == SERVICE_UNAVAILABLE
                val stalled = generateSequence<Throwable>(failure) { it.cause }.take(6)
                    .any { it is InterruptedIOException }
                if (retries >= MAX_RETRIES || (busy && busyRetries >= MAX_BUSY_RETRIES) ||
                    (stalled && ++timeouts >= 2)) {
                    // One unavailable page may be isolated. Two in a row should
                    // not tie up a bulk save slot for the rest of a long gallery.
                    if (!busy && !stalled) exhaustedPages.set(0)
                    else if (exhaustedPages.incrementAndGet() >= 2) unavailable = true
                    throw failure
                }
                retries++
                if (busy) {
                    delay(FIRST_DELAY_MS shl busyRetries)
                    busyRetries++
                }
            }
        }
    }
}

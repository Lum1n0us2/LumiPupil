package xyz.quaver.pupil.util

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import xyz.quaver.pupil.R

// One trip through the reader can save history, progress and the list position.
private var nextNotice = 0L

internal fun Context.reportStorageFailure(error: Exception) {
    Crashlytics.recordException(error)
    val app = applicationContext
    ContextCompat.getMainExecutor(app).execute {
        val now = SystemClock.elapsedRealtime()
        if (now >= nextNotice) {
            nextNotice = now + 5_000L
            Toast.makeText(app, R.string.local_storage_error, Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * A single writer for one private DataStore. Menus need immediate feedback,
 * but a failed edit must not leak into a later save or undo a newer edit.
 * Always transform the last disk value, then reconcile the UI when idle.
 */
internal class StoreWrites<T : Any>(
    private val store: DataStore<T>,
    private val scope: CoroutineScope,
    initial: T,
    private val onFailure: (Exception) -> Unit,
    private val publish: (T) -> Unit,
) {
    private val writes = Mutex()
    private var confirmed = initial
    private var preview = initial
    private var pending = 0

    fun load(blocking: Boolean = true) {
        if (blocking) runBlocking { loadFirst() }
        else scope.launch(start = CoroutineStart.UNDISPATCHED) { loadFirst() }
    }

    private suspend fun loadFirst() = handleStorageFailure { snapshot() }

    @Synchronized
    fun update(transform: (T) -> T) {
        preview = transform(preview)
        pending++
        publish(preview)
        // Enter the mutex queue in call order even on a multi-threaded scope.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writes.withLock {
                try {
                    handleStorageFailure { confirmed = store.updateData(transform) }
                } finally {
                    synchronized(this@StoreWrites) {
                        pending--
                        reconcile()
                    }
                }
            }
        }
    }

    suspend fun commit(transform: (T) -> T, onSaved: (T) -> Unit) = writes.withLock {
        confirmed = handleStorageFailure { store.updateData(transform) } ?: return@withLock
        reconcile()
        onSaved(confirmed)
    }

    private suspend fun <R> handleStorageFailure(block: suspend () -> R): R? = try {
        block()
    } catch (error: Exception) {
        if (error !is IOException && error !is SecurityException) throw error
        onFailure(error)
        null
    }

    // Backups must observe completed writes and propagate errors to the
    // caller, which can then abort the backup or roll back a partial restore.
    suspend fun snapshot(): T = writes.withLock {
        confirmed = store.data.first()
        reconcile()
        confirmed
    }

    suspend fun restore(value: T) = writes.withLock {
        confirmed = store.updateData { value }
        reconcile()
    }

    @Synchronized
    private fun reconcile() {
        if (pending != 0) return
        preview = confirmed
        publish(confirmed)
    }
}

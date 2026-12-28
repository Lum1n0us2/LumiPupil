package xyz.quaver.pupil.util.downloader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class TransferStatus { ACTIVE, PAUSED, FAILED }
internal enum class QueueMove { UP, DOWN, FIRST }
internal const val SAVE_SLOTS = 2

@Serializable
internal data class PendingDownload(
    val status: TransferStatus,
    val completed: Int = 0,
    val total: Int = 0,
    val reason: DownloadFailure? = null,
    val verifying: Boolean = false,
    @Transient val running: Boolean = false,
    // A ZIP has no directory entry until packing. Keep its name with this
    // destination's task in case the external download index becomes unreadable.
    val reservedArchive: String? = null,
    val failureId: String? = null,
    val replacesVerification: Boolean = false,
) {
    val waiting get() = status == TransferStatus.ACTIVE && !running

    // Sort stably. The order within a group is the order chosen by the user.
    val group get() = when (status) {
        TransferStatus.ACTIVE -> if (running) 0 else 1
        TransferStatus.PAUSED -> 2
        TransferStatus.FAILED -> 3
    }

    fun paused(state: DownloadState?): PendingDownload? {
        if (status != TransferStatus.ACTIVE) return null
        // No worker has published results for a waiting item yet.
        if (waiting) return copy(status = TransferStatus.PAUSED)
        // The last page may have arrived between a tap and the service command.
        if (state is DownloadState.Complete || state is DownloadState.Failed || state is DownloadState.NotFound)
            return null
        val pages = state as? DownloadState.Downloading
        val packed = (state as? DownloadState.Packing)?.total
        return copy(status = TransferStatus.PAUSED, running = false,
            completed = pages?.completed ?: packed ?: completed, total = pages?.total ?: packed ?: total)
    }
}

// A reservation may be the empty folder of an interrupted save. Its presence
// alone does not make the gallery a completed download that can be checked.
internal fun PendingDownload?.canStartVerification(saved: Boolean) =
    saved && (this == null || (status == TransferStatus.FAILED && verifying))

internal enum class TransferRequest {
    READ, SAVE, VERIFY, RESUME;

    fun verifies(task: PendingDownload?): Boolean = when (this) {
        READ -> false
        VERIFY -> true
        // The card's Resume button uses the same permission flow as Download again.
        SAVE -> task?.verifying == true && task.status == TransferStatus.PAUSED
        // Retrying an unreadable manifest needs a normal save. A transient
        // failure or a pause should continue the original selective check.
        RESUME -> task?.verifying == true &&
            (task.status == TransferStatus.PAUSED || task.reason != DownloadFailure.INTEGRITY)
    }
}

/**
 * Only explicit saves belong here. A screen can leave before the download has
 * a folder, so the download index alone cannot tell us which failures to retry.
 * Progress is written at transitions, never for every byte or page. On restart
 * the files are authoritative and interrupted work waits for an explicit resume.
 */
internal class DownloadQueue(
    serialized: String,
    val failureHistory: DownloadFailureHistory = DownloadFailureHistory(),
    private val persist: (String) -> Unit,
) {
    var items by mutableStateOf(
        runCatching { Json.decodeFromString<Map<Int, PendingDownload>>(serialized) }
            .getOrDefault(emptyMap())
            .filterKeys { it > 0 }
            .mapValues { (_, task) ->
                if (task.status == TransferStatus.ACTIVE) task.copy(status = TransferStatus.PAUSED) else task
            }.entries.sortedBy { it.value.group }.associate { it.toPair() },
        // A map compares equal after reordering. Compose must still show the new order.
        referentialEqualityPolicy(),
    )
        private set

    // Grant slots in command order, even if a later coroutine starts first.
    // Awaiting a slot never starts network, storage or image workers.
    private val admitted = MutableStateFlow(emptySet<Int>())

    suspend fun awaitSlot(id: Int) {
        admitted.first { id in it }
    }

    private fun publish(tasks: Map<Int, PendingDownload>) {
        val running = tasks.filterValues { it.running }.keys.toMutableSet()
        val ordered = tasks.entries.sortedBy { it.value.group }.associate { (id, task) ->
            if (task.waiting && running.size < SAVE_SLOTS) {
                running.add(id)
                id to task.copy(running = true)
            } else id to task
        }
        items = ordered
        admitted.value = running
        persist(Json.encodeToString(ordered))
    }

    @Synchronized
    fun move(id: Int, expected: PendingDownload, move: QueueMove) {
        if (items[id] !== expected || !(expected.waiting || expected.status == TransferStatus.PAUSED)) return
        val order = items.keys.toMutableList()
        val from = order.indexOf(id)
        val to = when (move) {
            QueueMove.UP -> from - 1
            QueueMove.DOWN -> from + 1
            QueueMove.FIRST -> order.indexOfFirst { items.getValue(it).group == expected.group }
        }
        if (to == from || to !in order.indices || items.getValue(order[to]).group != expected.group) return
        order.removeAt(from)
        order.add(to, id)
        publish(order.associateWith(items::getValue))
    }

    @Synchronized
    fun restorePaused(id: Int, task: PendingDownload) {
        if (id > 0 && id !in items)
            update(id, task.copy(status = TransferStatus.PAUSED, running = false, reason = null))
    }

    @Synchronized
    fun rememberArchive(id: Int, name: String) {
        val task = items[id] ?: return
        if (!task.verifying) update(id, task.copy(reservedArchive = name))
    }

    fun ids(status: TransferStatus) = items.filterValues { it.status == status }.keys

    private fun update(id: Int, task: PendingDownload?) {
        if (items[id] == task) return
        publish(if (task == null) items - id else items + (id to task))
    }

    @Synchronized
    fun start(id: Int, verifying: Boolean = false, reader: Boolean = false, first: Boolean = false) {
        if (items[id]?.status == TransferStatus.ACTIVE) return
        if (verifying && items.values.none { it.verifying && it.status == TransferStatus.ACTIVE })
            lastChecks = emptyMap()
        val previous = items[id]
        val old = previous?.takeIf { it.verifying == verifying }
        // Retrying an unreadable manifest starts a fresh save instead of checking it again.
        val replacesVerification = !verifying && (previous?.replacesVerification == true ||
            (previous?.verifying == true && previous.reason == DownloadFailure.INTEGRITY))
        val task = PendingDownload(TransferStatus.ACTIVE, old?.completed ?: 0, old?.total ?: 0,
            verifying = verifying, running = reader, reservedArchive = old?.reservedArchive,
            replacesVerification = replacesVerification)
        if (first) publish(mapOf(id to task) + (items - id)) else update(id, task)
    }

    var lastChecks by mutableStateOf(emptyMap<Int, Int>())
        private set

    @Synchronized
    fun checked(id: Int, repaired: Int) {
        lastChecks = lastChecks + (id to repaired)
    }

    @Synchronized
    fun dismissChecks() { lastChecks = emptyMap() }

    @Synchronized
    fun pause(id: Int, state: DownloadState?): Boolean {
        val task = items[id]?.paused(state) ?: return false
        update(id, task)
        return true
    }

    @Synchronized
    fun pauseAll(exclude: Set<Int> = emptySet(), state: (Int) -> DownloadState?): List<Int> {
        // One transition, so stopping the first worker cannot start a waiting one.
        val paused = mutableListOf<Int>()
        val next = items.mapValues { (id, task) ->
            if (id in exclude) task else task.paused(state(id))?.also { paused.add(id) } ?: task
        }
        if (paused.isNotEmpty()) publish(next)
        return paused
    }

    fun retryableFailure(id: Int): DownloadFailureRecord? {
        val task = items[id]?.takeIf { it.status == TransferStatus.FAILED } ?: return null
        val latest = failureHistory.entries.firstOrNull { it.galleryId == id } ?: return null
        return latest.takeIf {
            !it.resolved && it.verifying == task.verifying && it.attemptId == task.failureId &&
                it.reason == task.reason && it.completed == task.completed && it.total == task.total
        }
    }

    @Synchronized
    fun finish(id: Int, state: DownloadState?) {
        val task = items[id]?.takeIf { it.status == TransferStatus.ACTIVE } ?: return
        when (state) {
            is DownloadState.Failed -> {
                val failureId = UUID.randomUUID().toString()
                update(id, task.copy(
                    status = TransferStatus.FAILED, running = false,
                    completed = state.completed, total = state.total, reason = state.reason, failureId = failureId,
                ))
                failureHistory.record(id, state, task.verifying, failureId)
            }
            DownloadState.NotFound -> {
                update(id, null)
                failureHistory.record(id, DownloadState.Failed(DownloadFailure.SOURCE_MISSING, 0, 0), task.verifying)
            }
            is DownloadState.Complete -> {
                update(id, null)
                failureHistory.resolve(id, task.verifying, task.replacesVerification)
            }
            else -> pause(id, state)
        }
    }

    /**
     * 1.1.4 also queued an already-saved ZIP while it was being opened. Confirm
     * that the same stopped entry is still current after checking the archive
     * on disk. A resume or another pause requested in the meantime wins.
     */
    @Synchronized
    fun retireVerifiedArchive(id: Int, checked: PendingDownload): Boolean {
        if (checked.verifying || checked.status != TransferStatus.PAUSED || items[id] !== checked) return false
        remove(id)
        return true
    }

    @Synchronized
    fun remove(id: Int) = update(id, null)
}

/** Serializes a cancelled worker's last write with resume, unsave and cache eviction. */
internal object GalleryAccess {
    private class Entry(val lock: Mutex = Mutex(), var users: Int = 0)
    private val entries = mutableMapOf<Int, Entry>()

    private inline fun <T> use(id: Int, block: (Mutex) -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(id) { Entry() }.also { it.users++ } }
        try {
            return block(entry.lock)
        } finally {
            synchronized(entries) { if (--entry.users == 0) entries.remove(id) }
        }
    }

    suspend fun run(id: Int, block: suspend () -> Unit) =
        use(id) { lock -> lock.withLock { block() } }

    fun tryRun(id: Int, block: () -> Boolean): Boolean = use(id) { lock ->
        if (!lock.tryLock()) return@use false
        try { block() } finally { lock.unlock() }
    }
}

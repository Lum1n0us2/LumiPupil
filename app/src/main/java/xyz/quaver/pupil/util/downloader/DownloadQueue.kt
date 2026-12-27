package xyz.quaver.pupil.util.downloader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class TransferStatus { ACTIVE, PAUSED, FAILED }

@Serializable
internal data class PendingDownload(
    val status: TransferStatus,
    val completed: Int = 0,
    val total: Int = 0,
    val reason: DownloadFailure? = null,
    val verifying: Boolean = false,
)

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
internal class DownloadQueue(serialized: String, private val persist: (String) -> Unit) {
    var items by mutableStateOf(
        runCatching { Json.decodeFromString<Map<Int, PendingDownload>>(serialized) }
            .getOrDefault(emptyMap())
            .filterKeys { it > 0 }
            .mapValues { (_, task) ->
                if (task.status == TransferStatus.ACTIVE) task.copy(status = TransferStatus.PAUSED) else task
            }
    )
        private set

    fun ids(status: TransferStatus) = items.filterValues { it.status == status }.keys

    private fun update(id: Int, task: PendingDownload?) {
        if (items[id] == task) return
        items = if (task == null) items - id else items + (id to task)
        persist(Json.encodeToString(items))
    }

    @Synchronized
    fun start(id: Int, verifying: Boolean = false) {
        if (verifying && items.values.none { it.verifying && it.status == TransferStatus.ACTIVE })
            lastChecks = emptyMap()
        update(id, PendingDownload(TransferStatus.ACTIVE, verifying = verifying))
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
        if (items[id]?.status != TransferStatus.ACTIVE) return false
        // The last page may have arrived between a tap and the service command.
        if (state is DownloadState.Complete || state is DownloadState.Failed || state is DownloadState.NotFound)
            return false
        val pages = state as? DownloadState.Downloading
        val total = pages?.total ?: (state as? DownloadState.Packing)?.total ?: 0
        update(id, PendingDownload(TransferStatus.PAUSED, pages?.completed ?: total, total,
            verifying = items[id]?.verifying == true))
        return true
    }

    @Synchronized
    fun finish(id: Int, state: DownloadState?) {
        if (items[id]?.status != TransferStatus.ACTIVE) return
        when (state) {
            is DownloadState.Failed -> update(id, PendingDownload(
                TransferStatus.FAILED, state.completed, state.total, state.reason, items[id]?.verifying == true
            ))
            is DownloadState.Complete, DownloadState.NotFound -> update(id, null)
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

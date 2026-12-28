package xyz.quaver.pupil.util.downloader

import androidx.compose.runtime.mutableStateOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val FAILURE_HISTORY_LIMIT = 100

/** One terminal attempt. Page numbers are one-based, as shown in the reader. */
@Serializable
internal data class DownloadFailureRecord(
    val galleryId: Int,
    val title: String?,
    val reason: DownloadFailure,
    val failedPages: List<Int>,
    val attemptedAt: Long,
    val verifying: Boolean,
    val completed: Int,
    val total: Int,
    // Null on older records. An empty map means every attempted page had the same cause.
    val otherPageReasons: Map<Int, DownloadFailure>? = null,
    val attemptId: String? = null,
    val resolved: Boolean = false,
) {
    // Older queues did not store attempt IDs. Only their latest matching row is eligible.
    val retryKey get() = attemptId ?: "legacy-$attemptedAt-$verifying"

    fun pagesByReason(): Map<DownloadFailure, List<Int>> {
        if (failedPages.isEmpty() || otherPageReasons == null) return mapOf(reason to failedPages)
        return failedPages.groupBy { otherPageReasons[it] ?: reason }.toSortedMap()
    }
}

/** Scoped to the queue's original folder, independent of its resumable tasks. */
internal class DownloadFailureHistory(
    private val load: () -> String? = { null },
    private val titleOf: (Int) -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    private val persist: (String) -> Unit = {},
    private val erase: () -> Boolean = { true },
) {
    // Checking other folders for reservations should never load their logs.
    private val records by lazy {
        val stored = try {
            load()?.let { Json.decodeFromString<List<DownloadFailureRecord>>(it) }
        } catch (_: Exception) {
            null
        }
        mutableStateOf(stored.orEmpty().take(FAILURE_HISTORY_LIMIT))
    }
    val entries: List<DownloadFailureRecord> get() = records.value

    @Synchronized
    fun record(galleryId: Int, state: DownloadState.Failed, verifying: Boolean, attemptId: String? = null) {
        if (galleryId <= 0) return
        val title = titleOf(galleryId)?.trim()?.takeIf { it.isNotEmpty() }?.take(256)
        val entry = DownloadFailureRecord(
            galleryId, title, state.reason, state.failedPages.toList(), now(), verifying,
            state.completed, state.total,
            state.otherPageReasons.takeIf { state.failedPages.isNotEmpty() }?.toMap(), attemptId,
        )
        save(listOf(entry) + entries.take(FAILURE_HISTORY_LIMIT - 1))
    }

    @Synchronized
    fun resolve(galleryId: Int, verifying: Boolean, replacedVerification: Boolean) {
        fun matches(row: DownloadFailureRecord) = row.galleryId == galleryId && !row.resolved &&
            (row.verifying == verifying || (replacedVerification && row.reason == DownloadFailure.INTEGRITY))
        if (entries.any(::matches)) save(entries.map { if (matches(it)) it.copy(resolved = true) else it })
    }

    private fun save(updated: List<DownloadFailureRecord>) {
        records.value = updated
        try {
            persist(Json.encodeToString(entries))
        } catch (_: Exception) {
            // A full device can also prevent writing the log. Keep this session's
            // results available and let the next write persist the whole list.
        }
    }

    /** Clear on the IO dispatcher. Keep the list visible for retry if deletion fails. */
    @Synchronized
    fun clear(): Boolean {
        val removed = try {
            erase()
        } catch (_: Exception) {
            false
        }
        if (removed) records.value = emptyList()
        return removed
    }
}

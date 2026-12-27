package xyz.quaver.pupil.util

import androidx.collection.MutableIntSet
import xyz.quaver.pupil.R

internal enum class ReadingFilter(val label: Int) {
    ALL(R.string.read_filter_all),
    UNREAD(R.string.read_unread),
    READING(R.string.read_in_progress),
    FINISHED(R.string.read_finished);

    fun matches(progress: ReadProgress?): Boolean = when (this) {
        ALL -> true
        UNREAD -> progress == null
        READING -> progress != null && !progress.finished
        FINISHED -> progress?.finished == true
    }

    fun membershipChanged(before: Map<Int, ReadProgress>, after: Map<Int, ReadProgress>): Boolean {
        if (this == ALL || before === after) return false
        return before.any { (id, p) -> matches(p) != matches(after[id]) } ||
            after.any { (id, p) -> id !in before && matches(p) != matches(null) }
    }
}

// A search result can include millions of IDs. Keep the original ordering and
// avoid boxing the entire result, including when almost all works are unread.
internal fun IntArray.filterReading(filter: ReadingFilter, progress: Map<Int, ReadProgress>): IntArray {
    if (filter == ReadingFilter.ALL || isEmpty()) return this
    val unread = filter == ReadingFilter.UNREAD
    val keys = MutableIntSet(progress.size)
    progress.forEach { (id, p) -> if (unread || filter.matches(p)) keys.add(id) }
    if (keys.isEmpty()) return if (unread) this else intArrayOf()
    val count = count { keys.contains(it) != unread }
    if (count == size) return this
    val result = IntArray(count)
    var next = 0
    for (id in this) if (keys.contains(id) != unread) result[next++] = id
    return result
}

// A manual mark carries no invented page number and never moves Home's
// continue-reading shortcut. Removing it reveals the last real checkpoint.
internal fun Map<Int, ReadProgress>.markFinished(ids: Set<Int>, finished: Boolean): Map<Int, ReadProgress> =
    toMutableMap().apply {
        for (id in ids) {
            if (id <= 0) continue
            val p = this[id]
            when {
                finished && p?.finished != true -> this[id] = (p ?: ReadProgress(0, 0)).copy(manuallyFinished = true)
                !finished && p?.manuallyFinished == true ->
                    if (p.pageCount > 0) this[id] = p.copy(manuallyFinished = false) else remove(id)
            }
        }
    }

package xyz.quaver.pupil.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import xyz.quaver.pupil.favoriteTags
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.listStyle
import xyz.quaver.pupil.nightMode
import xyz.quaver.pupil.readLater
import xyz.quaver.pupil.readProgress
import xyz.quaver.pupil.settings

private fun defaultFilters() = Json.decodeFromString<List<String>>(DefaultQuery.signature)

// A scheduled backup must never capture half of a multi-store restore.
private val backupAccess = Mutex()

internal suspend fun currentBackup() = backupAccess.withLock {
    FullBackup.create(
        favorites.items, favoriteTags.items, histories.items, readProgress.snapshot(),
        readLater.items, settings.value, nightMode.mode, listStyle.style, defaultFilters(),
    )
}

// History is oldest first. Imported items keep their order and the last entry
// remains the one offered on Home. Local-only items always survive a restore.
internal fun <T> mergeBackupItems(current: List<T>, saved: List<T>): List<T> {
    val imported = saved.toSet()
    return current - imported + imported
}

internal fun mergeBackupProgress(
    current: Map<Int, ReadProgress>,
    saved: Map<Int, ReadProgress>,
): Map<Int, ReadProgress> = current + saved.mapValues { (id, position) ->
    val local = current[id]
    // An older, shorter edition must not make a longer work look finished or
    // move its resume point. Still keep any additional pages read there.
    if (local != null && local.pageCount > position.pageCount) {
        local.copy(page = maxOf(local.page, position.page))
    } else {
        local.advancedTo(position.page, position.pageCount, position.lastPage, position.verticalOffset)
    }
}

// The app has separate DataStores. Await each commit before announcing success
// and roll back earlier writes if another store fails (e.g. low storage).
internal class BackupWrites {
    private val undo = mutableListOf<suspend () -> Unit>()

    suspend fun <T> replace(old: T, new: T, write: suspend (T) -> Unit) {
        if (old == new) return
        undo.add { write(old) }
        write(new)
    }

    suspend fun commit(block: suspend BackupWrites.() -> Unit) {
        try {
            block()
        } catch (failure: Exception) {
            for (step in undo.asReversed()) {
                try {
                    step()
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            throw failure
        }
    }
}

internal suspend fun restoreBackup(backup: BackupPreview) = withContext(Dispatchers.IO + NonCancellable) {
    backupAccess.withLock { applyBackup(backup) }
}

private suspend fun applyBackup(backup: BackupPreview) {
    val data = backup.full
    val mergedSettings = data?.let { settings.value.withBackupSettings(it.settings) }
    BackupWrites().commit {
        replace(favorites.items, mergeBackupItems(favorites.items, backup.entries.galleries), favorites::restore)
        replace(favoriteTags.items, mergeBackupItems(favoriteTags.items, backup.entries.tags), favoriteTags::restore)
        if (data != null) {
            val progress = readProgress.snapshot()
            replace(progress, mergeBackupProgress(progress, data.progress), readProgress::restore)
            replace(histories.items, mergeBackupItems(histories.items, data.history), histories::restore)
            replace(readLater.items, mergeBackupItems(readLater.items, data.readLater), readLater::restore)
            replace(settings.value, requireNotNull(mergedSettings), settings::restore)
            replace(listStyle.style, data.listStyle, listStyle::restore)
            replace(nightMode.mode, data.nightMode, nightMode::restore)
            replace(defaultFilters(), data.defaultQuery) { DefaultQuery.restore(it) }
        }
    }
}

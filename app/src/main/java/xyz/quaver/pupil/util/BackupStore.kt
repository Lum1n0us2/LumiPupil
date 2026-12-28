package xyz.quaver.pupil.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
        favorites.snapshot(), favoriteTags.snapshot(), histories.snapshot(), readProgress.snapshot(),
        readLater.snapshot(), settings.snapshot(), nightMode.mode, listStyle.style, defaultFilters(),
        FavoriteFolders.snapshot(), readerOverrides.snapshot(), defaultWebtoonSeconds,
    )
}

// History is oldest first. Imported items keep their order and the last entry
// remains the one offered on Home. Local-only items always survive a restore.
internal fun <T> mergeBackupItems(current: List<T>, saved: List<T>): List<T> {
    val imported = saved.toSet()
    return current - imported + imported
}

internal fun mergeBackupHistory(current: List<Int>, picked: List<Int>, keepHistoryOrder: Boolean): List<Int> {
    if (picked.isEmpty()) return current
    // History is stored oldest first. Put missing works before local history
    // when the user wants the current order and Home shortcut to take priority.
    return if (keepHistoryOrder) mergeBackupItems(picked, current) else mergeBackupItems(current, picked)
}

internal fun mergeBackupProgress(
    current: Map<Int, ReadProgress>,
    saved: Map<Int, ReadProgress>,
): Map<Int, ReadProgress> = current + saved.mapValues { (id, position) ->
    mergeReadingPosition(current[id], position)
}

internal fun mergeReadingPosition(local: ReadProgress?, position: ReadProgress): ReadProgress {
    if (local == null) return position
    // Manual completion has no page when applied to an unopened gallery. Merge
    // that flag independently, leaving the actual resume point in the longer edition.
    val progress = if (local.pageCount > position.pageCount) {
        local.copy(page = maxOf(local.page, position.page))
    } else {
        local.advancedTo(position.page, position.pageCount, position.lastPage, position.verticalOffset)
    }
    return progress.copy(manuallyFinished = local.manuallyFinished || position.manuallyFinished)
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

    suspend fun <T : Any> merge(store: SetStore<T>, items: List<T>) {
        if (items.isEmpty()) return
        val current = store.snapshot()
        replace(current, mergeBackupItems(current, items), store::restore)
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

internal suspend fun restoreBackup(
    backup: BackupPreview,
    selected: BackupSelection = BackupSelection(),
) = withContext(Dispatchers.IO + NonCancellable) {
    backupAccess.withLock { applyBackup(backup, selected) }
}

private suspend fun applyBackup(backup: BackupPreview, selected: BackupSelection) {
    val data = backup.full
    BackupWrites().commit {
        merge(favorites, selected[BackupPart.FAVORITES].filter(backup.entries.galleries))
        merge(favoriteTags, selected[BackupPart.TAGS].filter(backup.entries.tags))
        if (data == null) return@commit

        val folders = selected[BackupPart.FOLDERS].filter(data.favoriteFolders)
        if (folders.isNotEmpty()) {
            val local = FavoriteFolders.snapshot()
            val imported = folders.onlyFavorites(favorites.snapshot())
            replace(local, mergeFavoriteFolders(local, imported), FavoriteFolders::restore)
        }
        val savedProgress = selected[BackupPart.PROGRESS].filter(data.progress)
        if (savedProgress.isNotEmpty()) {
            val progress = readProgress.snapshot()
            replace(progress, mergeBackupProgress(progress, savedProgress), readProgress::restore)
        }
        val pickedHistory = selected[BackupPart.HISTORY].filter(data.history)
        if (pickedHistory.isNotEmpty()) {
            val local = histories.snapshot()
            replace(local, mergeBackupHistory(local, pickedHistory, selected.keepHistoryOrder), histories::restore)
        }
        merge(readLater, selected[BackupPart.LATER].filter(data.readLater))

        val overrides = selected[BackupPart.READERS].filter(data.readerOverrides)
        if (overrides.isNotEmpty()) {
            val local = readerOverrides.snapshot()
            replace(local, local + overrides, readerOverrides::restore)
        }

        // Merge against live values, so a change made after preview survives
        // if its checkbox is off. Device paths and credentials are never imported.
        val options = selected[BackupPart.SETTINGS].filter(data.optionKeys()).toSet()
        val incoming = data.settings.filterKeys { it in options }
        if (incoming.isNotEmpty()) {
            val local = settings.snapshot()
            val safe = local.withBackupSettings(JsonObject(local.portableSettings() + incoming))
            val next = if ("downloadFolderName" in options) safe
                else safe.copy(downloadFolderName = local.downloadFolderName)
            replace(local, next, settings::restore)
        }
        if ("listStyle" in options) replace(listStyle.style, data.listStyle, listStyle::restore)
        if ("nightMode" in options) replace(nightMode.mode, data.nightMode, nightMode::restore)
        if ("webtoonSeconds" in options) {
            replace(defaultWebtoonSeconds, requireNotNull(data.webtoonSeconds), ::restoreWebtoonSeconds)
        }
        if ("defaultQuery" in options) replace(defaultFilters(), data.defaultQuery) { DefaultQuery.restore(it) }
    }
}

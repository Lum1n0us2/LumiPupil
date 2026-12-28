package xyz.quaver.pupil.util

internal enum class BackupPart {
    FAVORITES, TAGS, FOLDERS, LATER, HISTORY, PROGRESS, READERS, SETTINGS,
}

// Keep a sparse set of exceptions, so selecting a whole library costs the same as one row.
// Indices refer only to the immutable, already parsed file displayed in this preview.
internal data class BackupPick(val all: Boolean = true, val exceptions: Set<Int> = emptySet()) {
    operator fun contains(index: Int) = all != (index in exceptions)
    fun count(total: Int) = if (all) total - exceptions.size else exceptions.size

    fun toggle(index: Int) = copy(
        exceptions = if (index in exceptions) exceptions - index else exceptions + index,
    )

    fun <T> filter(items: List<T>): List<T> = when {
        exceptions.isEmpty() -> if (all) items else emptyList()
        else -> items.filterIndexed { index, _ -> index in this }
    }

    fun <T> filter(items: Map<Int, T>): Map<Int, T> {
        if (exceptions.isEmpty()) return if (all) items else emptyMap()
        var index = 0
        return items.filterValues { index++ in this }
    }
}

internal data class BackupSelection(
    private val all: Boolean = true,
    private val picks: Map<BackupPart, BackupPick> = emptyMap(),
    val keepHistoryOrder: Boolean = false,
) {
    operator fun get(part: BackupPart): BackupPick = picks[part] ?: BackupPick(all)
    fun choose(part: BackupPart, pick: BackupPick) = copy(picks = picks + (part to pick))
}

internal data class BackupCount(
    val part: BackupPart,
    val current: Int,
    val incoming: Int,
    val added: Int,
    val changed: Int = 0,
)

internal data class ReadingPreview(
    val history: BackupCount,
    val progress: BackupCount,
    val before: ReadingPosition?,
    val after: ReadingPosition?,
    val moved: Set<Int>,
)

internal fun FullBackup.optionKeys() = buildList {
    addAll(settings.keys)
    addAll(listOf("nightMode", "listStyle", "defaultQuery"))
    if (webtoonSeconds != null) add("webtoonSeconds")
}

internal fun FullBackup.optionValue(key: String): Any = when (key) {
    "nightMode" -> nightMode
    "listStyle" -> listStyle
    "defaultQuery" -> defaultQuery
    "webtoonSeconds" -> webtoonSeconds ?: DEFAULT_WEBTOON_SECONDS
    else -> settings.getValue(key)
}

// Compute differences off the UI thread. The per-gallery detail rows are loaded lazily.
internal class BackupReview(val current: FullBackup, val source: BackupPreview) {
    private val full = source.full
    val progressIDs = full?.progress?.keys?.toList().orEmpty()
    val readerIDs = full?.readerOverrides?.keys?.toList().orEmpty()
    val options = full?.optionKeys().orEmpty()
    val optionOrder = options.indices.sortedBy { index ->
        val key = options[index]
        full != null && current.optionValue(key) == full.optionValue(key)
    }
    val favorites = current.favorites.toHashSet()
    val tags = current.favoriteTags.toHashSet()
    val later = current.readLater.toHashSet()
    val history = current.history.toHashSet()
    private val folders = current.favoriteFolders.associateBy { it.name.folderKey() }
    fun localFolder(item: FavoriteFolder) = folders[item.name.folderKey()]

    val reading = full?.let { previewReading(BackupSelection()) }

    fun previewReading(selected: BackupSelection): ReadingPreview {
        val data = requireNotNull(full)
        val picked = selected[BackupPart.HISTORY].filter(data.history)
        val order = mergeBackupHistory(current.history, picked, selected.keepHistoryOrder)
        // Count a selected work once if its position among existing works
        // changed. A newly added work shifting the other rows is not a move.
        val moved = mutableSetOf<Int>()
        if (!selected.keepHistoryOrder && picked.isNotEmpty()) {
            var index = 0
            for (id in order) {
                if (id in history && current.history[index++] != id) moved.add(id)
            }
            moved.retainAll(picked.toHashSet())
        }
        val saved = selected[BackupPart.PROGRESS].filter(data.progress)
        val progress = if (saved.isEmpty()) current.progress else mergeBackupProgress(current.progress, saved)
        return ReadingPreview(
            BackupCount(BackupPart.HISTORY, history.size, data.history.size,
                picked.count { it !in history }, moved.size),
            BackupCount(BackupPart.PROGRESS, current.progress.size, progressIDs.size,
                saved.keys.count { it !in current.progress },
                saved.keys.count { it in current.progress && progress[it] != current.progress[it] }),
            lastReadingPosition(current.history, current.progress),
            lastReadingPosition(order, progress),
            moved,
        )
    }

    val groups = buildList<BackupCount> {
        fun <T> list(part: BackupPart, local: Set<T>, incoming: List<T>) {
            add(BackupCount(part, local.size, incoming.size, incoming.count { it !in local }))
        }
        list(BackupPart.FAVORITES, favorites, source.entries.galleries)
        list(BackupPart.TAGS, tags, source.entries.tags)
        val data = full ?: return@buildList
        if (data.version >= 2) {
            add(BackupCount(
                BackupPart.FOLDERS, folders.size, data.favoriteFolders.size,
                data.favoriteFolders.count { localFolder(it) == null },
                data.favoriteFolders.count { item ->
                    localFolder(item)?.let { !it.galleries.containsAll(item.galleries) } == true
                },
            ))
        }
        list(BackupPart.LATER, later, data.readLater)
        val positions = requireNotNull(reading)
        add(positions.history)
        add(positions.progress)
        if (data.version >= 2) {
            add(BackupCount(
                BackupPart.READERS, current.readerOverrides.size, readerIDs.size,
                readerIDs.count { it !in current.readerOverrides },
                data.readerOverrides.count { (id, value) ->
                    id in current.readerOverrides && current.readerOverrides[id] != value
                },
            ))
        }
        add(BackupCount(
            BackupPart.SETTINGS, options.size, options.size, 0,
            options.count { current.optionValue(it) != data.optionValue(it) },
        ))
    }
}

package xyz.quaver.pupil.util

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import java.text.Normalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
internal data class FavoriteFolder(val name: String, val galleries: Set<Int> = emptySet())

internal fun String.folderKey() = Normalizer.normalize(trim(), Normalizer.Form.NFC).lowercase()

private fun String.validFolderName(): Boolean =
    isNotBlank() && codePointCount(0, length) <= 60 && none(Char::isISOControl)

internal fun List<FavoriteFolder>.canNameFolder(name: String, previous: String? = null): Boolean {
    val key = name.folderKey()
    return name.trim().validFolderName() && none { it.name != previous && it.name.folderKey() == key }
}

internal fun validateFavoriteFolders(items: List<FavoriteFolder>) {
    val keys = hashSetOf<String>()
    for ((name, galleries) in items) {
        require(name == name.trim() && name.validFolderName())
        require(keys.add(name.folderKey()) && galleries.all { it > 0 })
    }
}

internal fun mergeFavoriteFolders(
    current: List<FavoriteFolder>,
    incoming: List<FavoriteFolder>,
): List<FavoriteFolder> {
    validateFavoriteFolders(current)
    validateFavoriteFolders(incoming)
    val folders = current.associateByTo(linkedMapOf()) { it.name.folderKey() }
    for (folder in incoming) {
        val key = folder.name.folderKey()
        val local = folders[key]
        folders[key] = local?.copy(galleries = local.galleries + folder.galleries) ?: folder
    }
    return folders.values.toList()
}

// Membership survives toggling a star back on. Hidden entries must never inflate
// counts or enter an exported backup.
internal fun List<FavoriteFolder>.onlyFavorites(ids: Collection<Int>): List<FavoriteFolder> {
    val starred = ids.toHashSet()
    return map { it.copy(galleries = it.galleries.intersect(starred)) }
}

// null is all favorites and the empty string is the unfiled filter. A removed
// or unavailable folder returns to all favorites, preserving their order.
internal fun List<Int>.inFavoriteFolder(name: String?, folders: List<FavoriteFolder>): List<Int> {
    if (name == null) return this
    if (name.isEmpty()) {
        val filed = folders.flatMapTo(hashSetOf()) { it.galleries }
        return filterNot(filed::contains)
    }
    val folder = folders.firstOrNull { it.name == name } ?: return this
    return filter(folder.galleries::contains)
}

internal fun List<FavoriteFolder>.editMembership(
    ids: Set<Int>,
    changes: Map<String, Boolean>,
): List<FavoriteFolder> = map { folder ->
    when (changes[folder.name]) {
        true -> folder.copy(galleries = folder.galleries + ids)
        false -> folder.copy(galleries = folder.galleries - ids)
        null -> folder
    }
}

internal object FavoriteFolders {
    private var writes: StoreWrites<List<FavoriteFolder>>? = null
    var items: List<FavoriteFolder> by mutableStateOf(emptyList())
        private set

    @Synchronized
    fun init(context: Context) {
        if (writes != null) return
        val app = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = DataStoreFactory.create(
            serializer = JsonListSerializer(ListSerializer(FavoriteFolder.serializer())),
            corruptionHandler = ReplaceFileCorruptionHandler {
                Crashlytics.recordException(it)
                emptyList()
            },
            scope = scope,
            produceFile = { app.dataStoreFile("favorite_folders.json") },
        )
        writes = StoreWrites(store, scope, items, app::reportStorageFailure) { items = it }
        writes?.load()
    }

    suspend fun snapshot(): List<FavoriteFolder> = writes?.snapshot() ?: items

    suspend fun restore(value: List<FavoriteFolder>) {
        validateFavoriteFolders(value)
        checkNotNull(writes).restore(value)
    }

    fun saveName(name: String, previous: String?) {
        val clean = name.trim()
        checkNotNull(writes).update { current ->
            when {
                !current.canNameFolder(clean, previous) -> current
                previous == null -> current + FavoriteFolder(clean)
                else -> current.map { if (it.name == previous) it.copy(name = clean) else it }
            }
        }
    }

    fun delete(name: String) {
        checkNotNull(writes).update { current -> current.filterNot { it.name == name } }
    }

    fun assign(ids: Set<Int>, changes: Map<String, Boolean>) {
        if (ids.isEmpty() || changes.isEmpty()) return
        checkNotNull(writes).update { current -> current.editMembership(ids, changes) }
    }
}

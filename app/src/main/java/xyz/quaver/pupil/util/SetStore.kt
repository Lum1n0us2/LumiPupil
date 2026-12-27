/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2020  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.util

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Insertion-ordered set persisted through DataStore and mirrored into snapshot
 * state so Compose recomposes on every change.
 *
 * Writes are atomic and leave the caller's thread; reads never do, because the
 * reader wants an answer the moment it starts.
 * DataStore stays the source of truth -- every write goes to it and comes back
 * through [items].
 */
class SetStore<T : Any>(
    private val fileName: String,
    elementSerializer: KSerializer<T>,
    // Null for a set that never had a [SavedSet] file to import.
    private val legacyFileName: String? = null,
    // How to read that file when what it holds is not already [T]: 5.x kept the
    // search history as the query lines the reader typed, not as queries.
    private val readLegacy: ((String) -> List<T>)? = null,
    // Apply the same identity to the stored list and to later lookups and writes.
    private val normalize: ((T) -> T)? = null,
) {
    private val serializer = ListSerializer(elementSerializer)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var writes: StoreWrites<List<T>>

    var items: List<T> by mutableStateOf(emptyList())
        private set

    // A selection can remove a single item too. Observers cannot infer a
    // bulk action from the number of changed entries or the active screen.
    internal var removalBatch by mutableLongStateOf(0L)
        private set

    val size: Int get() = items.size

    fun init(context: Context) {
        val store = DataStoreFactory.create(
            serializer = JsonListSerializer(serializer),
            corruptionHandler = ReplaceFileCorruptionHandler {
                Crashlytics.recordException(it)
                emptyList()
            },
            migrations = buildList {
                legacyFileName?.let { name ->
                    add(SavedSetMigration(
                        File(ContextCompat.getDataDir(context), name),
                        readLegacy ?: { text -> Json.decodeFromString(serializer, text) },
                    ))
                }
                normalize?.let { add(NormalizeSetMigration(it)) }
            },
            scope = scope,
            produceFile = { context.dataStoreFile(fileName) },
        )

        writes = StoreWrites(store, scope, items, context.applicationContext::reportStorageFailure) { items = it }
        writes.load()
    }

    private fun key(item: T) = normalize?.invoke(item) ?: item

    fun contains(item: T) = items.contains(key(item))

    fun add(item: T) {
        val value = key(item)
        update { it - value + value }
    }

    fun remove(item: T) = update { it - key(item) }

    fun toggle(item: T) = if (contains(item)) remove(item) else add(item)

    fun addAll(newItems: Collection<T>) {
        val values = normalize?.let { newItems.map(it).distinct() } ?: newItems
        update { it - values.toSet() + values }
    }

    fun removeAll(oldItems: Collection<T>) {
        if (oldItems.isEmpty()) return
        val removed = oldItems.map(::key).toSet()
        update { it - removed }
        removalBatch++
    }

    fun clear() = update { emptyList() }

    internal suspend fun snapshot() = writes.snapshot()

    internal suspend fun restore(value: List<T>) {
        writes.restore(normalize?.let { value.map(it).distinct() } ?: value)
    }

    private fun update(transform: (List<T>) -> List<T>) = writes.update(transform)
}

/** Also handles duplicates introduced by merging an older saved set. */
internal class NormalizeSetMigration<T>(private val normalize: (T) -> T) : DataMigration<List<T>> {
    override suspend fun shouldMigrate(currentData: List<T>): Boolean {
        val seen = HashSet<T>()
        return currentData.any { it != normalize(it) || !seen.add(it) }
    }

    override suspend fun migrate(currentData: List<T>) = currentData.map(normalize).distinct()

    override suspend fun cleanUp() = Unit
}

internal class JsonListSerializer<T>(
    private val serializer: KSerializer<List<T>>,
) : Serializer<List<T>> {

    override val defaultValue = emptyList<T>()

    override suspend fun readFrom(input: InputStream): List<T> {
        val text = input.readBytes().decodeToString()
        return runCatching { Json.decodeFromString(serializer, text) }
            .getOrElse { throw CorruptionException("Unreadable saved set", it) }
    }

    override suspend fun writeTo(t: List<T>, output: OutputStream) =
        output.write(Json.encodeToString(serializer, t).encodeToByteArray())
}

/** One-shot import of the [SavedSet] JSON file the store replaces. */
internal class SavedSetMigration<T>(
    private val file: File,
    private val read: (String) -> List<T>,
) : DataMigration<List<T>> {

    override suspend fun shouldMigrate(currentData: List<T>) = file.exists()

    override suspend fun migrate(currentData: List<T>): List<T> {
        val text = file.readText()
        val legacy = runCatching { read(text) }.getOrDefault(emptyList())

        return currentData + legacy.filterNot(currentData::contains)
    }

    override suspend fun cleanUp() {
        file.delete()
    }
}

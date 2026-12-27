/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

/** The progress bar tracks the furthest page. Home reopens the spread the reader actually left. */
@Serializable
data class ReadProgress(
    val page: Int,
    val pageCount: Int,
    val lastPage: Int = page,
    // Fraction of the displayed page above the viewport. It scales with the image
    // when the reader width or screen density changes.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val verticalOffset: Double? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val manuallyFinished: Boolean = false,
) {
    internal val finished get() = manuallyFinished || pageCount > 0 && page >= pageCount

    val fraction: Float
        get() = if (manuallyFinished) 1f else if (pageCount > 0) (page.toFloat() / pageCount).coerceIn(0f, 1f) else 0f
}

fun ReadProgress?.advancedTo(
    page: Int, pageCount: Int, lastPage: Int? = null, verticalOffset: Double? = null,
): ReadProgress {
    val furthest = maxOf(page, this?.page ?: 0).coerceAtMost(pageCount)
    val displayed = lastPage?.takeIf { it in 1..furthest }
    val offset = verticalOffset?.takeIf { displayed != null && it in 0.0..1.0 }
    return ReadProgress(furthest, pageCount, displayed ?: furthest, offset, this?.manuallyFinished == true)
}

internal data class ReadingPosition(val galleryID: Int, val page: Int, val pageCount: Int)

internal fun lastReadingPosition(history: List<Int>, progress: Map<Int, ReadProgress>): ReadingPosition? {
    // Opening the reader adds to history even if loading failed before any image appeared.
    for (galleryID in history.asReversed()) {
        val entry = progress[galleryID] ?: continue
        if (galleryID > 0 && entry.lastPage in 1..entry.page && entry.page <= entry.pageCount)
            return ReadingPosition(galleryID, entry.lastPage, entry.pageCount)
    }
    return null
}

/** The page the reader opens at: the furthest read, or the first one once the gallery was finished. */
fun ReadProgress?.resumePage(pageCount: Int) =
    if (this == null || page !in 1 until pageCount) 1 else page

/** A revived reader stays on its last spread, including at the end of a work. */
internal fun ReadProgress?.openingPage(
    pageCount: Int, requested: Int, restoring: Boolean, webtoon: Boolean = false,
): Int = when {
    requested in 1..pageCount -> requested
    this != null && (restoring || webtoon && verticalOffset != null) &&
        lastPage in 1..pageCount && lastPage <= page -> lastPage
    else -> resumePage(pageCount)
}

/**
 * [ReadProgress] by gallery ID, persisted through DataStore and mirrored into
 * snapshot state so the gallery cards recompose on every change.
 */
class ReadProgressStore(private val fileName: String) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var writes: StoreWrites<Map<Int, ReadProgress>>

    var progress: Map<Int, ReadProgress> by mutableStateOf(emptyMap())
        private set

    fun init(context: Context) {
        val store = DataStoreFactory.create(
            serializer = ReadProgressSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler {
                Crashlytics.recordException(it)
                emptyMap()
            },
            scope = scope,
            produceFile = { context.dataStoreFile(fileName) },
        )

        writes = StoreWrites(store, scope, progress, context.applicationContext::reportStorageFailure) { progress = it }
        writes.load(blocking = false)
    }

    operator fun get(galleryID: Int) = progress[galleryID]

    fun record(
        galleryID: Int, page: Int, pageCount: Int, lastPage: Int = page, verticalOffset: Double? = null,
    ) = update {
        it + (galleryID to it[galleryID].advancedTo(page, pageCount, lastPage, verticalOffset))
    }

    internal fun markFinished(ids: Collection<Int>, finished: Boolean) {
        val selected = ids.toSet()
        if (selected.isNotEmpty()) update { it.markFinished(selected, finished) }
    }

    fun remove(galleryID: Int) = update { it - galleryID }

    fun clear() = update { emptyMap() }

    internal suspend fun snapshot() = writes.snapshot()

    internal suspend fun restore(value: Map<Int, ReadProgress>) = writes.restore(value)

    private fun update(transform: (Map<Int, ReadProgress>) -> Map<Int, ReadProgress>) =
        writes.update(transform)
}

internal object ReadProgressSerializer : Serializer<Map<Int, ReadProgress>> {

    private val serializer = MapSerializer(Int.serializer(), ReadProgress.serializer())

    override val defaultValue = emptyMap<Int, ReadProgress>()

    override suspend fun readFrom(input: InputStream): Map<Int, ReadProgress> {
        val text = input.readBytes().decodeToString()
        return runCatching { Json.decodeFromString(serializer, text) }
            .getOrElse { throw CorruptionException("Unreadable read progress", it) }
    }

    override suspend fun writeTo(t: Map<Int, ReadProgress>, output: OutputStream) =
        output.write(Json.encodeToString(serializer, t).encodeToByteArray())
}

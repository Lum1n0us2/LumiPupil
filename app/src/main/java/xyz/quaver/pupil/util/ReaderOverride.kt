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
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.pupil.settings

// Only choices from the reader sheet belong to a work. Device settings,
// storage paths and transient playback state are never copied or exported here.
@Serializable
internal data class ReaderOverride(
    val readerOrientation: ReaderOrientation,
    val readerLayout: ReaderLayout,
    val readerReverse: Boolean,
    val readerDirectionFromFirstTap: Boolean,
    val readerPagedOnTap: Boolean,
    val readerPaperTurn: Boolean,
    val readerSnap: Boolean,
    val readerPadding: Boolean,
    val multipageCover: Boolean,
    val multipageOrder: MultipageOrder,
    val scrollSeconds: Int,
) {
    init { require(scrollSeconds in WEBTOON_SPEED_RANGE) }

    constructor(options: Settings, scrollSeconds: Int = DEFAULT_WEBTOON_SECONDS) : this(
        options.readerOrientation, options.readerLayout, options.readerReverse,
        options.readerDirectionFromFirstTap, options.readerPagedOnTap, options.readerPaperTurn,
        options.readerSnap, options.readerPadding, options.multipageCover, options.multipageOrder,
        scrollSeconds,
    )

    fun applyTo(defaults: Settings): Settings = defaults.copy(
        readerOrientation = readerOrientation,
        readerLayout = readerLayout,
        readerReverse = readerReverse,
        readerDirectionFromFirstTap = readerDirectionFromFirstTap,
        readerPagedOnTap = readerPagedOnTap,
        readerPaperTurn = readerPaperTurn,
        readerSnap = readerSnap,
        readerPadding = readerPadding,
        multipageCover = multipageCover,
        multipageOrder = multipageOrder,
        // Imported work settings can be opened before the first-run chooser.
        readerPresetsIntroduced = true,
    )
}

internal val WEBTOON_SPEED_RANGE = 2..30
internal const val DEFAULT_WEBTOON_SECONDS = 10
private const val SPEED_KEY = "reader_webtoon_seconds_per_screen"
internal var defaultWebtoonSeconds: Int
    get() = Preferences[SPEED_KEY, DEFAULT_WEBTOON_SECONDS].coerceIn(WEBTOON_SPEED_RANGE)
    set(value) { Preferences[SPEED_KEY] = value.coerceIn(WEBTOON_SPEED_RANGE) }

internal fun restoreWebtoonSeconds(seconds: Int) {
    require(seconds in WEBTOON_SPEED_RANGE)
    check(Preferences.edit().putInt(SPEED_KEY, seconds).commit())
}

internal val readerOverrides = ReaderOverrideStore()

internal class ReaderOverrideStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var writes: StoreWrites<Map<Int, ReaderOverride>>
    private var items by mutableStateOf(emptyMap<Int, ReaderOverride>())

    fun init(context: Context) {
        val store = DataStoreFactory.create(
            serializer = ReaderOverrideSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler {
                Crashlytics.recordException(it)
                emptyMap()
            },
            scope = scope,
            produceFile = { context.dataStoreFile("reader_overrides.json") },
        )
        writes = StoreWrites(store, scope, items, context.applicationContext::reportStorageFailure) { items = it }
        // The initial download focus and webtoon offset need the same layout as the reader.
        writes.load()
    }

    operator fun get(id: Int): ReaderOverride? = items[id]

    fun effective(id: Int): Settings = settings.value.let { defaults -> items[id]?.applyTo(defaults) ?: defaults }

    fun setEnabled(id: Int, enabled: Boolean) {
        if (id <= 0 || enabled == (id in items)) return
        if (enabled) {
            val initial = ReaderOverride(settings.value, defaultWebtoonSeconds)
            writes.update { it + (id to initial) }
        } else {
            writes.update { it - id }
        }
    }

    fun edit(id: Int, change: (Settings) -> Settings) {
        // A failed enable can roll back while a tap is pending. That tap
        // belongs to this work only and must never reach the shared settings.
        if (id !in items) return
        val defaults = settings.value
        writes.update { all ->
            val current = all[id] ?: return@update all
            all + (id to ReaderOverride(change(current.applyTo(defaults)), current.scrollSeconds))
        }
    }

    fun setSpeed(id: Int, seconds: Int) {
        writes.update { all ->
            val current = all[id] ?: return@update all
            all + (id to current.copy(scrollSeconds = seconds.coerceIn(WEBTOON_SPEED_RANGE)))
        }
    }

    suspend fun snapshot() = writes.snapshot()

    suspend fun restore(value: Map<Int, ReaderOverride>) {
        require(value.keys.all { it > 0 })
        writes.restore(value)
    }
}

internal object ReaderOverrideSerializer : Serializer<Map<Int, ReaderOverride>> {
    override val defaultValue = emptyMap<Int, ReaderOverride>()

    override suspend fun readFrom(input: InputStream): Map<Int, ReaderOverride> = try {
        Json.decodeFromString<Map<Int, ReaderOverride>>(input.readBytes().decodeToString())
            .also { entries -> require(entries.keys.all { it > 0 }) }
    } catch (failure: IllegalArgumentException) {
        throw CorruptionException("Unreadable gallery reader settings", failure)
    }

    override suspend fun writeTo(t: Map<Int, ReaderOverride>, output: OutputStream) =
        output.write(Json.encodeToString(t).encodeToByteArray())
}

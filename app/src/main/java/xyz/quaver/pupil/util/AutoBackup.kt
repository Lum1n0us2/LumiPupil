package xyz.quaver.pupil.util

import android.app.Application
import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import xyz.quaver.pupil.services.AutoBackupWorker

internal val backupIntervals = listOf(1, 3, 7, 30)
internal val backupCounts = listOf(3, 5, 7, 10, 30)

@Serializable
internal data class AutoBackupPlan(
    val enabled: Boolean = false,
    val folder: String = "",
    val label: String = "",
    val days: Int = 1,
    val keep: Int = 7,
) {
    fun validate() {
        require(!enabled || folder.startsWith("content://"))
        require(days in backupIntervals && keep in backupCounts)
    }
}

@Serializable
internal data class BackupFile(val id: String, val name: String, val size: Int, val digest: String, val savedAt: Long)

@Serializable
internal enum class BackupIssue { NONE, SAVE, CLEANUP }

@Serializable
internal data class AutoBackupState(
    val plan: AutoBackupPlan = AutoBackupPlan(),
    val files: Map<String, List<BackupFile>> = emptyMap(),
    val issue: BackupIssue = BackupIssue.NONE,
) {
    val recent get() = files[plan.folder].orEmpty()

    fun recorded(copies: List<BackupFile>, issue: BackupIssue = BackupIssue.NONE) =
        copy(files = files + (plan.folder to copies), issue = issue)
}

private object AutoBackupSerializer : Serializer<AutoBackupState> {
    override val defaultValue = AutoBackupState()

    override suspend fun readFrom(input: InputStream): AutoBackupState = try {
        Json.decodeFromString<AutoBackupState>(input.readBytes().decodeToString()).also { it.plan.validate() }
    } catch (error: IllegalArgumentException) {
        throw CorruptionException("Unreadable automatic backup settings", error)
    }

    override suspend fun writeTo(t: AutoBackupState, output: OutputStream) =
        output.write(Json.encodeToString(AutoBackupState.serializer(), t).encodeToByteArray())
}

internal interface BackupFolder {
    fun save(bytes: ByteArray): BackupFile
    fun unchanged(file: BackupFile): Boolean
    fun remove(file: BackupFile): Boolean
}

// Only the private list of files we created is eligible. A rename or edit
// transfers ownership to the user, and a missing file no longer fills a slot.
internal suspend fun BackupFolder.trim(state: AutoBackupState): AutoBackupState {
    if (state.recent.size <= state.plan.keep) return state
    val remaining = mutableListOf<BackupFile>()
    var issue = BackupIssue.NONE
    for (file in state.recent.distinctBy { it.id }) {
        currentCoroutineContext().ensureActive()
        if (!unchanged(file)) continue
        if (remaining.size < state.plan.keep) {
            remaining.add(file)
        } else if (!remove(file)) {
            remaining.add(file)
            issue = BackupIssue.CLEANUP
        }
    }
    return state.recorded(remaining, issue)
}

internal suspend fun createAutomaticBackup(
    state: AutoBackupState,
    folder: BackupFolder,
    bytes: ByteArray,
    commit: suspend (AutoBackupState) -> Unit,
): AutoBackupState {
    state.plan.validate()
    check(state.plan.enabled)
    currentCoroutineContext().ensureActive()
    val saved = folder.save(bytes)
    val published = state.recorded(listOf(saved) + state.recent)
    // No previous copy is removed until the verified new one is recorded.
    commit(published)
    val trimmed = try {
        folder.trim(published)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        published.copy(issue = BackupIssue.CLEANUP)
    }
    if (trimmed != published) commit(trimmed)
    return trimmed
}

/** Device-only schedule, folder grant and ownership history, excluded from all backups. */
internal class AutoBackups private constructor(private val app: Application) {
    private val access = Mutex()
    private val store = DataStoreFactory.create(
        serializer = AutoBackupSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler { AutoBackupState() },
        produceFile = { app.noBackupFilesDir.resolve("automatic-backup.json") },
    )
    val state = store.data

    suspend fun sync() = access.withLock {
        val plan = state.first().plan
        if (plan.folder.isNotEmpty()) AutoBackupWorker.schedule(app, plan)
    }

    suspend fun configure(change: (AutoBackupPlan) -> AutoBackupPlan) = access.withLock {
        val old = state.first()
        val plan = change(old.plan).also { it.validate() }
        val issue = if (plan.folder == old.plan.folder) old.issue else BackupIssue.NONE
        store.updateData { it.copy(plan = plan, issue = issue) }
        try {
            AutoBackupWorker.schedule(app, plan)
        } catch (failed: Exception) {
            store.updateData { old }
            throw failed
        }
    }

    suspend fun save(): BackupIssue = withContext(Dispatchers.IO) {
        access.withLock {
            val snapshot = state.first()
            if (!snapshot.plan.enabled) return@withLock BackupIssue.NONE
            try {
                val folder = DocumentBackupFolder(app.contentResolver, snapshot.plan.folder)
                createAutomaticBackup(snapshot, folder, currentBackup().encode()) { next ->
                    store.updateData { next }
                }.issue
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                store.updateData { it.copy(issue = BackupIssue.SAVE) }.issue
            }
        }
    }

    companion object {
        private var instance: AutoBackups? = null

        @Synchronized
        fun get(context: Context): AutoBackups =
            instance ?: AutoBackups(context.applicationContext as Application).also { instance = it }
    }
}

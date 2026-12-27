package xyz.quaver.pupil.util

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    // Editing the interval or retention must not authorize a saved location.
    fun editSchedule(change: (AutoBackupPlan) -> AutoBackupPlan): AutoBackupPlan =
        change(this).also {
            require(it.folder == folder && it.label == label)
            require(!it.enabled || enabled)
        }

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

// The provider and DataStore cannot commit together. Keep one private receipt
// per tree until DataStore owns the copy or rollback has completed.
internal class PendingBackup(directory: File, tree: String) {
    private val file = directory.resolve("backup-${UUID.nameUUIDFromBytes(tree.encodeToByteArray())}.pending")

    fun read(): BackupFile? =
        if (!file.exists()) null else Json.decodeFromString<BackupFile>(file.readText())

    fun write(copy: BackupFile) {
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            temp.outputStream().use {
                it.write(Json.encodeToString(BackupFile.serializer(), copy).encodeToByteArray())
                it.fd.sync()
            }
            if (!temp.renameTo(file)) throw IOException("Cannot record pending backup")
        } finally {
            temp.delete()
        }
    }

    fun clear() {
        if (file.exists() && !file.delete()) throw IOException("Cannot clear pending backup")
    }
}

private fun BackupFolder.rollback(state: AutoBackupState, copy: BackupFile) {
    // A crash after the main commit can leave the same receipt in both places.
    if (state.recent.any { it.id == copy.id } || !unchanged(copy)) return
    if (!remove(copy)) throw IOException("Cannot remove uncommitted backup")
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
    pending: PendingBackup? = null,
    commit: suspend (AutoBackupState) -> Unit,
): AutoBackupState {
    state.plan.validate()
    check(state.plan.enabled)
    currentCoroutineContext().ensureActive()
    pending?.read()?.let {
        folder.rollback(state, it)
        pending.clear()
        currentCoroutineContext().ensureActive()
    }
    val saved = folder.save(bytes)
    val published = state.recorded(listOf(saved) + state.recent)
    try {
        pending?.write(saved)
        currentCoroutineContext().ensureActive()
        // Do not mistake cancellation during a successful DataStore write for
        // a failed receipt. Only this first commit can trigger rollback.
        withContext(NonCancellable) { commit(published) }
    } catch (failure: Exception) {
        try {
            folder.rollback(state, saved)
            pending?.clear()
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
    currentCoroutineContext().ensureActive()
    val trimmed = try {
        pending?.clear()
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

    // WorkManager may run a newly enabled job immediately. Validate the chosen
    // tree and persist its grant before publishing the enabled plan.
    suspend fun selectFolder(uri: Uri) {
        val label = app.contentResolver.selectBackupFolder(uri)
        updatePlan { it.copy(enabled = true, folder = uri.toString(), label = label) }
    }

    suspend fun configure(change: (AutoBackupPlan) -> AutoBackupPlan) =
        updatePlan { it.editSchedule(change) }

    private suspend fun updatePlan(change: (AutoBackupPlan) -> AutoBackupPlan) = access.withLock {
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
                val pending = PendingBackup(app.noBackupFilesDir, snapshot.plan.folder)
                createAutomaticBackup(snapshot, folder, currentBackup().encode(), pending) { next ->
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

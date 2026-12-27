package xyz.quaver.pupil.util

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoBackupTest {
    private val enabled = AutoBackupPlan(enabled = true, folder = "content://provider/tree/a", keep = 3)
    @get:Rule val storage = TemporaryFolder()
    private val pending get() = PendingBackup(storage.root, enabled.folder)

    private class FakeFolder : BackupFolder {
        val files = linkedMapOf<String, ByteArray>()
        val names = mutableMapOf<String, String>()
        val removed = mutableListOf<String>()
        var failure: Exception? = null
        var blocked: String? = null
        private var counter = 0

        override fun save(bytes: ByteArray): BackupFile {
            failure?.let { throw it }
            val id = (++counter).toString()
            files[id] = bytes
            val name = "LumiPupil-auto-$id.json"
            names[id] = name
            return backupRecord(id, name, bytes, counter.toLong())
        }

        override fun unchanged(file: BackupFile): Boolean =
            names[file.id] == file.name && files[file.id]?.inputStream()?.use { it.matchesBackup(file) } == true

        override fun remove(file: BackupFile): Boolean {
            if (file.id == blocked) return false
            removed += file.id
            return files.remove(file.id) != null
        }
    }

    private val folder = FakeFolder()

    private suspend fun snapshot(old: AutoBackupState): AutoBackupState =
        createAutomaticBackup(old, folder, "snapshot".encodeToByteArray()) {}

    @Test fun optInRequiresAFolderAndBothOptionsStayLocal() {
        assertFalse(AutoBackupPlan().enabled)
        assertTrue(runCatching { AutoBackupPlan(enabled = true).validate() }.isFailure)
        assertTrue(runCatching { enabled.copy(keep = 0).validate() }.isFailure)
        assertTrue(runCatching { enabled.copy(days = -1).validate() }.isFailure)
        assertTrue(Settings().portableSettings().keys.none { it.contains("backup", ignoreCase = true) })
        val settings = AutoBackupState(plan = enabled.copy(days = 30, keep = 10))
        val serialized = Json.encodeToString(AutoBackupState.serializer(), settings)
        assertEquals(settings, Json.decodeFromString<AutoBackupState>(serialized))
    }

    @Test fun disabledScheduleCannotReactivateTheRememberedFolder() {
        val previous = enabled.copy(days = 7, label = "Previous")
        val off = previous.editSchedule { it.copy(enabled = false) }
        // A disabled plan persisted by an older version can still have a URI.
        val saved = Json.decodeFromString<AutoBackupPlan>(Json.encodeToString(AutoBackupPlan.serializer(), off))
        assertFalse(saved.enabled)
        assertEquals(previous.folder, saved.folder)
        assertTrue(runCatching { saved.editSchedule { it.copy(enabled = true) } }.isFailure)
        assertTrue(runCatching {
            previous.editSchedule { it.copy(folder = "content://provider/tree/b") }
        }.isFailure)
        assertEquals(off.copy(keep = 10), saved.editSchedule { it.copy(keep = 10) })
        assertEquals(previous.copy(days = 3), previous.editSchedule { it.copy(days = 3) })
    }

    @Test fun disabledWorkerCannotWriteEvenWithAValidPreviousFolder() = runTest {
        val state = AutoBackupState(plan = enabled.copy(enabled = false))
        assertTrue(runCatching { snapshot(state) }.isFailure)
        assertTrue(folder.files.isEmpty())
        assertTrue(folder.removed.isEmpty())
    }

    @Test fun trimsOldestOwnedFilesOnlyAfterNewSnapshotAndReceiptAreSafe() = runTest {
        folder.files["manual"] = byteArrayOf(1)
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        val commits = mutableListOf<List<String>>()
        val result = createAutomaticBackup(state, folder, byteArrayOf(4)) {
            if (commits.isEmpty()) assertTrue(folder.removed.isEmpty())
            commits.add(it.recent.map { file -> file.id })
        }
        assertEquals(listOf(listOf("4", "3", "2", "1"), listOf("4", "3", "2")), commits)
        assertEquals(listOf("1"), folder.removed)
        assertEquals(setOf("manual", "4", "3", "2"), folder.files.keys)
        assertEquals(BackupIssue.NONE, result.issue)
    }

    @Test fun aFailedSaveNeverPrunesAnOlderBackup() = runTest {
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        for (cause in listOf(IOException("short write"), CancellationException())) {
            folder.failure = cause
            assertEquals(cause, runCatching { snapshot(state) }.exceptionOrNull())
        }
        assertTrue(folder.removed.isEmpty())
        assertTrue(state.recent.all(folder::unchanged))
    }

    @Test fun failedReceiptsAndWorkerRetriesLeaveOnlyTheRequestedNumberOfFiles() = runTest {
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        repeat(2) {
            val failure = IOException("disk full")
            val result = runCatching {
                createAutomaticBackup(state, folder, byteArrayOf(9), pending) { throw failure }
            }
            assertTrue(result.exceptionOrNull() is IOException)
            assertEquals(failure.message, result.exceptionOrNull()?.message)
            assertTrue(state.recent.all(folder::unchanged))
            assertEquals(setOf("1", "2", "3"), folder.files.keys)
            assertNull(pending.read())
        }
        assertEquals(listOf("4", "5"), folder.removed)
        repeat(5) { state = snapshot(state) }
        assertEquals(3, folder.files.size)
        assertEquals(state.recent.map { it.id }.toSet(), folder.files.keys)
    }

    @Test fun failedOrCancelledReceiptNeverRemovesManualRenamedOrEditedFiles() = runTest {
        val state = AutoBackupState(plan = enabled)
        folder.files["manual"] = byteArrayOf(9)
        for (failure in listOf(IOException(), CancellationException())) {
            val result = runCatching {
                createAutomaticBackup(state, folder, byteArrayOf(9), pending) {
                    val id = it.recent.first().id
                    if (failure is IOException) folder.names[id] = "my-backup.json"
                    else folder.files[id] = byteArrayOf(8)
                    throw failure
                }
            }
            assertEquals(failure.javaClass, result.exceptionOrNull()?.javaClass)
            assertEquals(failure.message, result.exceptionOrNull()?.message)
        }
        assertTrue(folder.removed.isEmpty())
        assertEquals(setOf("manual", "1", "2"), folder.files.keys)
        assertNull(pending.read())
    }

    @Test fun blockedRollbackIsRetriedFromDiskBeforeAnotherFileIsCreated() = runTest {
        val state = AutoBackupState(plan = enabled)
        folder.blocked = "1"
        val cancelled = CancellationException("cancelled before receipt")
        val result = runCatching {
            createAutomaticBackup(state, folder, byteArrayOf(9), pending) { throw cancelled }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(cancelled.message, result.exceptionOrNull()?.message)
        assertTrue(result.exceptionOrNull()?.suppressed?.any { it is IOException } == true)
        assertEquals("1", pending.read()?.id)
        assertNull(PendingBackup(storage.root, "content://provider/tree/b").read())
        assertTrue(runCatching {
            createAutomaticBackup(state, folder, byteArrayOf(8), pending) {}
        }.exceptionOrNull() is IOException)
        assertEquals(setOf("1"), folder.files.keys)

        folder.blocked = null
        createAutomaticBackup(state, folder, byteArrayOf(7), pending) {}
        assertEquals(listOf("1"), folder.removed)
        assertEquals(setOf("2"), folder.files.keys)
        assertNull(pending.read())
    }

    @Test fun cancellationDuringCommitKeepsTheRecordedCopyAcrossRestart() = runTest {
        var state = AutoBackupState(plan = enabled)
        val worker = launch {
            val caller = currentCoroutineContext().job
            createAutomaticBackup(state, folder, byteArrayOf(9), pending) {
                caller.cancel()
                yield()
                state = it
            }
        }
        worker.join()
        assertTrue(worker.isCancelled)
        assertEquals("1", state.recent.single().id)
        assertEquals("1", pending.read()?.id)
        createAutomaticBackup(state, folder, byteArrayOf(8), pending) {}
        assertEquals(setOf("1", "2"), folder.files.keys)
        assertTrue(folder.removed.isEmpty())
        assertNull(pending.read())
    }

    @Test fun failedPruningReceiptDoesNotRollBackThePublishedBackup() = runTest {
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        val result = runCatching {
            createAutomaticBackup(state, folder, byteArrayOf(9), pending) {
                if (it.recent.size == enabled.keep) throw IOException("disk full")
                state = it
            }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(listOf("1"), folder.removed)
        assertTrue(folder.unchanged(state.recent.first()))
        assertNull(pending.read())
    }

    @Test fun editedOrMissingFilesNeverDisplaceGoodCopies() = runTest {
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        folder.files["2"] = "my edits".encodeToByteArray()
        folder.files.remove("3")
        repeat(2) { state = snapshot(state) }
        assertEquals(listOf("5", "4", "1"), state.recent.map { it.id })
        assertEquals("my edits", folder.files.getValue("2").decodeToString())
        assertTrue(folder.removed.isEmpty())
    }

    @Test fun switchedTreesAreIndependentAndFailedCleanupIsRetried() = runTest {
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        state = snapshot(state.copy(plan = enabled.copy(folder = "content://provider/tree/b")))
        assertEquals(listOf("4"), state.recent.map { it.id })
        assertTrue(folder.removed.isEmpty())
        folder.blocked = "1"
        state = snapshot(state.copy(plan = enabled))
        assertEquals(BackupIssue.CLEANUP, state.issue)
        assertEquals(4, state.recent.size)
        folder.blocked = null
        state = snapshot(state)
        assertEquals(BackupIssue.NONE, state.issue)
        assertEquals(listOf("6", "5", "3"), state.recent.map { it.id })
        assertTrue("4" in folder.files)
    }

    @Test fun rejectsShortLongOrCorruptedWrites() {
        val bytes = ByteArray(16000) { it.toByte() }
        val record = backupRecord("id", "copy", bytes, 0)
        assertTrue(bytes.inputStream().matchesBackup(record))
        assertFalse(bytes.copyOf(bytes.size - 1).inputStream().matchesBackup(record))
        assertFalse((bytes + byteArrayOf(9)).inputStream().matchesBackup(record))
        bytes[100]++
        assertFalse(bytes.inputStream().matchesBackup(record))
    }
}

package xyz.quaver.pupil.util

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBackupTest {
    private val enabled = AutoBackupPlan(enabled = true, folder = "content://provider/tree/a", keep = 3)

    private class FakeFolder : BackupFolder {
        val files = linkedMapOf<String, ByteArray>()
        val removed = mutableListOf<String>()
        var failure: Exception? = null
        var blocked: String? = null
        private var counter = 0

        override fun save(bytes: ByteArray): BackupFile {
            failure?.let { throw it }
            val id = (++counter).toString()
            files[id] = bytes
            return backupRecord(id, "LumiPupil-auto-$id.json", bytes, counter.toLong())
        }

        override fun unchanged(file: BackupFile): Boolean =
            files[file.id]?.inputStream()?.use { it.matchesBackup(file) } == true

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

    @Test fun aFailedSaveOrReceiptNeverPrunesAnOlderBackup() = runTest {
        var state = AutoBackupState(plan = enabled)
        repeat(3) { state = snapshot(state) }
        for (cause in listOf(IOException("short write"), CancellationException())) {
            folder.failure = cause
            assertEquals(cause, runCatching { snapshot(state) }.exceptionOrNull())
        }
        folder.failure = null
        assertTrue(runCatching {
            createAutomaticBackup(state, folder, byteArrayOf(9)) { throw IOException("disk full") }
        }.isFailure)
        assertTrue(folder.removed.isEmpty())
        assertTrue(state.recent.all(folder::unchanged))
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

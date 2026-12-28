package xyz.quaver.pupil.util

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LockStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val store get() = LockStore(folder.root)
    private val primary get() = folder.root.resolve("lock.json")
    private val backup get() = folder.root.resolve("lock.json.backup")
    private val temporary get() = folder.root.resolve("lock.json.tmp")
    private val pin = Lock.generate(Lock.Type.PIN, "1234")
    private val pattern = Lock.generate(Lock.Type.PATTERN, "test pattern")

    @Test fun missingDataDirectoryIsNotAFirstRun() {
        assertNull(LockStore(folder.root.resolve("missing")).load())
        assertEquals(emptyList<Lock>(), store.load())
        assertFalse(primary.exists())
    }

    @Test fun legacyLocksKeepTheirFormatAndRecoverFromAnInterruptedWrite() {
        val locks = listOf(pin, pattern)
        val original = Json.encodeToString(locks)
        primary.writeText(original)
        assertEquals(locks, store.load())
        assertEquals(original, primary.readText())
        assertEquals(original, backup.readText())
        temporary.writeText("[")
        assertEquals(locks, store.load())
        primary.writeText("[")
        assertEquals(locks, store.load())
        assertEquals(original, primary.readText())
        assertEquals(original, backup.readText())
    }

    @Test fun corruptFilesNeverBecomeAnEmptyConfiguration() {
        primary.writeText("[")
        assertNull(store.load())
        backup.writeText("[]")
        assertNull(store.load())
        assertFalse(store.save(emptyList(), listOf(pin)))
        assertEquals("[", primary.readText())
        backup.writeText("broken")
        assertNull(store.load())
        primary.writeText(Json.encodeToString(listOf(pin.copy(hash = ""))))
        assertNull(store.load())
    }

    @Test fun failedChangeKeepsTheExistingCredentialAndRecoveryCopy() {
        val previous = listOf(pin, pattern)
        assertTrue(store.save(emptyList(), previous))
        assertTrue(temporary.mkdir())
        temporary.resolve("occupied").writeText("busy")
        assertFalse(store.save(previous, listOf(pattern)))
        assertEquals(previous, store.load())
        assertEquals(Json.encodeToString(previous), backup.readText())
    }

    @Test fun aReadableBackupStillRequiresAuthenticationWhenRepairFails() {
        backup.writeText(Json.encodeToString(listOf(pin)))
        primary.writeText("{")
        assertTrue(temporary.mkdir())
        temporary.resolve("occupied").writeText("busy")
        assertEquals(listOf(pin), store.load())
        assertFalse(store.save(listOf(pin), emptyList()))
        assertEquals(listOf(pin), store.load())
    }

    @Test fun recoveryNeverRestoresARetiredPinOrAnOlderSettingsSnapshot() {
        val original = listOf(pin)
        val replacement = listOf(Lock.generate(Lock.Type.PIN, "4321"))
        assertTrue(store.save(emptyList(), original))
        assertTrue(store.save(original, replacement))
        assertFalse(store.save(original, emptyList()))
        assertTrue(primary.delete())
        assertEquals(replacement, store.load())
        assertTrue(store.save(replacement, emptyList()))
        assertEquals(emptyList<Lock>(), store.load())
        assertFalse(backup.exists())
        primary.writeText("")
        assertNull(store.load())
    }
}

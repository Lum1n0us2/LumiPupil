package xyz.quaver.pupil.util

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.*
import org.junit.Test

class StoreWritesTest {
    private class Disk<T>(var value: T) : DataStore<T> {
        var unreadable = false
        var full = false
        var gate: CompletableDeferred<Unit>? = null
        override val data = flow {
            if (unreadable) throw IOException("Cannot read file")
            emit(value)
        }

        override suspend fun updateData(transform: suspend (t: T) -> T): T {
            val next = transform(value)
            gate?.await()
            if (full) throw IOException("ENOSPC")
            value = next
            return next
        }
    }

    @Test fun failedFavoriteChangeRollsBackAndCanBeRetried() = runTest {
        val disk = Disk(listOf(1, 2))
        val errors = mutableListOf<Exception>()
        var shown = emptyList<Int>()
        val writes = StoreWrites(disk, this, shown, { errors += it }) { shown = it }
        writes.load()
        disk.full = true
        writes.update { it - 1 }
        assertEquals(listOf(1, 2), shown)
        assertEquals(disk.value, shown)
        assertEquals("ENOSPC", errors.single().message)
        disk.full = false
        writes.update { it - 1 }
        assertEquals(listOf(2), writes.snapshot())
        assertEquals(disk.value, shown)
    }

    @Test fun olderFailureCannotUndoOrPolluteALaterEdit() = runTest {
        val disk = Disk(listOf(1))
        var shown = disk.value
        val changes = mutableListOf<List<Int>>()
        val writes = StoreWrites(disk, this, shown, { disk.full = false }) {
            shown = it
            changes += it
        }
        disk.full = true
        val gate = CompletableDeferred<Unit>()
        disk.gate = gate
        writes.update { it + 2 }
        writes.update { it + 3 }
        assertEquals(listOf(1, 2, 3), shown)
        gate.complete(Unit)
        assertEquals(listOf(1, 3), writes.snapshot())
        assertFalse(changes.contains(listOf(1)))
        assertEquals(listOf(1, 3), shown)
    }

    @Test fun failedProgressWriteKeepsLastPageAndOffsetAndRestoreStillReportsErrors() = runTest {
        val original = ReadProgress(18, 23, 7, 0.625)
        val disk = Disk(mapOf(1 to original))
        var shown = emptyMap<Int, ReadProgress>()
        var failures = 0
        val writes = StoreWrites(disk, this, shown, { failures++ }) { shown = it }
        writes.load(blocking = false)
        disk.full = true
        writes.update { it + (1 to it[1].advancedTo(21, 23, 20)) }
        assertEquals(1, failures)
        assertEquals(original, shown[1])
        val restore = runCatching { writes.restore(emptyMap()) }
        assertTrue(restore.exceptionOrNull() is IOException)
        assertEquals(original, disk.value[1])
        disk.full = false
        writes.update { it + (1 to it[1].advancedTo(10, 23, 9)) }
        assertEquals(ReadProgress(18, 23, 9), writes.snapshot()[1])
    }

    @Test fun initialReadFailureDoesNotReplaceDataOrProduceAnEmptyBackup() = runTest {
        val disk = Disk(listOf(1))
        disk.unreadable = true
        var shown = emptyList<Int>()
        var failures = 0
        val writes = StoreWrites(disk, this, shown, { failures++ }) { shown = it }
        writes.load()
        assertEquals(1, failures)
        assertTrue(runCatching { writes.snapshot() }.exceptionOrNull() is IOException)
        disk.unreadable = false
        writes.update { it + 3 }
        assertEquals(listOf(1, 3), shown)
        assertEquals(shown, writes.snapshot())
    }

    @Test fun failedSettingsDoNotSwitchQueuesOrReappearOnTheNextSave() = runTest {
        val disk = Disk(Settings(downloadFolder = "first"))
        var shown = disk.value
        var errors = 0
        val applied = mutableListOf<String>()
        val writes = StoreWrites(disk, this, shown, { errors++ }) { shown = it }
        disk.full = true
        writes.commit({ it.copy(downloadFolder = "second") }) { applied.add(it.downloadFolder) }
        writes.update { it.copy(securityMode = true) }
        assertEquals(2, errors)
        assertEquals(disk.value, shown)
        assertTrue(applied.isEmpty())
        disk.full = false
        writes.update { it.copy(perPage = 50) }
        assertEquals(Settings(downloadFolder = "first", perPage = 50), writes.snapshot())
        writes.commit({ it.copy(downloadFolder = "second") }) { applied.add(it.downloadFolder) }
        assertEquals(listOf("second"), applied)
        assertEquals("second", shown.downloadFolder)
        assertEquals(shown, disk.value)
    }

    @Test fun temporaryReadErrorsMustNotTriggerReplacementOfGoodFiles() = runTest {
        val input = object : InputStream() {
            override fun read(): Int = throw IOException("I/O error")
        }
        for (serializer in listOf(JsonListSerializer(ListSerializer(Int.serializer())),
            ReadProgressSerializer, GalleryListStateSerializer, SettingsSerializer)) {
            val error = runCatching { serializer.readFrom(input) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertFalse(error is CorruptionException)
        }
    }
}

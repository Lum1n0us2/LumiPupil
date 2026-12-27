package xyz.quaver.pupil.util

import androidx.datastore.dataStoreFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageFailure123Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // Block DataStore's temporary output without consuming real device space.
    private suspend fun rejectWrites(file: File, verify: suspend () -> Unit) {
        val original = file.readBytes()
        val temporary = File(file.path + ".tmp")
        check(temporary.mkdir())
        val marker = File(temporary, "occupied")
        check(marker.createNewFile())
        try {
            verify()
            assertArrayEquals(original, file.readBytes())
        } finally {
            marker.delete()
            temporary.delete()
        }
    }

    @Test fun favoritesAndProgressSurviveFailedWritesAndCanBeSavedAgain(): Unit = runBlocking {
        val favFile = context.dataStoreFile("favorites-${UUID.randomUUID()}.json")
        val progressFile = context.dataStoreFile("progress-${UUID.randomUUID()}.json")
        val favorites = SetStore(favFile.name, Int.serializer())
        val progress = ReadProgressStore(progressFile.name)
        favorites.init(context)
        progress.init(context)
        try {
            favorites.restore(listOf(41, 42))
            rejectWrites(favFile) {
                favorites.removeAll(listOf(41, 42))
                assertEquals(listOf(41, 42), favorites.snapshot())
                assertEquals(listOf(41, 42), favorites.items)
                assertTrue(runCatching { favorites.restore(listOf(90)) }.exceptionOrNull() is IOException)
            }
            favorites.toggle(41)
            assertEquals(listOf(42), favorites.snapshot())

            val initial = ReadProgress(18, 23, 7, 0.625)
            progress.restore(mapOf(41 to initial))
            rejectWrites(progressFile) {
                progress.record(41, 22, 23)
                assertEquals(initial, progress.snapshot()[41])
                assertEquals(initial, progress[41])
            }
            progress.record(41, 19, 23, 12, 0.35)
            assertEquals(ReadProgress(19, 23, 12, 0.35), progress.snapshot()[41])
        } finally {
            favFile.delete()
            progressFile.delete()
        }
    }
}

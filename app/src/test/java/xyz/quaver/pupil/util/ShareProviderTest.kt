package xyz.quaver.pupil.util

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShareProviderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun uri(file: File, name: String = file.name): Uri =
        FileProvider.getUriForFile(app, "${app.packageName}.provider", file, name)

    @Test fun providerRejectsUnrelatedFiles() {
        for (file in listOf(
            File(app.filesDir, "datastore/settings.json"),
            File(app.cacheDir, "other.png"),
            File(app.getExternalFilesDir(null), "other.apk"),
            File(app.getExternalFilesDir(null), "updates-old/other.apk"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { uri(file) }
        }
    }

    @Test fun delayedRecipientsCanStillReadTheFileTheyWereSent() {
        // AndroidX checks for a literal slash after the canonical directory.
        // Robolectric inherits the host filesystem. CI runs this on Linux.
        assumeTrue("Android paths require Unix separators", File.separatorChar == '/')
        val image = newShareFile(app.cacheDir, "page.png").apply { writeText("first") }
        val first = uri(image, "page.png")
        val second = uri(newShareFile(app.cacheDir, "page.png").apply { writeText("next") }, "page.png")
        assertNotEquals(first, second)
        assertEquals("shared", first.pathSegments.first())
        val backup = newShareFile(app.cacheDir, "pupil-backup.json").apply { writeText("favorites") }
        val update = File(app.getExternalFilesDir("updates"), "test.apk").apply { writeText("update") }
        val provider = requireNotNull(app.packageManager.resolveContentProvider(
            "${app.packageName}.provider", android.content.pm.PackageManager.GET_META_DATA,
        ))
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        val reader = FileProvider().apply { attachInfo(app, provider) }
        fun read(uri: Uri): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(reader.openFile(uri, "r"))
            .bufferedReader().use { it.readText() }
        assertEquals("update", read(uri(update)))
        assertEquals("favorites", read(uri(backup, "pupil-backup.json")))
        assertEquals("next", read(second))
        assertEquals("first", read(first))
    }
}

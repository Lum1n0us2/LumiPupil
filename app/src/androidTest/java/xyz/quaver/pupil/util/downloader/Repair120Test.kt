package xyz.quaver.pupil.util.downloader

import android.graphics.Bitmap
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.GalleryFiles
import xyz.quaver.pupil.hitomi.GalleryInfo
import xyz.quaver.pupil.settings

@RunWith(AndroidJUnit4::class)
class Repair120Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = 999999743
    private lateinit var root: File
    private lateinit var old: String
    private val manager get() = DownloadManager.getInstance(context)
    private val cache get() = Cache.getInstance(context, id)
    private val names = listOf("0.png", "1.png", "2.png", "3.png")
    private val images by lazy {
        names.indices.map { index ->
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff00ff00.toInt() + index)
            ByteArrayOutputStream().apply {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
                bitmap.recycle()
            }.toByteArray()
        }
    }
    private fun record() = Metadata(
        galleryBlock = GalleryBlock(id, "", emptyList(), "test", emptyList(), emptyList(), "imageset", "", emptyList()),
        galleryInfo = GalleryInfo(id.toString(), "test", type = "imageset", date = "", files =
            names.map { GalleryFiles(32, "hash-$it", name = it, height = 32) }),
        imageList = names.toMutableList(),
        pageChecksums = names.indices.associateWith { images[it].pageChecksum() }.toMutableMap(),
    )

    @Before fun setup() {
        root = File(context.cacheDir, "repair-" + UUID.randomUUID()).apply { check(mkdir()) }
        old = settings.value.downloadFolder
        settings.update { it.copy(downloadFolder = root.toUri().toString()) }
        Cache.delete(context, id)
    }

    @After fun cleanup() {
        Cache.delete(context, id)
        settings.update { it.copy(downloadFolder = old) }
        root.deleteRecursively()
    }

    private fun verify(fail: Boolean = false): List<Int> = runBlocking {
        val requested = mutableListOf<Int>()
        val completed = mutableListOf<Int>()
        val count = cache.verifyDownload({ assertEquals(4, it) }, { completed += it }, {}) { index, file ->
            requested += index
            assertEquals(names[index], file.name)
            if (fail) throw java.io.IOException("Offline")
            images[index]
        }
        assertEquals(names.indices.toList(), completed.sorted())
        assertEquals(requested.size, count)
        requested
    }

    @Test fun damagedCacheCannotMaskAHealthySavedPage() {
        manager.replaceDownloadFolders(mapOf(id to "test"))
        val folder = File(root, "test").apply { mkdir() }
        val local = File(context.cacheDir, "imageCache/$id").apply { mkdirs() }
        for (dir in listOf(folder, local)) {
            File(dir, ".metadata").writeText(Json.encodeToString(record()))
            names.forEachIndexed { index, name -> File(dir, name).writeBytes(images[index]) }
        }
        val damaged = File(local, names[2])
        damaged.writeBytes(images[2].copyOf().also { it[35] = (it[35] + 1).toByte() })
        assertTrue(verify().isEmpty())
        assertFalse(damaged.exists())
        val visible = cache.getImage(2) as xyz.quaver.io.RawFileX
        assertEquals(File(folder, names[2]).canonicalFile, visible.canonicalFile)
        assertArrayEquals(images[2], visible.readBytes())
        assertArrayEquals(images[1], File(local, names[1]).readBytes())
    }

    @Test fun folderRestoresOnlyMissingAndSameSizeDamagedPages() {
        manager.replaceDownloadFolders(mapOf(id to "test"))
        val folder = File(root, "test").apply { mkdir() }
        File(folder, ".metadata").writeText(Json.encodeToString(record()))
        names.forEachIndexed { index, name -> File(folder, name).writeBytes(images[index]) }
        val first = File(folder, names[0])
        val originalTime = first.lastModified()
        File(folder, names[1]).delete()
        File(folder, names[2]).writeBytes(images[2].copyOf().also { it[35] = (it[35] + 1).toByte() })
        assertEquals(listOf(1, 2), verify())
        assertEquals(originalTime, first.lastModified())
        names.forEachIndexed { index, name -> assertArrayEquals(images[index], File(folder, name).readBytes()) }
        assertTrue(verify().isEmpty())
    }

    @Test fun oldFolderLearnsChecksumsAndRejectsATruncatedFile() {
        manager.replaceDownloadFolders(mapOf(id to "legacy"))
        val folder = File(root, "legacy").apply { mkdir() }
        File(folder, ".metadata").writeText(Json.encodeToString(record().also { it.pageChecksums.clear() }))
        names.forEachIndexed { index, name -> File(folder, name).writeBytes(images[index]) }
        File(folder, names[0]).writeBytes(images[0].copyOf(images[0].size - 7))
        assertEquals(listOf(0), verify())
        assertEquals(4, decodeMetadata(File(folder, ".metadata").readText())?.pageChecksums?.size)
    }

    @Test fun zipRepairPreservesOriginalOnFailureAndCopiesHealthyEntriesOffline() {
        manager.replaceDownloadFolders(mapOf(id to "book.zip"))
        val zip = File(root, "book.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            fun put(name: String, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
            put(".metadata", Json.encodeToString(record()).encodeToByteArray())
            put(names[0], images[0])
            put(names[2], images[2].copyOf(12))
            put(names[3], images[3])
        }
        val original = zip.readBytes()
        assertTrue(runCatching { verify(fail = true) }.exceptionOrNull() is RepairNetworkFailure)
        assertArrayEquals(original, zip.readBytes())
        assertEquals(listOf(1, 2), verify())
        assertTrue(manager.getDownloadArchive(id)!!.isSavedArchive(id, verifyContents = true))
        ZipFile(zip).use { saved ->
            names.forEachIndexed { index, name ->
                assertArrayEquals(images[index], saved.getInputStream(saved.getEntry(name)).use { it.readBytes() })
            }
        }
        assertTrue(verify().isEmpty())
        assertFalse(root.listFiles()!!.any { it.name.endsWith(".part") })
    }
}

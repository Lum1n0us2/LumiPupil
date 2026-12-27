package xyz.quaver.pupil.util.downloader

import android.graphics.Bitmap
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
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
import xyz.quaver.io.util.readBytes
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
            if (fail) throw IOException("Offline")
            images[index]
        }
        assertEquals(names.indices.toList(), completed.sorted())
        assertEquals(requested.size, count)
        requested
    }

    private fun savedAndCachedPages(cacheMetadata: Boolean = true): Pair<File, File> {
        manager.replaceDownloadFolders(mapOf(id to "test"))
        val folder = File(root, "test").apply { check(mkdir()) }
        val local = File(context.cacheDir, "imageCache/$id").apply { mkdirs() }
        for (dir in listOf(folder, local)) {
            if (dir == folder || cacheMetadata) File(dir, ".metadata").writeText(Json.encodeToString(record()))
            names.forEachIndexed { index, name -> File(dir, name).writeBytes(images[index]) }
        }
        return folder to local
    }

    private fun assertSavedAndReadable(folder: File, index: Int) {
        assertArrayEquals(images[index], File(folder, names[index]).readBytes())
        assertArrayEquals(images[index], cache.getImage(index)?.readBytes())
    }

    private fun sameLengthDamage(index: Int) = images[index].copyOf().also { it[35] = (it[35] + 1).toByte() }

    @Test fun damagedCacheCannotMaskAHealthySavedPage() {
        val (folder, local) = savedAndCachedPages()
        val damaged = File(local, names[2])
        damaged.writeBytes(sameLengthDamage(2))
        assertTrue(verify().isEmpty())
        assertFalse(damaged.exists())
        assertSavedAndReadable(folder, 2)
        assertArrayEquals(images[1], File(local, names[1]).readBytes())
    }

    @Test fun verifiedPageSurvivesReopeningWithAnUntrackedTruncatedCacheFile() {
        val (folder, local) = savedAndCachedPages(cacheMetadata = false)
        File(local, names[1]).writeBytes(images[1].copyOf(12))

        assertTrue(verify(fail = true).isEmpty())
        assertSavedAndReadable(folder, 1)
        Cache.instances.remove(id)
        assertEquals(names.indices.toSet(), runBlocking { cache.reconcile() })
        assertSavedAndReadable(folder, 1)
    }

    @Test fun openingWithoutVerificationNeverPromotesAnUntrackedDamagedPage(): Unit = runBlocking {
        val (folder, local) = savedAndCachedPages(cacheMetadata = false)
        File(local, names[1]).writeBytes(images[1].copyOf(12))
        File(local, names[2]).writeBytes(sameLengthDamage(2))

        assertSavedAndReadable(folder, 1)
        assertSavedAndReadable(folder, 2)
        assertEquals(names.indices.toSet(), cache.reconcile())
        Cache.instances.remove(id)
        assertSavedAndReadable(folder, 1)
        assertSavedAndReadable(folder, 2)
    }

    @Test fun reconcileRepairsSameLengthDamageFromChecksummedCache(): Unit = runBlocking {
        val (folder, _) = savedAndCachedPages()
        val damaged = File(folder, names[1])
        damaged.writeBytes(sameLengthDamage(1))
        assertEquals(images[1].size.toLong(), damaged.length())

        assertEquals(names.indices.toSet(), cache.reconcile())
        Cache.instances.remove(id)
        assertSavedAndReadable(folder, 1)
    }

    @Test fun retryAfterAShortPageListKeepsKnownPagesAndRestoresMissingSlots(): Unit = runBlocking {
        manager.replaceDownloadFolders(mapOf(id to "test"))
        val folder = File(root, "test").apply { check(mkdir()) }
        val partial = record().apply { imageList = mutableListOf(names[0]) }
        File(folder, ".metadata").writeText(Json.encodeToString(partial))
        File(folder, names[0]).writeBytes(images[0])
        assertTrue(runCatching { verify() }.exceptionOrNull() is InvalidDownload)
        assertEquals(setOf(0), cache.reconcile(verifyExisting = true))
        for (i in 1..3) cache.putImage(i, names[i], images[i])
        Cache.instances.remove(id)
        assertTrue(verify(fail = true).isEmpty())
        names.indices.forEach { assertSavedAndReadable(folder, it) }
    }

    @Test fun blockedReplacementKeepsTheOnlyHealthyCopyForOfflineRetry(): Unit = runBlocking {
        val (folder, local) = savedAndCachedPages()
        val blocked = File(folder, names[1])
        assertTrue(blocked.delete())
        assertTrue(blocked.mkdir())
        val other = File(blocked, "other").apply { writeText("keep") }

        assertTrue(runCatching { cache.reconcile() }.exceptionOrNull() is IOException)
        assertEquals("keep", other.readText())
        assertArrayEquals(images[1], File(local, names[1]).readBytes())
        assertTrue(other.delete())
        assertTrue(blocked.delete())
        Cache.instances.remove(id)
        assertEquals(names.indices.toSet(), cache.reconcile())
        assertSavedAndReadable(folder, 1)
    }

    @Test fun folderRestoresOnlyMissingAndSameSizeDamagedPages() {
        manager.replaceDownloadFolders(mapOf(id to "test"))
        val folder = File(root, "test").apply { mkdir() }
        File(folder, ".metadata").writeText(Json.encodeToString(record()))
        names.forEachIndexed { index, name -> File(folder, name).writeBytes(images[index]) }
        val first = File(folder, names[0])
        val originalTime = first.lastModified()
        File(folder, names[1]).delete()
        File(folder, names[2]).writeBytes(sameLengthDamage(2))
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

    private suspend fun assertOnlyHealthyPagesAvailableOffline() {
        val totals = mutableListOf<Int>()
        val available = mutableListOf<Int>()
        cache.readablePages({ totals += it }, { available += it })
        assertEquals(listOf(names.size), totals)
        assertEquals(listOf(0, 3), available.sorted())
        for (index in available) assertArrayEquals(images[index], cache.getImage(index)?.readBytes())
    }

    @Test fun readingIncompleteFolderOfflineSkipsBrokenPagesWithoutChangingFiles(): Unit = runBlocking {
        manager.replaceDownloadFolders(mapOf(id to "test"))
        val folder = File(root, "test").apply { check(mkdir()) }
        val original = mapOf(
            ".metadata" to Json.encodeToString(record()).encodeToByteArray(),
            names[0] to images[0],
            names[2] to sameLengthDamage(2),
            names[3] to images[3],
        )
        original.forEach { (name, bytes) -> File(folder, name).writeBytes(bytes) }

        assertOnlyHealthyPagesAvailableOffline()
        assertFalse(File(folder, names[1]).exists())
        original.forEach { (name, bytes) -> assertArrayEquals(bytes, File(folder, name).readBytes()) }
    }

    private fun incompleteZip(damagedPage: ByteArray): File {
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
            put(names[2], damagedPage)
            put(names[3], images[3])
        }
        return zip
    }

    @Test fun readingIncompleteZipOfflineChecksPageMetadataEvenWhenEntryCrcMatches(): Unit = runBlocking {
        // The ZIP writer computes a valid entry CRC over the already damaged bytes.
        val zip = incompleteZip(sameLengthDamage(2))
        val original = zip.readBytes()

        assertOnlyHealthyPagesAvailableOffline()
        assertArrayEquals(original, zip.readBytes())
    }

    @Test fun zipRepairPreservesOriginalOnFailureAndCopiesHealthyEntriesOffline() {
        val zip = incompleteZip(images[2].copyOf(12))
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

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

    private fun interruptedPage(): File {
        manager.replaceDownloadFolders(mapOf(id to "interrupted"))
        val folder = File(root, "interrupted").apply { check(mkdir()) }
        val partial = record().apply {
            imageList!![1] = null
            pageChecksums.remove(1)
        }
        File(folder, ".metadata").writeText(Json.encodeToString(partial))
        names.forEachIndexed { i, name -> File(folder, if (i == 1) "1.webp" else name).writeBytes(images[i]) }
        return folder
    }

    @Test fun interruptedPageIsIndexedOfflineAndSurvivesAnotherRestart() {
        val folder = interruptedPage()
        val file = File(folder, "1.webp")
        val originalTime = file.lastModified()
        assertTrue(verify(fail = true).isEmpty())
        Cache.instances.remove(id)
        assertEquals("1.webp", cache.metadata.imageList!![1])
        assertEquals(images[1].pageChecksum(), cache.metadata.pageChecksums[1])
        assertArrayEquals(images[1], cache.getImage(1)?.readBytes())
        assertEquals(originalTime, file.lastModified())
        assertTrue(verify(fail = true).isEmpty())
    }

    @Test fun ordinaryResumeRecognizesPageWrittenBeforeMetadata(): Unit = runBlocking {
        interruptedPage()
        assertEquals(names.indices.toSet(), cache.reconcile(verifyExisting = true))
        Cache.instances.remove(id)
        assertArrayEquals(images[1], cache.getImage(1)?.readBytes())
        assertTrue(verify(fail = true).isEmpty())
    }

    @Test fun incompleteZipResumesWithTheAlreadyWrittenPage(): Unit = runBlocking {
        manager.replaceDownloadFolders(mapOf(id to "pending.zip"))
        val folder = File(context.cacheDir, "imageCache/$id").apply { mkdirs() }
        val partial = record().apply {
            imageList!![1] = null
            pageChecksums.remove(1)
        }
        File(folder, ".metadata").writeText(Json.encodeToString(partial))
        names.forEachIndexed { i, name -> File(folder, if (i == 1) "1.webp" else name).writeBytes(images[i]) }
        assertEquals(names.indices.toSet(), cache.reconcile(verifyExisting = true))
        assertTrue(cache.saveToArchive(keepImages = false))
        assertTrue(verify(fail = true).isEmpty())
    }

    @Test fun wrongImageDimensionsNeverClaimAnUnrelatedFile() {
        val folder = interruptedPage()
        val partial = decodeMetadata(File(folder, ".metadata").readText())!!
        val info = partial.galleryInfo!!
        partial.galleryInfo = info.copy(files = info.files.mapIndexed { i, file ->
            if (i == 1) file.copy(height = 48) else file
        })
        File(folder, ".metadata").writeText(Json.encodeToString(partial))
        assertEquals(listOf(1), verify())
        assertNotEquals("1.webp", cache.metadata.imageList!![1])
        assertArrayEquals(images[1], File(folder, "1.webp").readBytes())
    }

    @Test fun unrecognizedCollisionIsPreservedAndOnlyMissingPageFetched() {
        val folder = interruptedPage()
        val orphan = File(folder, "1.webp")
        val partial = images[1].copyOf(12)
        orphan.writeBytes(partial)
        assertEquals(listOf(1), verify())
        assertArrayEquals(partial, orphan.readBytes())
        Cache.instances.remove(id)
        assertNotEquals("1.webp", cache.metadata.imageList!![1])
        assertArrayEquals(images[1], cache.getImage(1)?.readBytes())
        assertTrue(verify(fail = true).isEmpty())
    }

    @Test fun ambiguousPageNamesDoNotClaimOtherFilesOnResume(): Unit = runBlocking {
        val folder = interruptedPage()
        val neighbor = File(folder, "1.png").apply { writeBytes(images[2]) }
        assertEquals(setOf(0, 2, 3), cache.reconcile(verifyExisting = true))
        cache.putImage(1, "1.webp", images[1])
        assertArrayEquals(images[2], neighbor.readBytes())
        assertArrayEquals(images[1], File(folder, "1.webp").readBytes())
        assertNotEquals("1.webp", cache.metadata.imageList!![1])
        assertTrue(verify(fail = true).isEmpty())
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

    private fun legacyZip(metadata: Metadata = record()): File {
        manager.replaceDownloadFolders(mapOf(id to "legacy.zip"))
        val zip = File(root, "legacy.zip")
        metadata.pageChecksums.clear()
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry(".metadata"))
            out.write(Json.encodeToString(metadata).encodeToByteArray())
            out.closeEntry()
            for (index in listOf(0, 3)) {
                out.putNextEntry(ZipEntry(names[index]))
                out.write(images[index])
                out.closeEntry()
            }
        }
        return zip
    }

    private fun retryLegacyZip(expectedRequests: List<Int>) {
        Cache.instances.remove(id)
        val requested = mutableListOf<Int>()
        val repaired = runBlocking {
            cache.verifyDownload({}, {}, {}) { index, _ ->
                requested += index
                images[index]
            }
        }
        assertEquals(2, repaired)
        assertEquals(expectedRequests, requested)
        assertTrue(manager.getDownloadArchive(id)!!.isSavedArchive(id, verifyContents = true))
        assertFalse(File(context.cacheDir, "imageCache/$id/.zip-repair").exists())
    }

    @Test fun legacyZipRetryUsesOnlyProvenReplacementsAfterNetworkFailure() {
        val original = legacyZip().readBytes()
        val local = File(context.cacheDir, "imageCache/$id").apply { mkdirs() }
        val cached = Json.encodeToString(record().also { it.galleryBlockFetchedAt = 123L })
        val manifest = File(local, ".metadata").apply { writeText(cached) }
        // A valid image in the right slot without a matching receipt is not proof.
        File(local, names[2]).writeBytes(images[3])
        val repairing = mutableListOf<Int?>()
        val failure = runCatching {
            runBlocking {
                cache.verifyDownload({}, {}, {}, onRepairPage = { repairing += it }) { index, _ ->
                    if (index == 2) throw IOException("Network unavailable")
                    images[index]
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is RepairNetworkFailure)
        assertEquals(listOf(1, null, 2), repairing)
        Cache.instances.remove(id)
        val available = mutableListOf<Int>()
        runBlocking { cache.readablePages({}, { available += it }) }
        assertEquals(listOf(0, 1, 3), available)
        assertArrayEquals(images[1], cache.getImage(1)?.readBytes())
        assertEquals(cached, manifest.readText())
        assertArrayEquals(original, File(root, "legacy.zip").readBytes())
        retryLegacyZip(listOf(2))
    }

    @Test fun cancelledLegacyZipPackingCanRetryWithoutNetwork() {
        val zip = legacyZip()
        val original = zip.readBytes()
        val failure = runCatching {
            runBlocking {
                val job = coroutineContext[kotlinx.coroutines.Job]!!
                cache.verifyDownload({}, {}, { job.cancel() }) { index, _ -> images[index] }
            }
        }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        assertArrayEquals(original, zip.readBytes())
        assertFalse(root.listFiles()!!.any { it.name.endsWith(".part") })
        retryLegacyZip(emptyList())
    }

    @Test fun failedLegacyZipPackingRefetchesOnlyTheDamagedReplacement() {
        val zip = legacyZip()
        val original = zip.readBytes()
        val repairing = mutableListOf<Int?>()
        val failure = runCatching {
            runBlocking {
                cache.verifyDownload({}, {}, { throw IOException("Storage full") },
                    onRepairPage = { repairing += it }) { index, _ -> images[index] }
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(listOf(1, null, 2, null), repairing)
        assertArrayEquals(original, zip.readBytes())
        File(context.cacheDir, "imageCache/$id/${names[1]}").writeBytes(sameLengthDamage(1))
        val available = mutableListOf<Int>()
        runBlocking { cache.readablePages({}, { available += it }) }
        assertEquals(listOf(0, 2, 3), available)
        retryLegacyZip(listOf(1))
    }

    @Test fun aDifferentEditionCannotReuseLegacyZipReceipts() {
        legacyZip()
        val failure = runCatching {
            runBlocking {
                cache.verifyDownload({}, {}, { throw IOException("Storage full") }) { index, _ -> images[index] }
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        val revised = record()
        val info = revised.galleryInfo!!
        revised.galleryInfo = info.copy(files = info.files.mapIndexed { i, file ->
            if (i == 0) file.copy(hash = "new-cover") else file
        })
        legacyZip(revised)
        retryLegacyZip(listOf(1, 2))
    }
}

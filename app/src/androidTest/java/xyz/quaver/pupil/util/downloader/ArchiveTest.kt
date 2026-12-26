/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.util.downloader

import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import xyz.quaver.io.FileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.readBytes
import xyz.quaver.io.util.writeBytes
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.ui.compose.settings.recoverDownloads

private const val GALLERY_ID = 999999999

@RunWith(AndroidJUnit4::class)
class ArchiveTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var workingFolder: File
    private var previousDownloadFolder = ""

    @Before
    fun setUp() {
        previousDownloadFolder = settings.value.downloadFolder

        workingFolder = File(context.cacheDir, "archiveTest-" + UUID.randomUUID()).apply {
            check(mkdir())
        }

        settings.update { it.copy(downloadFolder = workingFolder.toUri().toString()) }

        Cache.delete(context, GALLERY_ID)
    }

    @After
    fun tearDown() {
        Cache.delete(context, GALLERY_ID)

        settings.update { it.copy(downloadFolder = previousDownloadFolder) }

        workingFolder.deleteRecursively()
    }

    @Test
    fun packsAndUnpacksEveryEntry() {
        val source = folder("source")
        val destination = folder("destination")

        val files = mapOf(
            ".metadata" to """{"galleryBlock":null}""".toByteArray(),
            "00.webp" to ByteArray(4096) { it.toByte() },
            "01.avif" to byteArrayOf(7, 8, 9),
        )

        files.forEach { (name, content) ->
            source.getChild(name).apply { createNewFile() }.writeBytes(content)
        }

        val archive = FileX(context, workingFolder, "gallery.zip")

        packArchive(archive, files.keys.map { source.getChild(it) })

        assertEquals(files.keys, unpackArchive(archive, destination))

        files.forEach { (name, content) ->
            assertArrayEquals(name, content, destination.getChild(name).readBytes())
        }
    }

    @Test
    fun readsASingleEntryWithoutUnpacking() {
        val source = folder("source")

        val metadata = """{"galleryBlock":null}""".toByteArray()

        source.getChild(".metadata").apply { createNewFile() }.writeBytes(metadata)
        source.getChild("00.webp").apply { createNewFile() }.writeBytes(byteArrayOf(1, 2))

        val archive = FileX(context, workingFolder, "gallery.zip")

        packArchive(archive, listOf(source.getChild(".metadata"), source.getChild("00.webp")))

        assertArrayEquals(metadata, readArchiveEntry(archive, ".metadata"))
        assertNull(readArchiveEntry(archive, ".nothing"))
    }

    /**
     * The round trip a gallery saved as an archive makes: packed once it is
     * complete, and read back out of the zip the next time it is opened.
     */
    @Test
    fun packsAGalleryAndRestoresItIntoTheCache(): Unit = runBlocking {
        val downloadManager = DownloadManager.getInstance(context)
        downloadManager.replaceDownloadFolders(mapOf(GALLERY_ID to "gallery.zip"))

        val pages = listOf(
            "00.webp" to ByteArray(2048) { it.toByte() },
            "01.webp" to byteArrayOf(4, 5, 6),
        )

        val cache = Cache.getInstance(context, GALLERY_ID)
        cache.setMetadata {
            it.galleryBlock = GalleryBlock(GALLERY_ID, "", emptyList(), "Offline", emptyList(),
                emptyList(), "imageset", "", emptyList())
            it.imageList = MutableList(pages.size) { null }
        }
        pages.forEachIndexed { index, (name, content) -> cache.putImage(index, name, content) }

        assertTrue(cache.saveToArchive(keepImages = false))

        val archive = downloadManager.getDownloadArchive(GALLERY_ID)
        assertTrue(archive != null && archive.exists())

        // The cover is what the downloads list draws, so it stays behind.
        assertTrue(cache.cacheFolder.getChild("00.webp").exists())
        assertFalse(cache.cacheFolder.getChild("01.webp").exists())

        assertTrue(clearIdleCache(context, GALLERY_ID))
        assertEquals("Offline", cachedTitle(context, GALLERY_ID))

        val reopened = Cache.getInstance(context, GALLERY_ID)
        assertEquals("Offline", reopened.getGalleryBlock()?.title)
        assertTrue(reopened.restoreFromArchive())
        assertEquals(pages.map { it.first }, reopened.metadata.imageList)

        pages.forEachIndexed { index, (name, content) ->
            assertArrayEquals(name, content, reopened.getImage(index)?.readBytes())
        }
    }

    @Test
    fun leavesAGallerySavedAsAFolderAlone(): Unit = runBlocking {
        DownloadManager.getInstance(context).replaceDownloadFolders(mapOf(GALLERY_ID to "gallery"))

        val cache = Cache.getInstance(context, GALLERY_ID)

        assertFalse(cache.restoreFromArchive())
        assertFalse(cache.saveToArchive(keepImages = false))
    }

    private suspend fun stagedGallery(): Cache {
        val cache = Cache.getInstance(context, GALLERY_ID)
        cache.setMetadata {
            it.galleryBlock = GalleryBlock(GALLERY_ID, "", emptyList(), "Test", emptyList(),
                emptyList(), "imageset", "", emptyList())
            it.imageList = MutableList(2) { null }
        }
        cache.putImage(0, "00.webp", byteArrayOf(1, 2, 3))
        cache.putImage(1, "01.webp", byteArrayOf(4, 5, 6))
        return cache
    }

    @Test
    fun failedArchivePublicationKeepsEveryPageAndAllowsRetry(): Unit = runBlocking {
        val cache = stagedGallery()
        DownloadManager.getInstance(context).replaceDownloadFolders(mapOf(GALLERY_ID to "gallery.zip"))
        val obstruction = File(workingFolder, "gallery.zip").apply { mkdir() }

        val result = runCatching { cache.saveToArchive(keepImages = false) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertFalse(cache.restoreFromArchive())
        assertTrue(Cache.hasPendingSave(context, GALLERY_ID))
        assertTrue(workingFolder.listFiles().orEmpty().none { it.name.endsWith(".part") })
        assertArrayEquals(byteArrayOf(4, 5, 6), cache.getImage(1)?.readBytes())

        assertTrue(obstruction.delete())
        assertTrue(cache.saveToArchive(keepImages = false))
        assertTrue(cache.downloadArchive!!.isSavedArchive())
        assertFalse(Cache.hasPendingSave(context, GALLERY_ID))
        assertTrue(cache.restoreFromArchive())
        assertArrayEquals(byteArrayOf(4, 5, 6), cache.getImage(1)?.readBytes())
    }

    @Test
    fun failedCopyKeepsSourcesAcrossRestartAndRepairsShortDestinations(): Unit = runBlocking {
        val cache = stagedGallery()
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "gallery"))
        val destination = File(workingFolder, "gallery").apply { mkdir() }
        val obstruction = File(destination, "01.webp").apply { mkdir() }

        assertTrue(runCatching { cache.reconcile() }.exceptionOrNull() is IOException)
        assertTrue(cache.cacheFolder.getChild("00.webp").isFile)
        assertTrue(cache.cacheFolder.getChild("01.webp").isFile)
        assertTrue(cache.cacheFolder.getChild(".metadata").isFile)
        assertTrue(Cache.hasPendingSave(context, GALLERY_ID))

        assertTrue(obstruction.delete())
        obstruction.writeBytes(byteArrayOf(4))
        Cache.instances.remove(GALLERY_ID)
        val reopened = Cache.getInstance(context, GALLERY_ID)
        assertArrayEquals(byteArrayOf(4, 5, 6), reopened.getImage(1)?.readBytes())
        assertTrue(manager.addDownloadFolder(GALLERY_ID))
        assertEquals(setOf(0, 1), reopened.reconcile())
        assertArrayEquals(byteArrayOf(4, 5, 6), obstruction.readBytes())
        assertFalse(reopened.cacheFolder.getChild("01.webp").exists())
        assertTrue(File(destination, ".metadata").isFile)
        assertFalse(Cache.hasPendingSave(context, GALLERY_ID))
    }

    @Test
    fun recoveryRejectsActiveSaveAndPreservesPausedZipReservation(): Unit = runBlocking {
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "pending.zip"))
        val queue = manager.queue
        queue.start(GALLERY_ID)
        try {
            assertTrue(runCatching { recoverDownloads(context) }.exceptionOrNull() is IOException)
            assertEquals("pending.zip", manager.downloadFolderMap[GALLERY_ID])
            queue.pause(GALLERY_ID, DownloadState.Downloading(1, 2))
            recoverDownloads(context)
            assertEquals("pending.zip", manager.downloadFolderMap[GALLERY_ID])
            assertFalse(manager.getDownloadArchive(GALLERY_ID)!!.exists())
        } finally {
            queue.remove(GALLERY_ID)
        }
    }

    @Test
    fun missingArchivePageProtectsLooseFiles(): Unit = runBlocking {
        val cache = stagedGallery()
        DownloadManager.getInstance(context).replaceDownloadFolders(mapOf(GALLERY_ID to "partial.zip"))
        val archive = cache.downloadArchive!!
        packArchive(archive, listOf(".metadata", "00.webp").map { cache.cacheFolder.getChild(it) })

        assertFalse(archive.isSavedArchive(GALLERY_ID))
        assertFalse(clearIdleCache(context, GALLERY_ID))
        assertArrayEquals(byteArrayOf(4, 5, 6), cache.getImage(1)?.readBytes())
    }

    @Test
    fun changingDestinationCannotPromotePagesOfAPausedZip(): Unit = runBlocking {
        val cache = stagedGallery()
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "pending.zip"))
        val queue = manager.queue
        queue.start(GALLERY_ID)
        queue.pause(GALLERY_ID, DownloadState.Downloading(1, 2))
        try {
            val other = File(workingFolder, "elsewhere").apply { mkdir() }
            settings.update { it.copy(downloadFolder = other.toUri().toString()) }
            assertFalse(manager.addDownloadFolder(GALLERY_ID))
            assertTrue(runCatching { cache.reconcile() }.exceptionOrNull() is IOException)
        } finally {
            settings.update { it.copy(downloadFolder = workingFolder.toUri().toString()) }
            queue.remove(GALLERY_ID)
        }
        assertArrayEquals(byteArrayOf(4, 5, 6), cache.getImage(1)?.readBytes())
    }

    @Test
    fun retryRepairsBrokenMetadataAndLeavesUnverifiedLegacyFilesAlone(): Unit = runBlocking {
        val cache = stagedGallery()
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "gallery"))
        val destination = File(workingFolder, "gallery").apply { mkdir() }
        assertEquals(setOf(0, 1), cache.reconcile())

        val primary = File(destination, ".metadata")
        primary.writeText("{")
        Cache.instances.remove(GALLERY_ID)
        assertTrue(manager.addDownloadFolder(GALLERY_ID))
        assertEquals(setOf(0, 1), Cache.getInstance(context, GALLERY_ID).reconcile())
        assertEquals(GALLERY_ID, decodeMetadata(primary.readText())?.galleryBlock?.id)

        assertTrue(File(destination, METADATA_BACKUP).delete())
        primary.writeText("{")
        Cache.instances.remove(GALLERY_ID)
        Cache.getInstance(context, GALLERY_ID).setMetadata { it.galleryBlock = cache.metadata.galleryBlock }
        assertTrue(manager.addDownloadFolder(GALLERY_ID))
        assertFalse(manager.downloadFolderMap[GALLERY_ID] == "gallery")
        assertEquals("{", primary.readText())
        assertArrayEquals(byteArrayOf(4, 5, 6), File(destination, "01.webp").readBytes())
    }

    private fun folder(name: String) =
        FileX(context, workingFolder, name).also { it.mkdirs() }
}

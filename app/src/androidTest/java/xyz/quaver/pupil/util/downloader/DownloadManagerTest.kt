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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import xyz.quaver.io.util.readBytes
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.Settings
import java.io.File
import java.util.UUID

private const val GALLERY_ID = 999999998

@RunWith(AndroidJUnit4::class)
class DownloadManagerTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var workingFolder: File
    private lateinit var previousSettings: Settings

    @Before
    fun setUp() {
        previousSettings = settings.value
        workingFolder = File(context.cacheDir, "downloadManagerTest-" + UUID.randomUUID()).apply {
            check(mkdir())
        }

        settings.update {
            it.copy(downloadFolder = workingFolder.toUri().toString(), downloadFolderName = "", downloadArchive = false)
        }

        Cache.delete(context, GALLERY_ID)
    }

    @After
    fun tearDown() {
        Cache.delete(context, GALLERY_ID)
        settings.update {
            it.copy(
                downloadFolder = previousSettings.downloadFolder,
                downloadFolderName = previousSettings.downloadFolderName,
                downloadArchive = previousSettings.downloadArchive,
            )
        }

        workingFolder.deleteRecursively()
    }

    @Test
    fun savesIntoAFolderWhoseNameHasAPercentSign() = savesInto("[3060250] Fuyuko-chan to 120% Icha Love")

    @Test
    fun savesIntoAFolderWhoseNameLooksPercentEncoded() = savesInto("[1] 100%41")

    private val block = GalleryBlock(
        id = GALLERY_ID,
        galleryUrl = "",
        thumbnails = emptyList(),
        title = "Gallery",
        artists = emptyList(),
        series = emptyList(),
        type = "imageset",
        language = "japanese",
        relatedTags = emptyList(),
    )

    @Test
    fun mountedLaterLoadsOriginalIndexAndKeepsTheSelectedQueue(): Unit = runBlocking {
        val manager = DownloadManager.getInstance(context)
        val selected = File(workingFolder, "card")
        val uri = selected.toUri().toString()
        settings.update { it.copy(downloadFolder = uri) }
        val queue = manager.queue
        queue.start(GALLERY_ID)
        try {
            assertFalse(manager.refreshDownloadFolder())
            assertTrue(manager.downloadFolderMap.isEmpty())
            assertFalse(manager.addDownloadFolder(GALLERY_ID))
            assertFalse(manager.deleteDownloadFolder(GALLERY_ID))
            assertFalse(selected.exists())
            assertEquals(uri, settings.value.downloadFolder)
            assertTrue(manager.isPending(GALLERY_ID))

            assertTrue(selected.mkdir())
            val initial = mapOf(GALLERY_ID to "book.zip")
            val record = File(selected, ".download").apply { writeText(Json.encodeToString(initial)) }
            assertEquals(initial, manager.downloadFolderMap)
            assertTrue(manager.queue === queue)
            assertTrue(manager.isPending(GALLERY_ID))

            val detached = File(workingFolder, "detached")
            assertTrue(selected.renameTo(detached))
            assertFalse(manager.refreshDownloadFolder())
            assertEquals(initial, manager.downloadFolderMap)
            assertFalse(manager.deleteDownloadFolder(GALLERY_ID))
            assertFalse(selected.exists())
            assertTrue(detached.renameTo(selected))
            assertTrue(manager.refreshDownloadFolder())
            assertEquals(initial, manager.downloadFolderMap)
            assertEquals(Json.encodeToString(initial), record.readText())
        } finally {
            queue.remove(GALLERY_ID)
        }
    }

    @Test
    fun invalidProviderNeverBorrowsTheDefaultFolderOrAnotherIndex(): Unit = runBlocking {
        val manager = DownloadManager.getInstance(context)
        val local = settings.value.downloadFolder
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "book.zip"))
        val badUri = "content://offline.example/invalid"
        settings.update { it.copy(downloadFolder = badUri) }
        assertFalse(manager.refreshDownloadFolder())
        assertFalse(manager.isSaved(GALLERY_ID))
        assertFalse(manager.addDownloadFolder(GALLERY_ID))
        assertFalse(manager.deleteDownloadFolder(GALLERY_ID))
        assertEquals(badUri, settings.value.downloadFolder)
        settings.update { it.copy(downloadFolder = local) }
        assertEquals(mapOf(GALLERY_ID to "book.zip"), manager.downloadFolderMap)
    }

    @Test
    fun unreadableIndexIsNotReplacedWithAnEmptyOne() {
        val manager = DownloadManager.getInstance(context)
        val index = File(workingFolder, ".download").apply { writeText("{") }
        assertFalse(manager.refreshDownloadFolder())
        assertTrue(runCatching { manager.restoreDownloadOrder() }.isFailure)
        assertEquals("{", index.readText())
        val initial = mapOf(GALLERY_ID to "book")
        assertTrue(manager.replaceRecoveredFolders(manager.downloadFolder, manager.downloadFolderMap, initial))
        assertEquals(initial, manager.downloadFolderMap)
        assertEquals(Json.encodeToString(initial), index.readText())
    }

    @Test
    fun legacyBlankIndexNeverResolvesToTheDownloadRoot() {
        File(workingFolder, ".download").writeText(Json.encodeToString(mapOf(GALLERY_ID to "", 2 to "other")))
        val other = File(workingFolder, "other").apply { mkdir() }
        val page = File(other, "0.webp").apply { writeText("keep") }

        val manager = DownloadManager.getInstance(context)
        assertEquals(workingFolder.canonicalFile, manager.downloadFolder.canonicalFile)
        assertNull(manager.getDownloadFolder(GALLERY_ID))
        manager.deleteDownloadFolder(GALLERY_ID)
        assertEquals("keep", page.readText())
        assertEquals(mapOf(2 to "other"), manager.downloadFolderMap)
    }

    @Test
    fun ignoresAnIndexPointingAtAnotherGallery() {
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "other"))
        val folder = File(workingFolder, "other").apply { mkdir() }
        val metadata = Metadata(galleryBlock = block.copy(id = 2), imageList = mutableListOf("0.webp"))
        File(folder, ".metadata").writeText(Json.encodeToString(metadata))
        val page = File(folder, "0.webp").apply { writeText("keep") }

        assertFalse(manager.deleteDownloadFolder(GALLERY_ID))
        assertTrue(manager.isSaved(GALLERY_ID))
        assertEquals("keep", page.readText())
        assertTrue(File(folder, ".metadata").exists())
    }

    @Test
    fun onlyRemovesOwnedPagesOfAPartlySavedGallery(): Unit = runBlocking {
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "gallery"))
        val folder = File(workingFolder, "gallery").apply { mkdir() }
        val metadata = Metadata(galleryBlock = block, imageList = mutableListOf("0.webp", null, "../2.webp"))
        File(folder, ".metadata").writeText(Json.encodeToString(metadata))
        val owned = File(folder, "0.webp").apply { writeText("page") }
        val other = File(folder, "other").apply { mkdir() }
        val nested = File(other, "0.webp").apply { writeText("keep") }
        val sibling = File(workingFolder, "2.webp").apply { writeText("keep") }

        assertTrue(manager.addDownloadFolder(GALLERY_ID))
        assertTrue(manager.deleteDownloadFolder(GALLERY_ID))
        assertFalse(manager.isSaved(GALLERY_ID))
        assertFalse(owned.exists())
        assertEquals("keep", nested.readText())
        assertEquals("keep", sibling.readText())
    }

    @Test
    fun failureKeepsTheIndexAndRecordForRetry() {
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "book"))
        val folder = File(workingFolder, "book").apply { mkdir() }
        val metadata = Metadata(galleryBlock = block, imageList = mutableListOf("0.webp", "1.webp"))
        val primary = File(folder, ".metadata").apply { writeText(Json.encodeToString(metadata)) }
        val page = File(folder, "0.webp").apply { writeText("page") }
        val obstruction = File(folder, "1.webp").apply { mkdir() }
        val index = File(workingFolder, ".download").readText()

        assertFalse(manager.deleteDownloadFolder(GALLERY_ID))
        assertTrue(manager.isSaved(GALLERY_ID))
        assertEquals(index, File(workingFolder, ".download").readText())
        assertTrue(primary.isFile && page.isFile && obstruction.isDirectory)

        assertTrue(obstruction.delete())
        assertTrue(manager.deleteDownloadFolder(GALLERY_ID))
        assertFalse(folder.exists())
        assertFalse(manager.isSaved(GALLERY_ID))
    }

    @Test
    fun damagedZipIsNotSilentlyRemovedFromTheList() {
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "book.zip"))
        val zip = File(workingFolder, "book.zip").apply { writeText("incomplete") }
        assertFalse(manager.deleteDownloadFolder(GALLERY_ID))
        assertTrue(manager.isSaved(GALLERY_ID))
        assertEquals("incomplete", zip.readText())
        assertTrue(zip.delete())
        assertTrue(manager.deleteDownloadFolder(GALLERY_ID))
        assertFalse(manager.isSaved(GALLERY_ID))
    }

    @Test
    fun cancellingAnUnpublishedArchiveRemovesOnlyItsReservation() {
        val manager = DownloadManager.getInstance(context)
        manager.replaceDownloadFolders(mapOf(GALLERY_ID to "pending.zip"))
        val queue = manager.queue
        queue.start(GALLERY_ID)
        try {
            assertTrue(manager.deleteDownloadFolder(GALLERY_ID))
            assertFalse(manager.isSaved(GALLERY_ID))
        } finally {
            queue.remove(GALLERY_ID)
        }
    }

    @Test
    fun blankPatternAvoidsExistingAndRegisteredNames(): Unit = runBlocking {
        val manager = DownloadManager.getInstance(context)
        val existing = File(workingFolder, "[$GALLERY_ID]").apply { mkdir() }
        manager.replaceDownloadFolders(mapOf(2 to "[$GALLERY_ID] ($GALLERY_ID)"))
        Cache.getInstance(context, GALLERY_ID).setMetadata {
            it.galleryBlock = block
            it.galleryBlockFetchedAt = System.currentTimeMillis()
        }
        assertTrue(manager.addDownloadFolder(GALLERY_ID))
        assertEquals("[$GALLERY_ID] ($GALLERY_ID-2)", manager.getDownloadFolder(GALLERY_ID)?.name)
        assertTrue(existing.isDirectory)
    }

    private fun savesInto(name: String): Unit = runBlocking {
        DownloadManager.getInstance(context).replaceDownloadFolders(mapOf(GALLERY_ID to name))

        val content = byteArrayOf(1, 2, 3)

        val cache = Cache.getInstance(context, GALLERY_ID)
        cache.setMetadata { it.imageList = MutableList(1) { null } }
        cache.putImage(0, "0.webp", content)

        val written = File(File(workingFolder, name), "0.webp")
        assertTrue(written.path, written.exists())
        assertArrayEquals(content, cache.getImage(0)?.readBytes())
    }
}

/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2020  tom5079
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

package xyz.quaver.pupil.services

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.*
import xyz.quaver.pupil.hitomi.HitomiResponseException
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.hitomi.hitomiClient
import xyz.quaver.pupil.hitomi.imageUrlFromImage
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.ui.ReaderActivity
import xyz.quaver.pupil.util.*
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadQueue
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.GalleryAccess
import xyz.quaver.pupil.util.downloader.GalleryLookupFailure
import xyz.quaver.pupil.util.downloader.ImageProgress
import xyz.quaver.pupil.util.downloader.InvalidDownload
import xyz.quaver.pupil.util.downloader.PendingDownload
import xyz.quaver.pupil.util.downloader.QueueMove
import xyz.quaver.pupil.util.downloader.RepairNetworkFailure
import xyz.quaver.pupil.util.downloader.SAVE_SLOTS
import xyz.quaver.pupil.util.downloader.SpaceReservation
import xyz.quaver.pupil.util.downloader.SpaceShortage
import xyz.quaver.pupil.util.downloader.TransferRequest
import xyz.quaver.pupil.util.downloader.TransferStatus
import xyz.quaver.pupil.util.downloader.archivedMetadata
import xyz.quaver.pupil.util.downloader.canStartVerification
import xyz.quaver.pupil.util.downloader.decodeMetadata
import xyz.quaver.pupil.util.downloader.defaultPageName
import xyz.quaver.pupil.util.downloader.imageName
import xyz.quaver.pupil.util.downloader.isArchiveName
import xyz.quaver.pupil.util.downloader.isReadablePage
import xyz.quaver.pupil.util.downloader.isSavedArchive
import xyz.quaver.pupil.util.downloader.message
import xyz.quaver.pupil.util.downloader.readablePages
import xyz.quaver.pupil.util.downloader.reserveDownloadSpace
import xyz.quaver.pupil.util.downloader.verifyDownload

class DownloadService : Service() {

    //region Notification
    private val notificationManager by lazy {
        NotificationManagerCompat.from(this)
    }

    private val serviceNotification by lazy {
        NotificationCompat.Builder(this, "downloader")
            .setContentTitle(getString(R.string.downloader_running))
            .setProgress(0, 0, false)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
    }

    private val notification = ConcurrentHashMap<Int, NotificationCompat.Builder?>()

    private fun initNotification(galleryID: Int, saving: Boolean) {
        val intent = Intent(this, ReaderActivity::class.java)
            .putExtra("galleryID", galleryID)

        val pendingIntent = TaskStackBuilder.create(this).run {
            addNextIntentWithParentStack(intent)
            getPendingIntent(galleryID, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        }
        val action =
            NotificationCompat.Action.Builder(0, getText(if (saving) R.string.download_pause else android.R.string.cancel),
                PendingIntent.getService(
                    this,
                    galleryID,
                    Intent(this, DownloadService::class.java)
                        .putExtra(KEY_COMMAND, if (saving) COMMAND_PAUSE else COMMAND_CANCEL)
                        .putExtra(KEY_ID, galleryID),
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0),
            ).build()

        notification[galleryID] = NotificationCompat.Builder(this, "download").apply {
            setContentTitle(getString(R.string.reader_loading))
            setContentText(getString(R.string.reader_notification_text))
            setSmallIcon(R.drawable.ic_notification)
            setContentIntent(pendingIntent)
            addAction(action)
            setProgress(0, 0, true)
            setOngoing(true)
        }

        notify(galleryID, requestedSave = saving)
    }

    @SuppressLint("RestrictedApi", "MissingPermission")
    private fun notify(galleryID: Int, requestedSave: Boolean = false) {
        val notification = notification[galleryID] ?: return

        if (!checkNotificationEnabled(this)) return

        // Preparing keeps the indeterminate bar initNotification set: there is no
        // image count to put on it yet.
        when (val state = Downloads.state(galleryID)) {
            is DownloadState.Complete -> {
                notification
                    .setContentText(manager.queue.lastChecks[galleryID]?.takeIf {
                        manager.queue.items[galleryID]?.verifying == true
                    }?.let { getString(R.string.download_verified, 1, it) }
                        ?: getString(R.string.reader_notification_complete))
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .mActions.clear()

                notificationManager.cancel(galleryID)
            }
            is DownloadState.Downloading ->
                notification
                    .setProgress(state.total, state.completed, false)
                    .setContentText("${state.completed}/${state.total}")

            is DownloadState.Packing ->
                notification
                    .setProgress(0, 0, true)
                    .setContentText(getString(R.string.download_packing))

            is DownloadState.Failed ->
                notification
                    .setContentText(getString(state.reason.message()))
                    .setProgress(0, 0, false)
                    .setOngoing(false)
                    .mActions.clear()

            else -> Unit
        }

        if (requestedSave || DownloadManager.getInstance(this).isSaved(galleryID) || galleryID == Downloads.priority)
            notification.let { notificationManager.notify(galleryID, it.build()) }
        else
            notificationManager.cancel(galleryID)
    }
    //endregion

    //region Image fetching
    private suspend fun fetchImage(galleryID: Int, index: Int, url: String, retry: ImageRetry): ByteArray =
        retry.fetch {
            hitomiClient.getImage(url) { bytesRead, contentLength ->
                if (contentLength != null && contentLength > 0L)
                    Downloads.advance(galleryID, index, bytesRead.toFloat() / contentLength)
            }
        }

    /** An image that did not land, and what to tell the user about it. */
    private class ImageFailure(val reason: DownloadFailure, cause: Throwable) : IOException(cause)

    /**
     * A disk with no room reports it as the errno behind the write, or as a plain
     * message from `createNewFile`, depending on which of the two runs out first.
     */
    private fun Throwable.isOutOfSpace(): Boolean =
        generateSequence(this) { it.cause }.take(CAUSE_DEPTH).any { failure ->
            (failure as? ErrnoException)?.errno == OsConstants.ENOSPC ||
                failure.message?.contains("ENOSPC") == true ||
                failure.message?.contains("No space left on device") == true
        }

    private suspend fun downloadImage(
        galleryID: Int, index: Int, url: String, total: Int, retry: ImageRetry, space: SpaceReservation,
    ) {
        val image = try {
            fetchImage(galleryID, index, url, retry)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw ImageFailure(DownloadFailure.NETWORK, e)
        }

        val worker = currentCoroutineContext()
        worker.ensureActive()
        if (!image.isReadablePage { worker.ensureActive() })
            throw ImageFailure(DownloadFailure.NETWORK, IOException("Invalid page image"))
        val ext = url.substringBefore('?').substringAfterLast('.')

        try {
            Cache.getInstance(this, galleryID)
                .putImage(index, defaultPageName(index, total, ext), image)
            space.pageSaved(index, image.size.toLong())
        } catch (e: Exception) {
            throw ImageFailure(
                if (e.isOutOfSpace()) DownloadFailure.OUT_OF_SPACE else DownloadFailure.STORAGE,
                e,
            )
        }

        currentCoroutineContext().ensureActive()
        Downloads.complete(galleryID, index)
        notify(galleryID)
    }
    //endregion

    //region Downloader
    private val downloadScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val manager by lazy { DownloadManager.getInstance(applicationContext) }
    // The queue grants turns. Also bound workers still flushing after cancellation.
    private val saveSlots = Semaphore(SAVE_SLOTS)
    // The old queue entry stays visible until moving its files has succeeded.
    // Stale controls and batch commands must never cancel or replace that move.
    private val removing = mutableSetOf<Int>()
    private val priorityGallery = MutableStateFlow(0)
    private var lastStartId = 0

    // An older request can finish last. Only the most recent start id can stop
    // this service, even if that command was a pause or a duplicate.
    @Synchronized
    private fun stopIfIdle() {
        if (lastStartId > 0 && downloadJobs.isEmpty()) stopSelf(lastStartId)
    }

    private fun clearNotification(id: Int) {
        notification.remove(id)
        notificationManager.cancel(id)
    }

    @Synchronized
    private fun pause(id: Int) {
        if (manager.queue.pause(id, Downloads.state(id))) stopPaused(id)
    }

    private fun stopPaused(id: Int) {
        downloadJobs[id]?.cancel()
        Downloads.paused(id)
        clearNotification(id)
    }

    @Synchronized
    private fun cancelVerification(id: Int) {
        val queue = manager.queue
        if (queue.items[id]?.verifying != true) return
        // Cancel the inspection only. The saved work is still owned by the library.
        queue.remove(id)
        downloadJobs[id]?.cancel()
        clearNotification(id)
        Downloads.forget(id)
    }

    @Synchronized
    private fun cancel(id: Int) {
        // A reader may have closed while an explicit save was still waiting
        // for a folder. Its stale cache-cancel command must not cancel that save.
        if (id in removing || manager.isPending(id) || manager.isSaved(id)) return
        downloadJobs[id]?.cancel()
        Downloads.forget(id)
        clearNotification(id)
    }

    @Synchronized
    private fun runGallery(
        id: Int,
        save: Boolean = false,
        verifying: Boolean = false,
        reader: Boolean = false,
        first: Boolean = false,
        onFolderChanged: () -> Unit = {},
        action: suspend () -> Unit,
    ) {
        val queue = manager.queue
        val job = downloadScope.launch(start = CoroutineStart.LAZY) {
            if (save) queue.awaitSlot(id)
            GalleryAccess.run(id) {
                currentCoroutineContext().ensureActive()
                if (manager.queue === queue) action() else onFolderChanged()
            }
        }
        // Recovery rechecks hasJobs() under this same lock before publishing
        // the index. Publish the reservation before dispatching any work.
        synchronized(manager) { downloadJobs[id] = job }
        if (save) queue.start(id, verifying, reader, first)
        job.invokeOnCompletion {
            synchronized(this) {
                if (downloadJobs[id] === job) {
                    removing.remove(id)
                    // Also retire interrupted work that never entered GalleryAccess.
                    queue.finish(id, Downloads.state(id))
                    if (queue.items[id]?.status == TransferStatus.PAUSED) {
                        Downloads.paused(id)
                        clearNotification(id)
                    }
                    downloadJobs.remove(id, job)
                }
                stopIfIdle()
            }
        }
        job.start()
    }

    private fun removalFailed() {
        val app = applicationContext
        ContextCompat.getMainExecutor(app).execute {
            Toast.makeText(app, R.string.download_remove_failed, Toast.LENGTH_LONG).show()
        }
    }

    @Synchronized
    private fun remove(id: Int, deleteCache: Boolean, removeHistory: Boolean) {
        val queue = manager.queue
        // Save the latest progress for trash restoration before replacing the worker.
        if (queue.pause(id, Downloads.state(id))) Downloads.paused(id)
        downloadJobs[id]?.cancel()
        removing.add(id)
        clearNotification(id)
        runGallery(id, onFolderChanged = ::removalFailed) {
            val removed = if (deleteCache) manager.deleteDownloadFolder(id, deleteCache = true)
                else manager.moveToTrash(id)
            if (!removed) {
                removalFailed()
                return@runGallery
            }
            queue.remove(id)
            Downloads.forget(id)
            if (!deleteCache) TrashCleanupWorker.schedule(applicationContext)
            if (removeHistory) {
                ContextCompat.getMainExecutor(applicationContext).execute { removeFromHistory(id) }
            }
        }
    }

    /** Opening stopped work is strictly local. A failed repair may still have readable pages. */
    private suspend fun showAvailablePages(id: Int, task: PendingDownload, failedRepairIndex: Int? = null) {
        try {
            val cache = Cache.getInstance(this, id)
            if (task.verifying) {
                cache.readablePages(
                    onStart = { Downloads.begin(id, it, verifyDestination = true) },
                    onPage = { Downloads.complete(id, it) },
                )
            } else {
                val files = cache.metadata.imageList.orEmpty()
                Downloads.begin(id, files.size, verifyDestination = true)
                for (index in files.indices) {
                    currentCoroutineContext().ensureActive()
                    if (cache.getImage(index) != null) Downloads.complete(id, index)
                }
            }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            Crashlytics.recordException(failure)
        }
        currentCoroutineContext().ensureActive()
        Downloads.restoreStopped(id, task, failedRepairIndex)
    }

    @Synchronized
    private fun download(
        galleryID: Int,
        request: TransferRequest,
        priority: Boolean = false,
        first: Boolean = false,
        retryKey: String? = null,
    ) {
        if (galleryID in removing) return
        val queue = manager.queue
        if (retryKey != null && queue.retryableFailure(galleryID)?.retryKey != retryKey) return
        val pending = queue.items[galleryID]
        val previous = downloadJobs[galleryID]
        val save = request != TransferRequest.READ
        val checking = request.verifies(pending)
        if (request == TransferRequest.VERIFY && (!pending.canStartVerification(manager.isSaved(galleryID)) ||
                previous?.isActive == true)) {
            Toast.makeText(this, R.string.download_verify_busy, Toast.LENGTH_SHORT).show()
            return
        }
        if (manager.hasPendingSaveElsewhere(galleryID)) {
            if (save) {
                queue.failureHistory.record(
                    galleryID, DownloadState.Failed(DownloadFailure.OTHER_DESTINATION, 0, 0), verifying = checking
                )
                Toast.makeText(this, R.string.download_pending_elsewhere, Toast.LENGTH_LONG).show()
            }
            if (previous?.isActive != true) runGallery(galleryID) {
                showAvailablePages(galleryID, PendingDownload(
                    TransferStatus.FAILED, reason = DownloadFailure.OTHER_DESTINATION
                ))
            }
            return
        }
        if (previous?.isActive == true) {
            if (priority && pending?.waiting == true) queue.move(galleryID, pending, QueueMove.FIRST)
            // Promote a cache fill to a save. Cancellation can take a moment,
            // so the new worker waits for GalleryAccess before touching files.
            if (!save || pending?.status == TransferStatus.ACTIVE) return
            previous.cancel()
        }

        Downloads.preparing(galleryID)
        runGallery(galleryID, save, checking, reader = priority, first = first) {
            var repairing: Int? = null
            suspend fun transfer() {
                if (checking) verifyGallery(galleryID, queue) { repairing = it }
                else downloadGallery(galleryID, priority, save)
            }
            try {
                if (!save && pending != null && pending.status != TransferStatus.ACTIVE) {
                    // A 1.1.4 process could be killed while *reading* a complete
                    // ZIP, leaving a spurious paused entry for that archive.
                    retireCompleteZip(manager, queue, galleryID, pending, currentCoroutineContext()[Job]!!, opening = true)
                    queue.items[galleryID]?.let {
                        showAvailablePages(galleryID, it)
                        return@runGallery
                    }
                }
                currentCoroutineContext().ensureActive()
                if (save && !priority) {
                    saveSlots.withPermit {
                        if (manager.queue !== queue) return@withPermit
                        transfer()
                    }
                } else transfer()
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                val reason = storageFailure(failure)
                when {
                    // A reader opened during verification may need the surviving
                    // ZIP entries extracted before it can display them.
                    checking && Downloads.reading == galleryID -> showAvailablePages(
                        galleryID, PendingDownload(TransferStatus.FAILED, reason = reason, verifying = true), repairing
                    )
                    checking || failure is SpaceShortage -> Downloads.verificationFailed(galleryID, reason, repairing)
                    else -> Downloads.failed(galleryID, reason)
                }
                notify(galleryID, requestedSave = save)
            }
        }
    }

    private suspend fun verifyGallery(id: Int, queue: DownloadQueue, onRepairPage: (Int?) -> Unit) {
        initNotification(id, saving = true)
        val cache = Cache.getInstance(this, id)
        notification[id]?.setContentTitle(getString(R.string.download_verifying))
        val missing = manager.getDownloadArchive(id) ?: manager.getDownloadFolder(id)
        if (missing == null) throw InvalidDownload()
        if (!missing.exists()) {
            // The entire registered file or directory was removed externally.
            val name = manager.downloadFolderMap[id] ?: throw InvalidDownload()
            if (manager.downloadFolder.list()?.contains(name) != false) throw InvalidDownload()
            downloadGallery(id, priority = false, save = true)
            (Downloads.state(id) as? DownloadState.Complete)?.let { queue.checked(id, it.total) }
            return
        }
        var total = 0
        val retry = ImageRetry()
        val repaired = cache.verifyDownload(
            onStart = { count ->
                total = count
                Downloads.begin(id, count, verifyDestination = true)
            },
            onPage = { page ->
                Downloads.complete(id, page)
                if (page % 10 == 0 || page + 1 == total) notify(id)
            },
            onPacking = {
                notification[id]?.setContentText(getString(R.string.download_packing))?.setProgress(0, 0, true)
                notification[id]?.let { postProgress(id, it) }
            },
            onRepairPage = onRepairPage,
            fetch = { index, file ->
                fetchImage(id, index, hitomiClient.imageUrlFromImage(id, file, false), retry)
            },
        )
        currentCoroutineContext().ensureActive()
        if (queue !== manager.queue || !manager.isSaved(id)) throw InvalidDownload()
        if (Downloads.reading == id && cache.downloadArchive != null && !cache.restoreFromArchive())
            throw InvalidDownload()
        Downloads.finishFolder(id, true)
        queue.checked(id, repaired)
        notification[id]?.setContentTitle(getString(R.string.download_verify))
        notify(id, requestedSave = true)
    }

    @SuppressLint("MissingPermission")
    private fun postProgress(id: Int, builder: NotificationCompat.Builder) {
        if (checkNotificationEnabled(this)) notificationManager.notify(id, builder.build())
    }

    private suspend fun downloadGallery(galleryID: Int, priority: Boolean, save: Boolean) =
        SpaceReservation().use { downloadGallery(galleryID, priority, save, it) }

    private suspend fun downloadGallery(galleryID: Int, priority: Boolean, save: Boolean, space: SpaceReservation) {
        cleanCache(this)

        // A reader reopening a saved folder or unpacking a ZIP is not a save.
        // Only put it in the queue if missing pages actually need downloading.
        val existingDownload = manager.isSaved(galleryID)
        if (save || !existingDownload) initNotification(galleryID, saving = save)
        if (save && !manager.addDownloadFolder(galleryID))
            throw IOException("Unable to register download folder")

        var folder = manager.downloadFolderMap[galleryID]
        if (save && folder == null) throw IOException("Missing download reservation")
        if (folder != null && !manager.ownsReservation(galleryID, folder))
            throw IOException("Invalid download reservation")
        val archive = folder != null && isArchiveName(folder)
        val cache = Cache.getInstance(this, galleryID)
        val archived = archive && cache.restoreFromArchive()
        currentCoroutineContext().ensureActive()
        if (folder != null && archive && !archived) {
            val target = manager.getDownloadArchive(galleryID) ?: throw IOException("Lost ZIP destination")
            if (target.exists()) {
                // A reader cannot authorize replacing an existing archive.
                // Even an explicit retry keeps the previous file untouched.
                val worker = currentCoroutineContext()[Job]
                if (!save || !target.isFile ||
                    target.isSavedArchive(galleryID, cache.metadata, verifyContents = true) { worker?.ensureActive() }
                ) throw IOException("Cannot restore saved ZIP")
                folder = manager.reserveReplacementArchive(galleryID, folder)
            }
        }

        val galleryInfo = kotlin.runCatching { cache.getGalleryInfo() }.getOrElse { failure ->
            currentCoroutineContext().ensureActive()
            // Hitomi answering that it has no such gallery is the gallery being gone.
            // Hitomi not answering is not, so nothing is deleted over it.
            if ((failure as? HitomiResponseException)?.statusCode != NOT_FOUND) {
                Downloads.failed(galleryID, DownloadFailure.NETWORK)
                notify(galleryID, requestedSave = save)
                return
            }

            // Retrying a damaged download may need to fetch its metadata again.
            // A remote 404 says nothing about the value of the files already on disk.
            if (existingDownload) {
                Downloads.failed(galleryID, DownloadFailure.SOURCE_MISSING)
                notify(galleryID, requestedSave = save)
                return
            }

            // Torn down inline rather than through delete(), which would cancel this
            // very job and leave the state unset.
            notification.remove(galleryID)
            notificationManager.cancel(galleryID)

            if (folder != null && !manager.deleteDownloadFolder(galleryID)) {
                Downloads.failed(galleryID, DownloadFailure.STORAGE)
                removalFailed()
                return
            }
            if (!manager.hasPendingSaveElsewhere(galleryID)) Cache.delete(this, galleryID)
            Downloads.notFound(galleryID)
            return
        }

        // Compare against the captured name. A disappeared ZIP reservation
        // must never turn a save into an apparently successful cache fill.
        if (folder != null && !manager.ownsReservation(galleryID, folder))
            throw IOException("Lost download reservation")
        val present = cache.reconcile(verifyExisting = save)
        val total = galleryInfo.files.size
        // Legacy ZIPs can have a valid directory and CRC for an incomplete
        // image. Repack any replacement pages without overwriting the old ZIP.
        val needsArchive = archive && (!archived || (save && present.size < total))
        if (archived && needsArchive && folder != null)
            folder = manager.reserveReplacementArchive(galleryID, folder)
        if (!save && folder != null && (needsArchive || present.size < total)) {
            val worker = currentCoroutineContext()[Job]
            synchronized(this) {
                if (downloadJobs[galleryID] !== worker || worker?.isActive != true) return
                manager.queue.start(galleryID, reader = true)
            }
            initNotification(galleryID, saving = true)
        }
        Downloads.begin(galleryID, total, needsArchive, verifyDestination = folder != null)
        present.forEach { index -> Downloads.complete(galleryID, index) }
        val state = Downloads.state(galleryID)
        if (state is DownloadState.Downloading && state.completed < total) {
            if (folder != null) cache.reserveDownloadSpace(galleryInfo.files, present, needsArchive, space)
            notification[galleryID]?.setContentTitle(galleryInfo.displayTitle)
            notify(galleryID)
            // Park other workers between images without replaying their commands.
            if (priority) priorityGallery.value = galleryID
            try {
                downloadImages(galleryID, galleryInfo.getImageUrls(), space)
            } finally {
                if (priority) priorityGallery.compareAndSet(galleryID, 0)
            }
        }

        currentCoroutineContext().ensureActive()
        if (folder == null) {
            if (Downloads.state(galleryID) is DownloadState.Complete) notificationManager.cancel(galleryID)
            else notify(galleryID)
            return
        }
        if (Downloads.state(galleryID) is DownloadState.Packing) {
            saveArchive(cache, folder, space)
        } else {
            val valid = manager.ownsReservation(galleryID, folder) &&
                (!archive || manager.getDownloadArchive(galleryID)?.exists() == true)
            Downloads.finishFolder(galleryID, valid)
            notify(galleryID)
        }
    }

    private fun storageFailure(failure: Exception): DownloadFailure {
        if (failure is GalleryLookupFailure) return failure.reason
        if (failure is SpaceShortage) {
            val text = getString(
                if (failure.packing) R.string.download_space_zip else R.string.download_space_pages,
                byteToString(failure.required), byteToString(failure.available),
            )
            val app = applicationContext
            ContextCompat.getMainExecutor(app).execute { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
            return DownloadFailure.OUT_OF_SPACE
        }
        if (failure is InvalidDownload || failure is java.util.zip.ZipException) return DownloadFailure.INTEGRITY
        if (failure is RepairNetworkFailure) return DownloadFailure.NETWORK
        Crashlytics.recordException(failure)
        return if (failure.isOutOfSpace()) DownloadFailure.OUT_OF_SPACE else DownloadFailure.STORAGE
    }

    private suspend fun saveArchive(cache: Cache, folder: String, space: SpaceReservation) {
        val id = cache.galleryID
        val failure = try {
            if (manager.ownsReservation(id, folder) &&
                cache.saveToArchive(keepImages = id == Downloads.reading, space = space) &&
                manager.ownsReservation(id, folder) && manager.getDownloadArchive(id)?.exists() == true
            ) null else DownloadFailure.STORAGE
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            storageFailure(e)
        }
        Downloads.finishArchive(id, failure)
        notify(id)
    }

    /**
     * Fetches what [galleryID] is still missing, [concurrentImages] at a time, each
     * worker taking the image nearest the page being read.
     *
     * A queue of its own rather than every image at once: requests beyond the few
     * okhttp runs concurrently wait in its dispatcher in the order they were made,
     * where a reader that has turned to a later page can no longer overtake them.
     */
    private suspend fun downloadImages(galleryID: Int, urls: List<String>, space: SpaceReservation) = coroutineScope {
        // Already on disk, or past the image count the gallery info gave.
        val pending = urls.indices.filter {
            Downloads.imageProgress(galleryID, it) is ImageProgress.Downloading
        }

        val queue = ImageQueue(pending, urls.size)
        val retry = ImageRetry()

        // A device that has run out of room has none for the next image either, so
        // the rest of the gallery is given up rather than fetched to be thrown away.
        val outOfSpace = AtomicBoolean(false)

        repeat(minOf(concurrentImages(), pending.size)) {
            launch {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    priorityGallery.first { it == 0 || it == galleryID }
                    val index = queue.take(Downloads.focusOf(galleryID)) ?: break

                    if (outOfSpace.get()) {
                        Downloads.fail(galleryID, index, DownloadFailure.OUT_OF_SPACE, attempted = false)
                        continue
                    }
                    if (retry.unavailable) {
                        Downloads.fail(galleryID, index, DownloadFailure.NETWORK, attempted = false)
                        continue
                    }

                    kotlin.runCatching {
                        downloadImage(galleryID, index, urls[index], urls.size, retry, space)
                    }.onFailure { failure ->
                        currentCoroutineContext().ensureActive()
                        val reason =
                            (failure as? ImageFailure)?.reason ?: DownloadFailure.STORAGE

                        if (reason == DownloadFailure.OUT_OF_SPACE) outOfSpace.set(true)

                        Log.d("PUPILD", "DOWNLOAD FAILED $galleryID $index, $failure")
                        Crashlytics.recordException(failure)

                        Downloads.fail(galleryID, index, reason)
                        notify(galleryID)
                    }
                }
            }
        }
    }

    /**
     * How many images of one gallery to have in flight, from the preference that caps
     * every request the app makes. Unlimited is a cap all the same here: filling
     * okhttp's queue is what settles the order before the reader can ask for another
     * page.
     */
    private fun concurrentImages(): Int =
        settings.value.maxConcurrentDownload.takeIf { it > 0 }
            ?: DEFAULT_CONCURRENT_IMAGES
    //endregion

    companion object {
        const val KEY_COMMAND = "COMMAND"   // String
        const val KEY_ID = "ID"             // Int
        const val KEY_PRIORITY = "PRIORITY" // Boolean
        const val KEY_SAVE = "SAVE"         // Boolean
        private const val KEY_REMOVE_HISTORY = "REMOVE_HISTORY"
        private const val KEY_DESTINATION = "DESTINATION"
        private const val KEY_RETRY = "RETRY"

        const val COMMAND_DOWNLOAD = "DOWNLOAD"
        private const val COMMAND_VERIFY = "VERIFY"
        private const val COMMAND_CANCEL_VERIFY = "CANCEL_VERIFY"
        const val COMMAND_CANCEL = "CANCEL"
        private const val COMMAND_PAUSE = "PAUSE"
        private const val COMMAND_RETRY_FAILED = "RETRY_FAILED"
        private const val COMMAND_RESUME = "RESUME"
        private const val COMMAND_PAUSE_ALL = "PAUSE_ALL"
        private const val COMMAND_RESUME_ALL = "RESUME_ALL"
        private const val COMMAND_RESUME_FIRST = "RESUME_FIRST"
        const val COMMAND_UNSAVE = "UNSAVE"
        const val COMMAND_DELETE = "DELETE"

        private const val NOT_FOUND = 404
        private const val CAUSE_DEPTH = 8
        private const val DEFAULT_CONCURRENT_IMAGES = 4

        /**
         * In-flight gallery downloads, keyed by gallery ID. Process-wide because
         * [DownloadManager] has to answer "is this downloading?" without the service.
         */
        private val downloadJobs = ConcurrentHashMap<Int, Job>()

        fun isDownloading(galleryID: Int) = downloadJobs.containsKey(galleryID)
        fun hasJobs() = downloadJobs.isNotEmpty()

        internal fun tryWhileIdle(galleryID: Int, block: () -> Boolean) =
            GalleryAccess.tryRun(galleryID) { !isDownloading(galleryID) && block() }

        private fun retireCompleteZip(
            manager: DownloadManager,
            queue: DownloadQueue,
            id: Int,
            task: PendingDownload,
            worker: Job,
            opening: Boolean = false,
        ) {
            if (task.verifying || task.status != TransferStatus.PAUSED || manager.queue !== queue || queue.items[id] !== task) return
            val archive = manager.getDownloadArchive(id) ?: return
            // A valid older edition of the same work can have fewer pages.
            // It must not retire newer staged work or expose it to eviction.
            val staged = File(manager.cacheDir, "imageCache/$id/.metadata")
            val expected = if (!staged.isFile) Cache.instances[id]?.metadata
            else decodeMetadata(staged.readText()) ?: run {
                // Older versions unpacked .metadata directly. An interruption
                // could leave it truncated, even before the first page landed.
                if (!opening || task.total != 0) return
                val contents = archive.archivedMetadata() ?: return
                val pages = contents.imageList?.toSet() ?: return
                val local = staged.parentFile?.list() ?: return
                if (local.any { imageName.matches(it) && it !in pages }) return
                contents
            }
            if (!archive.isSavedArchive(id, expected, verifyContents = true) { worker.ensureActive() }) return
            worker.ensureActive()
            synchronized(manager) {
                if (manager.queue === queue && manager.getDownloadArchive(id)?.uri == archive.uri)
                    queue.retireVerifiedArchive(id, task)
            }
        }

        /** Reconcile old paused ZIPs without unpacking them, fetching metadata or starting a save. */
        internal suspend fun recoverCompletedArchives(context: Context) = withContext(Dispatchers.IO) {
            val manager = DownloadManager.getInstance(context.applicationContext)
            val queue = manager.queue
            val worker = currentCoroutineContext()[Job]!!
            for ((id, task) in queue.items) {
                worker.ensureActive()
                if (task.status != TransferStatus.PAUSED) continue
                try {
                    tryWhileIdle(id) {
                        retireCompleteZip(manager, queue, id, task, worker)
                        true
                    }
                } catch (failure: Exception) {
                    worker.ensureActive()
                    Crashlytics.recordException(failure)
                }
            }
        }

        private fun command(context: Context, extras: Intent.() -> Unit) {
            ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java).apply(extras))
        }

        /** [save] registers the download folder before anything is fetched. */
        fun download(context: Context, galleryID: Int, priority: Boolean = false, save: Boolean = false) {
            command(context) {
                putExtra(KEY_COMMAND, COMMAND_DOWNLOAD)
                putExtra(KEY_PRIORITY, priority)
                putExtra(KEY_SAVE, save)
                putExtra(KEY_ID, galleryID)
            }
        }

        fun verify(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_VERIFY)
            putExtra(KEY_ID, galleryID)
            putExtra(KEY_DESTINATION, settings.value.downloadFolder)
        }

        fun cancelVerification(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_CANCEL_VERIFY)
            putExtra(KEY_ID, galleryID)
            putExtra(KEY_DESTINATION, settings.value.downloadFolder)
        }

        fun pause(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_PAUSE)
            putExtra(KEY_ID, galleryID)
        }

        fun resume(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_RESUME)
            putExtra(KEY_ID, galleryID)
        }

        fun pauseAll(context: Context) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_PAUSE_ALL)
            putExtra(KEY_DESTINATION, settings.value.downloadFolder)
        }

        fun resumeAll(context: Context) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_RESUME_ALL)
            putExtra(KEY_DESTINATION, settings.value.downloadFolder)
        }

        fun resumeFirst(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_RESUME_FIRST)
            putExtra(KEY_DESTINATION, settings.value.downloadFolder)
            putExtra(KEY_ID, galleryID)
        }

        fun retryFailed(context: Context) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_RETRY_FAILED)
            putExtra(KEY_DESTINATION, settings.value.downloadFolder)
        }

        internal fun retryAttempt(context: Context, queue: DownloadQueue, id: Int, key: String) {
            val folder = settings.value.downloadFolder
            if (DownloadManager.getInstance(context.applicationContext).queue !== queue ||
                queue.retryableFailure(id)?.retryKey != key) return
            command(context) {
                putExtra(KEY_COMMAND, COMMAND_RESUME)
                putExtra(KEY_DESTINATION, folder)
                putExtra(KEY_ID, id)
                putExtra(KEY_RETRY, key)
            }
        }

        fun unsave(context: Context, galleryID: Int, removeHistory: Boolean = false) {
            try {
                command(context) {
                    putExtra(KEY_COMMAND, COMMAND_UNSAVE)
                    putExtra(KEY_ID, galleryID)
                    putExtra(KEY_REMOVE_HISTORY, removeHistory)
                    putExtra(KEY_DESTINATION, settings.value.downloadFolder)
                }
            } catch (_: RuntimeException) {
                Toast.makeText(context, R.string.download_remove_failed, Toast.LENGTH_LONG).show()
            }
        }

        fun cancel(context: Context, galleryID: Int? = null) {
            command(context) {
                putExtra(KEY_COMMAND, COMMAND_CANCEL)
                galleryID?.let { putExtra(KEY_ID, it) }
            }
        }

        fun delete(context: Context, galleryID: Int) {
            command(context) {
                putExtra(KEY_COMMAND, COMMAND_DELETE)
                putExtra(KEY_ID, galleryID)
            }
        }
    }

    /**
     * Android refuses the promotion for a start that reached here from the
     * background, which a download notification outliving its process does: it
     * keeps its cancel action long after the app was last open. Stopping is what
     * clears the start's obligation to become foreground within five seconds.
     */
    private fun promoteToForeground(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.TIRAMISU) {
            startForeground(R.id.downloader_notification_id, serviceNotification.build())
        } else {
            startForeground(R.id.downloader_notification_id, serviceNotification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }.onFailure { failure ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || failure !is ForegroundServiceStartNotAllowedException)
            throw failure

        Crashlytics.recordException(failure)
    }.isSuccess

    @Synchronized
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent?.getStringExtra(KEY_COMMAND)
        val galleryID = intent?.getIntExtra(KEY_ID, -1) ?: -1

        val foreground = promoteToForeground()
        when {
            galleryID in removing -> Unit
            command == COMMAND_PAUSE && galleryID > 0 -> pause(galleryID)
            command == COMMAND_PAUSE_ALL -> {
                if (intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder)
                    manager.queue.pauseAll(removing, Downloads::state).forEach(::stopPaused)
            }
            foreground && command == COMMAND_RESUME_ALL -> {
                if (intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder)
                    for (id in manager.queue.ids(TransferStatus.PAUSED)) download(id, TransferRequest.RESUME)
            }
            foreground && command == COMMAND_RESUME_FIRST && galleryID > 0 -> {
                if (intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder &&
                    manager.queue.items[galleryID]?.status == TransferStatus.PAUSED)
                    download(galleryID, TransferRequest.RESUME, first = true)
            }
            command == COMMAND_CANCEL_VERIFY && galleryID > 0 -> {
                if (intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder)
                    cancelVerification(galleryID)
            }
            command == COMMAND_CANCEL -> {
                if (galleryID > 0) cancel(galleryID) else downloadJobs.keys.toList().forEach { cancel(it) }
            }
            galleryID > 0 && (command == COMMAND_UNSAVE || command == COMMAND_DELETE) -> {
                val folder = intent.getStringExtra(KEY_DESTINATION)
                if (!foreground || (folder != null && folder != settings.value.downloadFolder)) {
                    removalFailed()
                } else {
                    remove(galleryID, command == COMMAND_DELETE, intent.getBooleanExtra(KEY_REMOVE_HISTORY, false))
                }
            }
            foreground && command == COMMAND_RETRY_FAILED -> {
                if (intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder)
                    for (id in manager.queue.ids(TransferStatus.FAILED)) download(id, TransferRequest.RESUME)
            }
            foreground && galleryID > 0 -> when (command) {
                COMMAND_DOWNLOAD -> download(
                    galleryID,
                    if (intent.getBooleanExtra(KEY_SAVE, false)) TransferRequest.SAVE else TransferRequest.READ,
                    intent.getBooleanExtra(KEY_PRIORITY, false),
                )
                COMMAND_VERIFY -> if (intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder) {
                    download(galleryID, TransferRequest.VERIFY)
                }
                COMMAND_RESUME -> {
                    val key = intent.getStringExtra(KEY_RETRY)
                    if (manager.isPending(galleryID) &&
                        (key == null || intent.getStringExtra(KEY_DESTINATION) == settings.value.downloadFolder))
                        download(galleryID, TransferRequest.RESUME, retryKey = key)
                }
            }
        }
        lastStartId = startId
        stopIfIdle()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?) = null

    override fun onDestroy() {
        downloadScope.cancel()
    }
}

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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.log10
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import xyz.quaver.pupil.*
import xyz.quaver.pupil.hitomi.HitomiHttpException
import xyz.quaver.pupil.hitomi.HitomiResponseException
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.hitomi.hitomiClient
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.ui.ReaderActivity
import xyz.quaver.pupil.util.*
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.ImageProgress
import xyz.quaver.pupil.util.downloader.GalleryAccess
import xyz.quaver.pupil.util.downloader.TransferStatus
import xyz.quaver.pupil.util.downloader.message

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
                    .setContentText(getString(R.string.reader_notification_complete))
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
    /**
     * Hitomi answers 503 while it brings a subdomain up, so a retry there is expected
     * rather than exceptional and is not counted. Anything else gets [MAX_RETRY]
     * attempts before the image is given up on.
     */
    private suspend fun fetchImage(galleryID: Int, index: Int, url: String): ByteArray {
        var limit = MAX_RETRY

        while (true) {
            currentCoroutineContext().ensureActive()
            val attempt = kotlin.runCatching {
                hitomiClient.getImage(url) { bytesRead, contentLength ->
                    if (contentLength != null && contentLength > 0L)
                        Downloads.advance(galleryID, index, bytesRead.toFloat() / contentLength)
                }
            }

            attempt.getOrNull()?.let { return it }

            val failure = attempt.exceptionOrNull()

            if ((failure as? HitomiHttpException)?.status == SERVICE_UNAVAILABLE)
                delay(RETRY_DELAY)
            else if (--limit < 0)
                throw IOException("$galleryID $index $url", failure)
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

    private suspend fun downloadImage(galleryID: Int, index: Int, url: String, total: Int) {
        val image = try {
            fetchImage(galleryID, index, url)
        } catch (e: Exception) {
            throw ImageFailure(DownloadFailure.NETWORK, e)
        }

        currentCoroutineContext().ensureActive()
        val padding = ceil(log10(total.toFloat())).toInt()
        val ext = url.substringBefore('?').substringAfterLast('.')

        try {
            Cache.getInstance(this, galleryID)
                .putImage(index, "${index.toString().padStart(padding, '0')}.$ext", image)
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
        if (!manager.queue.pause(id, Downloads.state(id))) return
        downloadJobs[id]?.cancel()
        Downloads.paused(id)
        clearNotification(id)
    }

    @Synchronized
    private fun cancel(id: Int) {
        // A reader may have closed while an explicit save was still waiting
        // for a folder. Its stale cache-cancel command must not cancel that save.
        if (manager.isPending(id) || manager.isSaved(id)) return
        downloadJobs[id]?.cancel()
        Downloads.forget(id)
        clearNotification(id)
    }

    @Synchronized
    private fun runGallery(id: Int, action: suspend () -> Unit) {
        val job = downloadScope.launch(start = CoroutineStart.LAZY) {
            GalleryAccess.run(id) {
                currentCoroutineContext().ensureActive()
                action()
            }
        }
        downloadJobs[id] = job
        job.invokeOnCompletion {
            synchronized(this) {
                if (downloadJobs.remove(id, job) && manager.queue.items[id]?.status == TransferStatus.PAUSED) {
                    Downloads.paused(id)
                    clearNotification(id)
                }
                stopIfIdle()
            }
        }
        job.start()
    }

    @Synchronized
    private fun remove(id: Int, deleteCache: Boolean) {
        downloadJobs[id]?.cancel()
        val queue = manager.queue
        queue.remove(id)
        clearNotification(id)
        runGallery(id) {
            if (manager.queue !== queue) return@runGallery
            manager.deleteDownloadFolder(id)
            if (deleteCache) Cache.delete(this@DownloadService, id)
            Downloads.forget(id)
        }
    }

    @Synchronized
    private fun download(galleryID: Int, priority: Boolean = false, save: Boolean = false) {
        val queue = manager.queue
        val pending = queue.items[galleryID]
        val previous = downloadJobs[galleryID]
        if (previous?.isActive == true) {
            // Promote a cache fill to a save. Cancellation can take a moment,
            // so the new worker waits for GalleryAccess before touching files.
            if (!save || pending?.status == TransferStatus.ACTIVE) return
            previous.cancel()
        }

        if (!save && pending != null && pending.status != TransferStatus.ACTIVE) {
            // Opening a paused or failed save should not implicitly retry it. Restore
            // enough per-image state to display pages already on disk offline.
            runGallery(galleryID) {
                try {
                    val cache = Cache.getInstance(this@DownloadService, galleryID)
                    val files = cache.metadata.imageList.orEmpty()
                    Downloads.begin(galleryID, files.size)
                    for (index in files.indices) {
                        currentCoroutineContext().ensureActive()
                        if (cache.getImage(index) != null) Downloads.complete(galleryID, index)
                    }
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    Crashlytics.recordException(failure)
                }
                Downloads.restoreStopped(galleryID, pending)
            }
            return
        }

        val saving = save || manager.isSaved(galleryID)
        Downloads.preparing(galleryID)
        if (saving) queue.start(galleryID)
        runGallery(galleryID) {
            try {
                downloadGallery(galleryID, priority, save)
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                Downloads.failed(galleryID, storageFailure(failure))
                notify(galleryID, requestedSave = save)
            } finally {
                val worker = currentCoroutineContext()[Job]
                synchronized(this@DownloadService) {
                    if (saving && downloadJobs[galleryID] === worker)
                        queue.finish(galleryID, Downloads.state(galleryID))
                }
            }
        }
    }

    private suspend fun downloadGallery(galleryID: Int, priority: Boolean, save: Boolean) {
        cleanCache(this)

        initNotification(galleryID, saving = save || manager.isSaved(galleryID))
        if (save && !DownloadManager.getInstance(this).addDownloadFolder(galleryID))
            throw IOException("Unable to register download folder")

        val cache = Cache.getInstance(this, galleryID)

        // A gallery saved as an archive is read out of the cache like any other, so
        // it is unpacked back into it before anything asks what is on disk.
        val archived = cache.restoreFromArchive()

        val galleryInfo = kotlin.runCatching { cache.getGalleryInfo() }.getOrElse { failure ->
            currentCoroutineContext().ensureActive()
            // Hitomi answering that it has no such gallery is the gallery being gone.
            // Hitomi not answering is not, so nothing is deleted over it.
            if ((failure as? HitomiResponseException)?.statusCode != NOT_FOUND) {
                Downloads.failed(galleryID, DownloadFailure.NETWORK)
                notify(galleryID)
                return
            }

            // Torn down inline rather than through delete(), which would cancel this
            // very job and leave the state unset.
            notification.remove(galleryID)
            notificationManager.cancel(galleryID)

            DownloadManager.getInstance(this).deleteDownloadFolder(galleryID)
            Cache.delete(this, galleryID)

            Downloads.notFound(galleryID)
            return
        }

        // Brings over anything cached before the gallery became a download, and
        // answers which images are in the folder this job writes to.
        val present = cache.reconcile()

        val needsArchive = !archived && cache.downloadArchive != null
        Downloads.begin(galleryID, galleryInfo.files.size, needsArchive)
        present.forEach { index -> Downloads.complete(galleryID, index) }

        if (Downloads.state(galleryID) is DownloadState.Complete) {
            notificationManager.cancel(galleryID)
            return
        }

        notification[galleryID]?.setContentTitle(galleryInfo.displayTitle)
        notify(galleryID)
        if (Downloads.state(galleryID) is DownloadState.Packing) {
            saveArchive(cache)
            return
        }

        // Park other workers between images. Cancelling and replaying their
        // commands would lose a manual pause or restart an unsaved gallery.
        if (priority) priorityGallery.value = galleryID
        try {
            downloadImages(galleryID, galleryInfo.getImageUrls())
            currentCoroutineContext().ensureActive()
            if (Downloads.state(galleryID) is DownloadState.Packing) saveArchive(cache)
        } finally {
            if (priority) priorityGallery.compareAndSet(galleryID, 0)
        }
    }

    private fun storageFailure(failure: Exception): DownloadFailure {
        Crashlytics.recordException(failure)
        return if (failure.isOutOfSpace()) DownloadFailure.OUT_OF_SPACE else DownloadFailure.STORAGE
    }

    private suspend fun saveArchive(cache: Cache) {
        val id = cache.galleryID
        val failure = try {
            if (cache.saveToArchive(keepImages = id == Downloads.reading)) null else DownloadFailure.STORAGE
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
    private suspend fun downloadImages(galleryID: Int, urls: List<String>) = coroutineScope {
        // Already on disk, or past the image count the gallery info gave.
        val pending = urls.indices.filter {
            Downloads.imageProgress(galleryID, it) is ImageProgress.Downloading
        }

        val queue = ImageQueue(pending, urls.size)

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
                        Downloads.fail(galleryID, index, DownloadFailure.OUT_OF_SPACE)
                        continue
                    }

                    kotlin.runCatching {
                        downloadImage(galleryID, index, urls[index], urls.size)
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

        const val COMMAND_DOWNLOAD = "DOWNLOAD"
        const val COMMAND_CANCEL = "CANCEL"
        private const val COMMAND_PAUSE = "PAUSE"
        private const val COMMAND_RETRY_FAILED = "RETRY_FAILED"
        private const val COMMAND_RESUME = "RESUME"
        const val COMMAND_UNSAVE = "UNSAVE"
        const val COMMAND_DELETE = "DELETE"

        private const val MAX_RETRY = 10
        private const val RETRY_DELAY = 200L
        private const val SERVICE_UNAVAILABLE = 503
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

        fun pause(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_PAUSE)
            putExtra(KEY_ID, galleryID)
        }

        fun resume(context: Context, galleryID: Int) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_RESUME)
            putExtra(KEY_ID, galleryID)
        }

        fun retryFailed(context: Context) = command(context) {
            putExtra(KEY_COMMAND, COMMAND_RETRY_FAILED)
        }

        fun unsave(context: Context, galleryID: Int) {
            command(context) {
                putExtra(KEY_COMMAND, COMMAND_UNSAVE)
                putExtra(KEY_ID, galleryID)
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
        lastStartId = startId
        val command = intent?.getStringExtra(KEY_COMMAND)
        val galleryID = intent?.getIntExtra(KEY_ID, -1) ?: -1

        val foreground = promoteToForeground()
        when {
            command == COMMAND_PAUSE && galleryID > 0 -> pause(galleryID)
            command == COMMAND_CANCEL -> {
                if (galleryID > 0) cancel(galleryID) else downloadJobs.keys.toList().forEach { cancel(it) }
            }
            foreground && command == COMMAND_RETRY_FAILED -> {
                for (id in manager.queue.ids(TransferStatus.FAILED)) download(id, save = true)
            }
            foreground && galleryID > 0 -> when (command) {
                COMMAND_DOWNLOAD -> download(
                    galleryID,
                    intent.getBooleanExtra(KEY_PRIORITY, false),
                    intent.getBooleanExtra(KEY_SAVE, false),
                )
                COMMAND_RESUME -> if (manager.isPending(galleryID)) download(galleryID, save = true)
                COMMAND_UNSAVE, COMMAND_DELETE -> remove(galleryID, deleteCache = command == COMMAND_DELETE)
            }
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?) = null

    override fun onDestroy() {
        downloadScope.cancel()
    }
}

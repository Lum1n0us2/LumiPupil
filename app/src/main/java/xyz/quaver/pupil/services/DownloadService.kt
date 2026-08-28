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
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import xyz.quaver.pupil.*
import xyz.quaver.pupil.hitomi.HitomiHttpException
import xyz.quaver.pupil.hitomi.hitomiClient
import xyz.quaver.pupil.ui.ReaderActivity
import xyz.quaver.pupil.util.*
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadManager
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.log10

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

    private fun initNotification(galleryID: Int) {
        val intent = Intent(this, ReaderActivity::class.java)
            .putExtra("galleryID", galleryID)

        val pendingIntent = TaskStackBuilder.create(this).run {
            addNextIntentWithParentStack(intent)
            getPendingIntent(galleryID, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        }
        val action =
            NotificationCompat.Action.Builder(0, getText(android.R.string.cancel),
                PendingIntent.getService(
                    this,
                    R.id.notification_download_cancel_action.normalizeID(),
                    Intent(this, DownloadService::class.java)
                        .putExtra(KEY_COMMAND, COMMAND_CANCEL)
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

        notify(galleryID)
    }

    @SuppressLint("RestrictedApi", "MissingPermission")
    private fun notify(galleryID: Int) {
        val max = progress[galleryID]?.size ?: 0
        val progress = progress[galleryID]?.count { it == Float.POSITIVE_INFINITY } ?: 0

        val notification = notification[galleryID] ?: return

        if (!checkNotificationEnabled(this)) return

        if (isCompleted(galleryID)) {
            notification
                .setContentText(getString(R.string.reader_notification_complete))
                .setProgress(0, 0, false)
                .setOngoing(false)
                .mActions.clear()

            notificationManager.cancel(galleryID)
        } else
            notification
                .setProgress(max, progress, false)
                .setContentText("$progress/$max")

        if (DownloadManager.getInstance(this).getDownloadFolder(galleryID) != null || galleryID == priority)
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
            val attempt = kotlin.runCatching {
                hitomiClient.getImage(url) { bytesRead, contentLength ->
                    if (contentLength != null && contentLength > 0L)
                        progress[galleryID]?.let {
                            if (it[index].isFinite())
                                it[index] = bytesRead * 100F / contentLength
                        }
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

    private suspend fun downloadImage(galleryID: Int, index: Int, url: String) {
        val image = fetchImage(galleryID, index, url)

        val padding = ceil(progress[galleryID]?.size?.let { log10(it.toFloat()) } ?: 0F).toInt()
        val ext = Url(url).encodedPath.substringAfterLast('.')

        Cache.getInstance(this, galleryID)
            .putImage(index, "${index.toString().padStart(padding, '0')}.$ext", image)

        progress[galleryID]?.set(index, Float.POSITIVE_INFINITY)
        notify(galleryID)
    }
    //endregion

    //region Downloader
    /**
    * KEY
    *  primary galleryID
    *  secondary index
    * PRIMARY VALUE
    *  MutableList -> Download in progress
    *  null -> Loading / Gallery doesn't exist
    * SECONDARY VALUE
    *  0 <= value < 100 -> Download in progress
    *  Float.POSITIVE_INFINITY -> Download completed
    */
    val progress = ConcurrentHashMap<Int, MutableList<Float>>()
    var priority = 0

    fun isCompleted(galleryID: Int) = progress[galleryID]?.toList()?.all { it == Float.POSITIVE_INFINITY } == true

    private val downloadScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Stops the service only once nothing else is still downloading. */
    private fun stopIfIdle(startId: Int?) {
        if (startId != null && downloadJobs.values.none { it.isActive })
            stopSelf(startId)
    }

    fun cancel(startId: Int? = null) {
        downloadJobs.keys.toList().forEach { cancel(it) }

        progress.clear()
        notification.clear()
        notificationManager.cancelAll()

        stopIfIdle(startId)
    }

    fun cancel(galleryID: Int, startId: Int? = null) {
        downloadJobs.remove(galleryID)?.cancel()

        progress.remove(galleryID)
        notification.remove(galleryID)
        notificationManager.cancel(galleryID)

        stopIfIdle(startId)
    }

    fun delete(galleryID: Int, startId: Int? = null) = downloadScope.launch {
        cancel(galleryID)
        DownloadManager.getInstance(this@DownloadService).deleteDownloadFolder(galleryID)
        Cache.delete(this@DownloadService, galleryID)

        stopIfIdle(startId)
    }

    @Synchronized
    fun download(galleryID: Int, priority: Boolean = false, startId: Int? = null): Job {
        downloadJobs[galleryID]?.let { if (it.isActive) return it }

        val job = downloadScope.launch(start = CoroutineStart.LAZY) {
            downloadGallery(galleryID, priority)
        }

        downloadJobs[galleryID] = job
        job.invokeOnCompletion {
            downloadJobs.remove(galleryID, job)
            stopIfIdle(startId)
        }
        job.start()

        return job
    }

    private suspend fun downloadGallery(galleryID: Int, priority: Boolean) {
        cleanCache(this)

        val cache = Cache.getInstance(this, galleryID)

        initNotification(galleryID)

        val galleryInfo = cache.getGalleryInfo()

        // Gallery doesn't exist. Torn down inline rather than through delete(), which
        // would cancel this very job and leave progress unset.
        if (galleryInfo == null) {
            notification.remove(galleryID)
            notificationManager.cancel(galleryID)

            DownloadManager.getInstance(this).deleteDownloadFolder(galleryID)
            Cache.delete(this, galleryID)

            // An empty list is how the reader tells "not found" from "still loading".
            progress[galleryID] = mutableListOf()
            return
        }

        histories.add(galleryID)

        progress[galleryID] = MutableList(galleryInfo.files.size) { 0F }

        cache.metadata.imageList?.forEachIndexed { index, image ->
            progress[galleryID]?.set(index, if (image != null) Float.POSITIVE_INFINITY else 0F)
        }

        if (isCompleted(galleryID)) {
            if (DownloadManager.getInstance(this).getDownloadFolder(galleryID) != null)
                cache.moveToDownload()

            notificationManager.cancel(galleryID)
            return
        }

        notification[galleryID]?.setContentTitle(galleryInfo.title.ellipsize(32))
        notify(galleryID)

        // A priority gallery jumps the queue: everything else is parked and resumed after.
        val preempted = if (priority)
            downloadJobs.keys.filterNot { it == galleryID }.onEach { cancel(it) }
        else
            emptyList()

        coroutineScope {
            galleryInfo.getImageUrls().forEachIndexed { index, url ->
                if (progress[galleryID]?.get(index)?.isInfinite() != false) return@forEachIndexed

                launch {
                    kotlin.runCatching {
                        downloadImage(galleryID, index, url)
                    }.onFailure {
                        Log.d("PUPILD", "DOWNLOAD FAILED $galleryID $index, $it")
                        Crashlytics.recordException(it)
                    }
                }
            }
        }

        if (isCompleted(galleryID) && DownloadManager.getInstance(this).getDownloadFolder(galleryID) != null)
            cache.moveToDownload()

        preempted.forEach { download(it) }
    }
    //endregion

    companion object {
        const val KEY_COMMAND = "COMMAND"   // String
        const val KEY_ID = "ID"             // Int
        const val KEY_PRIORITY = "PRIORITY" // Boolean

        const val COMMAND_DOWNLOAD = "DOWNLOAD"
        const val COMMAND_CANCEL = "CANCEL"
        const val COMMAND_DELETE = "DELETE"

        private const val MAX_RETRY = 10
        private const val RETRY_DELAY = 200L
        private const val SERVICE_UNAVAILABLE = 503

        /**
         * In-flight gallery downloads, keyed by gallery ID. Process-wide because
         * [DownloadManager] has to answer "is this downloading?" without the service.
         */
        private val downloadJobs = ConcurrentHashMap<Int, Job>()

        fun isDownloading(galleryID: Int) = downloadJobs[galleryID]?.isActive == true

        private fun command(context: Context, extras: Intent.() -> Unit) {
            ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java).apply(extras))
        }

        fun download(context: Context, galleryID: Int, priority: Boolean = false) {
            command(context) {
                putExtra(KEY_COMMAND, COMMAND_DOWNLOAD)
                putExtra(KEY_PRIORITY, priority)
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.TIRAMISU) {
            startForeground(R.id.downloader_notification_id, serviceNotification.build())
        } else {
            startForeground(R.id.downloader_notification_id, serviceNotification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }

        when (intent?.getStringExtra(KEY_COMMAND)) {
            COMMAND_DOWNLOAD -> intent.getIntExtra(KEY_ID, -1).let { if (it > 0)
                download(it, intent.getBooleanExtra(KEY_PRIORITY, false), startId)
            }
            COMMAND_CANCEL -> intent.getIntExtra(KEY_ID, -1).let { if (it > 0) cancel(it, startId) else cancel(startId = startId) }
            COMMAND_DELETE -> intent.getIntExtra(KEY_ID, -1).let { if (it > 0) delete(it, startId) }
        }

        return START_NOT_STICKY
    }

    inner class Binder : android.os.Binder() {
        val service = this@DownloadService
    }

    private val binder = Binder()
    override fun onBind(p0: Intent?) = binder

    override fun onCreate() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.TIRAMISU) {
            startForeground(R.id.downloader_notification_id, serviceNotification.build())
        } else {
            startForeground(R.id.downloader_notification_id, serviceNotification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }

    override fun onDestroy() {
        downloadScope.cancel()
    }
}
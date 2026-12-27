package xyz.quaver.pupil.services

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.util.downloader.DownloadManager

/** Only the selected download folder may be changed. Offline drives wait for reconnection. */
class TrashCleanupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            clean(DownloadManager.getInstance(applicationContext))
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A periodic job will have another chance when the volume is available.
            Result.success()
        }
    }

    companion object {
        internal suspend fun clean(manager: DownloadManager, now: Long = System.currentTimeMillis()) {
            for (entry in manager.trashEntries()) {
                currentCoroutineContext().ensureActive()
                if (now >= entry.expiresAt) manager.purgeTrashed(entry)
            }
        }

        internal fun schedule(context: Context) {
            runCatching {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    "lumipupil-trash-cleanup",
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<TrashCleanupWorker>(1, TimeUnit.DAYS)
                        .setInitialDelay(1, TimeUnit.DAYS)
                        .build(),
                )
            }
        }
    }
}

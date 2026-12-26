package xyz.quaver.pupil.services

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import xyz.quaver.pupil.util.AutoBackupPlan
import xyz.quaver.pupil.util.AutoBackups
import xyz.quaver.pupil.util.BackupIssue

class AutoBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val result = try {
            AutoBackups.get(applicationContext).save()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            BackupIssue.SAVE
        }
        return when {
            result != BackupIssue.SAVE -> Result.success()
            runAttemptCount < 2 -> Result.retry()
            else -> Result.failure()
        }
    }

    companion object {
        internal const val WORK_NAME = "lumipupil-automatic-backup"

        fun sync(context: Context) {
            val backups = AutoBackups.get(context)
            CoroutineScope(Dispatchers.IO).launch {
                // A temporarily unavailable local store should not stop app startup.
                try {
                    backups.sync()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Leave any previous schedule intact until the next start.
                }
            }
        }

        internal suspend fun schedule(context: Context, plan: AutoBackupPlan) {
            val manager = WorkManager.getInstance(context)
            if (!plan.enabled) {
                manager.cancelUniqueWork(WORK_NAME).await()
                return
            }
            manager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AutoBackupWorker>(plan.days.toLong(), TimeUnit.DAYS).build(),
            ).await()
        }
    }
}

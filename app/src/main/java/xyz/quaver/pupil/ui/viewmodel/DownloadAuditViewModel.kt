package xyz.quaver.pupil.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.util.downloader.AuditFinding
import xyz.quaver.pupil.util.downloader.AuditIssue
import xyz.quaver.pupil.util.downloader.AuditProgress
import xyz.quaver.pupil.util.downloader.AuditReport
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadQueue
import xyz.quaver.pupil.util.downloader.auditDownloads
import xyz.quaver.pupil.util.downloader.canStartVerification

internal class AuditSession(val destination: DownloadQueue) {
    val progress = MutableStateFlow<AuditProgress?>(null)
    var result by mutableStateOf<Result<AuditReport>?>(null)
    var requested by mutableStateOf(emptySet<Int>())
}

internal class DownloadAuditViewModel(private val app: Application) : AndroidViewModel(app) {
    private val manager get() = DownloadManager.getInstance(app)
    private var job: Job? = null
    var session by mutableStateOf<AuditSession?>(null)
        private set

    fun start() {
        reset()
        val scan = AuditSession(manager.queue)
        session = scan
        job = viewModelScope.launch {
            scan.result = try {
                val report = withContext(Dispatchers.IO) {
                    manager.auditDownloads(scan.destination) { scan.progress.value = it }
                }
                Result.success(report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
    }

    fun reset() {
        job?.cancel()
        job = null
        session = null
    }

    // The permission dialog can outlive a folder switch, removal or another repair.
    fun repair(scan: AuditSession, item: AuditFinding): Boolean {
        val id = item.id
        if (session !== scan || manager.queue !== scan.destination || id in scan.requested ||
            item.issue != AuditIssue.DAMAGED || manager.downloadFolderMap[id] != item.destination ||
            !manager.queue.items[id].canStartVerification(true) || manager.hasPendingSaveElsewhere(id)
        ) return false
        DownloadService.verify(app, id)
        scan.requested += id
        return true
    }
}

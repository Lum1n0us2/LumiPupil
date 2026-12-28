package xyz.quaver.pupil.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.setMaxConcurrentRequests
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.AutoBackupPlan
import xyz.quaver.pupil.util.AutoBackupState
import xyz.quaver.pupil.util.AutoBackups
import xyz.quaver.pupil.util.BackupIssue
import xyz.quaver.pupil.util.BackupPart
import xyz.quaver.pupil.util.BackupReview
import xyz.quaver.pupil.util.BackupSelection
import xyz.quaver.pupil.util.BackupVerification
import xyz.quaver.pupil.util.currentBackup
import xyz.quaver.pupil.util.readBackup
import xyz.quaver.pupil.util.restoreBackup
import xyz.quaver.pupil.util.updateTranslations
import xyz.quaver.pupil.util.writeManualBackup

internal class BackupViewModel(private val app: Application) : AndroidViewModel(app) {
    var pending by mutableStateOf<BackupReview?>(null)
        private set
    var selected by mutableStateOf(BackupSelection())
    var busy by mutableStateOf(false)
        private set

    private val automatic = AutoBackups.get(app)
    val automaticState = automatic.state.catch { emit(AutoBackupState(issue = BackupIssue.SAVE)) }

    fun selectFolder(uri: Uri) = runTask(R.string.auto_backup_folder_error) {
        withContext(Dispatchers.IO) { automatic.selectFolder(uri) }
    }

    fun configureBackup(change: (AutoBackupPlan) -> AutoBackupPlan) = runTask(R.string.auto_backup_folder_error) {
        withContext(Dispatchers.IO) { automatic.configure(change) }
    }

    fun backupNow() = runTask(R.string.backup_save_failed) {
        val message = when (automatic.save()) {
            BackupIssue.NONE -> R.string.settings_backup_file_created
            BackupIssue.SAVE -> R.string.backup_save_failed
            BackupIssue.CLEANUP -> R.string.auto_backup_cleanup_error
        }
        Toast.makeText(app, message, Toast.LENGTH_LONG).show()
    }

    fun export(uri: Uri) = runTask(R.string.backup_save_failed) {
        val result = withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            val bytes = currentBackup().encode()
            val resolver = app.contentResolver
            writeManualBackup(bytes, resolver.openOutputStream(uri, "wt")) { resolver.openInputStream(uri) }
        }
        val message = when (result) {
            BackupVerification.VERIFIED -> R.string.backup_verified
            BackupVerification.UNVERIFIED -> R.string.backup_unverified
            BackupVerification.MISMATCH -> R.string.backup_mismatch
        }
        Toast.makeText(app, message, Toast.LENGTH_LONG).show()
    }

    fun preview(uri: Uri, favoritesOnly: Boolean) = runTask(R.string.backup_invalid_file) {
        pending = withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            val parsed = checkNotNull(app.contentResolver.openInputStream(uri)).use { readBackup(it, favoritesOnly) }
            BackupReview(currentBackup(), parsed)
        }
        selected = BackupSelection()
    }

    fun cancel() {
        pending = null
        selected = BackupSelection()
    }

    fun restore() {
        val review = pending ?: return
        val choices = selected
        val count = review.groups.sumOf { choices[it.part].count(it.incoming) }
        if (busy || count == 0) return
        pending = null
        selected = BackupSelection()
        runTask(R.string.settings_restore_failed) {
            restoreBackup(review.source, choices)
            val keys = choices[BackupPart.SETTINGS].filter(review.options)
            if ("maxConcurrentDownload" in keys) setMaxConcurrentRequests(settings.value.maxConcurrentDownload)
            if ("tagTranslation" in keys) updateTranslations()
            Toast.makeText(app, R.string.preview_restored, Toast.LENGTH_LONG).show()
            if ("nightMode" in keys) review.source.full?.let {
                AppCompatDelegate.setDefaultNightMode(it.nightMode.delegateMode)
            }
        }
    }

    private fun runTask(error: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(app, error, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
}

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
import xyz.quaver.pupil.util.BackupPreview
import xyz.quaver.pupil.util.currentBackup
import xyz.quaver.pupil.util.readBackup
import xyz.quaver.pupil.util.restoreBackup
import xyz.quaver.pupil.util.selectBackupFolder
import xyz.quaver.pupil.util.updateTranslations

internal class BackupViewModel(private val app: Application) : AndroidViewModel(app) {
    var pending by mutableStateOf<BackupPreview?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    private val automatic = AutoBackups.get(app)
    val automaticState = automatic.state.catch { emit(AutoBackupState(issue = BackupIssue.SAVE)) }

    fun selectFolder(uri: Uri) = runTask(R.string.auto_backup_folder_error) {
        withContext(Dispatchers.IO) {
            val label = app.contentResolver.selectBackupFolder(uri)
            automatic.configure { it.copy(enabled = true, folder = uri.toString(), label = label) }
        }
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
        withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            val bytes = currentBackup().encode()
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }
        Toast.makeText(app, R.string.settings_backup_file_created, Toast.LENGTH_LONG).show()
    }

    fun preview(uri: Uri, favoritesOnly: Boolean) = runTask(R.string.backup_invalid_file) {
        pending = withContext(Dispatchers.IO) {
            require(uri.scheme == "content")
            checkNotNull(app.contentResolver.openInputStream(uri)).use { readBackup(it, favoritesOnly) }
        }
    }

    fun cancel() {
        pending = null
    }

    fun restore() {
        val backup = pending ?: return
        pending = null
        runTask(R.string.settings_restore_failed) {
            restoreBackup(backup)
            val data = backup.full
            if (data == null) {
                val count = backup.entries.galleries.size + backup.entries.tags.size
                Toast.makeText(app, app.getString(R.string.settings_restore_success, count), Toast.LENGTH_LONG).show()
            } else {
                setMaxConcurrentRequests(settings.value.maxConcurrentDownload)
                updateTranslations()
                Toast.makeText(app, R.string.full_restore_success, Toast.LENGTH_LONG).show()
                AppCompatDelegate.setDefaultNightMode(data.nightMode.delegateMode)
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

package xyz.quaver.pupil.util

import android.app.DownloadManager

internal enum class UpdateDownloadAction { IGNORE, WAIT, MANAGE, INSTALL, NO_SPACE, RETRY }

internal fun updateDownloadAction(
    requestId: Long,
    currentId: Long,
    status: Int?,
    reason: Int?,
    hasApk: Boolean,
    manual: Boolean = false,
): UpdateDownloadAction = when {
    requestId == -1L || requestId != currentId -> UpdateDownloadAction.IGNORE
    status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING ||
        status == DownloadManager.STATUS_PAUSED ->
        if (manual) UpdateDownloadAction.MANAGE else UpdateDownloadAction.WAIT
    status == DownloadManager.STATUS_SUCCESSFUL && hasApk -> UpdateDownloadAction.INSTALL
    status == DownloadManager.STATUS_FAILED && reason == DownloadManager.ERROR_INSUFFICIENT_SPACE ->
        UpdateDownloadAction.NO_SPACE
    else -> UpdateDownloadAction.RETRY
}

// Older versions only persisted the version number. GitHub allows tags with
// and without a leading v. Retry only that release in the configured repository.
internal fun retryApkUrl(repository: String, version: String, saved: String): String {
    val base = "$repository/releases/download"
    val file = "LumiPupil-v$version.apk"
    return if (saved == "$base/$version/$file") saved else "$base/v$version/$file"
}

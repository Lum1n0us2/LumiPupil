/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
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

package xyz.quaver.pupil.util

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import ru.noties.markwon.Markwon
import xyz.quaver.pupil.*
import xyz.quaver.pupil.network.pupilClient
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.ui.MainComposeActivity
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.*
import java.util.concurrent.TimeUnit

const val UPDATE_DOWNLOAD_ID = "update_download_id"
const val UPDATE_DOWNLOAD_VERSION = "update_download_version"
internal const val UPDATE_DOWNLOAD_URL = "update_download_url"
const val LAST_UPDATE_CHECK = "last_github_update_success"
internal const val LAST_UPDATE_ATTEMPT = "last_github_update_attempt"
const val UPDATE_IGNORED_AT = "update_ignored_at"

val UPDATE_CHECK_INTERVAL = TimeUnit.DAYS.toMillis(3)
private val UPDATE_RETRY_INTERVAL = TimeUnit.MINUTES.toMillis(15)
val IGNORED_UPDATE_INTERVAL = TimeUnit.DAYS.toMillis(7)

private fun hasElapsed(interval: Long, since: Long, now: Long): Boolean =
    now - since !in 0 until interval

fun isUpdateCheckDue(lastCheck: Long, ignoredAt: Long, now: Long, lastAttempt: Long = 0L): Boolean =
    hasElapsed(UPDATE_CHECK_INTERVAL, lastCheck, now) && hasElapsed(IGNORED_UPDATE_INTERVAL, ignoredAt, now) &&
        hasElapsed(UPDATE_RETRY_INTERVAL, lastAttempt, now)

suspend fun getReleases(url: String): JsonArray = try {
    withTimeoutOrNull(15_000L) { pupilClient.getReleases(url) } ?: JsonArray(emptyList())
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    JsonArray(emptyList())
}

suspend fun checkUpdate(url: String): JsonObject? =
    selectUpdate(getReleases(url), BuildConfig.VERSION_NAME, settings.value.beta)

private fun Activity.openReleases() {
    val path = if (settings.value.beta) "releases" else "releases/latest"
    val url = Uri.parse("${getString(R.string.github)}/$path")
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, url.toString(), Toast.LENGTH_LONG).show()
    }
}

private fun ComponentActivity.showUpdateStatus(message: Int) {
    AlertDialog.Builder(this)
        .setTitle("${getString(R.string.app_name)} v${BuildConfig.VERSION_NAME}")
        .setMessage(message)
        .setNeutralButton(R.string.update_open_releases) { _, _ -> openReleases() }
        .apply {
            if (message == R.string.update_check_failed) {
                setPositiveButton(R.string.reader_fab_retry) { _, _ -> checkUpdate(this@showUpdateStatus, force = true) }
                setNegativeButton(android.R.string.cancel, null)
            } else setPositiveButton(android.R.string.ok, null)
        }
        .show()
}

fun checkUpdate(context: ComponentActivity, force: Boolean = false): Job = context.lifecycleScope.launch {
    val queued = Preferences.get<Long>(UPDATE_DOWNLOAD_ID)
    if (queued != -1L && offerUpdateDownload(context, queued, force)) return@launch
    val now = System.currentTimeMillis()
    if (!force && !isUpdateCheckDue(
            Preferences[LAST_UPDATE_CHECK, 0L], Preferences[UPDATE_IGNORED_AT, 0L], now,
            Preferences[LAST_UPDATE_ATTEMPT, 0L],
        )
    ) return@launch

    if (force) Toast.makeText(context, R.string.update_checking, Toast.LENGTH_SHORT).show()
    Preferences[LAST_UPDATE_ATTEMPT] = now
    val releases = withContext(Dispatchers.IO) { getReleases(context.getString(R.string.release_url)) }
    if (!context.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || context.isFinishing) return@launch

    val update = latestRelease(releases, settings.value.beta)
    val version = update?.releaseVersion()
    val url = update?.let(::getApkUrl)
    val repository = context.getString(R.string.github)
    if (update == null || version == null || url == null ||
        !url.startsWith("$repository/releases/download/")) {
        if (force) context.showUpdateStatus(R.string.update_check_failed)
        return@launch
    }

    Preferences[LAST_UPDATE_CHECK] = now
    if (!isNewerVersion(version, BuildConfig.VERSION_NAME)) {
        if (force) context.showUpdateStatus(R.string.update_current)
        return@launch
    }

    if (Preferences.get<Long>(UPDATE_DOWNLOAD_ID) != -1L) return@launch
    val note = context.getString(R.string.update_release_note, version, releaseNotes(update, Locale.getDefault()))
    AlertDialog.Builder(context)
        .setTitle(R.string.update_title)
        .setMessage(Markwon.create(context).toMarkdown(note))
        .setNeutralButton(R.string.update_open_releases) { _, _ -> context.openReleases() }
        .setPositiveButton(R.string.main_download) { _, _ ->
            enqueueUpdate(context, -1L, version, url)
        }
        .setNegativeButton(if (force) android.R.string.cancel else R.string.ignore) { _, _ ->
            if (!force) Preferences[UPDATE_IGNORED_AT] = System.currentTimeMillis()
        }
        .show()
}

private fun enqueueUpdate(activity: Activity, previousId: Long, version: String, url: String) {
    if (Preferences.get<Long>(UPDATE_DOWNLOAD_ID) != previousId) return
    if (previousId != -1L) discardUpdateDownload(activity, previousId)

    try {
        val manager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val directory = activity.getExternalFilesDir("updates") ?: throw IOException("Storage unavailable")
        // A removed request can still be deleting its file when a retry starts.
        val target = File(directory, "LumiPupil-${UUID.randomUUID()}.apk")
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(activity.getText(R.string.update_notification_description))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(target))

        val id = manager.enqueue(request)
        if (id < 0) throw IOException("Could not queue update")
        Preferences.edit()
            .putString(UPDATE_DOWNLOAD_VERSION, version)
            .putString(UPDATE_DOWNLOAD_URL, url)
            .putLong(UPDATE_DOWNLOAD_ID, id)
            .apply()
        Toast.makeText(activity, R.string.update_notification_description, Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        showDownloadFailure(activity, -1L, version, url, R.string.update_download_failed_description)
    }
}

private var downloadDialog = WeakReference<AlertDialog>(null)

private fun showDownloadFailure(activity: Activity, id: Long, version: String, url: String, message: Int) {
    val dialog = AlertDialog.Builder(activity)
        .setTitle(R.string.update_download_failed)
        .setMessage(message)
        .setPositiveButton(R.string.reader_fab_retry) { _, _ -> enqueueUpdate(activity, id, version, url) }
        .setNeutralButton(R.string.update_open_releases) { _, _ ->
            discardUpdateDownload(activity, id)
            activity.openReleases()
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> discardUpdateDownload(activity, id) }
        .setOnCancelListener { discardUpdateDownload(activity, id) }
        .show()
    downloadDialog = WeakReference(dialog)
}

private fun installDialog(activity: Activity, id: Long, uri: Uri) =
    AlertDialog.Builder(activity)
        .setTitle(R.string.update_download_completed)
        .setMessage(R.string.update_download_completed_description)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            if (id == Preferences.get<Long>(UPDATE_DOWNLOAD_ID)) activity.startActivity(installIntent(uri))
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> discardUpdateDownload(activity, id) }
        .setOnCancelListener { discardUpdateDownload(activity, id) }

private fun discardUpdateDownload(context: Context, id: Long) {
    if (id == -1L || id != Preferences.get<Long>(UPDATE_DOWNLOAD_ID)) return
    Preferences.edit()
        .remove(UPDATE_DOWNLOAD_ID)
        .remove(UPDATE_DOWNLOAD_VERSION)
        .remove(UPDATE_DOWNLOAD_URL)
        .apply()
    NotificationManagerCompat.from(context).cancel(R.id.notification_id_update)
    runCatching { (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id) }
}

private fun installIntent(uri: Uri) = Intent(Intent.ACTION_VIEW).apply {
    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
    setDataAndType(uri, MimeTypeMap.getSingleton().getMimeTypeFromExtension("apk"))
}

private data class DownloadResult(
    val status: Int? = null,
    val reason: Int? = null,
    val uri: Uri? = null,
)

private fun installUriOf(context: Context, value: String): Uri? {
    val uri = Uri.parse(value)
    return when (uri.scheme) {
        "file" -> {
            val file = File(uri.path ?: return null)
            if (!file.isFile || file.length() == 0L) return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
                FileProvider.getUriForFile(context, context.applicationContext.packageName + ".provider", file)
            else uri
        }
        "content" -> uri.takeIf {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize != 0L } == true
        }
        else -> null
    }
}

private fun readDownload(context: Context, id: Long): DownloadResult = try {
    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        val reason = if (status == DownloadManager.STATUS_FAILED || status == DownloadManager.STATUS_PAUSED)
            cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)) else null
        val uri = if (status == DownloadManager.STATUS_SUCCESSFUL) {
            val local = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
            // Pre-1.5.2 requests may have used the root of external files. The
            // system can still grant access to that single completed download.
            runCatching { local?.let { installUriOf(context, it) } }.getOrNull()
                ?: manager.getUriForDownloadedFile(id)?.takeIf { it.scheme == "content" }
                    ?.let { installUriOf(context, it.toString()) }
        } else null
        DownloadResult(status, reason, uri)
    } ?: DownloadResult()
} catch (_: Exception) {
    DownloadResult()
}

private var pendingUpdateDialog = WeakReference<AlertDialog>(null)

private fun ComponentActivity.managePendingUpdate(id: Long, version: String, result: DownloadResult) {
    if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
    if (pendingUpdateDialog.get()?.isShowing == true) return
    val status = when (result.status) {
        DownloadManager.STATUS_PENDING -> R.string.update_pending
        DownloadManager.STATUS_PAUSED -> when (result.reason) {
            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> R.string.update_no_network
            DownloadManager.PAUSED_QUEUED_FOR_WIFI -> R.string.update_wait_wifi
            DownloadManager.PAUSED_WAITING_TO_RETRY -> R.string.update_wait_retry
            else -> R.string.update_paused
        }
        else -> R.string.update_notification_description
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(getString(R.string.update_pending_version, version))
        .setMessage(status)
        .setPositiveButton(R.string.update_cancel_check) { _, _ ->
            if (id == Preferences.get<Long>(UPDATE_DOWNLOAD_ID)) {
                discardUpdateDownload(this, id)
                checkUpdate(this, force = true)
            }
        }
        .setNegativeButton(R.string.update_keep_request, null)
        .show()
    pendingUpdateDialog = WeakReference(dialog)
}

// A stopped app can miss the completion broadcast. Check its saved request on
// resume before applying the release feed cooldown. A retry replaces its ID.
internal suspend fun offerUpdateDownload(context: Context, id: Long, manual: Boolean = false): Boolean {
    if (id == -1L || id != Preferences.get<Long>(UPDATE_DOWNLOAD_ID)) return false
    val version = Preferences.get<String>(UPDATE_DOWNLOAD_VERSION)
    if (!isNewerVersion(version, BuildConfig.VERSION_NAME)) {
        // On the first launch after installation, retire the completed request
        // and its APK even when the next release check is still days away.
        discardUpdateDownload(context, id)
        return false
    }
    val result = withContext(Dispatchers.IO) { readDownload(context, id) }
    val action = updateDownloadAction(
        id, Preferences[UPDATE_DOWNLOAD_ID], result.status, result.reason, result.uri != null, manual,
    )
    if (action == UpdateDownloadAction.IGNORE || action == UpdateDownloadAction.WAIT) return true
    if (action == UpdateDownloadAction.MANAGE) {
        (context as? ComponentActivity)?.managePendingUpdate(id, version, result)
        return true
    }
    pendingUpdateDialog.get()?.dismiss()

    val activity = (context.applicationContext as? Pupil)?.resumedActivity
        ?: (context as? ComponentActivity)?.takeIf { it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
        notifyUpdateResult(context, result.uri)
        return true
    }
    // A completion broadcast and onResume may finish their queries together.
    if (downloadDialog.get()?.isShowing == true) return true
    NotificationManagerCompat.from(context).cancel(R.id.notification_id_update)
    if (action == UpdateDownloadAction.INSTALL) {
        downloadDialog = WeakReference(installDialog(activity, id, requireNotNull(result.uri)).show())
    } else {
        val message = if (action == UpdateDownloadAction.NO_SPACE) R.string.download_failed_out_of_space
            else R.string.update_download_failed_description
        val url = retryApkUrl(context.getString(R.string.github), version, Preferences[UPDATE_DOWNLOAD_URL])
        showDownloadFailure(activity, id, version, url, message)
    }
    return true
}

@SuppressLint("MissingPermission")
private fun notifyUpdateResult(context: Context, uri: Uri?) {
    if (!checkNotificationEnabled(context)) return

    val intent = if (uri != null) installIntent(uri) else
        Intent(context, MainComposeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val pendingIntent = PendingIntent.getActivity(
        context,
        System.currentTimeMillis().toInt(),
        intent,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0
    )

    val title = if (uri != null) R.string.update_download_completed else R.string.update_download_failed
    val body = if (uri != null) R.string.update_download_completed_description else R.string.update_download_retry_notification
    val notification = NotificationCompat.Builder(context, "update")
        .setSmallIcon(if (uri != null) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
        .setContentTitle(context.getText(title))
        .setContentText(context.getText(body))
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()

    NotificationManagerCompat.from(context).notify(R.id.notification_id_update, notification)
}

fun restore(url: String, onFailure: ((Throwable) -> Unit)? = null, onSuccess: ((Int) -> Unit)? = null) {
    if (!URLUtil.isValidUrl(url)) {
        onFailure?.invoke(IllegalArgumentException())
        return
    }

    CoroutineScope(Dispatchers.IO).launch {
        kotlin.runCatching {
            restoreFavoritesBackup(pupilClient.getBackup(url))
            onSuccess?.invoke(favorites.size + favoriteTags.size)
        }.onFailure { onFailure?.invoke(it) }
    }
}
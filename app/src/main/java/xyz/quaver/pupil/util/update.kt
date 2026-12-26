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
import xyz.quaver.pupil.types.Tag
import java.io.File
import java.util.*
import java.util.concurrent.TimeUnit

const val UPDATE_DOWNLOAD_ID = "update_download_id"
const val UPDATE_DOWNLOAD_VERSION = "update_download_version"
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

private fun ComponentActivity.openReleases() {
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
        .setPositiveButton(android.R.string.ok, null)
        .show()
}

fun checkUpdate(context: ComponentActivity, force: Boolean = false): Job = context.lifecycleScope.launch {
    if (!force && offerFinishedDownload(context)) return@launch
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

    val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val queued: Long = Preferences[UPDATE_DOWNLOAD_ID]
    if (queued != -1L && Preferences.get<String>(UPDATE_DOWNLOAD_VERSION) == version) {
        when (withContext(Dispatchers.IO) { downloadStatusOf(downloadManager, queued) }) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                offerUpdateInstall(context, queued)
                return@launch
            }
            DownloadManager.STATUS_PENDING,
            DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED -> {
                if (force) Toast.makeText(context, R.string.update_notification_description, Toast.LENGTH_SHORT).show()
                return@launch
            }
        }
    }

    val note = context.getString(R.string.update_release_note, version, releaseNotes(update, Locale.getDefault()))
    AlertDialog.Builder(context)
        .setTitle(R.string.update_title)
        .setMessage(Markwon.create(context).toMarkdown(note))
        .setNeutralButton(R.string.update_open_releases) { _, _ -> context.openReleases() }
        .setPositiveButton(R.string.main_download) { _, _ ->
            try {
                if (queued != -1L) downloadManager.remove(queued)
                val target = File(context.getExternalFilesDir(null), "LumiPupil.apk").also { it.delete() }
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle(context.getText(R.string.update_notification_description))
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationUri(Uri.fromFile(target))

                val id = downloadManager.enqueue(request)
                Preferences[UPDATE_DOWNLOAD_VERSION] = version
                Preferences[UPDATE_DOWNLOAD_ID] = id
                Toast.makeText(context, R.string.update_notification_description, Toast.LENGTH_SHORT).show()
            } catch (_: RuntimeException) {
                context.openReleases()
            }
        }
        .setNegativeButton(if (force) android.R.string.cancel else R.string.ignore) { _, _ ->
            if (!force) Preferences[UPDATE_IGNORED_AT] = System.currentTimeMillis()
        }
        .show()
}

private suspend fun offerFinishedDownload(context: Context): Boolean {
    val id: Long = Preferences[UPDATE_DOWNLOAD_ID]
    if (id == -1L || !isNewerVersion(Preferences[UPDATE_DOWNLOAD_VERSION], BuildConfig.VERSION_NAME))
        return false

    val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    if (withContext(Dispatchers.IO) { downloadStatusOf(downloadManager, id) } != DownloadManager.STATUS_SUCCESSFUL)
        return false

    offerUpdateInstall(context, id)
    return true
}

private fun installDialog(activity: Activity, id: Long, uri: Uri) =
    AlertDialog.Builder(activity)
        .setTitle(R.string.update_download_completed)
        .setMessage(R.string.update_download_completed_description)
        .setPositiveButton(android.R.string.ok) { _, _ -> activity.startActivity(installIntent(uri)) }
        .setNegativeButton(android.R.string.cancel) { _, _ -> discardUpdateDownload(activity, id) }
        .setOnCancelListener { discardUpdateDownload(activity, id) }

/**
 * Turning the offer down throws the apk away rather than remembering it, so the
 * dialog stops coming back on every resume and the next update check starts over
 * from the ordinary offer to download.
 */
private fun discardUpdateDownload(context: Context, id: Long) {
    (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id)

    Preferences.remove(UPDATE_DOWNLOAD_ID)
    Preferences.remove(UPDATE_DOWNLOAD_VERSION)
}

private fun installIntent(uri: Uri) = Intent(Intent.ACTION_VIEW).apply {
    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
    setDataAndType(uri, MimeTypeMap.getSingleton().getMimeTypeFromExtension("apk"))
}

private fun downloadStatusOf(downloadManager: DownloadManager, id: Long): Int? =
    downloadManager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
        if (!cursor.moveToFirst()) return@use null

        val status = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)

        if (status < 0) null else cursor.getInt(status)
    }

private fun installUriOf(context: Context, id: Long): Uri? {
    val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    return downloadManager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
        if (!cursor.moveToFirst()) return@use null

        val status = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
        if (status < 0 || cursor.getInt(status) != DownloadManager.STATUS_SUCCESSFUL) return@use null

        val localUri = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)

        if (localUri < 0) return@use null

        cursor.getString(localUri)?.let {
            val uri = Uri.parse(it)

            when (uri.scheme) {
                "file" ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
                        FileProvider.getUriForFile(context, context.applicationContext.packageName + ".provider", File(uri.path!!))
                    else
                        uri
                "content" -> uri
                else -> null
            }
        }
    }
}

/**
 * Hands a finished download to the package installer: a dialog when the user is
 * looking at the app, a notification when they are not. Called from the
 * DownloadManager broadcast and again from the next update check, because a
 * broadcast to a stopped package is dropped and would otherwise leave the apk on
 * disk with nothing to open it.
 *
 * Main thread only.
 */
fun offerUpdateInstall(context: Context, id: Long) {
    val uri = installUriOf(context, id) ?: return

    Pupil.instance.resumedActivity?.let {
        installDialog(it, id, uri).show()
        return
    }

    notifyUpdateDownloaded(context, uri)
}

@SuppressLint("MissingPermission")
private fun notifyUpdateDownloaded(context: Context, uri: Uri) {
    if (!checkNotificationEnabled(context)) return

    val pendingIntent = PendingIntent.getActivity(
        context,
        System.currentTimeMillis().toInt(),
        installIntent(uri),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0
    )

    val notification = NotificationCompat.Builder(context, "update")
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle(context.getText(R.string.update_download_completed))
        .setContentText(context.getText(R.string.update_download_completed_description))
        .setContentIntent(pendingIntent)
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
            when (val data = pupilClient.getBackup(url)) {
                is JsonArray -> favorites.addAll(data.map { it.jsonPrimitive.int })
                is JsonObject -> {
                    val newFavorites = data["favorites"]?.let { Json.decodeFromJsonElement<List<Int>>(it) }.orEmpty()
                    val newFavoriteTags = data["favorite_tags"]?.let { Json.decodeFromJsonElement<List<Tag>>(it) }.orEmpty()

                    favorites.addAll(newFavorites)
                    favoriteTags.addAll(newFavoriteTags)

                    onSuccess?.invoke(favorites.size + favoriteTags.size)
                }
                else -> error("data is neither JsonArray or JsonObject")
            }
        }.onFailure { onFailure?.invoke(it) }
    }
}
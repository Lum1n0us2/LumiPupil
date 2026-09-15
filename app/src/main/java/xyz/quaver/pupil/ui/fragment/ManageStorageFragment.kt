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

package xyz.quaver.pupil.ui.fragment

import android.content.Context
import android.graphics.ColorFilter
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.swiperefreshlayout.widget.CircularProgressDrawable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import xyz.quaver.io.FileX
import xyz.quaver.io.SAFileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.readText
import xyz.quaver.pupil.R
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.hitomi.json
import xyz.quaver.pupil.readProgress
import xyz.quaver.pupil.util.byteToString
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.Metadata
import xyz.quaver.pupil.util.downloader.isArchiveName
import xyz.quaver.pupil.util.downloader.readArchiveEntry
import java.io.File
import kotlin.math.roundToInt

class ManageStorageFragment : PreferenceFragmentCompat(), Preference.OnPreferenceClickListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.manage_storage_preferences, rootKey)

        initPreferences()
    }

    override fun onPreferenceClick(preference: Preference): Boolean {
        val context = context ?: return false

        with(preference) {
            when (key) {
                "delete_cache" -> {
                    val dir = File(context.cacheDir, "imageCache")

                    AlertDialog.Builder(context).apply {
                        setTitle(R.string.warning)
                        setMessage(R.string.settings_clear_cache_alert_message)
                        setPositiveButton(android.R.string.ok) { _, _ ->
                            if (dir.exists())
                                dir.deleteRecursively()

                            Cache.instances.clear()

                            summary = context.getString(R.string.settings_storage_usage, byteToString(0))
                            CoroutineScope(Dispatchers.IO).launch {
                                var size = 0L

                                dir.walk().forEach {
                                    size += it.length()

                                    launch(Dispatchers.Main) {
                                        summary = context.getString(R.string.settings_storage_usage, byteToString(size))
                                    }
                                }
                            }
                        }
                        setNegativeButton(android.R.string.cancel) { _, _ -> }
                    }.show()
                }
                "recover_downloads" -> {
                    this.icon = progressIcon(context)

                    val downloadManager = DownloadManager.getInstance(context)

                    val downloadFolderMap = mutableMapOf<Int, String>()

                    downloadManager.downloadFolder.listFiles()?.forEach { entry ->
                        val serialized = when {
                            entry.isDirectory ->
                                FileX(context, entry, ".metadata")
                                    .takeIf { it.exists() }
                                    ?.readText()

                            isArchiveName(entry.name) ->
                                readArchiveEntry(FileX(context, entry), ".metadata")
                                    ?.decodeToString()

                            else -> null
                        } ?: return@forEach

                        val metadata = runCatching {
                            json.decodeFromString<Metadata>(serialized)
                        }.getOrNull() ?: return@forEach

                        val galleryID = metadata.galleryBlock?.id ?: metadata.galleryInfo?.id?.toIntOrNull() ?: return@forEach

                        downloadFolderMap[galleryID] = entry.name
                    }

                    downloadManager.replaceDownloadFolders(downloadFolderMap)

                    this.icon = null
                    Toast.makeText(context, android.R.string.ok, Toast.LENGTH_SHORT).show()
                }
                "restore_download_order" -> {
                    this.icon = progressIcon(context)
                    isEnabled = false

                    CoroutineScope(Dispatchers.IO).launch {
                        DownloadManager.getInstance(context).restoreDownloadOrder()

                        launch(Dispatchers.Main) {
                            icon = null
                            isEnabled = true
                            Toast.makeText(context, android.R.string.ok, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                "clear_history" -> {
                    AlertDialog.Builder(context).apply {
                        setTitle(R.string.warning)
                        setMessage(R.string.settings_clear_history_alert_message)
                        setPositiveButton(android.R.string.ok) { _, _ ->
                            histories.clear()
                            readProgress.clear()
                            summary = context.getString(R.string.settings_clear_history_summary, histories.size)
                        }
                        setNegativeButton(android.R.string.cancel) { _, _ -> }
                    }.show()
                }
                else -> return false
            }
        }

        return true
    }

    private fun initPreferences() {
        val context = context ?: return

        with(findPreference<Preference>("delete_cache")) {
            this ?: return@with

            val dir = File(context.cacheDir, "imageCache")

            summary = context.getString(R.string.settings_storage_usage, byteToString(0))
            CoroutineScope(Dispatchers.IO).launch {
                var size = 0L

                dir.walk().forEach {
                    size += it.length()

                    launch(Dispatchers.Main) {
                        summary = context.getString(R.string.settings_storage_usage, byteToString(size))
                    }
                }
            }

            onPreferenceClickListener = this@ManageStorageFragment
        }

        with(findPreference<Preference>("clear_history")) {
            this ?: return@with

            summary = context.getString(R.string.settings_clear_history_summary, histories.size)

            onPreferenceClickListener = this@ManageStorageFragment
        }

        with(findPreference<Preference>("recover_downloads")) {
            this ?: return@with

            onPreferenceClickListener = this@ManageStorageFragment
        }

        with(findPreference<Preference>("restore_download_order")) {
            this ?: return@with

            onPreferenceClickListener = this@ManageStorageFragment
        }
    }

    private fun progressIcon(context: Context): CircularProgressDrawable {
        val density = context.resources.displayMetrics.density

        return object: CircularProgressDrawable(context) {
            override fun getIntrinsicHeight() = (24*density).roundToInt()
            override fun getIntrinsicWidth() = (24*density).roundToInt()
        }.apply {
            setStyle(CircularProgressDrawable.DEFAULT)
            colorFilter = PorterDuffColorFilter(ContextCompat.getColor(context, R.color.colorAccent), PorterDuff.Mode.SRC_IN)
            start()
        }
    }

}
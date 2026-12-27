/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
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

package xyz.quaver.pupil.ui.compose.settings

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favoriteTags
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.ui.viewmodel.BackupViewModel
import xyz.quaver.pupil.util.AutoBackupState
import xyz.quaver.pupil.util.BackupIssue
import xyz.quaver.pupil.util.backupCounts
import xyz.quaver.pupil.util.backupIntervals
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun ManageFavoritesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val model: BackupViewModel = viewModel()
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) model.export(it)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.preview(it, favoritesOnly = false)
    }
    val openFavorites = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.preview(it, favoritesOnly = true)
    }

    fun launchPicker(failure: Int, action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            Toast.makeText(context, failure, Toast.LENGTH_LONG).show()
        }
    }

    BackHandler(enabled = model.busy) {}
    SettingsScaffold(
        title = stringResource(R.string.backup_and_restore),
        onBack = { if (!model.busy) onBack() },
    ) {
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        PreferenceCategory(stringResource(R.string.full_backup_summary))
        Preference(
            title = stringResource(R.string.save_full_backup),
            summary = stringResource(R.string.full_backup_privacy),
            enabled = !model.busy,
            onClick = {
                launchPicker(R.string.backup_save_failed) { create.launch("LumiPupil-backup.json") }
            },
        )
        Preference(
            title = stringResource(R.string.restore_full_backup),
            summary = stringResource(R.string.full_restore_summary),
            enabled = !model.busy,
            onClick = {
                launchPicker(R.string.settings_restore_failed) { open.launch(arrayOf("*/*")) }
            },
        )

        AutomaticBackupPreferences(model)

        PreferenceCategory(stringResource(R.string.settings_manage_favorites))
        Preference(
            title = stringResource(R.string.settings_backup_title),
            enabled = !model.busy,
            onClick = { launchPicker(R.string.backup_save_failed) { shareFavoritesBackup(context) } },
        )
        Preference(
            title = stringResource(R.string.settings_restore_title),
            enabled = !model.busy,
            onClick = {
                launchPicker(R.string.settings_restore_failed) { openFavorites.launch(arrayOf("*/*")) }
            },
        )
    }

    model.pending?.let { preview ->
        val data = preview.full
        val entries = preview.entries
        AlertDialog(
            onDismissRequest = model::cancel,
            title = {
                Text(stringResource(if (data == null) R.string.settings_restore_title else R.string.restore_full_backup))
            },
            text = {
                val value = if (data == null) {
                    stringResource(R.string.favorites_restore_preview, entries.galleries.size, entries.tags.size)
                } else {
                    stringResource(
                        R.string.full_restore_preview, entries.galleries.size, entries.tags.size,
                        data.readLater.size, data.history.size, data.progress.size,
                    ) + "\n\n" + stringResource(R.string.full_restore_summary)
                }
                Text(value, Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = model::restore) { Text(stringResource(R.string.backup_restore_action)) }
            },
            dismissButton = {
                TextButton(onClick = model::cancel) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun AutomaticBackupPreferences(model: BackupViewModel) {
    val context = LocalContext.current
    val state by model.automaticState.collectAsState(initial = AutoBackupState())
    val plan = state.plan
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.selectFolder(uri)
    }
    fun choose() {
        try {
            folder.launch(plan.folder.takeIf { it.isNotBlank() }?.toUri())
        } catch (_: Exception) {
            Toast.makeText(context, R.string.auto_backup_folder_error, Toast.LENGTH_LONG).show()
        }
    }

    PreferenceCategory(stringResource(R.string.auto_backup))
    SwitchPreference(
        title = stringResource(R.string.auto_backup_enable),
        summary = stringResource(R.string.auto_backup_summary),
        checked = plan.enabled,
        enabled = !model.busy,
        onCheckedChange = { enabled ->
            // The previous tree is only a starting location in the picker.
            // Cancelling must leave the schedule disabled, even on re-enable.
            if (enabled) choose()
            else model.configureBackup { it.copy(enabled = false) }
        },
    )
    if (!plan.enabled) return

    Preference(
        title = stringResource(R.string.auto_backup_folder),
        summary = plan.label,
        enabled = !model.busy,
        onClick = ::choose,
    )
    ListPreference(
        title = stringResource(R.string.auto_backup_interval),
        value = plan.days,
        entries = backupIntervals.map { days ->
            days to if (days == 1) stringResource(R.string.auto_backup_daily)
            else pluralStringResource(R.plurals.auto_backup_days, days, days)
        },
        enabled = !model.busy,
        onValueChange = { days -> model.configureBackup { it.copy(days = days) } },
    )
    ListPreference(
        title = stringResource(R.string.auto_backup_retention),
        value = plan.keep,
        entries = backupCounts.map { it to pluralStringResource(R.plurals.auto_backup_keep, it, it) },
        enabled = !model.busy,
        onValueChange = { count -> model.configureBackup { it.copy(keep = count) } },
    )
    val last = state.recent.firstOrNull()?.savedAt?.let {
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        stringResource(R.string.auto_backup_last, date.format(Date(it)))
    }
    val warning = when (state.issue) {
        BackupIssue.NONE -> null
        BackupIssue.SAVE -> stringResource(R.string.backup_save_failed)
        BackupIssue.CLEANUP -> stringResource(R.string.auto_backup_cleanup_error)
    }
    Preference(
        title = stringResource(R.string.auto_backup_now),
        summary = if (warning == null && last == null) stringResource(R.string.auto_backup_waiting)
            else listOfNotNull(last, warning).joinToString("\n"),
        enabled = !model.busy,
        onClick = model::backupNow,
    )
}

private fun shareFavoritesBackup(context: Context) {
    val backup = buildJsonObject {
        put("favorites", Json.encodeToJsonElement(favorites.items))
        put("favorite_tags", Json.encodeToJsonElement(favoriteTags.items))
    }

    val file = File(context.filesDir, "pupil-backup.json").apply { writeText(backup.toString()) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)

    val share = Intent(Intent.ACTION_SEND)
        .setDataAndType(uri, "application/json")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .putExtra(Intent.EXTRA_STREAM, uri)

    context.startActivity(Intent.createChooser(share, context.getString(R.string.settings_backup_share)))
}

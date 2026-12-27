package xyz.quaver.pupil.ui.compose

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.checkNotificationEnabled

/** Advance only on a user action or a matching system result, never on recomposition. */
internal enum class DownloadPermission {
    IDLE, EXPLAIN, REQUEST, OFFER_SETTINGS, SETTINGS, GRANTED;

    fun next(granted: Boolean, rationale: Boolean): DownloadPermission {
        if (granted) return GRANTED
        return when (this) {
            IDLE -> if (rationale) EXPLAIN else REQUEST
            EXPLAIN -> REQUEST
            // Android also returns false for rationale before the first request.
            // Only offer Settings after a request actually came back denied.
            REQUEST -> if (rationale) IDLE else OFFER_SETTINGS
            OFFER_SETTINGS -> SETTINGS
            SETTINGS, GRANTED -> IDLE
        }
    }
}

/** One permission flow covers a single save, a verification or a whole selection. */
@Composable
internal fun rememberDownloadPermission(onGranted: () -> Unit): () -> Unit {
    val activity = LocalContext.current.findActivity()
    if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return onGranted

    val permission = Manifest.permission.POST_NOTIFICATIONS
    var step by rememberSaveable { mutableStateOf(DownloadPermission.IDLE) }

    fun advance(granted: Boolean) {
        val rationale = !granted && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        step = step.next(granted, rationale)
        if (step == DownloadPermission.GRANTED) {
            step = DownloadPermission.IDLE
            onGranted()
        }
    }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (step == DownloadPermission.REQUEST) advance(granted)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Settings can return RESULT_CANCELED even after the user has enabled notifications.
        if (step == DownloadPermission.SETTINGS) advance(checkNotificationEnabled(activity))
    }

    fun proceed() {
        advance(checkNotificationEnabled(activity))
        when (step) {
            DownloadPermission.REQUEST -> request.launch(permission)
            DownloadPermission.SETTINGS -> {
                val opened = listOf(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + activity.packageName)),
                ).any { intent ->
                    try {
                        settings.launch(intent)
                        true
                    } catch (_: ActivityNotFoundException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                }
                if (!opened) {
                    step = DownloadPermission.IDLE
                    Toast.makeText(activity, R.string.notification_settings_hint, Toast.LENGTH_LONG).show()
                }
            }
            else -> Unit
        }
    }

    val blocked = step == DownloadPermission.OFFER_SETTINGS
    if (blocked || step == DownloadPermission.EXPLAIN) {
        val cancel = { step = DownloadPermission.IDLE }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text(stringResource(R.string.notification_title)) },
            text = {
                Text(stringResource(if (blocked) R.string.notification_settings_hint else R.string.notification_denied))
            },
            confirmButton = {
                TextButton(onClick = ::proceed) {
                    Text(stringResource(if (blocked) R.string.notification_settings else R.string.notification_request_again))
                }
            },
            dismissButton = {
                TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    return { if (step == DownloadPermission.IDLE) proceed() }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

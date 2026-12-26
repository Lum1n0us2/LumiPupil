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

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.*
import xyz.quaver.pupil.R
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.GalleryFiles
import xyz.quaver.pupil.hitomi.GalleryInfo
import xyz.quaver.pupil.hitomi.hitomiClient
import xyz.quaver.pupil.hitomi.imageUrlFromImage
import java.util.*
import kotlin.collections.ArrayList
import xyz.quaver.pupil.settings

@OptIn(ExperimentalStdlibApi::class)
fun String.wordCapitalize() : String {
    val result = ArrayList<String>()

    @SuppressLint("DefaultLocale")
    for (word in this.split(" "))
        result.add(word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() })

    return result.joinToString(" ")
}

private val suffix = listOf(
    "B",
    "kB",
    "MB",
    "GB",
    "TB" //really?
)

fun byteToString(byte: Long, precision : Int = 1) : String {
    var size = byte.toDouble(); var suffixIndex = 0

    while (size >= 1024) {
        size /= 1024
        suffixIndex++
    }

    return "%.${precision}f ${suffix[suffixIndex]}".format(size)
}

/**
 * Convert android generated ID to requestCode
 * to prevent java.lang.IllegalArgumentException: Can only use lower 16 bits for requestCode
 *
 * https://stackoverflow.com/questions/38072322/generate-16-bit-unique-ids-in-android-for-startactivityforresult
 */
fun Int.normalizeID() = this.and(0xFFFF)

val formatMap = mapOf<String, GalleryBlock.() -> (String)>(
    "-id-" to { id.toString() },
    "-title-" to { title },
    "-jtitle-" to { japaneseTitle ?: title },
    "-artist-" to { if (artists.isNotEmpty()) artists.joinToString() else "N/A" },
    "-group-" to { if (groups.isNotEmpty()) groups.joinToString() else "N/A" }
    // TODO
)

private val invalidDownloadCharacters = Regex("""[\p{Cc}*\\|"?><:/]""")
private val reservedDownloadNames = setOf("", ".download", ".metadata", ".nomedia", ".zip")

// Some removable storage treats names differing only in trailing dots or spaces as equal.
internal fun String.downloadNameKey() = trimStart().trimEnd { it == '.' || it.isWhitespace() }.lowercase()

internal fun isSafeDownloadName(name: String): Boolean =
    name.downloadNameKey() !in reservedDownloadNames &&
        !invalidDownloadCharacters.containsMatchIn(name)

fun GalleryBlock.formatDownloadFolder(): String =
    formatDownloadFolderTest(settings.value.downloadFolderName)

fun GalleryBlock.formatDownloadFolderTest(format: String): String =
    formatMap.entries.fold(format) { str, (k, v) ->
        str.replace(k, v.invoke(this), true)
    }.replace(invalidDownloadCharacters, "").trim().ellipsize(127)
        .takeIf(::isSafeDownloadName) ?: "[$id]"

suspend fun GalleryInfo.getImageUrls(): List<String> {
    val galleryID = this.id.toIntOrNull() ?: 0
    return this.files.map {
        runCatching {
            hitomiClient.imageUrlFromImage(galleryID, it, false)
        }
        .onFailure {
            Crashlytics.recordException(it)
        }
        .getOrDefault("https://a/")
    }
}

//Neither landscape nor a webtoon strip
val GalleryFiles.fitsSpread: Boolean
    get() = height in width..width*2

fun byteCount(codePoint: Int): Int = when (codePoint) {
    in 0 ..< 0x80 -> 1
    in 0x80 ..< 0x800 -> 2
    in 0x800 ..< 0x10000 -> 3
    in 0x10000 ..< 0x110000 -> 4
    else -> 0
}

fun String.ellipsize(n: Int): String {
    if (toByteArray(Charsets.UTF_8).size <= n) return this

    return buildString {
        var count = 0
        var offset = 0

        while (offset < this@ellipsize.length) {
            val codePoint = this@ellipsize.codePointAt(offset)
            val bytes = byteCount(codePoint)
            if (count + bytes > n - 3) break

            appendCodePoint(codePoint)
            count += bytes
            offset += Character.charCount(codePoint)
        }

        append("…")
    }
}

operator fun JsonElement.get(index: Int) =
    this.jsonArray[index]

operator fun JsonElement.get(tag: String) =
    this.jsonObject[tag]

fun JsonElement.getOrNull(tag: String) = kotlin.runCatching {
    this.jsonObject[tag]
}.getOrNull()

val JsonElement.content
    get() = this.jsonPrimitive.contentOrNull

fun Context.copyToClipboard(label: String, text: String) {
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .setPrimaryClip(ClipData.newPlainText(label, text))

    // 13 and up shows its own copy confirmation, which a toast would double up on.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
}

fun checkNotificationEnabled(context: Context) =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

fun showNotificationPermissionExplanationDialog(context: Context) {
    AlertDialog.Builder(context)
        .setTitle(R.string.warning)
        .setMessage(R.string.notification_denied)
        .setPositiveButton(android.R.string.ok) { _, _ -> }
        .show()
}

fun requestNotificationPermission(
    activity: Activity,
    requestPermissionLauncher: ActivityResultLauncher<String>,
    showRationale: Boolean = true,
    ifGranted: () -> Unit,
) {
    when {
        checkNotificationEnabled(activity) -> ifGranted()
        showRationale && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS) ->
            showNotificationPermissionExplanationDialog(activity)
        else ->
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

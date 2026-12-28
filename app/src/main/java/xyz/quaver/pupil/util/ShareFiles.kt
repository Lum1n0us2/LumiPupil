package xyz.quaver.pupil.util

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

private val SHARE_LIFETIME = TimeUnit.HOURS.toMillis(24)

internal fun pruneShares(cacheDir: File, now: Long = System.currentTimeMillis()) {
    val folder = File(cacheDir, "shared")
    folder.listFiles()?.forEach { file ->
        if (file.isFile && file.lastModified() in 1..(now - SHARE_LIFETIME)) file.delete()
    }
}

// Recipients can open a URI after the chooser has closed, even across another share.
internal fun newShareFile(cacheDir: File, displayName: String): File {
    val extension = displayName.substringAfterLast('.', "")
    require(extension.matches(Regex("[A-Za-z0-9]{1,16}")))
    val folder = File(cacheDir, "shared")
    if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("Cannot create share folder")
    pruneShares(cacheDir)
    return File.createTempFile("LumiPupil-", ".$extension", folder)
}

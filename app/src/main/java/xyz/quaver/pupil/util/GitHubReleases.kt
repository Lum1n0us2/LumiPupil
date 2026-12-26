package xyz.quaver.pupil.util

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

private val versionPattern = Regex("""v?([0-9]+)\.([0-9]+)\.([0-9]+)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?""")

private data class Version(val major: Int, val minor: Int, val patch: Int, val suffix: String) : Comparable<Version> {
    override fun compareTo(other: Version): Int {
        val numeric = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
        if (numeric != 0) return numeric
        if (suffix.isEmpty() || other.suffix.isEmpty()) return suffix.isEmpty().compareTo(other.suffix.isEmpty())

        val left = suffix.split('.')
        val right = other.suffix.split('.')
        for (i in 0 until minOf(left.size, right.size)) {
            val a = left[i].toIntOrNull()
            val b = right[i].toIntOrNull()
            val result = when {
                a == null && b == null -> left[i].compareTo(right[i])
                a == null -> 1
                b == null -> -1
                else -> a.compareTo(b)
            }
            if (result != 0) return result
        }
        return left.size.compareTo(right.size)
    }
}

private fun version(tag: String): Version? {
    val (major, minor, patch, suffix) = versionPattern.matchEntire(tag)?.destructured ?: return null
    return Version(major.toIntOrNull() ?: return null, minor.toIntOrNull() ?: return null,
        patch.toIntOrNull() ?: return null, suffix)
}

internal fun isNewerVersion(candidate: String, installed: String): Boolean {
    val current = version(installed.removeSuffix("-DEBUG")) ?: return false
    return (version(candidate) ?: return false) > current
}

private fun JsonObject.text(field: String) = (this[field] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.releaseVersion() = text("tag_name")?.removePrefix("v").orEmpty()

fun getApkUrl(release: JsonObject): String? {
    val tag = release.text("tag_name")?.removePrefix("v")
    val assets = release["assets"] as? JsonArray ?: return null
    return assets.filterIsInstance<JsonObject>().firstNotNullOfOrNull { asset ->
        val name = asset.text("name") ?: return@firstNotNullOfOrNull null
        if (!name.startsWith("LumiPupil-v") || !name.endsWith(".apk")) return@firstNotNullOfOrNull null
        val number = name.removePrefix("LumiPupil-v").removeSuffix(".apk")
        if (version(number) == null || (tag != null && number != tag)) return@firstNotNullOfOrNull null
        if (asset.containsKey("state") && asset.text("state") != "uploaded") return@firstNotNullOfOrNull null
        asset.text("browser_download_url")?.takeIf { it.isNotBlank() }
    }
}

internal fun latestRelease(releases: JsonArray, beta: Boolean): JsonObject? =
    releases.filterIsInstance<JsonObject>().mapNotNull { release ->
        if ((release["draft"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
        val prerelease = (release["prerelease"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null
        val number = version(release.text("tag_name") ?: return@mapNotNull null) ?: return@mapNotNull null
        if (!beta && (prerelease || number.suffix.isNotEmpty())) return@mapNotNull null
        if (getApkUrl(release) == null) return@mapNotNull null
        number to release
    }.maxByOrNull { it.first }?.second

internal fun selectUpdate(releases: JsonArray, installedVersion: String, beta: Boolean): JsonObject? =
    latestRelease(releases, beta)?.takeIf { isNewerVersion(it.releaseVersion(), installedVersion) }

internal fun releaseNotes(release: JsonObject, locale: Locale): String {
    val body = release.text("body").orEmpty().trim()
    val language = when (locale.language) {
        "ko" -> "한국어"
        "ja" -> "日本語"
        else -> "English"
    }
    val lines = body.lines()
    fun section(name: String): String? {
        val start = lines.indexOfFirst { it.trim() == "## $name" }
        if (start < 0) return null
        return lines.drop(start + 1)
            .takeWhile { !it.startsWith("## ") && !it.startsWith("# ") && !it.startsWith("[Source / ") }
            .joinToString("\n").trim().ifEmpty { null }
    }
    return section(language) ?: section("English") ?: body
}

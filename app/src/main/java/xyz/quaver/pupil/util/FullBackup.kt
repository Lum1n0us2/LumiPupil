package xyz.quaver.pupil.util

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import xyz.quaver.pupil.types.Tag
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val FORMAT = "LumiPupil"
private const val VERSION = 3
private const val MAX_BYTES = 16 * 1024 * 1024

private val backupFormat = Json { encodeDefaults = true }

// Only portable choices go into a backup. Device paths, proxy credentials, the app
// lock and security settings must stay local even when a file is edited by hand.
private val portableKeys = setOf(
    "beta", "perPage", "simplifiedSearch", "japaneseTitles", "tapSides",
    "readerLayout", "readerOrientation", "readerReverse", "readerDirectionFromFirstTap",
    "readerPagedOnTap", "readerPresetsIntroduced", "readerPaperTurn", "readerSnap",
    "readerPadding", "multipagePortrait", "multipageFit", "multipageOrder", "multipageCover",
    "volumePageTurn", "downloadFolderName", "downloadArchive", "cacheLimitGigabytes",
    "maxConcurrentDownload", "tagTranslation",
)

internal fun Settings.portableSettings(): JsonObject {
    val safe = if (isSafeDownloadName(downloadFolderName)) this
        else copy(downloadFolderName = DEFAULT_DOWNLOAD_FOLDER_NAME)
    return JsonObject(backupFormat.encodeToJsonElement(safe).jsonObject.filterKeys { it in portableKeys })
}

internal fun Settings.withBackupSettings(saved: JsonObject): Settings {
    require(saved.keys == portableKeys)
    val merged = backupFormat.encodeToJsonElement(this).jsonObject + saved
    return backupFormat.decodeFromJsonElement<Settings>(JsonObject(merged)).also {
        require(it.perPage in 1..1000)
        require(it.maxConcurrentDownload in 0..64 && it.cacheLimitGigabytes in 0..1024)
        require(isSafeDownloadName(it.downloadFolderName) && it.downloadFolderName.length <= 4096)
        require(it.tagTranslation.matches(Regex("[A-Za-z0-9_-]{0,32}")))
    }
}

// Keep the original favorites keys at the top level so older apps can still
// import that part of a full backup.
@Serializable
internal data class FullBackup(
    val favorites: List<Int>,
    @SerialName("favorite_tags") val favoriteTags: List<Tag>,
    val history: List<Int>,
    val progress: Map<Int, ReadProgress>,
    val readLater: List<Int>,
    val settings: JsonObject,
    val nightMode: NightMode,
    val listStyle: ListStyle,
    val defaultQuery: List<String>,
    val format: String,
    val version: Int,
    val favoriteFolders: List<FavoriteFolder> = emptyList(),
    val readerOverrides: Map<Int, ReaderOverride> = emptyMap(),
    val webtoonSeconds: Int? = null,
) {
    fun validate() {
        require(format == FORMAT && version in 1..VERSION)
        if (version >= 3) require(webtoonSeconds != null && webtoonSeconds in WEBTOON_SPEED_RANGE)
        else require(webtoonSeconds == null)
        if (version == 1) require(favoriteFolders.isEmpty() && readerOverrides.isEmpty())
        validateFavoriteFolders(favoriteFolders)
        require(readerOverrides.keys.all { it > 0 })
        require(listOf(favorites, history, readLater).all { ids -> ids.all { it > 0 } })
        require(favoriteTags.all { it.tag.isNotBlank() })
        require(progress.all { (id, p) ->
            val manualOnly = p.manuallyFinished && p.page == 0 && p.pageCount == 0 &&
                p.lastPage == 0 && p.verticalOffset == null
            val position = p.page in 1..p.pageCount && p.lastPage in 1..p.page &&
                (p.verticalOffset == null || p.verticalOffset in 0.0..1.0)
            id > 0 && (manualOnly || position)
        })
        Settings().withBackupSettings(settings)
    }

    fun encode(): ByteArray {
        validate()
        return backupFormat.encodeToString(serializer(), this).encodeToByteArray().also {
            require(it.size <= MAX_BYTES)
        }
    }

    companion object {
        fun create(
            favorites: List<Int>, favoriteTags: List<Tag>, history: List<Int>,
            progress: Map<Int, ReadProgress>, readLater: List<Int>, settings: Settings,
            nightMode: NightMode, listStyle: ListStyle, defaultQuery: List<String>,
            favoriteFolders: List<FavoriteFolder> = emptyList(),
            readerOverrides: Map<Int, ReaderOverride> = emptyMap(),
            webtoonSeconds: Int = DEFAULT_WEBTOON_SECONDS,
        ) = FullBackup(
            favorites, favoriteTags.normalizedFavorites(), history, progress, readLater,
            settings.portableSettings(), nightMode, listStyle, defaultQuery, FORMAT, VERSION,
            favoriteFolders.onlyFavorites(favorites), readerOverrides, webtoonSeconds,
        )
    }
}

internal data class BackupPreview(val entries: FavoritesBackup, val full: FullBackup?)

// Parse once, then restore the very data the user reviewed, even if the selected
// document changes in the meantime. Never downgrade a broken full file to a
// successful favorites-only restore.
internal fun readBackup(input: InputStream, favoritesOnly: Boolean = false): BackupPreview {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(bytes.size() + count <= MAX_BYTES)
        bytes.write(buffer, 0, count)
    }
    val json = backupFormat.parseToJsonElement(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
    if (!favoritesOnly && json is JsonObject &&
        json.keys.any { it in listOf("format", "version", "history", "progress", "settings", "favoriteFolders", "readerOverrides", "webtoonSeconds") }
    ) {
        val decoded = backupFormat.decodeFromJsonElement<FullBackup>(json)
        decoded.validate()
        if (decoded.version >= 2) require("favoriteFolders" in json && "readerOverrides" in json)
        val data = decoded.copy(
            favoriteTags = decoded.favoriteTags.normalizedFavorites(),
            favorites = decoded.favorites.distinct(),
            history = decoded.history.distinct(),
            readLater = decoded.readLater.distinct(),
            favoriteFolders = decoded.favoriteFolders.onlyFavorites(decoded.favorites),
        )
        return BackupPreview(FavoritesBackup(data.favorites, data.favoriteTags), data)
    }
    val entries = decodeFavoritesBackup(json)
    require(entries.galleries.all { it > 0 })
    return BackupPreview(entries, null)
}

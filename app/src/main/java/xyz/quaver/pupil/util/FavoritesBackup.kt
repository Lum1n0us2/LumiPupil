package xyz.quaver.pupil.util

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import xyz.quaver.pupil.favoriteTags
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.types.Tag

@OptIn(ExperimentalSerializationApi::class)
private val backupJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal data class FavoritesBackup(val galleries: List<Int>, val tags: List<Tag>)

// Normalize only the namespace. The label, including literal underscores, is
// the saved display name, not a query string.
internal fun List<Tag>.normalizedFavorites(): List<Tag> = map(Tag::namespaced).distinct()

internal fun decodeFavoriteTags(entries: JsonArray): List<Tag> =
    entries.mapNotNull { entry ->
        when {
            entry is JsonPrimitive && entry.isString -> Tag.parseNamespaced(entry.content)
            entry is JsonObject -> runCatching { backupJson.decodeFromJsonElement<Tag>(entry) }.getOrNull()
            else -> null
        }?.takeIf { it.tag.isNotBlank() }
    }.normalizedFavorites()

internal fun decodeFavoritesBackup(data: JsonElement): FavoritesBackup {
    val backup = when (data) {
        is JsonArray -> JsonObject(mapOf("favorites" to data))
        is JsonObject -> data
        else -> error("Invalid favorites backup")
    }
    val galleryEntries = backup["favorites"] as? JsonArray
    val tagEntries = backup["favorite_tags"] as? JsonArray
    require(galleryEntries != null || tagEntries != null) { "Missing favorites" }

    val galleries = galleryEntries.orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }.distinct()
    val tags = tagEntries?.let(::decodeFavoriteTags).orEmpty()
    if (!galleryEntries.isNullOrEmpty() || !tagEntries.isNullOrEmpty()) {
        require(galleries.isNotEmpty() || tags.isNotEmpty()) { "No readable favorites" }
    }
    return FavoritesBackup(galleries, tags)
}

internal fun restoreFavoritesBackup(data: JsonElement): Int {
    val (galleries, tags) = decodeFavoritesBackup(data)
    if (galleries.isNotEmpty()) favorites.addAll(galleries)
    if (tags.isNotEmpty()) favoriteTags.addAll(tags)
    return galleries.size + tags.size
}

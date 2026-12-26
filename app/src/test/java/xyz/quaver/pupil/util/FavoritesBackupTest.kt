package xyz.quaver.pupil.util

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.quaver.pupil.types.Tag
import java.io.ByteArrayOutputStream

class FavoritesBackupTest {
    @Test
    fun restoredNamesSurviveStoreRoundTrip() = runTest {
        val tags = listOf(
            Tag("artist", "blue_sky"),
            Tag("artist", "blue sky"),
            Tag("group", "blue_sky"),
            Tag(null, "_literal__underscores_"),
        )
        val backup = buildJsonObject {
            put("favorite_tags", Json.encodeToJsonElement(tags + tags.first()))
        }
        val restored = decodeFavoritesBackup(backup)
        val serializer = JsonListSerializer(ListSerializer(Tag.serializer()))
        val output = ByteArrayOutputStream()
        serializer.writeTo(restored.tags, output)

        assertEquals(tags, serializer.readFrom(output.toByteArray().inputStream()))
    }

    @Test
    fun mixedEntriesPreserveReadableTagsAndOrder() {
        val backup = Json.parseToJsonElement(
            """{
                "favorites": [7, 2, 7],
                "favorite_tags": [
                    "artist:one_two",
                    {"area":"group"},
                    {"area":"artist", "tag":"one_two"},
                    {"area":"group", "tag":"three_four", "extra":true},
                    {"tag":"no_area"}
                ]
            }"""
        )
        val restored = decodeFavoritesBackup(backup)

        assertEquals(listOf(7, 2), restored.galleries)
        assertEquals(
            listOf(Tag("artist", "one_two"), Tag("group", "three_four"), Tag(null, "no_area")),
            restored.tags,
        )
    }

    @Test
    fun legacyGalleryBackupStillLoads() {
        val restored = decodeFavoritesBackup(Json.parseToJsonElement("[4, 6]"))
        assertEquals(FavoritesBackup(listOf(4, 6), emptyList()), restored)
    }

    @Test(expected = IllegalArgumentException::class)
    fun unreadableTagListIsNotASuccessfulRestore() {
        decodeFavoritesBackup(Json.parseToJsonElement("""{"favorite_tags":[null,{}]}"""))
    }
}

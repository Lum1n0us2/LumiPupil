package xyz.quaver.pupil.util

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

        assertEquals(
            tags.take(3) + Tag("tag", "_literal__underscores_"),
            serializer.readFrom(output.toByteArray().inputStream()),
        )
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
            listOf(Tag("artist", "one_two"), Tag("group", "three_four"), Tag("tag", "no_area")),
            restored.tags,
        )
    }

    @Test
    fun oneFavoriteForEverySpellingOfAnImplicitNamespace() {
        val data = Json.parseToJsonElement(
            """{"favorite_tags":[
                {"area":null,"tag":"blue_sky"}, {"tag":"blue_sky"},
                {"area":"","tag":"blue_sky"}, "blue_sky", "tag:blue_sky",
                "female:blue_sky", "male:blue_sky", "tag:blue sky"
            ]}"""
        )
        val restored = decodeFavoritesBackup(data).tags
        assertEquals(
            listOf(
                Tag("tag", "blue_sky"), Tag("female", "blue_sky"),
                Tag("male", "blue_sky"), Tag("tag", "blue sky"),
            ),
            restored,
        )
        val selected = Tag.parseNamespaced("blue_sky")
        assertTrue(selected in restored)
        assertFalse(selected in (restored - selected))
    }

    @Test
    fun existingStoreMigratesOnceAndKeepsLiteralNamesAndOrder() = runTest {
        val serializer = JsonListSerializer(ListSerializer(Tag.serializer()))
        val old = serializer.readFrom(
            """[{"area":null,"tag":"one_two"},{"area":"group","tag":"one_two"},
                {"area":"tag","tag":"one_two"},{"tag":"two__three"}]""".byteInputStream()
        )
        val migration = NormalizeSetMigration(Tag::namespaced)
        assertTrue(migration.shouldMigrate(old))
        val migrated = migration.migrate(old)
        assertFalse(migration.shouldMigrate(migrated))
        val output = ByteArrayOutputStream()
        serializer.writeTo(migrated, output)
        assertEquals(
            listOf(Tag("tag", "one_two"), Tag("group", "one_two"), Tag("tag", "two__three")),
            serializer.readFrom(output.toByteArray().inputStream()),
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

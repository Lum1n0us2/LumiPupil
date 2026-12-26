package xyz.quaver.pupil.util

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class GitHubReleasesTest {
    private val base = "https://github.com/Lum1n0us2/LumiPupil/releases/download"

    private fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        name: String = "LumiPupil-v${tag.removePrefix("v")}.apk",
        state: String = "uploaded",
        body: String = "",
    ): JsonObject = buildJsonObject {
        put("tag_name", tag)
        put("draft", draft)
        put("prerelease", prerelease)
        put("body", body)
        putJsonArray("assets") {
            addJsonObject {
                put("name", "$name.sha256")
                put("state", "uploaded")
                put("browser_download_url", "$base/$tag/$name.sha256")
            }
            addJsonObject {
                put("name", name)
                put("state", state)
                put("browser_download_url", "$base/$tag/$name")
            }
        }
    }

    @Test
    fun numericVersionsAndMatchingApkDoNotDependOnReleaseOrAssetOrder() {
        val releases = JsonArray(listOf(release("v1.9.9"), release("v1.10.0"), release("1.1.1")))
        val latest = requireNotNull(selectUpdate(releases, "1.1.0", false))
        assertEquals("1.10.0", latest.releaseVersion())
        assertEquals("$base/v1.10.0/LumiPupil-v1.10.0.apk", getApkUrl(latest))
    }

    @Test
    fun currentAndOlderVersionsAreNeverOffered() {
        val releases = JsonArray(listOf(release("v1.1.1"), release("v1.0.0")))
        for (installed in listOf("1.1.1", "1.1.1-DEBUG", "1.2.0", "2.0.0", "unknown"))
            assertNull(selectUpdate(releases, installed, false))
        assertTrue(isNewerVersion("v1.1.1", "1.1.0"))
        assertFalse(isNewerVersion("1.1.1-beta", "1.1.1"))
    }

    @Test
    fun betaIsOptInAndPromotesToStable() {
        val releases = JsonArray(
            listOf(
                release("v1.2.0-beta.2", prerelease = true),
                release("v1.2.0-beta.10", prerelease = true),
                release("v1.1.2", prerelease = true),
                release("v1.1.1"),
            )
        )
        assertEquals("1.1.1", selectUpdate(releases, "1.1.0", false)?.releaseVersion())
        assertEquals("1.2.0-beta.10", selectUpdate(releases, "1.1.0", true)?.releaseVersion())
        assertTrue(isNewerVersion("1.2.0", "1.2.0-beta.10"))
    }

    @Test
    fun ignoresDraftsMissingOrIncompleteAssetsAndBrokenEntries() {
        val broken = listOf(
            JsonPrimitive(false),
            buildJsonObject { put("tag_name", "1.2.0") },
            release("v1.5.0", draft = true),
            release("v1.4.0", name = "LumiPupil-v1.2.1.apk"),
            release("v1.3.0", state = "new"),
            release("v1.2.0", name = "Pupil.zip"),
            release("nightly"),
            release("v1.99999999999.0"),
        )
        assertNull(selectUpdate(JsonArray(broken), "1.1.0", true))
        val stable = release("v1.1.1")
        assertEquals(stable, selectUpdate(JsonArray(broken + stable), "1.1.0", true))
    }

    @Test
    fun notesUseLocalizedSectionWithoutTheSourceFooter() {
        val update = release("v1.1.1", body = """
            # Release Note(v1.1.1)

            ## 한국어
            - 새 기능

            ## English
            - New feature

            ## 日本語
            - 新機能

            [Source / 소스 코드](https://github.com/Lum1n0us2/LumiPupil)
        """.trimIndent().replace("\n", "\r\n"))
        assertEquals("- 새 기능", releaseNotes(update, Locale.KOREAN))
        assertEquals("- New feature", releaseNotes(update, Locale.CHINESE))
        assertEquals("- 新機能", releaseNotes(update, Locale.JAPANESE))
        assertEquals("Fix", releaseNotes(release("v1.1.1", body = "## English\nFix"), Locale.KOREAN))
        assertEquals("Fix", releaseNotes(release("v1.1.1", body = "Fix"), Locale.KOREAN))
    }
}

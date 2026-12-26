package xyz.quaver.pupil.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LumiReleaseTest {
    private fun feed(vararg names: String) = Json.parseToJsonElement(
        names.joinToString(prefix = """{"assets":[""", postfix = "]}") {
            """{"name":"$it","browser_download_url":"https://example.org/$it"}"""
        }
    ).jsonObject

    @Test fun selectsOnlyLumiPupilApks() {
        assertEquals(
            "https://example.org/LumiPupil-v1.0.0.apk",
            getApkUrl(feed("Pupil-v6.1.3.apk", "LumiPupil-v1.0.0.apk.sha256", "LumiPupil-v1.0.0.apk")),
        )
        assertNull(getApkUrl(feed("Pupil-v6.1.3.apk")))
        assertNull(getApkUrl(feed("LumiPupil-vinvalid.apk", "LumiPupil-v1.0.0.apk.sha256")))
    }

    @Test fun anAssetListAloneCannotTriggerAnUpdate() {
        val assets = feed("LumiPupil-v1.1.1.apk")
        assertNull(selectUpdate(JsonArray(listOf(assets)), "1.1.0", false))
    }
}

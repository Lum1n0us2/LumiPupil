package xyz.quaver.pupil.util

import java.io.File
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element

class ShareFilesTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun sharingTheSameNameTwiceDoesNotChangeTheFirstRecipientFile() {
        val first = newShareFile(cache.root, "image.webp").apply { writeText("first") }
        val second = newShareFile(cache.root, "image.webp").apply { writeText("second") }
        assertNotEquals(first, second)
        assertEquals("first", first.readText())
        assertTrue(first.setLastModified(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25)))
        val unrelated = cache.newFile("keep")
        val backup = newShareFile(cache.root, "pupil-backup.json")
        assertFalse(first.exists())
        assertEquals("second", second.readText())
        assertTrue(unrelated.isFile)
        assertEquals(File(cache.root, "shared"), backup.parentFile)
    }

    @Test fun providerOnlyExposesDedicatedDirectories() {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/file_paths.xml"))
        val children = document.documentElement.childNodes
        val rules = (0 until children.length).mapNotNull { children.item(it) as? Element }
        assertEquals(2, rules.size)
        assertEquals(mapOf("cache-path" to "shared/", "external-files-path" to "updates/"),
            rules.associate { it.tagName to it.getAttribute("path") })
    }
}

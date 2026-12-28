package xyz.quaver.pupil.util

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class AndroidBackupRulesTest {
    @Test fun systemBackupAndDeviceTransferAllowOnlyDisplayPreferences() {
        val allowed = setOf("datastore/night_mode", "datastore/list_style")
        for ((file, groups) in mapOf(
            "backup_rules" to listOf("full-backup-content"),
            "data_extraction_rules" to listOf("cloud-backup", "device-transfer"),
        )) {
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/xml/$file.xml"))
            for (group in groups) {
                val sections = xml.getElementsByTagName(group)
                assertEquals(group, 1, sections.length)
                val includes = (sections.item(0) as Element).getElementsByTagName("include")
                val paths = (0 until includes.length).map { index ->
                    val rule = includes.item(index) as Element
                    assertEquals("file", rule.getAttribute("domain"))
                    rule.getAttribute("path")
                }
                assertEquals(group, allowed, paths.toSet())
            }
        }
    }
}

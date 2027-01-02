package com.simplesoftware.browser.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Ensures Android backup rules stay a strict allowlist containing only app settings (`main.xml.xml`).
 */
class BackupRulesXmlTest {
    private fun xmlFile(name: String): File {
        val candidates = listOf(
            File("src/main/res/xml/$name"),
            File("app/src/main/res/xml/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $name from ${File(".").absolutePath}")
    }

    private fun parse(name: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile(name)).documentElement

    private fun childElements(parent: Element): List<Element> {
        val nodes = parent.childNodes
        return (0 until nodes.length)
            .map { nodes.item(it) }
            .filterIsInstance<Element>()
    }

    private fun assertOnlyMainSettingsIncluded(section: Element) {
        val children = childElements(section)
        assertEquals(1, children.size)
        val entry = children.single()
        assertEquals("include", entry.tagName)
        assertEquals("sharedpref", entry.getAttribute("domain"))
        assertEquals("main.xml.xml", entry.getAttribute("path"))
    }

    @Test
    fun backupRulesIncludesOnlyMainSettings() {
        val root = parse("backup_rules.xml")
        assertEquals("full-backup-content", root.tagName)
        assertOnlyMainSettingsIncluded(root)
    }

    @Test
    fun dataExtractionRulesIncludesOnlyMainSettingsForCloudAndDeviceTransfer() {
        val root = parse("data_extraction_rules.xml")
        assertEquals("data-extraction-rules", root.tagName)
        val sections = childElements(root).associateBy { it.tagName }
        assertEquals(setOf("cloud-backup", "device-transfer"), sections.keys)
        assertOnlyMainSettingsIncluded(assertNotNullAndReturn(sections["cloud-backup"]))
        assertOnlyMainSettingsIncluded(assertNotNullAndReturn(sections["device-transfer"]))
    }

    private fun assertNotNullAndReturn(element: Element?): Element {
        assertNotNull(element)
        return element!!
    }
}

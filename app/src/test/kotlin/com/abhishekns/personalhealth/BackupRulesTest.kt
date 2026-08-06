package com.abhishekns.personalhealth

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackupRulesTest {
    @Test
    fun manifestDisablesAutomaticBackupAndReferencesBothRuleFormats() {
        val application = parse("src/main/AndroidManifest.xml")
            .getElementsByTagName("application")
            .item(0) as Element

        assertEquals("false", application.androidAttribute("allowBackup"))
        assertEquals(
            "@xml/backup_rules",
            application.androidAttribute("fullBackupContent"),
        )
        assertEquals(
            "@xml/data_extraction_rules",
            application.androidAttribute("dataExtractionRules"),
        )
    }

    @Test
    fun legacyRulesExcludeEverySensitiveStorageClass() {
        val exclusions = exclusions(parse("src/main/res/xml/backup_rules.xml"))

        assertSensitiveExclusions(exclusions)
    }

    @Test
    fun cloudAndDeviceTransferRulesExcludeEverySensitiveStorageClass() {
        val document = parse("src/main/res/xml/data_extraction_rules.xml")
        val cloud = document.getElementsByTagName("cloud-backup").item(0) as Element
        val deviceTransfer =
            document.getElementsByTagName("device-transfer").item(0) as Element

        assertSensitiveExclusions(exclusions(cloud))
        assertSensitiveExclusions(exclusions(deviceTransfer))
    }

    private fun assertSensitiveExclusions(exclusions: Set<Exclusion>) {
        assertTrue(Exclusion("database", ".") in exclusions)
        SENSITIVE_PATHS.forEach { path ->
            assertTrue(Exclusion("file", path) in exclusions, "file/$path")
            assertTrue(Exclusion("root", path) in exclusions, "root/$path")
        }
    }

    private fun exclusions(root: org.w3c.dom.Node): Set<Exclusion> {
        return buildSet {
            fun visit(node: org.w3c.dom.Node) {
                if (node is Element && node.tagName == "exclude") {
                    add(Exclusion(node.getAttribute("domain"), node.getAttribute("path")))
                }
                val children = node.childNodes
                for (index in 0 until children.length) {
                    visit(children.item(index))
                }
            }
            visit(root)
        }
    }

    private fun parse(relativePath: String) =
        DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(projectFile(relativePath))

    private fun projectFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.isFile) return direct
        val fromRoot = File("app", relativePath)
        check(fromRoot.isFile) { "Missing source file: $relativePath" }
        return fromRoot
    }

    private fun Element.androidAttribute(name: String): String =
        getAttributeNS(ANDROID_NAMESPACE, name)

    private data class Exclusion(
        val domain: String,
        val path: String,
    )

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
        val SENSITIVE_PATHS = setOf(
            "cryptographic",
            "staging",
            "temporary",
            "audit",
            "indexes",
        )
    }
}

package com.abhishekns.personalhealth

import com.abhishekns.personalhealth.core.foundation.FoundationText
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FoundationResourcesTest {
    @Test
    fun everyAccessibleFoundationTextHasALocalizableResource() {
        val resources = parse("src/main/res/values/strings.xml")
            .getElementsByTagName("string")
        val strings = buildMap {
            for (index in 0 until resources.length) {
                val element = resources.item(index) as Element
                put(element.getAttribute("name"), element.textContent)
            }
        }

        FoundationText.entries.forEach { text ->
            val name = text.name.lowercase()
            assertTrue(name in strings, "Missing @string/$name")
            assertTrue(strings.getValue(name).isNotBlank(), "@string/$name is blank")
        }
        strings.values.forEach { value ->
            assertFalse(value.any { it in BIDI_CONTROL_CHARACTERS })
        }
    }

    @Test
    fun manifestEnablesRtlAndUsesResourceBackedApplicationLabel() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val application = manifest
            .getElementsByTagName("application")
            .item(0) as Element

        assertEquals("true", application.androidAttribute("supportsRtl"))
        assertEquals("@string/app_name", application.androidAttribute("label"))
        assertEquals("@mipmap/ic_launcher", application.androidAttribute("icon"))
        val activities = manifest.getElementsByTagName("activity")
        assertEquals(1, activities.length)
        val activity = activities.item(0) as Element
        assertEquals(".MainActivity", activity.androidAttribute("name"))
        assertEquals("true", activity.androidAttribute("exported"))
        val categories = manifest.getElementsByTagName("category")
        assertTrue(
            (0 until categories.length).any {
                (categories.item(it) as Element).androidAttribute("name") ==
                    "android.intent.category.LAUNCHER"
            },
        )
        val permissions = manifest.getElementsByTagName("uses-permission")
        for (index in 0 until permissions.length) {
            val permission = permissions.item(index) as Element
            assertFalse(
                permission.androidAttribute("name") == "android.permission.INTERNET",
            )
        }
    }

    @Test
    fun productionSourcesDoNotEmitOperationalDetailsToLogs() {
        val repositoryRoot = requireNotNull(
            projectFile("src/main").canonicalFile
                .parentFile
                ?.parentFile
                ?.parentFile,
        )
        val forbidden = listOf(
            "android.util.Log",
            "Log.",
            "println(",
            "printStackTrace(",
            "System.out",
            "Timber.",
        )

        repositoryRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && "src${File.separator}main" in it.path }
            .forEach { source ->
                val content = source.readText()
                forbidden.forEach { token ->
                    assertFalse(content.contains(token), "${source.name} contains $token")
                }
            }
    }

    @Test
    fun sensitiveComposeInputsAreNotSavedAcrossProcessState() {
        val activity = projectFile(
            "src/main/kotlin/com/abhishekns/personalhealth/MainActivity.kt",
        ).readText()
        assertFalse(activity.contains("rememberSaveable"))
        assertFalse(activity.contains("SavedStateHandle"))
    }

    @Test
    fun fileCleanerNeverTouchesUnselectedExternalDocument() = kotlinx.coroutines.test.runTest {
        val directory = java.nio.file.Files.createTempDirectory("owned-artifacts").toFile()
        try {
            val owned = File(directory, "owned").apply {
                mkdir()
                resolve("wellness.tmp").writeText("sensitive")
            }
            val external = File(directory, "selected-backup.phbackup").apply {
                writeText("user controlled")
            }
            val cleaner = AndroidFileArtifactCleaner(
                com.abhishekns.personalhealth.core.foundation.SensitiveArtifactKind.BACKUP_STAGING,
                listOf(owned),
            )

            assertEquals(
                com.abhishekns.personalhealth.core.foundation.ArtifactOperationResult.Removed,
                cleaner.remove(),
            )
            assertFalse(owned.exists())
            assertTrue(external.isFile)
            assertEquals("user controlled", external.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun parse(relativePath: String) =
        DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(projectFile(relativePath))

    private fun projectFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromRoot = File("app", relativePath)
        check(fromRoot.exists()) { "Missing source: $relativePath" }
        return fromRoot
    }

    private fun Element.androidAttribute(name: String): String =
        getAttributeNS(ANDROID_NAMESPACE, name)

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
        val BIDI_CONTROL_CHARACTERS = setOf(
            '\u061c',
            '\u200e',
            '\u200f',
            '\u202a',
            '\u202b',
            '\u202c',
            '\u202d',
            '\u202e',
            '\u2066',
            '\u2067',
            '\u2068',
            '\u2069',
        )
    }
}

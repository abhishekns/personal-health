package com.abhishekns.personalhealth.core.backup

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptedBackupServiceTest {
    @Test
    fun `successful backup reopens exact persisted bytes before metadata-only audit`() = runBlocking {
        val document = FakeDocument()
        val audits = mutableListOf<BackupAuditMetadata>()
        val service = service(audits = audits)
        val ownedSecret = "do not persist".toCharArray()

        val result = service.create(
            selected = setOf(HYDRATION),
            passphrase = MutableBackupPassphrase.takeOwnership(ownedSecret),
            document = BackupDocumentSelection.Selected(document),
        )

        val success = assertIs<BackupResult.Success>(result)
        assertTrue(success.receipt.integrityVerified)
        assertEquals(2, success.receipt.recordCount)
        assertEquals(1, document.outputCloseCount)
        assertEquals(1, document.inputOpenCount)
        assertTrue(ownedSecret.all { it == '\u0000' })
        assertEquals(1, audits.size)
        assertEquals(setOf(HYDRATION), audits.single().categories)
        assertEquals(2, audits.single().recordCount)
        assertFalse(document.bytes.toString(Charsets.ISO_8859_1).contains("do not persist"))
    }

    @Test
    fun `selected category exclusion and empty selected category rules are exact`() = runBlocking {
        val document = FakeDocument()
        val result = service(
            snapshots = listOf(
                snapshot(HYDRATION, 2),
                snapshot(SLEEP, 1),
                snapshot(EMPTY, 0),
            ),
        ).create(
            selected = setOf(HYDRATION, EMPTY),
            passphrase = secret(),
            document = BackupDocumentSelection.Selected(document),
        )

        assertIs<BackupResult.Success>(result)
        val plaintext = testContainer().decryptAndAuthenticate(
            document.bytes.inputStream(),
            document.bytes.size.toLong(),
            "strong passphrase".toCharArray(),
        )
        val names = zipNames(plaintext)
        assertTrue("data/hydration.json" in names)
        assertFalse("data/sleep.json" in names)
        assertFalse("data/empty.json" in names)
        assertFalse(plaintext.toString(Charsets.UTF_8).contains("database"))
    }

    @Test
    fun `close then truncate and persisted length mismatch never succeed`() = runBlocking {
        val document = FakeDocument(truncateOnClose = 5, deleteResult = true)

        val result = service().create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        val failure = assertIs<BackupResult.Failure>(result)
        assertIs<BackupFailure.PersistedLengthMismatch>(failure.reason)
        assertFalse(failure.unverifiedArtifactMayRemain)
        assertTrue(document.deleteCalled)
    }

    @Test
    fun `reopen failure returns warning when cleanup cannot remove artifact`() = runBlocking {
        val document = FakeDocument(readFailure = IOException("provider offline"), deleteResult = false)

        val result = service().create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        val failure = assertIs<BackupResult.Failure>(result)
        assertIs<BackupFailure.PersistedDocumentUnreadable>(failure.reason)
        assertTrue(failure.unverifiedArtifactMayRemain)
        assertTrue(document.deleteCalled)
    }

    @Test
    fun `provider-modified bytes fail authentication and are cleaned`() = runBlocking {
        val document = FakeDocument(modifyOnRead = true)

        val result = service().create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        val failure = assertIs<BackupResult.Failure>(result)
        assertIs<BackupFailure.PersistedAuthentication>(failure.reason)
        assertFalse(failure.unverifiedArtifactMayRemain)
    }

    @Test
    fun `cancellation clears mutable secret without touching provider or audit`() = runBlocking {
        val audits = mutableListOf<BackupAuditMetadata>()
        val value = "strong passphrase".toCharArray()

        val result = service(audits = audits).create(
            setOf(HYDRATION),
            MutableBackupPassphrase.takeOwnership(value),
            BackupDocumentSelection.Cancelled,
        )

        assertIs<BackupFailure.Cancelled>(assertIs<BackupResult.Failure>(result).reason)
        assertTrue(value.all { it == '\u0000' })
        assertTrue(audits.isEmpty())
    }

    @Test
    fun `audit happens only after verification and failure is not success shaped`() = runBlocking {
        val audits = mutableListOf<BackupAuditMetadata>()
        val document = FakeDocument(modifyOnRead = true)

        val result = service(audits = audits).create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        assertIs<BackupResult.Failure>(result)
        assertTrue(audits.isEmpty())
    }

    @Test
    fun `preview exposes selected snapshot counts`() = runBlocking {
        val preview = service().preview(setOf(HYDRATION))

        assertEquals(mapOf(HYDRATION to 2), preview.counts)
    }

    @Test
    fun `prepared ZIP payload is byte stable`() {
        val codec = BackupPayloadCodec(BackupLimits())
        val snapshots = listOf(snapshot(HYDRATION, 2))
        val createdAt = Instant.parse("2026-08-06T08:00:00Z")
        val first = codec.prepare(snapshots, createdAt, "0.1.0")
        val second = codec.prepare(snapshots, createdAt, "0.1.0")
        val firstBytes = ByteArrayOutputStream().also { codec.write(first, it) }.toByteArray()
        val secondBytes = ByteArrayOutputStream().also { codec.write(second, it) }.toByteArray()

        assertTrue(firstBytes.contentEquals(secondBytes))
        assertEquals(first.zipLength, firstBytes.size.toLong())
        assertEquals(
            "ed0339130cb80d177bcce10ce5d3898381dc93449bedc3c7d12932f2a563b4ea",
            first.entries.single { it.name == "schema/manifest-v1.schema.json" }.bytes.sha256(),
        )
        assertEquals(
            "8ce6c52d6304ea9effc9c926d1a8e5db15b973097fc3e5bef5623466e259fde4",
            first.entries.single { it.name == "schema/category-v1.schema.json" }.bytes.sha256(),
        )
    }

    @Test
    fun `manifest count mismatch is rejected`() {
        val codec = BackupPayloadCodec(BackupLimits())
        val prepared = codec.prepare(
            listOf(snapshot(HYDRATION, 2)),
            Instant.parse("2026-08-06T08:00:00Z"),
            "0.1.0",
        )
        val tamperedEntries = prepared.entries.map { entry ->
            if (entry.name == "manifest.json") {
                entry.copy(
                    bytes = entry.bytes.toString(Charsets.UTF_8)
                        .replace("\"recordCount\":2", "\"recordCount\":3")
                        .toByteArray(),
                )
            } else {
                entry
            }
        }
        val tampered = ByteArrayOutputStream().also {
            codec.write(prepared.copy(entries = tamperedEntries), it)
        }.toByteArray()

        kotlin.test.assertFailsWith<IllegalArgumentException> {
            codec.verify(tampered, prepared.selectedCategories)
        }
    }

    private fun service(
        snapshots: List<BackupCategorySnapshot> = listOf(snapshot(HYDRATION, 2)),
        audits: MutableList<BackupAuditMetadata> = mutableListOf(),
    ): EncryptedBackupService {
        val source = BackupSnapshotSource { selected ->
            snapshots.filter { it.category.id in selected }
        }
        return EncryptedBackupService(
            knownCategories = setOf(HYDRATION, SLEEP, EMPTY),
            snapshotSource = source,
            auditSink = BackupAuditSink {
                audits += it
            },
            appVersion = "0.1.0",
            clock = Clock.fixed(Instant.parse("2026-08-06T08:00:00Z"), ZoneOffset.UTC),
            limits = BackupLimits(),
            container = testContainer(),
        )
    }

    private fun snapshot(id: BackupCategoryId, count: Int): BackupCategorySnapshot =
        BackupCategorySnapshot(
            category = ReleasedBackupCategory(
                id,
                recordType("wellness.${id.value}"),
                schemaVersion(1),
            ),
            records = List(count) { index ->
                jsonObject(
                    "createdAt" to "2026-08-06T08:00:00Z".json(),
                    "eventTime" to jsonObject(
                        "kind" to if (index == 0) "date".json() else "offset-date-time".json(),
                        "offset" to if (index == 0) JsonValue.NullValue else "+05:30".json(),
                        "precision" to if (index == 0) "date".json() else "minute".json(),
                        "value" to if (index == 0) "2026-08-06".json() else
                            "2026-08-06T13:30".json(),
                    ),
                    "modifiedAt" to "2026-08-06T08:00:00Z".json(),
                    "recordId" to "00000000-0000-0000-0000-00000000000${index + 1}".json(),
                    "recordType" to "wellness.${id.value}".json(),
                    "revisions" to jsonArray(
                        listOf(
                            jsonObject(
                                "change" to jsonObject("kind" to "created".json()),
                                "createdAt" to "2026-08-06T08:00:00Z".json(),
                                "number" to 1.json(),
                                "payload" to jsonObject(
                                    "note" to "पानी Καλημέρα".json(),
                                    "unit" to "millilitre".json(),
                                    "value" to JsonValue.NumberValue("250.00"),
                                ),
                                "provenance" to jsonObject(
                                    "originType" to "manual".json(),
                                ),
                                "recordId" to
                                    "00000000-0000-0000-0000-00000000000${index + 1}".json(),
                                "revisionId" to
                                    "10000000-0000-0000-0000-00000000000${index + 1}".json(),
                            ),
                        ),
                    ),
                    "schemaVersion" to 1.json(),
                    "status" to "active".json(),
                )
            },
        )

    private fun secret(): MutableBackupPassphrase =
        MutableBackupPassphrase.takeOwnership("strong passphrase".toCharArray())

    private fun testContainer(): PhBackupContainer = PhBackupContainer(
        TEST_PARAMETERS,
        TEST_POLICY,
        FastTestKeyDeriver,
        SecureRandom(),
        BackupLimits(),
    )

    private fun zipNames(bytes: ByteArray): Set<String> {
        val result = linkedSetOf<String>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) result += (zip.nextEntry ?: break).name
        }
        return result
    }

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

    private class FakeDocument(
        private val truncateOnClose: Int = 0,
        private val readFailure: IOException? = null,
        private val deleteResult: Boolean = true,
        private val modifyOnRead: Boolean = false,
    ) : BackupDocument {
        var bytes = ByteArray(0)
        var outputCloseCount = 0
        var inputOpenCount = 0
        var deleteCalled = false

        override fun openOutput(): OutputStream = object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                outputCloseCount++
                bytes = toByteArray().let {
                    if (truncateOnClose == 0) it else it.copyOf(it.size - truncateOnClose)
                }
            }
        }

        override fun openInput(): InputStream {
            inputOpenCount++
            readFailure?.let { throw it }
            val persisted = bytes.copyOf()
            if (modifyOnRead) persisted[persisted.lastIndex] =
                (persisted.last().toInt() xor 1).toByte()
            return ByteArrayInputStream(persisted)
        }

        override fun persistedLength(): Long = bytes.size.toLong()

        override fun delete(): Boolean {
            deleteCalled = true
            if (deleteResult) bytes = ByteArray(0)
            return deleteResult
        }
    }

    private companion object {
        val HYDRATION = BackupCategoryId("hydration")
        val SLEEP = BackupCategoryId("sleep")
        val EMPTY = BackupCategoryId("empty")
    }
}

private fun recordType(value: String) =
    (com.abhishekns.personalhealth.core.model.RecordType.parse(value) as
        com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid).value

private fun schemaVersion(value: Int) =
    (com.abhishekns.personalhealth.core.model.SchemaVersion.of(value) as
        com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid).value

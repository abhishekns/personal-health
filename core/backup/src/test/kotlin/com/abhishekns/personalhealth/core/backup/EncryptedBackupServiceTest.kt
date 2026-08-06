package com.abhishekns.personalhealth.core.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.nio.file.attribute.FileTime
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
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
            passphrase = MutableBackupPassphrase.forBackupCreation(ownedSecret),
            document = BackupDocumentSelection.Selected(document),
        )

        val success = assertIs<BackupResult.Success>(result)
        assertTrue(success.receipt.integrityVerified)
        assertEquals(2, success.receipt.recordCount)
        assertEquals(1, document.outputCloseCount)
        assertEquals(1, document.inputOpenCount)
        assertTrue(ownedSecret.all { it == '\u0000' })
        assertEquals(1, audits.size)
        assertEquals(BackupAuditResult.SUCCESS, audits.single().result)
        assertNull(audits.single().failureCode)
        assertEquals(setOf(HYDRATION), audits.single().categories)
        assertEquals(2, audits.single().recordCount)
        assertFalse(document.bytes.toString(Charsets.ISO_8859_1).contains("do not persist"))
        assertFalse(document.deleteCalled)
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
    fun `persisted schema validation failure is audited and never succeeds`() = runBlocking {
        val audits = mutableListOf<BackupAuditMetadata>()
        val document = FakeDocument(
            readTransform = { rewritePersistedStatus(it, "bogus!") },
        )

        val result = service(audits = audits).create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        assertIs<BackupFailure.PersistedValidation>(assertIs<BackupResult.Failure>(result).reason)
        assertEquals(BackupAuditFailureCode.SCHEMA_VALIDATION, audits.single().failureCode)
        assertFalse(document.bytes.isNotEmpty())
    }

    @Test
    fun `cancellation clears mutable secret without touching provider or audit`() = runBlocking {
        val audits = mutableListOf<BackupAuditMetadata>()
        val value = "strong passphrase".toCharArray()

        val result = service(audits = audits).create(
            setOf(HYDRATION),
            MutableBackupPassphrase.forBackupCreation(value),
            BackupDocumentSelection.Cancelled,
        )

        assertIs<BackupFailure.Cancelled>(assertIs<BackupResult.Failure>(result).reason)
        assertTrue(value.all { it == '\u0000' })
        assertTrue(audits.isEmpty())
    }

    @Test
    fun `invalid selection cleans an already-created document and reports cleanup failure`() =
        runBlocking {
            val document = FakeDocument(deleteResult = false)

            val result = service().create(
                emptySet(),
                secret(),
                BackupDocumentSelection.Selected(document),
            )

            val failure = assertIs<BackupResult.Failure>(result)
            assertIs<BackupFailure.NoCategoriesSelected>(failure.reason)
            assertTrue(failure.unverifiedArtifactMayRemain)
            assertTrue(document.deleteCalled)
            assertEquals(0, document.outputCloseCount)
        }

    @Test
    fun `creation passphrase has exclusive ownership and consumed bytes are cleared`() =
        runBlocking {
            val caller = "strong passphrase".toCharArray()
            val passphrase = MutableBackupPassphrase.forBackupCreation(caller)
            assertTrue(caller.all { it == '\u0000' })
            caller.fill('x')
            val keyDeriver = RecordingKeyDeriver()
            val document = FakeDocument()

            val result = service(container = testContainer(keyDeriver)).create(
                setOf(HYDRATION),
                passphrase,
                BackupDocumentSelection.Selected(document),
            )

            assertIs<BackupResult.Success>(result)
            assertTrue(requireNotNull(keyDeriver.lastPassphrase).all { it == '\u0000' })
            val verificationSecret = "strong passphrase".toCharArray()
            val plaintext = try {
                testContainer().decryptAndAuthenticate(
                    document.bytes.inputStream(),
                    document.bytes.size.toLong(),
                    verificationSecret,
                )
            } finally {
                verificationSecret.fill('\u0000')
            }
            assertTrue(plaintext.isNotEmpty())
            plaintext.fill(0)
        }

    @Test
    fun `closed passphrase is rejected before destination access`() {
        val passphrase = secret()
        passphrase.close()
        val document = FakeDocument()
        val audits = mutableListOf<BackupAuditMetadata>()

        assertFailsWith<IllegalStateException> {
            runBlocking {
                service(audits = audits).create(
                    setOf(HYDRATION),
                    passphrase,
                    BackupDocumentSelection.Selected(document),
                )
            }
        }

        assertEquals(0, document.outputCloseCount)
        assertEquals(0, document.inputOpenCount)
        assertTrue(document.deleteCalled)
        assertTrue(audits.isEmpty())
    }

    @Test
    fun `consumed passphrase cannot be reused`() = runBlocking {
        val passphrase = secret()
        assertIs<BackupResult.Success>(
            service().create(
                setOf(HYDRATION),
                passphrase,
                BackupDocumentSelection.Selected(FakeDocument()),
            ),
        )
        val secondDocument = FakeDocument()

        assertFailsWith<IllegalStateException> {
            runBlocking {
                service().create(
                    setOf(HYDRATION),
                    passphrase,
                    BackupDocumentSelection.Selected(secondDocument),
                )
            }
        }

        assertEquals(0, secondDocument.outputCloseCount)
        assertEquals(0, secondDocument.inputOpenCount)
    }

    @Test
    fun `only one concurrent passphrase consumption succeeds and it zeroizes`() = runBlocking {
        val passphrase = secret()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val rejected = CompletableDeferred<Throwable>()
        val successes = AtomicInteger()
        var consumed: CharArray? = null
        val attempts = List(2) {
            async(Dispatchers.Default) {
                runCatching {
                    passphrase.consume { secret ->
                        consumed = secret
                        entered.complete(Unit)
                        release.await()
                    }
                }.onSuccess {
                    successes.incrementAndGet()
                }.onFailure {
                    rejected.complete(it)
                }
            }
        }

        entered.await()
        assertIs<IllegalStateException>(rejected.await())
        release.complete(Unit)
        attempts.awaitAll()

        assertEquals(1, successes.get())
        assertTrue(requireNotNull(consumed).all { it == '\u0000' })
    }

    @Test
    fun `authentication failure appends only metadata failure audit`() = runBlocking {
        val audits = mutableListOf<BackupAuditMetadata>()
        val document = FakeDocument(modifyOnRead = true)

        val result = service(audits = audits).create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        assertIs<BackupResult.Failure>(result)
        assertEquals(1, audits.size)
        assertEquals(BackupAuditResult.FAILURE, audits.single().result)
        assertEquals(BackupAuditFailureCode.AUTHENTICATION, audits.single().failureCode)
        assertEquals(setOf(HYDRATION), audits.single().categories)
        assertEquals(2, audits.single().recordCount)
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
        val entries = readZipEntries(firstBytes)

        assertTrue(firstBytes.contentEquals(secondBytes))
        assertEquals(first.zipLength, firstBytes.size.toLong())
        assertEquals(
            "ed0339130cb80d177bcce10ce5d3898381dc93449bedc3c7d12932f2a563b4ea",
            entries.single { it.name == "schema/manifest-v1.schema.json" }.bytes.sha256(),
        )
        assertEquals(
            "57fdc96996f4fc959e044ce39e107192d36df59da81dc49abf0823682184f612",
            entries.single { it.name == "schema/category-v1.schema.json" }.bytes.sha256(),
        )
        assertTrue(first.delete())
        assertTrue(second.delete())
    }

    @Test
    fun `manifest count mismatch is rejected`() {
        val codec = BackupPayloadCodec(BackupLimits())
        val prepared = codec.prepare(
            listOf(snapshot(HYDRATION, 2)),
            Instant.parse("2026-08-06T08:00:00Z"),
            "0.1.0",
        )
        val preparedBytes = ByteArrayOutputStream().also { codec.write(prepared, it) }.toByteArray()
        val tamperedEntries = readZipEntries(preparedBytes).map { entry ->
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
        val tampered = writeStoredZip(tamperedEntries)

        assertFailsWith<IllegalArgumentException> {
            codec.verify(tampered, prepared.selectedCategories)
        }
        assertTrue(prepared.delete())
    }

    @Test
    fun `creation policy is Unicode aware and rejects weak secrets before destination access`() {
        val empty = CharArray(0)
        val permissiveInternalPolicy = BackupPassphrasePolicy(0, 256, 0)
        permissiveInternalPolicy.requireValid(empty)
        assertFailsWith<IllegalArgumentException> {
            MutableBackupPassphrase.forBackupCreation(empty)
        }
        val short = "short".toCharArray()
        assertFailsWith<IllegalArgumentException> {
            MutableBackupPassphrase.forBackupCreation(short)
        }
        assertTrue(short.all { it == '\u0000' })
        assertFailsWith<IllegalArgumentException> {
            MutableBackupPassphrase.forBackupCreation("aaaaaaaaaaaa".toCharArray())
        }
        val unicode = "🔐健康backup安全12".toCharArray()
        MutableBackupPassphrase.forBackupCreation(unicode).close()
        assertTrue(unicode.all { it == '\u0000' })
    }

    @Test
    fun `audit contract is metadata-only allow-listed`() {
        assertEquals(
            setOf(
                "categories",
                "containerVersion",
                "failureCode",
                "occurredAt",
                "recordCount",
                "result",
            ),
            BackupAuditMetadata::class.java.declaredFields
                .filterNot { it.isSynthetic }
                .map { it.name }
                .toSet(),
        )
        assertEquals(
            setOf(
                "SERIALIZATION",
                "DOCUMENT_WRITE",
                "PERSISTED_LENGTH",
                "PERSISTED_READ",
                "AUTHENTICATION",
                "SCHEMA_VALIDATION",
            ),
            BackupAuditFailureCode.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `generated documents reject unknown fields and incomplete provenance before output`() =
        runBlocking {
            val valid = snapshot(HYDRATION, 1)
            val original = valid.records.single()
            val unknownRecordField = valid.copy(
                records = listOf(JsonValue.ObjectValue(original.fields + ("unknown" to 1.json()))),
            )
            val document = FakeDocument()
            val audits = mutableListOf<BackupAuditMetadata>()

            val result = service(
                snapshots = listOf(unknownRecordField),
                audits = audits,
            ).create(
                setOf(HYDRATION),
                secret(),
                BackupDocumentSelection.Selected(document),
            )

            assertIs<BackupFailure.Serialization>(assertIs<BackupResult.Failure>(result).reason)
            assertEquals(0, document.outputCloseCount)
            assertEquals(BackupAuditFailureCode.SERIALIZATION, audits.single().failureCode)
            assertTrue(document.deleteCalled)

            val revision = (original.fields.getValue("revisions") as JsonValue.ArrayValue)
                .values.single() as JsonValue.ObjectValue
            val incomplete = jsonObject("originType" to "manual".json())
            val malformedRevision = JsonValue.ObjectValue(
                revision.fields + ("provenance" to incomplete),
            )
            val malformedRecord = JsonValue.ObjectValue(
                original.fields + (
                    "revisions" to JsonValue.ArrayValue(listOf(malformedRevision))
                    ),
            )
            assertFailsWith<IllegalArgumentException> {
                BackupPayloadCodec(BackupLimits()).prepare(
                    listOf(valid.copy(records = listOf(malformedRecord))),
                    Instant.parse("2026-08-06T08:00:00Z"),
                    "0.1.0",
                )
            }
            Unit
        }

    @Test
    fun `date-only event forbids offset field`() {
        val valid = snapshot(HYDRATION, 1)
        val record = valid.records.single()
        val time = record.fields.getValue("eventTime") as JsonValue.ObjectValue
        val malformed = JsonValue.ObjectValue(
            record.fields + (
                "eventTime" to JsonValue.ObjectValue(
                    time.fields + ("offset" to "+00:00".json()),
                )
                ),
        )

        assertFailsWith<IllegalArgumentException> {
            BackupPayloadCodec(BackupLimits()).prepare(
                listOf(valid.copy(records = listOf(malformed))),
                Instant.parse("2026-08-06T08:00:00Z"),
                "0.1.0",
            )
        }
    }

    @Test
    fun `invalid UUID and payload shape are rejected before encryption`() {
        val valid = snapshot(HYDRATION, 1)
        val record = valid.records.single()
        val badId = JsonValue.ObjectValue(record.fields + ("recordId" to "not-a-uuid".json()))
        assertFailsWith<IllegalArgumentException> {
            BackupPayloadCodec(BackupLimits()).prepare(
                listOf(valid.copy(records = listOf(badId))),
                Instant.parse("2026-08-06T08:00:00Z"),
                "0.1.0",
            )
        }

        val revision = (record.fields.getValue("revisions") as JsonValue.ArrayValue)
            .values.single() as JsonValue.ObjectValue
        val payload = revision.fields.getValue("payload") as JsonValue.ObjectValue
        val badPayload = JsonValue.ObjectValue(
            payload.fields + ("unexpected" to JsonValue.BooleanValue(true)),
        )
        val badRevision = JsonValue.ObjectValue(revision.fields + ("payload" to badPayload))
        val badRecord = JsonValue.ObjectValue(
            record.fields + ("revisions" to JsonValue.ArrayValue(listOf(badRevision))),
        )
        assertFailsWith<IllegalArgumentException> {
            BackupPayloadCodec(BackupLimits()).prepare(
                listOf(valid.copy(records = listOf(badRecord))),
                Instant.parse("2026-08-06T08:00:00Z"),
                "0.1.0",
            )
        }
    }

    @Test
    fun `changed field schema boundaries match creation and readback validation`() {
        val codec = BackupPayloadCodec(BackupLimits())
        val createdAt = Instant.parse("2026-08-06T08:00:00Z")
        val accepted = listOf(
            listOf("a"),
            listOf("a".repeat(120)),
            listOf("a.b2.cD3"),
        )
        accepted.forEach { fields ->
            val prepared = codec.prepare(
                listOf(snapshotWithCorrection(fields)),
                createdAt,
                "0.1.0",
            )
            val validZip = ByteArrayOutputStream().also { codec.write(prepared, it) }.toByteArray()
            codec.verify(validZip, prepared.selectedCategories)
            assertTrue(prepared.delete())
        }

        val baseline = codec.prepare(
            listOf(snapshotWithCorrection(listOf("validField"))),
            createdAt,
            "0.1.0",
        )
        val baselineBytes = ByteArrayOutputStream().also { codec.write(baseline, it) }.toByteArray()
        val schema = readZipEntries(baselineBytes)
            .single { it.name == "schema/category-v1.schema.json" }
            .bytes.toString(Charsets.UTF_8)
        assertTrue(schema.contains("\"minItems\": 1"))
        assertTrue(schema.contains("\"minLength\": 1"))
        assertTrue(schema.contains("\"maxLength\": 120"))
        assertTrue(schema.contains("\"pattern\": \"^[a-z][A-Za-z0-9]*"))

        val rejected = listOf(
            emptyList(),
            listOf("a".repeat(121)),
            listOf("A"),
            listOf("a.B"),
            listOf("a_underscore"),
        )
        rejected.forEach { fields ->
            assertFailsWith<IllegalArgumentException> {
                codec.prepare(
                    listOf(snapshotWithCorrection(fields)),
                    createdAt,
                    "0.1.0",
                )
            }
            assertFailsWith<IllegalArgumentException> {
                codec.verify(
                    rewriteChangedFields(baselineBytes, fields),
                    baseline.selectedCategories,
                )
            }
        }
        assertTrue(baseline.delete())
    }

    private fun rewriteChangedFields(
        preparedBytes: ByteArray,
        changedFields: List<String>,
    ): ByteArray {
        val entries = readZipEntries(preparedBytes)
        val originalData = entries.single { it.name == "data/hydration.json" }
        val originalFields = CanonicalJson.encode(jsonArray(listOf("validField".json())))
            .toString(Charsets.UTF_8)
        val replacementFields = CanonicalJson.encode(jsonArray(changedFields.map { it.json() }))
            .toString(Charsets.UTF_8)
        val changedData = originalData.bytes.toString(Charsets.UTF_8)
            .replace(originalFields, replacementFields)
            .toByteArray()
        require(!changedData.contentEquals(originalData.bytes))
        val changedEntries = entries.map { entry ->
            when (entry.name) {
                originalData.name -> entry.copy(bytes = changedData)
                "manifest.json" -> entry.copy(
                    bytes = entry.bytes.toString(Charsets.UTF_8)
                        .replace(originalData.bytes.sha256(), changedData.sha256())
                        .toByteArray(),
                )
                else -> entry
            }
        }
        return writeStoredZip(changedEntries)
    }

    @Test
    fun `entry bound accepts 64 non-empty categories and rejects 65`() {
        val codec = BackupPayloadCodec(BackupLimits())
        val maximum = (0 until MAXIMUM_BACKUP_CATEGORIES).map {
            snapshot(BackupCategoryId("category-$it"), 1)
        }

        val prepared = codec.prepare(maximum, Instant.parse("2026-08-06T08:00:00Z"), "0.1.0")
        val bytes = ByteArrayOutputStream().also { codec.write(prepared, it) }.toByteArray()

        assertEquals(FIXED_ZIP_ENTRY_COUNT + MAXIMUM_BACKUP_CATEGORIES, zipNames(bytes).size)
        assertTrue(prepared.delete())
        assertFailsWith<IllegalArgumentException> {
            codec.prepare(
                maximum + snapshot(BackupCategoryId("category-64"), 1),
                Instant.parse("2026-08-06T08:00:00Z"),
                "0.1.0",
            )
        }
    }

    @Test
    fun `cleanup exception preserves artifact warning and audit failure never masks primary`() =
        runBlocking {
            val document = FakeDocument(
                readFailure = IOException("provider offline"),
                deleteFailure = UnsupportedOperationException("cannot delete"),
            )
            val result = service(
                auditSink = BackupAuditSink { throw IOException("audit unavailable") },
            ).create(
                setOf(HYDRATION),
                secret(),
                BackupDocumentSelection.Selected(document),
            )

            val failure = assertIs<BackupResult.Failure>(result)
            assertIs<BackupFailure.PersistedDocumentUnreadable>(failure.reason)
            assertTrue(failure.unverifiedArtifactMayRemain)
            assertTrue(failure.failureAuditWriteFailed)
        }

    @Test
    fun `document write failure is audited without secret or destination metadata`() = runBlocking {
        val audits = mutableListOf<BackupAuditMetadata>()
        val document = FakeDocument(writeFailure = IOException("quota exceeded"))

        val result = service(audits = audits).create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(document),
        )

        assertIs<BackupFailure.DocumentWrite>(assertIs<BackupResult.Failure>(result).reason)
        assertEquals(BackupAuditFailureCode.DOCUMENT_WRITE, audits.single().failureCode)
        assertEquals(2, audits.single().recordCount)
        assertTrue(document.deleteCalled)
    }

    @Test
    fun `aggregate overflow stops before later category materialization and clears staging`() =
        runBlocking {
            val directory = Files.createTempDirectory("backup-overflow").toFile()
            try {
                val staging = TrackingFileStagingArea(directory)
                val limits = BackupLimits(
                    maximumContainerBytes = 32 * 1024,
                    maximumExpandedBytes = 17 * 1024,
                    maximumEntryBytes = 10 * 1024,
                )
                val read = mutableListOf<BackupCategoryId>()
                val snapshots = listOf(HYDRATION, SLEEP, EMPTY).associateWith {
                    snapshotWithNote(it, "x".repeat(5_000))
                }
                val source = BackupSnapshotSource { selected, consume ->
                    selected.sortedBy { it.value }.forEach { id ->
                        read += id
                        consume(requireNotNull(snapshots[id]))
                    }
                }
                val document = FakeDocument()

                val result = service(
                    stagingArea = staging,
                    snapshotSource = source,
                    knownCategories = snapshots.keys,
                    limits = limits,
                ).create(
                    snapshots.keys,
                    secret(),
                    BackupDocumentSelection.Selected(document),
                )

                assertIs<BackupFailure.Serialization>(
                    assertIs<BackupResult.Failure>(result).reason,
                )
                assertTrue(read.size < snapshots.size)
                assertTrue(document.deleteCalled)
                assertEquals(0, staging.liveFiles)
                assertTrue(directory.listFiles().orEmpty().isEmpty())
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun `large bounded backup stages files and recovers interrupted artifacts`() = runBlocking {
        val directory = Files.createTempDirectory("backup-bounded").toFile()
        try {
            val staging = TrackingFileStagingArea(directory)
            staging.create().openOutput().use { it.write("interrupted".toByteArray()) }
            val limits = BackupLimits(
                maximumContainerBytes = 128 * 1024,
                maximumExpandedBytes = 64 * 1024,
                maximumEntryBytes = 16 * 1024,
            )
            val snapshots = listOf(HYDRATION, SLEEP, EMPTY).map {
                snapshotWithNote(it, "x".repeat(10_000))
            }
            val document = FakeDocument()

            val result = service(
                snapshots = snapshots,
                stagingArea = staging,
                knownCategories = snapshots.map { it.category.id }.toSet(),
                limits = limits,
            ).create(
                snapshots.map { it.category.id }.toSet(),
                secret(),
                BackupDocumentSelection.Selected(document),
            )

            assertIs<BackupResult.Success>(result)
            assertTrue(staging.recoveryCount >= 1)
            assertTrue(staging.createdCount >= snapshots.size + 3)
            assertTrue(staging.maximumLiveFiles <= snapshots.size + 1)
            assertEquals(0, staging.liveFiles)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            assertFalse(document.deleteCalled)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `cancellation after document selection cleans provider and staged plaintext`() {
        val directory = Files.createTempDirectory("backup-cancel").toFile()
        try {
            val staging = TrackingFileStagingArea(directory)
            val document = FakeDocument()
            val source = BackupSnapshotSource { _, consume ->
                consume(snapshot(HYDRATION, 1))
                throw CancellationException("cancelled")
            }

            assertFailsWith<CancellationException> {
                runBlocking {
                    service(
                        stagingArea = staging,
                        snapshotSource = source,
                    ).create(
                        setOf(HYDRATION),
                        secret(),
                        BackupDocumentSelection.Selected(document),
                    )
                }
            }

            assertTrue(document.deleteCalled)
            assertEquals(0, staging.liveFiles)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `cleanup failure never replaces cancellation`() {
        val document = FakeDocument(
            deleteFailure = IOException("provider refused cleanup"),
        )
        val source = BackupSnapshotSource { _, _ ->
            throw CancellationException("cancelled")
        }

        val cancellation = assertFailsWith<CancellationException> {
            runBlocking {
                service(snapshotSource = source).create(
                    setOf(HYDRATION),
                    secret(),
                    BackupDocumentSelection.Selected(document),
                )
            }
        }

        assertEquals("cancelled", cancellation.message)
        assertTrue(document.deleteCalled)
        assertEquals(
            "Unverified backup artifact could not be removed",
            cancellation.suppressed.single().message,
        )
    }

    @Test
    fun `KDF and success-audit failures clean the selected document`() = runBlocking {
        val kdfDocument = FakeDocument()
        val failingDeriver = KeyDeriver { _, _, _, _ -> throw IOException("KDF unavailable") }
        val kdfResult = service(
            container = testContainer(failingDeriver),
        ).create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(kdfDocument),
        )
        assertIs<BackupFailure.DocumentWrite>(
            assertIs<BackupResult.Failure>(kdfResult).reason,
        )
        assertTrue(kdfDocument.deleteCalled)

        val auditDocument = FakeDocument()
        val auditResult = service(
            auditSink = BackupAuditSink { metadata ->
                if (metadata.result == BackupAuditResult.SUCCESS) {
                    throw IOException("audit unavailable")
                }
            },
        ).create(
            setOf(HYDRATION),
            secret(),
            BackupDocumentSelection.Selected(auditDocument),
        )
        assertIs<BackupFailure.AuditWrite>(
            assertIs<BackupResult.Failure>(auditResult).reason,
        )
        assertTrue(auditDocument.deleteCalled)
        assertTrue(auditDocument.bytes.isEmpty())
    }

    @Test
    fun `readback failure removes all staged files`() = runBlocking {
        val directory = Files.createTempDirectory("backup-readback").toFile()
        try {
            val staging = TrackingFileStagingArea(directory)
            val document = FakeDocument(readFailure = IOException("offline"))

            val result = service(stagingArea = staging).create(
                setOf(HYDRATION),
                secret(),
                BackupDocumentSelection.Selected(document),
            )

            assertIs<BackupFailure.PersistedDocumentUnreadable>(
                assertIs<BackupResult.Failure>(result).reason,
            )
            assertEquals(0, staging.liveFiles)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun BackupPayloadCodec.prepare(
        snapshots: List<BackupCategorySnapshot>,
        createdAt: Instant,
        appVersion: String,
    ): PreparedBackupPayload {
        val preparation = preparation(InMemoryBackupStagingArea(), createdAt, appVersion)
        var payload: PreparedBackupPayload? = null
        return try {
            snapshots.forEach(preparation::add)
            preparation.finish().also { payload = it }
        } finally {
            try {
                preparation.close()
            } catch (failure: Exception) {
                payload?.delete()
                throw failure
            }
        }
    }

    private fun BackupPayloadCodec.verify(
        plaintext: ByteArray,
        expectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
    ) = verify(plaintext.inputStream(), plaintext.size.toLong(), expectedCategories)

    private fun service(
        snapshots: List<BackupCategorySnapshot> = listOf(snapshot(HYDRATION, 2)),
        audits: MutableList<BackupAuditMetadata> = mutableListOf(),
        auditSink: BackupAuditSink = BackupAuditSink { audits += it },
        container: PhBackupContainer? = null,
        stagingArea: BackupStagingArea = InMemoryBackupStagingArea(),
        snapshotSource: BackupSnapshotSource? = null,
        knownCategories: Set<BackupCategoryId> = setOf(HYDRATION, SLEEP, EMPTY),
        limits: BackupLimits = BackupLimits(),
    ): EncryptedBackupService {
        val source = snapshotSource ?: BackupSnapshotSource { selected, consume ->
            snapshots.filter { it.category.id in selected }.forEach { consume(it) }
        }
        return EncryptedBackupService(
            knownCategories = knownCategories,
            snapshotSource = source,
            auditSink = auditSink,
            appVersion = "0.1.0",
            clock = Clock.fixed(Instant.parse("2026-08-06T08:00:00Z"), ZoneOffset.UTC),
            limits = limits,
            container = container ?: testContainer(limits = limits),
            stagingArea = stagingArea,
        )
    }

    private fun snapshot(id: BackupCategoryId, count: Int): BackupCategorySnapshot =
        BackupCategorySnapshot(
            category = ReleasedBackupCategory(
                id,
                recordType("wellness.${id.value}"),
                schemaVersion(1),
                TEST_PAYLOAD_VALIDATOR,
            ),
            records = List(count) { index ->
                jsonObject(
                    "createdAt" to "2026-08-06T08:00:00Z".json(),
                    "eventTime" to if (index == 0) {
                        jsonObject(
                            "kind" to "date".json(),
                            "precision" to "date".json(),
                            "value" to "2026-08-06".json(),
                        )

                    } else {
                        jsonObject(
                            "kind" to "offset-date-time".json(),
                            "offset" to "+05:30".json(),
                            "precision" to "minute".json(),
                            "value" to "2026-08-06T13:30".json(),
                        )
                    },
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
                                    "acquisitionHistory" to jsonArray(
                                        listOf(
                                            jsonObject(
                                                "acquiredAt" to
                                                    "2026-08-06T08:00:00Z".json(),
                                                "method" to "manual-entry".json(),
                                            ),
                                        ),
                                    ),
                                    "details" to jsonObject(
                                        "application" to JsonValue.NullValue,
                                        "device" to JsonValue.NullValue,
                                        "externalRecordId" to JsonValue.NullValue,
                                        "externalVersion" to JsonValue.NullValue,
                                    ),
                                    "originalRepresentation" to JsonValue.NullValue,
                                    "originType" to "manual".json(),
                                    "transformations" to jsonArray(emptyList()),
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

    private fun snapshotWithNote(id: BackupCategoryId, note: String): BackupCategorySnapshot {
        val snapshot = snapshot(id, 1)
        val record = snapshot.records.single()
        val revisions = record.fields.getValue("revisions") as JsonValue.ArrayValue
        val revision = revisions.values.single() as JsonValue.ObjectValue
        val payload = revision.fields.getValue("payload") as JsonValue.ObjectValue
        val updatedRevision = JsonValue.ObjectValue(
            revision.fields + (
                "payload" to JsonValue.ObjectValue(payload.fields + ("note" to note.json()))
                ),
        )
        return snapshot.copy(
            records = listOf(
                JsonValue.ObjectValue(
                    record.fields + (
                        "revisions" to JsonValue.ArrayValue(listOf(updatedRevision))
                        ),
                ),
            ),
        )
    }

    private fun snapshotWithCorrection(changedFields: List<String>): BackupCategorySnapshot {
        val snapshot = snapshot(HYDRATION, 1)
        val record = snapshot.records.single()
        val firstRevision = (record.fields.getValue("revisions") as JsonValue.ArrayValue)
            .values.single() as JsonValue.ObjectValue
        val correction = jsonObject(
            "change" to jsonObject(
                "changedFields" to jsonArray(changedFields.map { it.json() }),
                "kind" to "correction".json(),
                "previousRevisionId" to firstRevision.fields.getValue("revisionId"),
                "reason" to JsonValue.NullValue,
            ),
            "createdAt" to "2026-08-06T09:00:00Z".json(),
            "number" to 2.json(),
            "payload" to firstRevision.fields.getValue("payload"),
            "provenance" to firstRevision.fields.getValue("provenance"),
            "recordId" to firstRevision.fields.getValue("recordId"),
            "revisionId" to "20000000-0000-0000-0000-000000000001".json(),
        )
        return snapshot.copy(
            records = listOf(
                JsonValue.ObjectValue(
                    record.fields + (
                        "revisions" to JsonValue.ArrayValue(listOf(firstRevision, correction))
                        ),
                ),
            ),
        )
    }

    private fun secret(): MutableBackupPassphrase =
        MutableBackupPassphrase.forBackupCreation("strong passphrase".toCharArray())

    private fun testContainer(
        keyDeriver: KeyDeriver = FastTestKeyDeriver,
        limits: BackupLimits = BackupLimits(),
    ): PhBackupContainer = PhBackupContainer(
        TEST_PARAMETERS,
        TEST_POLICY,
        keyDeriver,
        SecureRandom(),
        limits,
    )

    private class RecordingKeyDeriver : KeyDeriver {
        var lastPassphrase: CharArray? = null

        override fun derive(
            passphrase: CharArray,
            salt: ByteArray,
            parameters: Argon2idParameters,
            destination: ByteArray,
        ) {
            lastPassphrase = passphrase
            FastTestKeyDeriver.derive(passphrase, salt, parameters, destination)
        }
    }

    private fun zipNames(bytes: ByteArray): Set<String> {
        val result = linkedSetOf<String>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) result += (zip.nextEntry ?: break).name
        }
        return result
    }

    private fun readZipEntries(bytes: ByteArray): List<TestPayloadEntry> {
        val result = mutableListOf<TestPayloadEntry>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                result += TestPayloadEntry(entry.name, zip.readBytes())
            }
        }
        return result
    }

    private fun writeStoredZip(entries: List<TestPayloadEntry>): ByteArray =
        ByteArrayOutputStream().also { output ->
            ZipOutputStream(output, Charsets.UTF_8).use { zip ->
                entries.forEach { payload ->
                    val crc = CRC32().apply { update(payload.bytes) }
                    zip.putNextEntry(
                        ZipEntry(payload.name).apply {
                            method = ZipEntry.STORED
                            size = payload.bytes.size.toLong()
                            compressedSize = size
                            this.crc = crc.value
                            lastModifiedTime = FileTime.fromMillis(315_532_800_000L)
                            lastAccessTime = lastModifiedTime
                            creationTime = lastModifiedTime
                        },
                    )
                    zip.write(payload.bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

    private fun rewritePersistedStatus(containerBytes: ByteArray, status: String): ByteArray {
        require(status.length == "active".length)
        val container = testContainer()
        val plaintext = container.decryptAndAuthenticate(
            containerBytes.inputStream(),
            containerBytes.size.toLong(),
            "strong passphrase".toCharArray(),
        )
        val entries = mutableListOf<TestPayloadEntry>()
        java.util.zip.ZipInputStream(plaintext.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val bytes = zip.readBytes().let {
                    if (entry.name.startsWith("data/")) {
                        it.toString(Charsets.UTF_8)
                            .replace("\"status\":\"active\"", "\"status\":\"$status\"")
                            .toByteArray()
                    } else {
                        it
                    }
                }
                entries += TestPayloadEntry(entry.name, bytes)
            }
        }
        val rewrittenZip = writeStoredZip(entries)
        require(rewrittenZip.size == plaintext.size)
        plaintext.fill(0)
        return ByteArrayOutputStream().also { output ->
            container.encrypt(
                rewrittenZip.size.toLong(),
                "strong passphrase".toCharArray(),
                output,
            ) {
                it.write(rewrittenZip)
            }
        }.toByteArray()
    }

    private class FakeDocument(
        private val truncateOnClose: Int = 0,
        private val readFailure: IOException? = null,
        private val deleteResult: Boolean = true,
        private val modifyOnRead: Boolean = false,
        private val deleteFailure: Exception? = null,
        private val writeFailure: IOException? = null,
        private val readTransform: ((ByteArray) -> ByteArray)? = null,
    ) : BackupDocument {
        var bytes = ByteArray(0)
        var outputCloseCount = 0
        var inputOpenCount = 0
        var deleteCalled = false
        override fun openOutput(): OutputStream {
            writeFailure?.let { throw it }
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    outputCloseCount++
                    bytes = toByteArray().let {
                        if (truncateOnClose == 0) it else it.copyOf(it.size - truncateOnClose)
                    }

                }

            }
        }

        override fun openInput(): InputStream {
            inputOpenCount++
            readFailure?.let { throw it }
            val persisted = readTransform?.invoke(bytes.copyOf()) ?: bytes.copyOf()
            if (modifyOnRead) persisted[persisted.lastIndex] =
                (persisted.last().toInt() xor 1).toByte()
            return ByteArrayInputStream(persisted)
        }

        override fun persistedLength(): Long = bytes.size.toLong()

        override fun delete(): Boolean {
            deleteCalled = true
            deleteFailure?.let { throw it }
            if (deleteResult) bytes = ByteArray(0)
            return deleteResult
        }
    }

    private data class TestPayloadEntry(
        val name: String,
        val bytes: ByteArray,
    )

    private class InMemoryBackupStagingArea : BackupStagingArea {
        private val files = mutableListOf<InMemoryBackupStagedFile>()

        override fun recover() {
            files.forEach { it.delete() }
            files.clear()
        }

        override fun create(): BackupStagedFile =
            InMemoryBackupStagedFile().also(files::add)
    }

    private class TrackingFileStagingArea(
        directory: java.io.File,
    ) : BackupStagingArea {
        private val delegate = FileBackupStagingArea(directory)
        var createdCount = 0
            private set
        var recoveryCount = 0
            private set
        var liveFiles = 0
            private set
        var maximumLiveFiles = 0
            private set

        override fun recover() {
            delegate.recover()
            recoveryCount++
            liveFiles = 0
        }

        override fun create(): BackupStagedFile {
            val staged = delegate.create()
            createdCount++
            liveFiles++
            maximumLiveFiles = maxOf(maximumLiveFiles, liveFiles)
            return object : BackupStagedFile by staged {
                private var deleted = false

                override fun delete(): Boolean {
                    val result = staged.delete()
                    if (result && !deleted) {
                        deleted = true
                        liveFiles--
                    }
                    return result
                }
            }
        }
    }

    private class InMemoryBackupStagedFile : BackupStagedFile {
        private var bytes = ByteArray(0)
        private var deleted = false

        override fun openOutput(): OutputStream {
            check(!deleted)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    bytes.fill(0)
                    bytes = toByteArray()
                }
            }
        }

        override fun openInput(): InputStream {
            check(!deleted)
            return ByteArrayInputStream(bytes)
        }

        override fun length(): Long = bytes.size.toLong()

        override fun delete(): Boolean {
            bytes.fill(0)
            bytes = ByteArray(0)
            deleted = true
            return true
        }
    }

    private companion object {
        val HYDRATION = BackupCategoryId("hydration")
        val SLEEP = BackupCategoryId("sleep")
        val EMPTY = BackupCategoryId("empty")
        val TEST_PAYLOAD_VALIDATOR = BackupPayloadValidator { payload ->
            require(payload.fields.keys == setOf("note", "unit", "value"))
            require(payload.fields["note"] is JsonValue.StringValue)
            require(payload.fields["unit"] is JsonValue.StringValue)
            require(payload.fields["value"] is JsonValue.NumberValue)
        }
    }
}

private fun recordType(value: String) =
    (com.abhishekns.personalhealth.core.model.RecordType.parse(value) as
        com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid).value

private fun schemaVersion(value: Int) =
    (com.abhishekns.personalhealth.core.model.SchemaVersion.of(value) as
        com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid).value

private fun PhBackupContainer.decryptAndAuthenticate(
    input: InputStream,
    actualLength: Long,
    passphrase: CharArray,
    expectedParameters: Argon2idParameters? = null,
): ByteArray = ByteArrayOutputStream().also { output ->
    decryptAndAuthenticate(input, actualLength, passphrase, output, expectedParameters)
}.toByteArray()

package com.abhishekns.personalhealth.core.backup

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.time.Instant
import java.nio.file.attribute.FileTime
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupLimits(
    val maximumContainerBytes: Long = 64L * 1024 * 1024,
    val maximumExpandedBytes: Long = 64L * 1024 * 1024,
    val maximumEntryBytes: Int = 16 * 1024 * 1024,
    val maximumEntries: Int = FIXED_ZIP_ENTRY_COUNT + MAXIMUM_BACKUP_CATEGORIES,
    val maximumRecordsPerCategory: Int = 100_000,
    val json: JsonLimits = JsonLimits(),
)

const val MAXIMUM_BACKUP_CATEGORIES = 64
const val FIXED_ZIP_ENTRY_COUNT = 3

internal class PreparedBackupPayload(
    private val stagedZip: BackupStagedFile,
    val zipLength: Long,
    val selectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
) {
    fun openInput(): InputStream = stagedZip.openInput()

    fun delete(): Boolean = stagedZip.delete()
}

internal data class ExpectedBackupCategory(
    val category: ReleasedBackupCategory,
    val recordCount: Int,
)

internal data class DecodedBackupPayload(
    val createdAt: Instant,
    val categories: List<RestoreCategoryPreview>,
    val records: List<RestoredBackupRecord>,
)

internal class BackupPayloadCodec(
    private val limits: BackupLimits,
) {
    fun preparation(
        stagingArea: BackupStagingArea,
        createdAt: Instant,
        appVersion: String,
    ): BackupPayloadPreparation = BackupPayloadPreparation(stagingArea, createdAt, appVersion)

    fun write(payload: PreparedBackupPayload, output: OutputStream) {
        payload.openInput().use { it.copyTo(output, 8 * 1024) }
    }

    fun verify(
        plaintext: InputStream,
        plaintextLength: Long,
        expectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
    ) {
        require(plaintextLength in 1..limits.maximumExpandedBytes) {
            "Expanded payload limit exceeded"
        }
        verifyZip(plaintext, expectedCategories)
    }

    fun readRestore(
        plaintext: InputStream,
        plaintextLength: Long,
        restoreCategories: Map<BackupCategoryId, ReleasedRestoreCategory<out com.abhishekns.personalhealth.core.model.RecordPayload>>,
    ): DecodedBackupPayload {
        require(plaintextLength in 1..limits.maximumExpandedBytes) {
            "Expanded payload limit exceeded"
        }
        return readRestoreZip(plaintext, restoreCategories)
    }

    internal inner class BackupPayloadPreparation(
        private val stagingArea: BackupStagingArea,
        private val createdAt: Instant,
        private val appVersion: String,
    ) : AutoCloseable {
        private val categories = mutableListOf<StagedCategory>()
        private var rawEntryBytes =
            SchemaAssets.manifest.size.toLong() + SchemaAssets.category.size.toLong()
        private var finished = false

        fun add(snapshot: BackupCategorySnapshot) {
            check(!finished) { "Backup payload preparation is already finished" }
            require(categories.size < MAXIMUM_BACKUP_CATEGORIES) {
                "Too many selected categories"
            }
            require(categories.none { it.expected.category.id == snapshot.category.id }) {
                "Duplicate selected category"
            }
            require(snapshot.records.size <= limits.maximumRecordsPerCategory) {
                "Category record limit exceeded"
            }
            val expected = ExpectedBackupCategory(snapshot.category, snapshot.records.size)
            val root = jsonObject(
                "category" to snapshot.category.id.value.json(),
                "records" to jsonArray(snapshot.records),
                "schemaVersion" to snapshot.category.schemaVersion.value.json(),
            )
            verifyCategoryRoot(root, expected)
            if (snapshot.records.isEmpty()) {
                categories += StagedCategory(expected, null, 0, 0, null)
                return
            }

            val remainingAggregate = limits.maximumExpandedBytes - rawEntryBytes
            require(remainingAggregate > 0) { "Expanded ZIP size limit exceeded" }
            val staged = stagingArea.create()
            var retained = false
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val crc = CRC32()
                staged.openOutput().use { fileOutput ->
                    val bounded = BoundedOutputStream(
                        fileOutput,
                        minOf(limits.maximumEntryBytes.toLong(), remainingAggregate),
                    )
                    DigestOutputStream(CheckedOutputStream(bounded, crc), digest).use { output ->
                        CanonicalJson.write(root, output)
                    }
                }
                val size = staged.length()
                require(size in 1..limits.maximumEntryBytes.toLong()) {
                    "ZIP entry size limit exceeded"
                }
                rawEntryBytes = Math.addExact(rawEntryBytes, size)
                require(rawEntryBytes <= limits.maximumExpandedBytes) {
                    "Expanded ZIP size limit exceeded"
                }
                categories += StagedCategory(
                    expected,
                    staged,
                    size,
                    crc.value,
                    digest.digest().toHex(),
                )
                retained = true
            } finally {
                if (!retained) require(staged.delete()) {
                    "Unable to remove failed category staging"
                }
            }
        }

        fun finish(): PreparedBackupPayload {
            check(!finished) { "Backup payload preparation is already finished" }
            finished = true
            require(categories.isNotEmpty()) { "No selected categories" }
            val sorted = categories.sortedBy { it.expected.category.id.value }
            val expectedCategories = sorted.associate {
                it.expected.category.id to it.expected
            }
            val manifestRoot = jsonObject(
                "appVersion" to appVersion.json(),
                "categories" to jsonArray(sorted.map { staged ->
                    val id = staged.expected.category.id
                    jsonObject(
                        "dataFile" to staged.file?.let { "data/${id.value}.json" }.nullableJson(),
                        "id" to id.value.json(),
                        "recordCount" to staged.expected.recordCount.json(),
                        "schemaVersion" to staged.expected.category.schemaVersion.value.json(),
                        "sha256" to staged.sha256.nullableJson(),
                    )
                }),
                "containerVersion" to PhBackupContainer.VERSION.json(),
                "createdAt" to createdAt.toString().json(),
                "payloadSchemaVersion" to PAYLOAD_SCHEMA_VERSION.json(),
            )
            validateManifest(manifestRoot, expectedCategories)
            val manifest = bounded(CanonicalJson.encode(manifestRoot))
            require(
                Math.addExact(rawEntryBytes, manifest.size.toLong()) <= limits.maximumExpandedBytes,
            ) {
                "Expanded ZIP size limit exceeded"
            }
            val sources = buildList {
                add(ByteArrayEntrySource("manifest.json", manifest))
                add(ByteArrayEntrySource(MANIFEST_SCHEMA_PATH, SchemaAssets.manifest))
                add(ByteArrayEntrySource(CATEGORY_SCHEMA_PATH, SchemaAssets.category))
                sorted.filter { it.file != null }.forEach {
                    add(
                        FileEntrySource(
                            "data/${it.expected.category.id.value}.json",
                            requireNotNull(it.file),
                            it.size,
                            it.crc,
                        ),
                    )
                }
            }
            require(sources.size <= limits.maximumEntries) { "ZIP entry count limit exceeded" }
            val zip = stagingArea.create()
            var retained = false
            try {
                zip.openOutput().use { output ->
                    writeZip(sources, BoundedOutputStream(output, limits.maximumExpandedBytes))
                }
                val zipLength = zip.length()
                require(zipLength in 1..limits.maximumExpandedBytes) {
                    "ZIP payload limit exceeded"
                }
                retained = true
                return PreparedBackupPayload(zip, zipLength, expectedCategories)
            } finally {
                if (!retained) require(zip.delete()) { "Unable to remove failed ZIP staging" }
            }
        }

        override fun close() {
            var deleted = true
            categories.mapNotNull { it.file }.forEach {
                deleted = it.delete() && deleted
            }
            categories.clear()
            require(deleted) { "Unable to remove category staging" }
        }
    }

    private fun verifyZip(
        plaintext: InputStream,
        expectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
    ) {
        val expanded = ExpandedCounter(limits.maximumExpandedBytes, limits.maximumEntries)
        ZipInputStream(plaintext, Charsets.UTF_8).use { zip ->
            val manifest = StrictJsonParser(
                nextEntry(zip, "manifest.json", expanded),
                limits.json,
            ).parse().objectValue()
            zip.closeEntry()
            val hashes = validateManifest(manifest, expectedCategories)
            requireContent(
                nextEntry(zip, MANIFEST_SCHEMA_PATH, expanded),
                SchemaAssets.manifest,
                "Manifest schema differs",
            )
            zip.closeEntry()
            requireContent(
                nextEntry(zip, CATEGORY_SCHEMA_PATH, expanded),
                SchemaAssets.category,
                "Category schema differs",
            )
            zip.closeEntry()
            expectedCategories.values
                .filter { it.recordCount > 0 }
                .sortedBy { it.category.id.value }
                .forEach { expected ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val input = DigestInputStream(
                        nextEntry(
                            zip,
                            "data/${expected.category.id.value}.json",
                            expanded,
                        ),
                        digest,
                    )
                    val root = StrictJsonParser(input, limits.json).parse().objectValue()
                    verifyCategoryRoot(root, expected)
                    require(digest.digest().toHex() == hashes.getValue(expected.category.id)) {
                        "Category checksum mismatch"
                    }
                    zip.closeEntry()
                }
            require(zip.nextEntry == null) { "Unexpected ZIP entries" }
        }
    }

    private fun readRestoreZip(
        plaintext: InputStream,
        restoreCategories: Map<BackupCategoryId, ReleasedRestoreCategory<out com.abhishekns.personalhealth.core.model.RecordPayload>>,
    ): DecodedBackupPayload {
        val expanded = ExpandedCounter(limits.maximumExpandedBytes, limits.maximumEntries)
        ZipInputStream(plaintext, Charsets.UTF_8).use { zip ->
            val manifest = StrictJsonParser(
                nextEntry(zip, "manifest.json", expanded),
                limits.json,
            ).parse().objectValue()
            zip.closeEntry()
            val expectedCategories = expectedRestoreCategories(manifest, restoreCategories)
            val hashes = validateManifest(manifest, expectedCategories)
            requireContent(
                nextEntry(zip, MANIFEST_SCHEMA_PATH, expanded),
                SchemaAssets.manifest,
                "Manifest schema differs",
            )
            zip.closeEntry()
            requireContent(
                nextEntry(zip, CATEGORY_SCHEMA_PATH, expanded),
                SchemaAssets.category,
                "Category schema differs",
            )
            zip.closeEntry()
            val records = mutableListOf<RestoredBackupRecord>()
            expectedCategories.values
                .filter { it.recordCount > 0 }
                .sortedBy { it.category.id.value }
                .forEach { expected ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val input = DigestInputStream(
                        nextEntry(
                            zip,
                            "data/${expected.category.id.value}.json",
                            expanded,
                        ),
                        digest,
                    )
                    val root = StrictJsonParser(input, limits.json).parse().objectValue()
                    verifyCategoryRoot(root, expected)
                    require(digest.digest().toHex() == hashes.getValue(expected.category.id)) {
                        "Category checksum mismatch"
                    }
                    val contract = requireNotNull(restoreCategories[expected.category.id])
                    root.array("records").values.forEach { value ->
                        records += RestoredBackupRecord(
                            category = expected.category.id,
                            record = BackupRecordJsonDecoder.decode(value.objectValue(), contract),
                            contract = contract,
                        )
                    }
                    zip.closeEntry()
                }
            require(zip.nextEntry == null) { "Unexpected ZIP entries" }
            require(records.size == expectedCategories.values.sumOf { it.recordCount }) {
                "Backup record total mismatch"
            }
            require(records.map { it.record.recordId }.toSet().size == records.size) {
                "Duplicate record identity across categories"
            }
            val revisionIds = records.flatMap { record ->
                record.record.revisions.map { it.revisionId }
            }
            require(revisionIds.toSet().size == revisionIds.size) {
                "Duplicate revision identity across records"
            }
            return DecodedBackupPayload(
                createdAt = Instant.parse(manifest.string("createdAt")),
                categories = expectedCategories.values.map {
                    RestoreCategoryPreview(
                        category = it.category.id,
                        schemaVersion = it.category.schemaVersion,
                        recordCount = it.recordCount,
                    )
                },
                records = records,
            )
        }
    }

    private fun expectedRestoreCategories(
        manifest: JsonValue.ObjectValue,
        restoreCategories: Map<BackupCategoryId, ReleasedRestoreCategory<out com.abhishekns.personalhealth.core.model.RecordPayload>>,
    ): Map<BackupCategoryId, ExpectedBackupCategory> {
        manifest.requireFields(
            "appVersion",
            "categories",
            "containerVersion",
            "createdAt",
            "payloadSchemaVersion",
        )
        require(manifest.int("containerVersion") == PhBackupContainer.VERSION) {
            "Unsupported manifest container version"
        }
        require(manifest.int("payloadSchemaVersion") == PAYLOAD_SCHEMA_VERSION) {
            "Unsupported payload schema version"
        }
        val values = manifest.array("categories").values
        require(values.isNotEmpty() && values.size <= MAXIMUM_BACKUP_CATEGORIES) {
            "Manifest category count mismatch"
        }
        return values.associate { value ->
            val category = value.objectValue()
            val id = BackupCategoryId(category.string("id"))
            val contract = requireNotNull(restoreCategories[id]) {
                "Unsupported backup category"
            }
            val schemaVersion = category.int("schemaVersion")
            require(schemaVersion == contract.category.schemaVersion.value) {
                "Unsupported category schema version"
            }
            val recordCount = category.int("recordCount")
            require(recordCount in 0..limits.maximumRecordsPerCategory) {
                "Category record count limit exceeded"
            }
            id to ExpectedBackupCategory(contract.category, recordCount)
        }.also {
            require(it.size == values.size) { "Duplicate manifest category" }
        }
    }

    private fun validateManifest(
        manifest: JsonValue.ObjectValue,
        expectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
    ): Map<BackupCategoryId, String?> {
        manifest.requireFields(
            "appVersion",
            "categories",
            "containerVersion",
            "createdAt",
            "payloadSchemaVersion",
        )
        require(manifest.int("containerVersion") == PhBackupContainer.VERSION) {
            "Unsupported manifest container version"
        }
        require(manifest.int("payloadSchemaVersion") == PAYLOAD_SCHEMA_VERSION) {
            "Unsupported payload schema version"
        }
        Instant.parse(manifest.string("createdAt"))
        require(manifest.string("appVersion").length in 1..128) { "Invalid app version" }
        val categories = manifest.array("categories").values.map { it.objectValue() }
        require(categories.size == expectedCategories.size && categories.isNotEmpty()) {
            "Manifest category count mismatch"
        }
        val actualCategories = linkedMapOf<BackupCategoryId, Pair<Int, Int>>()
        val hashes = linkedMapOf<BackupCategoryId, String?>()
        categories.forEach { category ->
            category.requireFields("dataFile", "id", "recordCount", "schemaVersion", "sha256")
            val id = BackupCategoryId(category.string("id"))
            val schemaVersion = category.int("schemaVersion")
            val count = category.int("recordCount")
            require(actualCategories.put(id, schemaVersion to count) == null) {
                "Duplicate manifest category"
            }
            val expected = requireNotNull(expectedCategories[id]) { "Unexpected manifest category" }
            require(schemaVersion == expected.category.schemaVersion.value) {
                "Unsupported category schema version"
            }
            require(count == expected.recordCount) { "Manifest category count mismatch" }
            if (count == 0) {
                require(category.nullableString("dataFile") == null)
                require(category.nullableString("sha256") == null)
                hashes[id] = null
            } else {
                val expectedPath = "data/${id.value}.json"
                require(category.string("dataFile") == expectedPath)
                val hash = category.string("sha256")
                require(SHA_256.matches(hash)) { "Invalid category checksum" }
                hashes[id] = hash
            }
        }
        require(actualCategories.keys == expectedCategories.keys) {
            "Manifest category selection, schema, or count mismatch"
        }
        return hashes
    }

    private fun verifyCategoryRoot(
        root: JsonValue.ObjectValue,
        expected: ExpectedBackupCategory,
    ) {
        root.requireFields("category", "records", "schemaVersion")
        require(root.string("category") == expected.category.id.value)
        require(root.int("schemaVersion") == expected.category.schemaVersion.value)
        val records = root.array("records").values
        require(
            records.size == expected.recordCount &&
                records.size <= limits.maximumRecordsPerCategory,
        ) {
            "Category record count mismatch"
        }
        records.forEach { recordValue ->
            val record = recordValue.objectValue()
            record.requireFields(
                "createdAt",
                "eventTime",
                "modifiedAt",
                "recordId",
                "recordType",
                "revisions",
                "schemaVersion",
                "status",
            )
            val recordId = record.string("recordId").canonicalUuid()
            require(record.string("recordType") == expected.category.recordType.value)
            require(record.int("schemaVersion") == expected.category.schemaVersion.value)
            require(record.string("status") in setOf("active", "entered-in-error"))
            Instant.parse(record.string("createdAt"))
            Instant.parse(record.string("modifiedAt"))
            record.objectField("eventTime").validateEventTime()
            val revisions = record.array("revisions").values
            require(revisions.isNotEmpty() && revisions.size <= MAX_REVISIONS_PER_RECORD)
            revisions.forEachIndexed { index, revision ->
                val value = revision.objectValue()
                value.requireFields(
                    "change",
                    "createdAt",
                    "number",
                    "payload",
                    "provenance",
                    "recordId",
                    "revisionId",
                )
                value.string("revisionId").canonicalUuid()
                require(value.string("recordId").canonicalUuid() == recordId)
                require(value.int("number") == index + 1)
                Instant.parse(value.string("createdAt"))
                expected.category.payloadValidator.validate(value.objectField("payload"))
                value.objectField("provenance").validateProvenance()
                value.objectField("change").validateChange(index)
            }
        }
    }

    private fun JsonValue.ObjectValue.validateEventTime() {
        when (string("kind")) {
            "date" -> {
                requireFields("kind", "precision", "value")
                require(string("precision") == "date")
                LocalDate.parse(string("value"))
            }
            "instant" -> {
                requireFields("kind", "precision", "value")
                require(string("precision") in TIME_PRECISIONS)
                Instant.parse(string("value"))
            }
            "offset-date-time" -> {
                requireFields("kind", "offset", "precision", "value")
                require(string("precision") in TIME_PRECISIONS)
                LocalDateTime.parse(string("value"))
                ZoneOffset.of(string("offset"))
            }
            else -> error("Unsupported event time kind")
        }
    }

    private fun JsonValue.ObjectValue.validateChange(revisionIndex: Int) {
        when (string("kind")) {
            "created" -> {
                require(revisionIndex == 0) { "Creation change must be first" }
                requireFields("kind")
            }
            "correction" -> {
                require(revisionIndex > 0) { "Correction requires a prior revision" }
                requireFields("changedFields", "kind", "previousRevisionId", "reason")
                string("previousRevisionId").canonicalUuid()
                nullableString("reason")?.let { require(it.length <= 1_000) }
                val fields = array("changedFields").values.map {
                    (it as? JsonValue.StringValue)?.value ?: error("Invalid changed field")
                }
                require(fields.isNotEmpty() && fields.toSet().size == fields.size)
                require(fields.all { it.length in 1..120 && FIELD_PATH.matches(it) })
            }
            else -> error("Unsupported revision change")
        }
    }

    private fun JsonValue.ObjectValue.validateProvenance() {
        requireFields(
            "acquisitionHistory",
            "details",
            "originalRepresentation",
            "originType",
            "transformations",
        )
        require(string("originType") in ORIGIN_TYPES)
        val acquisitions = array("acquisitionHistory").values
        require(acquisitions.size <= MAX_PROVENANCE_ITEMS)
        acquisitions.forEach {
            val event = it.objectValue()
            event.requireFields("acquiredAt", "method")
            Instant.parse(event.string("acquiredAt"))
            require(event.string("method") in ACQUISITION_METHODS)
        }
        val details = objectField("details")
        details.requireFields("application", "device", "externalRecordId", "externalVersion")
        details.fields.values.forEach { value ->
            require(
                value == JsonValue.NullValue ||
                    value is JsonValue.StringValue && value.value.length <= 500,
            ) {
                "Invalid provenance detail"
            }
        }
        when (val original = fields.getValue("originalRepresentation")) {
            JsonValue.NullValue -> Unit
            is JsonValue.ObjectValue -> {
                original.requireFields("unit", "value")
                require(original.string("value").length <= 1_000)
                original.nullableString("unit")?.let { require(it.length <= 500) }
            }
            else -> error("Invalid original representation")
        }
        val transformations = array("transformations").values
        require(transformations.size <= MAX_PROVENANCE_ITEMS)
        transformations.forEach {
            val step = it.objectValue()
            step.requireFields("appliedAt", "identifier", "version")
            Instant.parse(step.string("appliedAt"))
            require(step.string("identifier").isNotBlank())
            require(step.string("version").isNotBlank())
        }
    }

    private fun nextEntry(
        zip: ZipInputStream,
        expectedName: String,
        expanded: ExpandedCounter,
    ): InputStream {
        val entry = requireNotNull(zip.nextEntry) { "Missing ZIP entry $expectedName" }
        expanded.startEntry()
        require(
            !entry.isDirectory &&
                entry.method == ZipEntry.STORED &&
                entry.name == expectedName,
        ) {
            "Unexpected ZIP entry"
        }
        require(entry.size < 0 || entry.size <= limits.maximumEntryBytes) {
            "ZIP entry size limit exceeded"
        }
        return EntryBoundedInputStream(zip, limits.maximumEntryBytes.toLong(), expanded)
    }

    private fun requireContent(input: InputStream, expected: ByteArray, message: String) {
        val buffer = ByteArray(8 * 1024)
        var offset = 0
        while (offset < expected.size) {
            val count = input.read(buffer, 0, minOf(buffer.size, expected.size - offset))
            require(count >= 0) { message }
            if (count == 0) continue
            repeat(count) { index ->
                require(buffer[index] == expected[offset + index]) { message }
            }
            offset += count
        }
        require(input.read() == -1) { message }
    }

    private fun bounded(bytes: ByteArray): ByteArray {
        require(bytes.size <= limits.maximumEntryBytes) { "ZIP entry size limit exceeded" }
        return bytes
    }

    private fun writeZip(entries: List<EntrySource>, output: OutputStream) {
        ZipOutputStream(NonClosingOutputStream(output), Charsets.UTF_8).use { zip ->
            entries.forEach { payload ->
                val entry = ZipEntry(payload.name).apply {
                    method = ZipEntry.STORED
                    size = payload.size
                    compressedSize = size
                    this.crc = payload.crc
                    lastModifiedTime = FileTime.fromMillis(ZIP_TIMESTAMP)
                    lastAccessTime = FileTime.fromMillis(ZIP_TIMESTAMP)
                    creationTime = FileTime.fromMillis(ZIP_TIMESTAMP)
                }
                zip.putNextEntry(entry)
                var copied = 0L
                val buffer = ByteArray(8 * 1024)
                payload.openInput().use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        zip.write(buffer, 0, count)
                        copied += count
                    }
                }
                require(copied == payload.size) { "Staged ZIP entry length changed" }
                zip.closeEntry()
            }
        }
    }

    private sealed interface EntrySource {
        val name: String
        val size: Long
        val crc: Long

        fun openInput(): InputStream
    }

    private class ByteArrayEntrySource(
        override val name: String,
        private val bytes: ByteArray,
    ) : EntrySource {
        override val size: Long = bytes.size.toLong()
        override val crc: Long = CRC32().apply { update(bytes) }.value

        override fun openInput(): InputStream = ByteArrayInputStream(bytes)
    }

    private class FileEntrySource(
        override val name: String,
        private val file: BackupStagedFile,
        override val size: Long,
        override val crc: Long,
    ) : EntrySource {
        override fun openInput(): InputStream = file.openInput()
    }

    private data class StagedCategory(
        val expected: ExpectedBackupCategory,
        val file: BackupStagedFile?,
        val size: Long,
        val crc: Long,
        val sha256: String?,
    )

    private class BoundedOutputStream(
        private val delegate: OutputStream,
        private val maximumBytes: Long,
    ) : OutputStream() {
        private var count = 0L

        override fun write(value: Int) {
            require(count < maximumBytes) { "Expanded ZIP size limit exceeded" }
            delegate.write(value)
            count++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            require(length.toLong() <= maximumBytes - count) {
                "Expanded ZIP size limit exceeded"
            }
            delegate.write(buffer, offset, length)
            count += length
        }

        override fun flush() = delegate.flush()

        override fun close() = delegate.close()
    }

    private class ExpandedCounter(
        private val maximumBytes: Long,
        private val maximumEntries: Int,
    ) {
        private var bytes = 0L
        private var entries = 0

        fun startEntry() {
            entries++
            require(entries <= maximumEntries) {
                "ZIP entry count limit exceeded"
            }
        }

        fun add(count: Int) {
            bytes += count
            require(bytes <= maximumBytes) { "Expanded ZIP size limit exceeded" }
        }
    }

    private class EntryBoundedInputStream(
        input: InputStream,
        private val maximumEntryBytes: Long,
        private val expanded: ExpandedCounter,
    ) : FilterInputStream(input) {
        private var entryBytes = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) record(1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = super.read(buffer, offset, length)
            if (count > 0) record(count)
            return count
        }

        override fun close() = Unit

        private fun record(count: Int) {
            entryBytes += count
            require(entryBytes <= maximumEntryBytes) { "ZIP entry size limit exceeded" }
            expanded.add(count)
        }
    }

    private class NonClosingOutputStream(
        private val delegate: OutputStream,
    ) : OutputStream() {
        override fun write(value: Int) = delegate.write(value)

        override fun write(buffer: ByteArray, offset: Int, length: Int) =
            delegate.write(buffer, offset, length)

        override fun flush() = delegate.flush()
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it) }

    private fun JsonValue.objectValue(): JsonValue.ObjectValue =
        this as? JsonValue.ObjectValue ?: error("Expected JSON object")

    private fun JsonValue.ObjectValue.string(name: String): String =
        (fields[name] as? JsonValue.StringValue)?.value ?: error("Expected string field $name")

    private fun JsonValue.ObjectValue.nullableString(name: String): String? = when (
        val value = fields[name] ?: error("Missing field $name")
    ) {
        JsonValue.NullValue -> null
        is JsonValue.StringValue -> value.value
        else -> error("Expected nullable string field $name")
    }

    private fun JsonValue.ObjectValue.int(name: String): Int =
        (fields[name] as? JsonValue.NumberValue)?.value?.toIntOrNull()
            ?: error("Expected integer field $name")

    private fun JsonValue.ObjectValue.array(name: String): JsonValue.ArrayValue =
        fields[name] as? JsonValue.ArrayValue ?: error("Expected array field $name")

    private fun JsonValue.ObjectValue.objectField(name: String): JsonValue.ObjectValue =
        fields[name] as? JsonValue.ObjectValue ?: error("Expected object field $name")

    private fun JsonValue.ObjectValue.requireFields(vararg names: String) {
        require(fields.keys == names.toSet()) { "JSON object fields do not match schema" }
    }

    private fun String.canonicalUuid(): String {
        require(UUID.fromString(this).toString() == this) { "Invalid UUID" }
        return this
    }

    private companion object {
        const val PAYLOAD_SCHEMA_VERSION = 1
        const val ZIP_TIMESTAMP = 315_532_800_000L
        const val MAX_REVISIONS_PER_RECORD = 10_000
        const val MAX_PROVENANCE_ITEMS = 10_000
        const val MANIFEST_SCHEMA_PATH = "schema/manifest-v1.schema.json"
        const val CATEGORY_SCHEMA_PATH = "schema/category-v1.schema.json"
        val TIME_PRECISIONS = setOf("minute", "second", "millisecond", "nanosecond")
        val ORIGIN_TYPES = setOf("manual", "health-connect", "calculated")
        val ACQUISITION_METHODS = setOf(
            "manual-entry",
            "health-connect-import",
            "calculation",
            "backup-restore",
        )
        val FIELD_PATH = Regex("[a-z][A-Za-z0-9]*(?:\\.[a-z][A-Za-z0-9]*)*")
        val SHA_256 = Regex("[0-9a-f]{64}")
    }
}

private object SchemaAssets {
    val manifest: ByteArray by lazy { load("schemas/manifest-v1.schema.json") }
    val category: ByteArray by lazy { load("schemas/category-v1.schema.json") }

    private fun load(name: String): ByteArray =
        requireNotNull(SchemaAssets::class.java.classLoader?.getResourceAsStream(name)) {
            "Missing packaged backup schema $name"
        }.use { it.readBytes() }
}

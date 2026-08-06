package com.abhishekns.personalhealth.core.backup

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.nio.file.attribute.FileTime
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupLimits(
    val maximumContainerBytes: Long = 64L * 1024 * 1024,
    val maximumExpandedBytes: Long = 64L * 1024 * 1024,
    val maximumEntryBytes: Int = 16 * 1024 * 1024,
    val maximumEntries: Int = 66,
    val maximumRecordsPerCategory: Int = 100_000,
    val json: JsonLimits = JsonLimits(),
)

internal data class PreparedBackupPayload(
    val entries: List<PayloadEntry>,
    val zipLength: Long,
    val selectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
)

internal data class ExpectedBackupCategory(
    val schemaVersion: Int,
    val recordCount: Int,
)

internal data class PayloadEntry(
    val name: String,
    val bytes: ByteArray,
)

internal class BackupPayloadCodec(
    private val limits: BackupLimits,
) {
    fun prepare(
        snapshots: List<BackupCategorySnapshot>,
        createdAt: Instant,
        appVersion: String,
    ): PreparedBackupPayload {
        require(snapshots.size <= 64) { "Too many selected categories" }
        val sorted = snapshots.sortedBy { it.category.id.value }
        require(sorted.map { it.category.id }.toSet().size == sorted.size) {
            "Duplicate selected category"
        }
        sorted.forEach {
            require(it.records.size <= limits.maximumRecordsPerCategory) {
                "Category record limit exceeded"
            }
        }

        val dataEntries = sorted.filter { it.records.isNotEmpty() }.map { snapshot ->
            val bytes = CanonicalJson.encode(
                jsonObject(
                    "category" to snapshot.category.id.value.json(),
                    "records" to jsonArray(snapshot.records),
                    "schemaVersion" to snapshot.category.schemaVersion.value.json(),
                ),
            )
            bounded(PayloadEntry("data/${snapshot.category.id.value}.json", bytes))
        }
        val byCategory = dataEntries.associateBy { entry ->
            BackupCategoryId(entry.name.removePrefix("data/").removeSuffix(".json"))
        }
        val manifest = CanonicalJson.encode(
            jsonObject(
                "appVersion" to appVersion.json(),
                "categories" to jsonArray(sorted.map { snapshot ->
                    val entry = byCategory[snapshot.category.id]
                    jsonObject(
                        "dataFile" to entry?.name.nullableJson(),
                        "id" to snapshot.category.id.value.json(),
                        "recordCount" to snapshot.records.size.json(),
                        "schemaVersion" to snapshot.category.schemaVersion.value.json(),
                        "sha256" to entry?.bytes?.sha256().nullableJson(),
                    )
                }),
                "containerVersion" to PhBackupContainer.VERSION.json(),
                "createdAt" to createdAt.toString().json(),
                "payloadSchemaVersion" to PAYLOAD_SCHEMA_VERSION.json(),
            ),
        )
        val entries = buildList {
            add(bounded(PayloadEntry("manifest.json", manifest)))
            add(bounded(PayloadEntry(MANIFEST_SCHEMA_PATH, SchemaAssets.manifest)))
            add(bounded(PayloadEntry(CATEGORY_SCHEMA_PATH, SchemaAssets.category)))
            addAll(dataEntries)
        }
        require(entries.size <= limits.maximumEntries) { "ZIP entry count limit exceeded" }
        val counter = CountingOutputStream()
        writeZip(entries, counter)
        require(counter.count <= limits.maximumExpandedBytes) { "ZIP payload limit exceeded" }
        return PreparedBackupPayload(
            entries = entries,
            zipLength = counter.count,
            selectedCategories = sorted.associate {
                it.category.id to ExpectedBackupCategory(
                    schemaVersion = it.category.schemaVersion.value,
                    recordCount = it.records.size,
                )
            },
        )
    }

    fun write(payload: PreparedBackupPayload, output: OutputStream) {
        writeZip(payload.entries, output)
    }

    fun verify(
        plaintext: ByteArray,
        expectedCategories: Map<BackupCategoryId, ExpectedBackupCategory>,
    ) {
        require(plaintext.size.toLong() <= limits.maximumExpandedBytes) {
            "Expanded payload limit exceeded"
        }
        val entries = readZip(plaintext)
        require(entries.keys == expectedEntryNames(expectedCategories)) { "Unexpected ZIP entries" }
        require(entries[MANIFEST_SCHEMA_PATH]!!.contentEquals(SchemaAssets.manifest)) {
            "Manifest schema differs"
        }
        require(entries[CATEGORY_SCHEMA_PATH]!!.contentEquals(SchemaAssets.category)) {
            "Category schema differs"
        }
        val manifest = StrictJsonParser(entries.getValue("manifest.json"), limits.json)
            .parse().objectValue()
        require(manifest.int("containerVersion") == PhBackupContainer.VERSION) {
            "Unsupported manifest container version"
        }
        require(manifest.int("payloadSchemaVersion") == PAYLOAD_SCHEMA_VERSION) {
            "Unsupported payload schema version"
        }
        Instant.parse(manifest.string("createdAt"))
        require(manifest.string("appVersion").isNotBlank()) { "Missing app version" }
        val categories = manifest.array("categories").values.map { it.objectValue() }
        require(categories.size == expectedCategories.size) { "Manifest category count mismatch" }
        val actualCategories = linkedMapOf<BackupCategoryId, ExpectedBackupCategory>()
        categories.forEach { category ->
            val id = BackupCategoryId(category.string("id"))
            val actual = ExpectedBackupCategory(
                schemaVersion = category.int("schemaVersion"),
                recordCount = category.int("recordCount"),
            )
            require(actualCategories.put(id, actual) == null) {
                "Duplicate manifest category"
            }
            require(actual.schemaVersion > 0) { "Invalid category schema version" }
            val count = actual.recordCount
            if (count == 0) {
                require(category.nullableString("dataFile") == null)
                require(category.nullableString("sha256") == null)
            } else {
                val expectedPath = "data/${id.value}.json"
                require(category.string("dataFile") == expectedPath)
                val data = entries.getValue(expectedPath)
                require(category.string("sha256") == data.sha256()) { "Category checksum mismatch" }
                verifyCategoryData(data, id, actual)
            }
        }
        require(actualCategories == expectedCategories.toSortedMap(compareBy { it.value })) {
            "Manifest category selection, schema, or count mismatch"
        }
    }

    private fun verifyCategoryData(
        bytes: ByteArray,
        id: BackupCategoryId,
        expected: ExpectedBackupCategory,
    ) {
        val root = StrictJsonParser(bytes, limits.json).parse().objectValue()
        require(root.string("category") == id.value)
        require(root.int("schemaVersion") == expected.schemaVersion)
        val records = root.array("records").values
        require(
            records.size == expected.recordCount &&
                records.size <= limits.maximumRecordsPerCategory,
        ) {
            "Category record count mismatch"
        }
        records.forEach { recordValue ->
            val record = recordValue.objectValue()
            require(record.string("recordId").isNotBlank())
            require(record.string("recordType").isNotBlank())
            require(record.int("schemaVersion") > 0)
            require(record.string("status") in setOf("active", "entered-in-error"))
            Instant.parse(record.string("createdAt"))
            Instant.parse(record.string("modifiedAt"))
            record.objectField("eventTime")
            val revisions = record.array("revisions").values
            require(revisions.isNotEmpty() && revisions.size <= MAX_REVISIONS_PER_RECORD)
            revisions.forEach { revision ->
                val value = revision.objectValue()
                require(value.string("revisionId").isNotBlank())
                require(value.int("number") > 0)
                Instant.parse(value.string("createdAt"))
                value.objectField("payload")
                value.objectField("provenance")
                value.objectField("change")
            }
        }
    }

    private fun readZip(plaintext: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(plaintext.inputStream(), Charsets.UTF_8).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory && entry.method == ZipEntry.STORED) {
                    "Unsupported ZIP entry"
                }
                require(isAllowedPath(entry.name)) { "ZIP entry is not allowed" }
                require(result.size < limits.maximumEntries) { "ZIP entry count limit exceeded" }
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    require(output.size() + read <= limits.maximumEntryBytes) {
                        "ZIP entry size limit exceeded"
                    }
                    total += read
                    require(total <= limits.maximumExpandedBytes) {
                        "Expanded ZIP size limit exceeded"
                    }
                    output.write(buffer, 0, read)
                }
                require(result.put(entry.name, output.toByteArray()) == null) {
                    "Duplicate ZIP entry"
                }
                zip.closeEntry()
            }
        }
        return result
    }

    private fun expectedEntryNames(
        categories: Map<BackupCategoryId, ExpectedBackupCategory>,
    ): Set<String> = buildSet {
        add("manifest.json")
        add(MANIFEST_SCHEMA_PATH)
        add(CATEGORY_SCHEMA_PATH)
        categories.filterValues { it.recordCount > 0 }.keys.forEach {
            add("data/${it.value}.json")
        }
    }

    private fun isAllowedPath(path: String): Boolean =
        path == "manifest.json" ||
            path == MANIFEST_SCHEMA_PATH ||
            path == CATEGORY_SCHEMA_PATH ||
            (
                path.startsWith("data/") &&
                    path.endsWith(".json") &&
                    runCatching {
                        BackupCategoryId(path.removePrefix("data/").removeSuffix(".json"))
                    }.isSuccess
                )

    private fun bounded(entry: PayloadEntry): PayloadEntry {
        require(entry.bytes.size <= limits.maximumEntryBytes) { "ZIP entry size limit exceeded" }
        return entry
    }

    private fun writeZip(entries: List<PayloadEntry>, output: OutputStream) {
        ZipOutputStream(NonClosingOutputStream(output), Charsets.UTF_8).use { zip ->
            entries.forEach { payload ->
                val crc = CRC32().apply { update(payload.bytes) }
                val entry = ZipEntry(payload.name).apply {
                    method = ZipEntry.STORED
                    size = payload.bytes.size.toLong()
                    compressedSize = size
                    this.crc = crc.value
                    lastModifiedTime = FileTime.fromMillis(ZIP_TIMESTAMP)
                    lastAccessTime = FileTime.fromMillis(ZIP_TIMESTAMP)
                    creationTime = FileTime.fromMillis(ZIP_TIMESTAMP)
                }
                zip.putNextEntry(entry)
                zip.write(payload.bytes)
                zip.closeEntry()
            }
        }
    }

    private class CountingOutputStream : OutputStream() {
        var count = 0L
            private set

        override fun write(value: Int) {
            count++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            count += length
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

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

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

    private companion object {
        const val PAYLOAD_SCHEMA_VERSION = 1
        const val ZIP_TIMESTAMP = 315_532_800_000L
        const val MAX_REVISIONS_PER_RECORD = 10_000
        const val MANIFEST_SCHEMA_PATH = "schema/manifest-v1.schema.json"
        const val CATEGORY_SCHEMA_PATH = "schema/category-v1.schema.json"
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

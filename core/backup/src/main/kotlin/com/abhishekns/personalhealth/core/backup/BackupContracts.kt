package com.abhishekns.personalhealth.core.backup

import com.abhishekns.personalhealth.core.data.RecordQuery
import com.abhishekns.personalhealth.core.data.WellnessRecordRepository
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.SchemaVersion
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

@JvmInline
value class BackupCategoryId(val value: String) {
    init {
        require(FORMAT.matches(value)) { "Invalid backup category identifier" }
    }

    private companion object {
        val FORMAT = Regex("[a-z][a-z0-9-]{0,63}")
    }
}

data class ReleasedBackupCategory(
    val id: BackupCategoryId,
    val recordType: RecordType,
    val schemaVersion: SchemaVersion,
)

fun interface BackupPayloadMapper<P : RecordPayload> {
    fun map(payload: P): JsonValue.ObjectValue
}

interface BackupCategoryReader {
    val category: ReleasedBackupCategory

    suspend fun read(): BackupCategorySnapshot
}

class RepositoryBackupCategoryReader<P : RecordPayload>(
    override val category: ReleasedBackupCategory,
    private val repository: WellnessRecordRepository<P>,
    private val payloadMapper: BackupPayloadMapper<P>,
) : BackupCategoryReader {
    override suspend fun read(): BackupCategorySnapshot {
        val records = repository.query(
            RecordQuery(
                recordType = category.recordType,
                includeEnteredInError = true,
            ),
        )
        require(records.all {
            it.recordType == category.recordType && it.schemaVersion == category.schemaVersion
        }) {
            "Repository returned a record outside the released category schema"
        }
        return BackupCategorySnapshot(
            category,
            records.map { BackupRecordJsonMapper.map(it, payloadMapper) },
        )
    }
}

data class BackupCategorySnapshot(
    val category: ReleasedBackupCategory,
    val records: List<JsonValue.ObjectValue>,
)

fun interface BackupSnapshotSource {
    suspend fun snapshot(selected: Set<BackupCategoryId>): List<BackupCategorySnapshot>
}

data class BackupAuditMetadata(
    val occurredAt: Instant,
    val containerVersion: Int,
    val categories: Set<BackupCategoryId>,
    val recordCount: Int,
)

fun interface BackupAuditSink {
    suspend fun appendSuccessfulBackup(metadata: BackupAuditMetadata)
}

interface BackupDocument {
    fun openOutput(): OutputStream

    fun openInput(): InputStream

    fun persistedLength(): Long?

    fun delete(): Boolean
}

sealed interface BackupDocumentSelection {
    data class Selected(val document: BackupDocument) : BackupDocumentSelection

    data object Cancelled : BackupDocumentSelection
}

class MutableBackupPassphrase private constructor(
    private val value: CharArray,
) : AutoCloseable {
    internal fun chars(): CharArray = value

    override fun close() {
        value.fill('\u0000')
    }

    companion object {
        fun takeOwnership(value: CharArray): MutableBackupPassphrase {
            require(value.isNotEmpty()) { "Passphrase cannot be empty" }
            return MutableBackupPassphrase(value)
        }
    }
}

data class BackupPreview(
    val counts: Map<BackupCategoryId, Int>,
)

data class BackupReceipt(
    val createdAt: Instant,
    val containerVersion: Int,
    val categories: Set<BackupCategoryId>,
    val recordCount: Int,
    val persistedLength: Long,
    val integrityVerified: Boolean = true,
)

sealed interface BackupFailure {
    data object Cancelled : BackupFailure

    data object NoCategoriesSelected : BackupFailure

    data class UnknownCategories(val categories: Set<BackupCategoryId>) : BackupFailure

    data class Serialization(val cause: Throwable) : BackupFailure

    data class DocumentWrite(val cause: Throwable) : BackupFailure

    data class PersistedLengthMismatch(
        val expected: Long,
        val actual: Long,
    ) : BackupFailure

    data class PersistedDocumentUnreadable(val cause: Throwable) : BackupFailure

    data class PersistedAuthentication(val cause: Throwable) : BackupFailure

    data class PersistedValidation(val cause: Throwable) : BackupFailure

    data class AuditWrite(val cause: Throwable) : BackupFailure
}

sealed interface BackupResult {
    data class Success(val receipt: BackupReceipt) : BackupResult

    data class Failure(
        val reason: BackupFailure,
        val unverifiedArtifactMayRemain: Boolean,
    ) : BackupResult
}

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
    val payloadValidator: BackupPayloadValidator,
)

fun interface BackupPayloadMapper<P : RecordPayload> {
    fun map(payload: P): JsonValue.ObjectValue
}

/**
 * Enforces the released category's exact payload shape after bounded JSON parsing.
 * Implementations must reject unknown fields and validate canonical values and units.
 */
fun interface BackupPayloadValidator {
    fun validate(payload: JsonValue.ObjectValue)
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
    val result: BackupAuditResult,
    val containerVersion: Int,
    val categories: Set<BackupCategoryId>,
    val recordCount: Int?,
    val failureCode: BackupAuditFailureCode?,
)

fun interface BackupAuditSink {
    suspend fun append(metadata: BackupAuditMetadata)
}

enum class BackupAuditResult {
    SUCCESS,
    FAILURE,
}

enum class BackupAuditFailureCode {
    SERIALIZATION,
    DOCUMENT_WRITE,
    PERSISTED_LENGTH,
    PERSISTED_READ,
    AUTHENTICATION,
    SCHEMA_VALIDATION,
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
        /**
         * Takes ownership after creation-strength validation. Confirmation is a UI/use-case
         * responsibility and must happen before calling this function.
         */
        fun forBackupCreation(
            value: CharArray,
            policy: BackupPassphrasePolicy = BackupPassphrasePolicy.APPROVED_CREATION,
        ): MutableBackupPassphrase {
            try {
                policy.requireValid(value)
            } catch (failure: Exception) {
                value.fill('\u0000')
                throw failure
            }
            return MutableBackupPassphrase(value)
        }
    }
}

data class BackupPassphrasePolicy(
    val minimumCodePoints: Int,
    val maximumCodePoints: Int,
    val minimumDistinctCodePoints: Int,
) {
    fun requireValid(value: CharArray) {
        var offset = 0
        var count = 0
        val distinct = mutableSetOf<Int>()
        while (offset < value.size) {
            val first = value[offset]
            require(!Character.isLowSurrogate(first)) { "Passphrase contains invalid Unicode" }
            val codePoint = if (Character.isHighSurrogate(first)) {
                require(offset + 1 < value.size && Character.isLowSurrogate(value[offset + 1])) {
                    "Passphrase contains invalid Unicode"
                }
                Character.toCodePoint(first, value[offset + 1]).also { offset++ }
            } else {
                first.code
            }
            distinct += codePoint
            count++
            offset++
            require(count <= maximumCodePoints) { "Passphrase exceeds maximum length" }
        }
        require(count >= minimumCodePoints) { "Passphrase is too short" }
        require(distinct.size >= minimumDistinctCodePoints) {
            "Passphrase has insufficient character diversity"
        }
    }

    companion object {
        val APPROVED_CREATION = BackupPassphrasePolicy(
            minimumCodePoints = 12,
            maximumCodePoints = 256,
            minimumDistinctCodePoints = 4,
        )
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
        val failureAuditWriteFailed: Boolean = false,
    ) : BackupResult
}

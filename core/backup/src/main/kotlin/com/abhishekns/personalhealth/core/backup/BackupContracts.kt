package com.abhishekns.personalhealth.core.backup

import com.abhishekns.personalhealth.core.data.RecordQuery
import com.abhishekns.personalhealth.core.data.WellnessRecordRepository
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

const val BACKUP_CONTAINER_VERSION = 1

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

fun interface BackupPayloadDecoder<P : RecordPayload> {
    fun decode(payload: JsonValue.ObjectValue): P
}

fun interface BackupPayloadSemantics<P : RecordPayload> {
    fun areEquivalent(
        local: P,
        incoming: P,
    ): Boolean
}

fun interface RestoreRecordValidator<P : RecordPayload> {
    fun validate(record: WellnessRecord<P>)
}

class ReleasedRestoreCategory<P : RecordPayload>(
    val category: ReleasedBackupCategory,
    val payloadDecoder: BackupPayloadDecoder<P>,
    val payloadSemantics: BackupPayloadSemantics<P>,
    val recordValidator: RestoreRecordValidator<P> = RestoreRecordValidator { },
)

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
    /**
     * Supplies one category at a time from a consistent snapshot. Consumers must not retain
     * category contents after this call returns.
     */
    suspend fun snapshot(
        selected: Set<BackupCategoryId>,
        consume: suspend (BackupCategorySnapshot) -> Unit,
    )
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

interface BackupStagingArea {
    /**
     * Removes artifacts left by an interrupted operation before new plaintext is staged.
     */
    fun recover()

    fun create(): BackupStagedFile
}

interface BackupStagedFile {
    fun openOutput(): OutputStream

    fun openInput(): InputStream

    fun length(): Long

    fun delete(): Boolean
}

sealed interface BackupDocumentSelection {
    data class Selected(val document: BackupDocument) : BackupDocumentSelection

    data object Cancelled : BackupDocumentSelection
}

class MutableBackupPassphrase private constructor(
    private var value: CharArray?,
) : AutoCloseable {
    internal suspend fun <T> consume(block: suspend (CharArray) -> T): T {
        val secret = synchronized(this) {
            value?.also { value = null }
                ?: throw IllegalStateException("Passphrase is closed or already consumed")
        }
        return try {
            block(secret)
        } finally {
            secret.fill('\u0000')
        }
    }

    override fun close() {
        synchronized(this) {
            value?.fill('\u0000')
            value = null
        }
    }

    companion object {
        /**
         * Copies the passphrase into exclusive storage and immediately clears the caller's array.
         * Confirmation is a UI/use-case responsibility and must happen before this call.
         */
        fun forBackupCreation(value: CharArray): MutableBackupPassphrase {
            val owned = try {
                value.copyOf()
            } finally {
                value.fill('\u0000')
            }
            var accepted = false
            try {
                BackupPassphrasePolicy.APPROVED_CREATION.requireValid(owned)
                accepted = true
                return MutableBackupPassphrase(owned)
            } finally {
                if (!accepted) owned.fill('\u0000')
            }
        }

        /**
         * Restore accepts historically valid PHBK v1 secrets without applying today's
         * creation-strength guidance, while retaining bounded Unicode and one-shot ownership.
         */
        fun forRestore(value: CharArray): MutableBackupPassphrase {
            val owned = try {
                value.copyOf()
            } finally {
                value.fill('\u0000')
            }
            var accepted = false
            try {
                BackupPassphrasePolicy.RESTORE.requireValid(owned)
                accepted = true
                return MutableBackupPassphrase(owned)
            } finally {
                if (!accepted) owned.fill('\u0000')
            }
        }
    }
}

internal data class BackupPassphrasePolicy(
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
        val RESTORE = BackupPassphrasePolicy(
            minimumCodePoints = 1,
            maximumCodePoints = 256,
            minimumDistinctCodePoints = 1,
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

interface RestoreDocument {
    fun openInput(): InputStream

    fun persistedLength(): Long?
}

sealed interface RestoreDocumentSelection {
    data class Selected(val document: RestoreDocument) : RestoreDocumentSelection

    data object Cancelled : RestoreDocumentSelection
}

class RestoredBackupRecord(
    val category: BackupCategoryId,
    val record: WellnessRecord<out RecordPayload>,
    val contract: ReleasedRestoreCategory<out RecordPayload>,
)

data class RestoreCategoryPreview(
    val category: BackupCategoryId,
    val schemaVersion: SchemaVersion,
    val recordCount: Int,
)

sealed interface RestoreConflict {
    val incomingRecordId: RecordId

    data class RecordIdentity(
        override val incomingRecordId: RecordId,
        val localRevisionId: RevisionId,
        val incomingRevisionId: RevisionId,
        val separateCopyAllowed: Boolean,
    ) : RestoreConflict

    data class SourceIdentity(
        override val incomingRecordId: RecordId,
    ) : RestoreConflict

    data class RevisionIdentity(
        override val incomingRecordId: RecordId,
        val incomingRevisionId: RevisionId,
        val separateCopyAllowed: Boolean,
    ) : RestoreConflict
}

data class RestorePreview(
    val containerVersion: Int,
    val createdAt: Instant,
    val categories: List<RestoreCategoryPreview>,
    val conflicts: List<RestoreConflict>,
    val identicalRecordCount: Int,
)

enum class RestoreConflictResolution {
    KEEP_LOCAL,
    RESTORE_SEPARATE_COPY,
    CANCEL,
}

data class RestoreConfirmation(
    val selectedCategories: Set<BackupCategoryId>,
    val conflictResolutions: Map<RecordId, RestoreConflictResolution>,
)

data class RestoreInspection(
    val conflicts: List<RestoreConflict>,
    val identicalRecordCount: Int,
)

data class RestoreApplyCommand(
    val records: List<RestoredBackupRecord>,
    val selectedCategories: Set<BackupCategoryId>,
    val conflictResolutions: Map<RecordId, RestoreConflictResolution>,
    val expectedConflicts: List<RestoreConflict>,
    val restoredAt: Instant,
    val containerVersion: Int,
)

sealed interface RestoreGatewayResult {
    data class Applied(
        val insertedRecordCount: Int,
        val skippedRecordCount: Int,
    ) : RestoreGatewayResult

    data class ConflictsChanged(val conflicts: List<RestoreConflict>) : RestoreGatewayResult

    data object InvalidConflictResolution : RestoreGatewayResult

    data class InvalidRecords(val cause: Throwable) : RestoreGatewayResult

    data class StorageFailure(val cause: Throwable) : RestoreGatewayResult

    data class AuditFailure(val cause: Throwable) : RestoreGatewayResult
}

interface RestoreGateway {
    suspend fun inspect(records: List<RestoredBackupRecord>): RestoreInspection

    suspend fun apply(command: RestoreApplyCommand): RestoreGatewayResult
}

data class RestoreAuditMetadata(
    val occurredAt: Instant,
    val result: BackupAuditResult,
    val containerVersion: Int?,
    val categories: Set<BackupCategoryId>,
    val recordCount: Int?,
    val failureCode: RestoreAuditFailureCode?,
)

fun interface RestoreAuditSink {
    suspend fun append(metadata: RestoreAuditMetadata)
}

enum class RestoreAuditFailureCode {
    AUDIT,
    CANCELLED,
    DOCUMENT_READ,
    AUTHENTICATION,
    SCHEMA_VALIDATION,
    CONFLICT,
    STORAGE,
    CLEANUP,
}

data class RestoreReceipt(
    val restoredAt: Instant,
    val containerVersion: Int,
    val categories: Set<BackupCategoryId>,
    val insertedRecordCount: Int,
    val skippedRecordCount: Int,
)

sealed interface RestoreFailure {
    data object Cancelled : RestoreFailure

    data class DocumentUnreadable(val cause: Throwable) : RestoreFailure

    data class Authentication(val cause: Throwable) : RestoreFailure

    data class Validation(val cause: Throwable) : RestoreFailure

    data class ConflictResolutionRequired(val conflicts: List<RestoreConflict>) : RestoreFailure

    data object NoCategoriesSelected : RestoreFailure

    data class UnknownCategories(val categories: Set<BackupCategoryId>) : RestoreFailure

    data class Storage(val cause: Throwable) : RestoreFailure

    data class AuditWrite(val cause: Throwable) : RestoreFailure
}

sealed interface RestorePreviewResult {
    data class Ready(val session: RestoreSession) : RestorePreviewResult

    data class Failure(
        val reason: RestoreFailure,
        val plaintextCleanupFailed: Boolean,
        val failureAuditWriteFailed: Boolean = false,
    ) : RestorePreviewResult
}

sealed interface RestoreResult {
    data class Success(
        val receipt: RestoreReceipt,
        val plaintextCleanupFailed: Boolean = false,
    ) : RestoreResult

    data class Failure(
        val reason: RestoreFailure,
        val plaintextCleanupFailed: Boolean,
        val failureAuditWriteFailed: Boolean = false,
    ) : RestoreResult
}

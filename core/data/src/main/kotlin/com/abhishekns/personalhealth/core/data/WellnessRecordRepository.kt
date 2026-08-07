package com.abhishekns.personalhealth.core.data

import com.abhishekns.personalhealth.core.domain.CorrectionError
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.domain.StatusTransitionError
import com.abhishekns.personalhealth.core.domain.StructuralValidationError
import com.abhishekns.personalhealth.core.model.FieldPath
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.WellnessRecord
import kotlinx.coroutines.flow.Flow
import java.time.Instant

interface RecordPayloadCodec<P : RecordPayload> {
    fun encode(payload: P): ByteArray

    fun decode(bytes: ByteArray): P
}

data class ExpectedRecordVersion(
    val revisionId: RevisionId,
    val modifiedAt: Instant,
)

data class RecordQuery(
    val recordType: RecordType,
    val includeEnteredInError: Boolean = false,
)

data class CorrectRecordCommand<P : RecordPayload>(
    val recordId: RecordId,
    val expectedVersion: ExpectedRecordVersion,
    val replacement: P,
    val changedFields: Set<FieldPath>,
    val correctedAt: Instant,
    val replacementEventTime: RecordTime? = null,
    val replacementProvenance: Provenance? = null,
    val reason: String? = null,
)

data class ChangeRecordStatusCommand(
    val recordId: RecordId,
    val expectedVersion: ExpectedRecordVersion,
    val changedAt: Instant,
)

data class DeleteRecordCommand(
    val recordId: RecordId,
    val expectedVersion: ExpectedRecordVersion,
    val deletedAt: Instant,
)

sealed interface PersistenceConflict {
    data class RecordIdentity(val recordId: RecordId) : PersistenceConflict

    data object SourceIdentity : PersistenceConflict

    data class StaleRecord(val recordId: RecordId) : PersistenceConflict
}

sealed interface PersistenceFailure {
    data object StorageUnavailable : PersistenceFailure

    data object AuditUnavailable : PersistenceFailure

    data object SecureDeletionIncomplete : PersistenceFailure
}

sealed interface CreateRecordResult<out P : RecordPayload> {
    data class Created<P : RecordPayload>(
        val record: WellnessRecord<P>,
    ) : CreateRecordResult<P>

    data class Rejected(
        val errors: List<StructuralValidationError>,
    ) : CreateRecordResult<Nothing>

    data class Conflict(
        val conflict: PersistenceConflict,
    ) : CreateRecordResult<Nothing>

    data class Failed(
        val failure: PersistenceFailure,
    ) : CreateRecordResult<Nothing>
}

sealed interface CorrectRecordResult<out P : RecordPayload> {
    data class Corrected<P : RecordPayload>(
        val record: WellnessRecord<P>,
    ) : CorrectRecordResult<P>

    data object NotFound : CorrectRecordResult<Nothing>

    data class Rejected(
        val error: CorrectionError,
    ) : CorrectRecordResult<Nothing>

    data class Conflict(
        val conflict: PersistenceConflict.StaleRecord,
    ) : CorrectRecordResult<Nothing>

    data class Failed(
        val failure: PersistenceFailure,
    ) : CorrectRecordResult<Nothing>
}

sealed interface ChangeRecordStatusResult<out P : RecordPayload> {
    data class Changed<P : RecordPayload>(
        val record: WellnessRecord<P>,
    ) : ChangeRecordStatusResult<P>

    data object NotFound : ChangeRecordStatusResult<Nothing>

    data class Rejected(
        val error: StatusTransitionError,
    ) : ChangeRecordStatusResult<Nothing>

    data class Conflict(
        val conflict: PersistenceConflict.StaleRecord,
    ) : ChangeRecordStatusResult<Nothing>

    data class Failed(
        val failure: PersistenceFailure,
    ) : ChangeRecordStatusResult<Nothing>
}

sealed interface DeleteRecordResult {
    data object Deleted : DeleteRecordResult

    data object NotFound : DeleteRecordResult

    data class Conflict(
        val conflict: PersistenceConflict.StaleRecord,
    ) : DeleteRecordResult

    data class Failed(
        val failure: PersistenceFailure,
    ) : DeleteRecordResult
}

sealed interface SecureCleanupResult {
    data object NoPendingCleanup : SecureCleanupResult

    data object Completed : SecureCleanupResult

    data class Failed(
        val failure: PersistenceFailure,
    ) : SecureCleanupResult
}

interface WellnessRecordRepository<P : RecordPayload> {
    suspend fun create(command: CreateRecordCommand<P>): CreateRecordResult<P>

    suspend fun read(
        recordId: RecordId,
        includeEnteredInError: Boolean = false,
    ): WellnessRecord<P>?

    fun observe(query: RecordQuery): Flow<List<WellnessRecord<P>>>

    suspend fun query(query: RecordQuery): List<WellnessRecord<P>>

    suspend fun correct(command: CorrectRecordCommand<P>): CorrectRecordResult<P>

    suspend fun markEnteredInError(
        command: ChangeRecordStatusCommand,
    ): ChangeRecordStatusResult<P>

    suspend fun restoreEnteredInError(
        command: ChangeRecordStatusCommand,
    ): ChangeRecordStatusResult<P>

    suspend fun permanentlyDelete(command: DeleteRecordCommand): DeleteRecordResult

    suspend fun hasPendingSecureCleanup(): Boolean

    suspend fun retryPendingSecureCleanup(): SecureCleanupResult
}

fun <P : RecordPayload> WellnessRecord<P>.expectedVersion(): ExpectedRecordVersion =
    ExpectedRecordVersion(
        revisionId = currentRevision.revisionId,
        modifiedAt = modifiedAt,
    )

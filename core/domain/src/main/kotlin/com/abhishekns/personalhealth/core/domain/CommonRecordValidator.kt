package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord

fun interface RecordSchemaRegistry {
    fun supports(
        recordType: RecordType,
        schemaVersion: SchemaVersion,
    ): Boolean
}

sealed interface StructuralValidationError {
    data class UnsupportedSchema(
        val recordType: RecordType,
        val schemaVersion: SchemaVersion,
    ) : StructuralValidationError

    data object MissingRevision : StructuralValidationError

    data class RevisionRecordIdMismatch(val revisionIndex: Int) : StructuralValidationError

    data class RevisionNumberOutOfOrder(
        val revisionIndex: Int,
        val actualNumber: Int,
    ) : StructuralValidationError

    data class RevisionCreatedBeforeRecord(val revisionIndex: Int) : StructuralValidationError

    data class RevisionCreatedAfterModified(val revisionIndex: Int) : StructuralValidationError

    data class RevisionTimeOutOfOrder(val revisionIndex: Int) : StructuralValidationError

    data class DuplicateRevisionIdentity(
        val revisionIndex: Int,
        val firstRevisionIndex: Int,
        val revisionId: RevisionId,
    ) : StructuralValidationError

    data object ModifiedBeforeCreated : StructuralValidationError

    data object FirstRevisionNotCreation : StructuralValidationError

    data class CorrectionMetadataMissingFields(val revisionIndex: Int) : StructuralValidationError

    data class CorrectionPreviousRevisionMismatch(val revisionIndex: Int) : StructuralValidationError

    data class MissingAcquisitionHistory(val revisionIndex: Int) : StructuralValidationError

    data class OriginAcquisitionMismatch(
        val revisionIndex: Int,
        val originType: OriginType,
        val firstAcquisitionMethod: AcquisitionMethod,
    ) : StructuralValidationError

    data class AcquisitionTimeOutOfOrder(
        val revisionIndex: Int,
        val acquisitionIndex: Int,
    ) : StructuralValidationError
}

class CommonRecordValidator(
    private val schemas: RecordSchemaRegistry,
) {
    fun <P : RecordPayload> validate(
        record: WellnessRecord<P>,
    ): ValidationOutcome<WellnessRecord<P>, StructuralValidationError> {
        val errors = buildList {
            if (!schemas.supports(record.recordType, record.schemaVersion)) {
                add(StructuralValidationError.UnsupportedSchema(record.recordType, record.schemaVersion))
            }
            if (record.modifiedAt.isBefore(record.createdAt)) {
                add(StructuralValidationError.ModifiedBeforeCreated)
            }
            if (record.revisions.isEmpty()) {
                add(StructuralValidationError.MissingRevision)
            } else {
                validateRevisions(record)
            }
        }

        return if (errors.isEmpty()) {
            ValidationOutcome.Valid(record)
        } else {
            ValidationOutcome.Invalid(errors)
        }
    }

    private fun <P : RecordPayload> MutableList<StructuralValidationError>.validateRevisions(
        record: WellnessRecord<P>,
    ) {
        val revisionIndicesById = mutableMapOf<RevisionId, Int>()
        record.revisions.forEachIndexed { index, revision ->
            val firstRevisionIndex = revisionIndicesById.putIfAbsent(revision.revisionId, index)
            if (firstRevisionIndex != null) {
                add(
                    StructuralValidationError.DuplicateRevisionIdentity(
                        revisionIndex = index,
                        firstRevisionIndex = firstRevisionIndex,
                        revisionId = revision.revisionId,
                    ),
                )
            }
            if (revision.recordId != record.recordId) {
                add(StructuralValidationError.RevisionRecordIdMismatch(index))
            }
            if (revision.number.value != index + 1) {
                add(StructuralValidationError.RevisionNumberOutOfOrder(index, revision.number.value))
            }
            if (revision.createdAt.isBefore(record.createdAt)) {
                add(StructuralValidationError.RevisionCreatedBeforeRecord(index))
            }
            if (revision.createdAt.isAfter(record.modifiedAt)) {
                add(StructuralValidationError.RevisionCreatedAfterModified(index))
            }
            if (index > 0 && !revision.createdAt.isAfter(record.revisions[index - 1].createdAt)) {
                add(StructuralValidationError.RevisionTimeOutOfOrder(index))
            }
            validateProvenance(index, revision.provenance)

            when (val change = revision.change) {
                RevisionChange.Created -> {
                    if (index != 0) {
                        add(StructuralValidationError.CorrectionPreviousRevisionMismatch(index))
                    }
                }

                is RevisionChange.Correction -> {
                    if (index == 0) {
                        add(StructuralValidationError.FirstRevisionNotCreation)
                    } else if (change.previousRevisionId != record.revisions[index - 1].revisionId) {
                        add(StructuralValidationError.CorrectionPreviousRevisionMismatch(index))
                    }
                    if (change.changedFields.isEmpty()) {
                        add(StructuralValidationError.CorrectionMetadataMissingFields(index))
                    }
                }
            }
        }
    }

    private fun MutableList<StructuralValidationError>.validateProvenance(
        revisionIndex: Int,
        provenance: Provenance,
    ) {
        if (provenance.acquisitionHistory.isEmpty()) {
            add(StructuralValidationError.MissingAcquisitionHistory(revisionIndex))
            return
        }

        val expectedFirstMethod = when (provenance.originType) {
            OriginType.MANUAL -> AcquisitionMethod.MANUAL_ENTRY
            OriginType.HEALTH_CONNECT -> AcquisitionMethod.HEALTH_CONNECT_IMPORT
            OriginType.CALCULATED -> AcquisitionMethod.CALCULATION
        }
        val firstMethod = provenance.acquisitionHistory.first().method
        if (firstMethod != expectedFirstMethod) {
            add(
                StructuralValidationError.OriginAcquisitionMismatch(
                    revisionIndex = revisionIndex,
                    originType = provenance.originType,
                    firstAcquisitionMethod = firstMethod,
                ),
            )
        }

        provenance.acquisitionHistory.zipWithNext().forEachIndexed { index, (previous, next) ->
            if (next.acquiredAt.isBefore(previous.acquiredAt)) {
                add(
                    StructuralValidationError.AcquisitionTimeOutOfOrder(
                        revisionIndex = revisionIndex,
                        acquisitionIndex = index + 1,
                    ),
                )
            }
        }
    }
}

package com.abhishekns.personalhealth.core.model

import java.time.Instant

interface RecordPayload

enum class RecordStatus {
    ACTIVE,
    ENTERED_IN_ERROR,
}

sealed interface RevisionChange {
    data object Created : RevisionChange

    data class Correction(
        val previousRevisionId: RevisionId,
        val changedFields: Set<FieldPath>,
        val reason: String?,
    ) : RevisionChange
}

data class RecordRevision<P : RecordPayload>(
    val revisionId: RevisionId,
    val recordId: RecordId,
    val number: RevisionNumber,
    val payload: P,
    val provenance: Provenance,
    val createdAt: Instant,
    val change: RevisionChange,
)

data class WellnessRecord<P : RecordPayload>(
    val recordId: RecordId,
    val recordType: RecordType,
    val schemaVersion: SchemaVersion,
    val status: RecordStatus,
    val eventTime: RecordTime,
    val createdAt: Instant,
    val modifiedAt: Instant,
    val revisions: List<RecordRevision<P>>,
) {
    val currentRevision: RecordRevision<P>
        get() = revisions.last()
}

package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.WellnessRecord

sealed interface RestoreRecordClassification {
    data object Insert : RestoreRecordClassification

    data object SkipIdentical : RestoreRecordClassification

    data class IdentityConflict(
        val recordId: RecordId,
        val localRevisionId: RevisionId,
        val incomingRevisionId: RevisionId,
    ) : RestoreRecordClassification
}

fun interface RecordPayloadSemantics<P : RecordPayload> {
    fun areEquivalent(
        local: P,
        incoming: P,
    ): Boolean
}

class RestoreConflictPolicy<P : RecordPayload>(
    private val payloadSemantics: RecordPayloadSemantics<P>,
) {
    fun classify(
        local: WellnessRecord<P>?,
        incoming: WellnessRecord<P>,
    ): RestoreRecordClassification {
        if (local == null || local.recordId != incoming.recordId) {
            return RestoreRecordClassification.Insert
        }
        if (areSemanticallyIdentical(local, incoming)) {
            return RestoreRecordClassification.SkipIdentical
        }
        return RestoreRecordClassification.IdentityConflict(
            recordId = incoming.recordId,
            localRevisionId = local.currentRevision.revisionId,
            incomingRevisionId = incoming.currentRevision.revisionId,
        )
    }

    private fun areSemanticallyIdentical(
        local: WellnessRecord<P>,
        incoming: WellnessRecord<P>,
    ): Boolean =
        local.recordId == incoming.recordId &&
            local.recordType == incoming.recordType &&
            local.schemaVersion == incoming.schemaVersion &&
            local.status == incoming.status &&
            local.eventTime == incoming.eventTime &&
            local.createdAt == incoming.createdAt &&
            local.modifiedAt == incoming.modifiedAt &&
            local.revisions.size == incoming.revisions.size &&
            local.revisions.zip(incoming.revisions).all { (localRevision, incomingRevision) ->
                localRevision.revisionId == incomingRevision.revisionId &&
                    localRevision.recordId == incomingRevision.recordId &&
                    localRevision.number == incomingRevision.number &&
                    localRevision.provenance == incomingRevision.provenance &&
                    localRevision.createdAt == incomingRevision.createdAt &&
                    localRevision.change == incomingRevision.change &&
                    payloadSemantics.areEquivalent(
                        localRevision.payload,
                        incomingRevision.payload,
                    )
            }
}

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

object RestoreConflictPolicy {
    fun <P : RecordPayload> classify(
        local: WellnessRecord<P>?,
        incoming: WellnessRecord<P>,
    ): RestoreRecordClassification {
        if (local == null || local.recordId != incoming.recordId) {
            return RestoreRecordClassification.Insert
        }
        if (local == incoming) {
            return RestoreRecordClassification.SkipIdentical
        }
        return RestoreRecordClassification.IdentityConflict(
            recordId = incoming.recordId,
            localRevisionId = local.currentRevision.revisionId,
            incomingRevisionId = incoming.currentRevision.revisionId,
        )
    }
}

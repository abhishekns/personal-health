package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordRevision
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.SourceDetails
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.WellnessRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PHFound012RestoreConflictPolicyTest {
    private val policy = RestoreConflictPolicy<TestPayload> { local, incoming ->
        local.value == incoming.value
    }

    @Test
    fun `PH-FOUND-012 absent or distinct identity is classified for insertion`() {
        val local = TestFixtures.record()
        val incoming = TestFixtures.record()

        assertEquals(
            RestoreRecordClassification.Insert,
            policy.classify(null, incoming),
        )
        assertEquals(
            RestoreRecordClassification.Insert,
            policy.classify(local, incoming),
        )
    }

    @Test
    fun `PH-FOUND-012 identical record and revision is skipped`() {
        val record = TestFixtures.record()

        assertEquals(
            RestoreRecordClassification.SkipIdentical,
            policy.classify(record, record.copy()),
        )
    }

    @Test
    fun `PH-FOUND-012 separately decoded payloads use schema semantic equality`() {
        val local = semanticRecord(SemanticPayload(1))
        val incoming = local.withPayload(SemanticPayload(1))
        val semanticPolicy = RestoreConflictPolicy<SemanticPayload> { first, second ->
            first.value == second.value
        }

        assertEquals(
            RestoreRecordClassification.SkipIdentical,
            semanticPolicy.classify(local, incoming),
        )
    }

    @Test
    fun `PH-FOUND-012 differing content with the same identity is an explicit conflict`() {
        val local = TestFixtures.record()
        val incoming = local.copy(
            revisions = listOf(
                local.currentRevision.copy(payload = TestPayload(2)),
            ),
        )

        val result = assertIs<RestoreRecordClassification.IdentityConflict>(
            policy.classify(local, incoming),
        )

        assertEquals(local.recordId, result.recordId)
        assertEquals(local.currentRevision.revisionId, result.localRevisionId)
        assertEquals(incoming.currentRevision.revisionId, result.incomingRevisionId)
    }

    private class SemanticPayload(
        val value: Int,
    ) : RecordPayload

    private fun semanticRecord(payload: SemanticPayload): WellnessRecord<SemanticPayload> {
        val command = CreateRecordCommand(
            recordType = TestFixtures.recordType,
            schemaVersion = TestFixtures.schemaVersion,
            eventTime = RecordTime.instant(
                TestFixtures.committedAt,
                TimePrecision.SECOND,
            ).validValue(),
            provenance = Provenance(
                originType = OriginType.MANUAL,
                acquisitionHistory = listOf(
                    AcquisitionEvent(
                        AcquisitionMethod.MANUAL_ENTRY,
                        TestFixtures.committedAt,
                    ),
                ),
                details = SourceDetails(
                    application = SourceText.Known("personal-health"),
                ),
            ),
            payload = payload,
            committedAt = TestFixtures.committedAt,
        )
        return CreateWellnessRecord(validator = TestFixtures.validator).create(command).validValue()
    }

    private fun WellnessRecord<SemanticPayload>.withPayload(
        payload: SemanticPayload,
    ): WellnessRecord<SemanticPayload> =
        WellnessRecord(
            recordId = recordId,
            recordType = recordType,
            schemaVersion = schemaVersion,
            status = status,
            eventTime = eventTime,
            createdAt = createdAt,
            modifiedAt = modifiedAt,
            revisions = revisions.map { revision ->
                RecordRevision(
                    revisionId = revision.revisionId,
                    recordId = revision.recordId,
                    number = revision.number,
                    payload = payload,
                    provenance = revision.provenance,
                    createdAt = revision.createdAt,
                    change = revision.change,
                )
            },
        )
}

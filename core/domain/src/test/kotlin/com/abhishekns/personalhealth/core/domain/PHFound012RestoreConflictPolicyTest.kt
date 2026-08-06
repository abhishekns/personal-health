package com.abhishekns.personalhealth.core.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PHFound012RestoreConflictPolicyTest {
    @Test
    fun `PH-FOUND-012 absent or distinct identity is classified for insertion`() {
        val local = TestFixtures.record()
        val incoming = TestFixtures.record()

        assertEquals(
            RestoreRecordClassification.Insert,
            RestoreConflictPolicy.classify(null, incoming),
        )
        assertEquals(
            RestoreRecordClassification.Insert,
            RestoreConflictPolicy.classify(local, incoming),
        )
    }

    @Test
    fun `PH-FOUND-012 identical record and revision is skipped`() {
        val record = TestFixtures.record()

        assertEquals(
            RestoreRecordClassification.SkipIdentical,
            RestoreConflictPolicy.classify(record, record.copy()),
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
            RestoreConflictPolicy.classify(local, incoming),
        )

        assertEquals(local.recordId, result.recordId)
        assertEquals(local.currentRevision.revisionId, result.localRevisionId)
        assertEquals(incoming.currentRevision.revisionId, result.incomingRevisionId)
    }
}

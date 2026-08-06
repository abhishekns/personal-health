package com.abhishekns.personalhealth.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class PHFound003ProvenanceTest {
    @Test
    fun `PH-FOUND-003 unavailable source fields stay explicitly unknown`() {
        val provenance = Provenance(
            sourceType = SourceType.HEALTH_CONNECT,
            acquiredAt = Instant.EPOCH,
            details = SourceDetails(
                application = SourceText.Known("source.package"),
                externalRecordId = SourceText.Known("external-123"),
            ),
        )

        assertEquals(SourceText.Unknown, provenance.details.device)
        assertEquals(SourceText.Unknown, provenance.details.externalVersion)
        assertEquals(SourceText.Known("source.package"), provenance.details.application)
        assertEquals(SourceText.Known("external-123"), provenance.details.externalRecordId)
    }
}

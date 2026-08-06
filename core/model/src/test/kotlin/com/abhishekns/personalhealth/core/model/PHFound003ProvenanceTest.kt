package com.abhishekns.personalhealth.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class PHFound003ProvenanceTest {
    @Test
    fun `PH-FOUND-003 unavailable source fields stay explicitly unknown`() {
        val provenance = Provenance(
            originType = OriginType.HEALTH_CONNECT,
            acquisitionHistory = listOf(
                AcquisitionEvent(AcquisitionMethod.HEALTH_CONNECT_IMPORT, Instant.EPOCH),
            ),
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

    @Test
    fun `PH-FOUND-003 restore appends acquisition without replacing original source`() {
        val importedAt = Instant.parse("2026-08-01T10:00:00Z")
        val restoredAt = Instant.parse("2026-08-06T10:00:00Z")
        val provenance = Provenance(
            originType = OriginType.HEALTH_CONNECT,
            acquisitionHistory = listOf(
                AcquisitionEvent(AcquisitionMethod.HEALTH_CONNECT_IMPORT, importedAt),
                AcquisitionEvent(AcquisitionMethod.BACKUP_RESTORE, restoredAt),
            ),
            details = SourceDetails(
                application = SourceText.Known("source.package"),
                externalRecordId = SourceText.Known("external-123"),
            ),
        )

        assertEquals(OriginType.HEALTH_CONNECT, provenance.originType)
        assertEquals(
            listOf(AcquisitionMethod.HEALTH_CONNECT_IMPORT, AcquisitionMethod.BACKUP_RESTORE),
            provenance.acquisitionHistory.map { it.method },
        )
        assertEquals(SourceText.Known("external-123"), provenance.details.externalRecordId)
    }
}

package com.abhishekns.personalhealth.core.model

import java.time.Instant

enum class OriginType {
    MANUAL,
    HEALTH_CONNECT,
    CALCULATED,
}

enum class AcquisitionMethod {
    MANUAL_ENTRY,
    HEALTH_CONNECT_IMPORT,
    CALCULATION,
    BACKUP_RESTORE,
}

data class AcquisitionEvent(
    val method: AcquisitionMethod,
    val acquiredAt: Instant,
)

sealed interface SourceText {
    data object Unknown : SourceText

    data class Known(val value: String) : SourceText {
        init {
            require(value.isNotBlank()) { "Known source text cannot be blank" }
            require(value.length <= 500) { "Known source text cannot exceed 500 characters" }
        }
    }
}

data class SourceDetails(
    val application: SourceText = SourceText.Unknown,
    val device: SourceText = SourceText.Unknown,
    val externalRecordId: SourceText = SourceText.Unknown,
    val externalVersion: SourceText = SourceText.Unknown,
)

data class OriginalRepresentation(
    val value: String,
    val unit: SourceText = SourceText.Unknown,
) {
    init {
        require(value.isNotEmpty()) { "Original representation cannot be empty" }
        require(value.length <= 1_000) { "Original representation cannot exceed 1,000 characters" }
    }
}

data class TransformationStep(
    val identifier: String,
    val version: String,
    val appliedAt: Instant,
) {
    init {
        require(identifier.isNotBlank()) { "Transformation identifier cannot be blank" }
        require(version.isNotBlank()) { "Transformation version cannot be blank" }
    }
}

data class Provenance(
    val originType: OriginType,
    val acquisitionHistory: List<AcquisitionEvent>,
    val details: SourceDetails = SourceDetails(),
    val originalRepresentation: OriginalRepresentation? = null,
    val transformations: List<TransformationStep> = emptyList(),
)

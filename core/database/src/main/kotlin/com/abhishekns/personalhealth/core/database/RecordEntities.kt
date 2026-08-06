package com.abhishekns.personalhealth.core.database

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(
    tableName = "wellness_records",
    indices = [
        Index(value = ["source_identity_key"], unique = true),
        Index(value = ["record_type", "status", "created_at"]),
    ],
)
internal data class RecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "record_id")
    val recordId: String,
    @ColumnInfo(name = "record_type")
    val recordType: String,
    @ColumnInfo(name = "schema_version")
    val schemaVersion: Int,
    val status: String,
    @ColumnInfo(name = "event_time_kind")
    val eventTimeKind: String,
    @ColumnInfo(name = "event_time_value")
    val eventTimeValue: String,
    @ColumnInfo(name = "event_time_offset_seconds")
    val eventTimeOffsetSeconds: Int?,
    @ColumnInfo(name = "event_time_precision")
    val eventTimePrecision: String,
    @ColumnInfo(name = "created_at")
    val createdAt: String,
    @ColumnInfo(name = "modified_at")
    val modifiedAt: String,
    @ColumnInfo(name = "current_revision_number")
    val currentRevisionNumber: Int,
    @ColumnInfo(name = "source_identity_key")
    val sourceIdentityKey: String?,
)

@Entity(
    tableName = "record_revisions",
    foreignKeys = [
        ForeignKey(
            entity = RecordEntity::class,
            parentColumns = ["record_id"],
            childColumns = ["record_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = RecordRevisionEntity::class,
            parentColumns = ["revision_id"],
            childColumns = ["previous_revision_id"],
            deferred = true,
        ),
    ],
    indices = [
        Index(value = ["record_id", "revision_number"], unique = true),
        Index(value = ["previous_revision_id"]),
    ],
)
internal data class RecordRevisionEntity(
    @PrimaryKey
    @ColumnInfo(name = "revision_id")
    val revisionId: String,
    @ColumnInfo(name = "record_id")
    val recordId: String,
    @ColumnInfo(name = "revision_number")
    val revisionNumber: Int,
    @ColumnInfo(name = "payload_bytes", typeAffinity = ColumnInfo.BLOB)
    val payloadBytes: ByteArray,
    @ColumnInfo(name = "created_at")
    val createdAt: String,
    @ColumnInfo(name = "change_kind")
    val changeKind: String,
    @ColumnInfo(name = "previous_revision_id")
    val previousRevisionId: String?,
    @ColumnInfo(name = "change_reason")
    val changeReason: String?,
    @ColumnInfo(name = "origin_type")
    val originType: String,
    @ColumnInfo(name = "source_application")
    val sourceApplication: String?,
    @ColumnInfo(name = "source_device")
    val sourceDevice: String?,
    @ColumnInfo(name = "external_record_id")
    val externalRecordId: String?,
    @ColumnInfo(name = "external_version")
    val externalVersion: String?,
    @ColumnInfo(name = "original_value")
    val originalValue: String?,
    @ColumnInfo(name = "original_unit")
    val originalUnit: String?,
) {
    override fun equals(other: Any?): Boolean =
        other is RecordRevisionEntity &&
            revisionId == other.revisionId &&
            recordId == other.recordId &&
            revisionNumber == other.revisionNumber &&
            payloadBytes.contentEquals(other.payloadBytes) &&
            createdAt == other.createdAt &&
            changeKind == other.changeKind &&
            previousRevisionId == other.previousRevisionId &&
            changeReason == other.changeReason &&
            originType == other.originType &&
            sourceApplication == other.sourceApplication &&
            sourceDevice == other.sourceDevice &&
            externalRecordId == other.externalRecordId &&
            externalVersion == other.externalVersion &&
            originalValue == other.originalValue &&
            originalUnit == other.originalUnit

    override fun hashCode(): Int = 31 * revisionId.hashCode() + payloadBytes.contentHashCode()
}

@Entity(
    tableName = "record_acquisitions",
    primaryKeys = ["revision_id", "position"],
    foreignKeys = [
        ForeignKey(
            entity = RecordRevisionEntity::class,
            parentColumns = ["revision_id"],
            childColumns = ["revision_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("revision_id")],
)
internal data class AcquisitionEntity(
    @ColumnInfo(name = "revision_id")
    val revisionId: String,
    val position: Int,
    val method: String,
    @ColumnInfo(name = "acquired_at")
    val acquiredAt: String,
)

@Entity(
    tableName = "record_transformations",
    primaryKeys = ["revision_id", "position"],
    foreignKeys = [
        ForeignKey(
            entity = RecordRevisionEntity::class,
            parentColumns = ["revision_id"],
            childColumns = ["revision_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("revision_id")],
)
internal data class TransformationEntity(
    @ColumnInfo(name = "revision_id")
    val revisionId: String,
    val position: Int,
    val identifier: String,
    val version: String,
    @ColumnInfo(name = "applied_at")
    val appliedAt: String,
)

@Entity(
    tableName = "revision_changed_fields",
    primaryKeys = ["revision_id", "field_path"],
    foreignKeys = [
        ForeignKey(
            entity = RecordRevisionEntity::class,
            parentColumns = ["revision_id"],
            childColumns = ["revision_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("revision_id")],
)
internal data class ChangedFieldEntity(
    @ColumnInfo(name = "revision_id")
    val revisionId: String,
    @ColumnInfo(name = "field_path")
    val fieldPath: String,
)

@Entity(
    tableName = "record_audit_events",
    foreignKeys = [
        ForeignKey(
            entity = RecordEntity::class,
            parentColumns = ["record_id"],
            childColumns = ["record_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index("record_id"),
        Index("occurred_at"),
    ],
)
internal data class AuditEventEntity(
    @PrimaryKey
    @ColumnInfo(name = "event_id")
    val eventId: String,
    @ColumnInfo(name = "event_type")
    val eventType: String,
    @ColumnInfo(name = "occurred_at")
    val occurredAt: String,
    val result: String,
    @ColumnInfo(name = "app_schema_version")
    val appSchemaVersion: Int,
    @ColumnInfo(name = "record_id")
    val recordId: String?,
)

@Entity(tableName = "secure_cleanup_state")
internal data class SecureCleanupStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "state_key")
    val stateKey: Int = SINGLETON_KEY,
    val generation: Long = 0,
) {
    companion object {
        const val SINGLETON_KEY = 1
    }
}

internal data class RevisionAggregate(
    @Embedded
    val revision: RecordRevisionEntity,
    @Relation(
        parentColumn = "revision_id",
        entityColumn = "revision_id",
    )
    val acquisitions: List<AcquisitionEntity>,
    @Relation(
        parentColumn = "revision_id",
        entityColumn = "revision_id",
    )
    val transformations: List<TransformationEntity>,
    @Relation(
        parentColumn = "revision_id",
        entityColumn = "revision_id",
    )
    val changedFields: List<ChangedFieldEntity>,
)

internal data class RecordAggregate(
    @Embedded
    val record: RecordEntity,
    @Relation(
        entity = RecordRevisionEntity::class,
        parentColumn = "record_id",
        entityColumn = "record_id",
    )
    val revisions: List<RevisionAggregate>,
)

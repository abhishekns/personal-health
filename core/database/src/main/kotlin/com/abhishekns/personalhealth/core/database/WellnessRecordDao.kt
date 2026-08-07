package com.abhishekns.personalhealth.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
internal interface WellnessRecordDao {
    @Query("SELECT COUNT(*) FROM wellness_records")
    suspend fun countAllRecords(): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRecord(record: RecordEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRevision(revision: RecordRevisionEntity): Long

    @Insert
    suspend fun insertAcquisitions(acquisitions: List<AcquisitionEntity>)

    @Insert
    suspend fun insertTransformations(transformations: List<TransformationEntity>)

    @Insert
    suspend fun insertChangedFields(fields: List<ChangedFieldEntity>)

    @Insert
    suspend fun insertAuditEvent(event: AuditEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putStorageMetadata(metadata: StorageMetadata)

    @Query("SELECT value FROM storage_metadata WHERE name = :name")
    suspend fun storageMetadataValue(name: String): String?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun ensureSecureCleanupState(state: SecureCleanupStateEntity): Long

    @Query(
        """
        UPDATE secure_cleanup_state
        SET generation = generation + 1
        WHERE state_key = 1
        """,
    )
    suspend fun advanceSecureCleanupGeneration(): Int

    @Transaction
    @Query(
        """
        SELECT * FROM wellness_records
        WHERE record_id = :recordId
          AND record_type = :recordType
          AND schema_version = :schemaVersion
          AND (:includeEnteredInError OR status = 'ACTIVE')
        """,
    )
    suspend fun find(
        recordId: String,
        recordType: String,
        schemaVersion: Int,
        includeEnteredInError: Boolean,
    ): RecordAggregate?

    @Transaction
    @Query(
        """
        SELECT * FROM wellness_records
        WHERE record_id = :recordId
          AND record_type = :recordType
          AND schema_version = :schemaVersion
        """,
    )
    suspend fun findIncludingEnteredInError(
        recordId: String,
        recordType: String,
        schemaVersion: Int,
    ): RecordAggregate?

    @Transaction
    @Query("SELECT * FROM wellness_records WHERE record_id = :recordId")
    suspend fun findByRecordId(recordId: String): RecordAggregate?

    @Transaction
    @Query("SELECT * FROM wellness_records WHERE source_identity_key = :sourceIdentityKey")
    suspend fun findBySourceIdentity(sourceIdentityKey: String): RecordAggregate?

    @Transaction
    @Query(
        """
        SELECT wellness_records.* FROM wellness_records
        INNER JOIN record_revisions
            ON record_revisions.record_id = wellness_records.record_id
        WHERE record_revisions.revision_id = :revisionId
        """,
    )
    suspend fun findByRevisionId(revisionId: String): RecordAggregate?

    @Transaction
    @Query(
        """
        SELECT * FROM wellness_records
        WHERE record_type = :recordType
          AND schema_version = :schemaVersion
          AND (:includeEnteredInError OR status = 'ACTIVE')
        ORDER BY created_at, record_id
        """,
    )
    suspend fun query(
        recordType: String,
        schemaVersion: Int,
        includeEnteredInError: Boolean,
    ): List<RecordAggregate>

    @Transaction
    @Query(
        """
        SELECT * FROM wellness_records
        WHERE record_type = :recordType
          AND schema_version = :schemaVersion
          AND (:includeEnteredInError OR status = 'ACTIVE')
        ORDER BY created_at, record_id
        """,
    )
    fun observe(
        recordType: String,
        schemaVersion: Int,
        includeEnteredInError: Boolean,
    ): Flow<List<RecordAggregate>>

    @Query(
        """
        UPDATE wellness_records
        SET modified_at = :modifiedAt,
            current_revision_number = :newRevisionNumber,
            event_time_kind = :eventTimeKind,
            event_time_value = :eventTimeValue,
            event_time_offset_seconds = :eventTimeOffsetSeconds,
            event_time_precision = :eventTimePrecision
        WHERE record_id = :recordId
          AND record_type = :recordType
          AND schema_version = :schemaVersion
          AND current_revision_number = :expectedRevisionNumber
          AND modified_at = :expectedModifiedAt
        """,
    )
    suspend fun advanceRevision(
        recordId: String,
        recordType: String,
        schemaVersion: Int,
        expectedRevisionNumber: Int,
        expectedModifiedAt: String,
        newRevisionNumber: Int,
        eventTimeKind: String,
        eventTimeValue: String,
        eventTimeOffsetSeconds: Int?,
        eventTimePrecision: String,
        modifiedAt: String,
    ): Int

    @Query(
        """
        UPDATE wellness_records
        SET status = :newStatus,
            modified_at = :modifiedAt
        WHERE record_id = :recordId
          AND record_type = :recordType
          AND schema_version = :schemaVersion
          AND current_revision_number = :expectedRevisionNumber
          AND modified_at = :expectedModifiedAt
        """,
    )
    suspend fun updateStatus(
        recordId: String,
        recordType: String,
        schemaVersion: Int,
        expectedRevisionNumber: Int,
        expectedModifiedAt: String,
        newStatus: String,
        modifiedAt: String,
    ): Int

    @Query(
        """
        DELETE FROM wellness_records
        WHERE record_id = :recordId
          AND record_type = :recordType
          AND schema_version = :schemaVersion
          AND current_revision_number = :expectedRevisionNumber
          AND modified_at = :expectedModifiedAt
        """,
    )
    suspend fun deleteRecord(
        recordId: String,
        recordType: String,
        schemaVersion: Int,
        expectedRevisionNumber: Int,
        expectedModifiedAt: String,
    ): Int

    @Query("SELECT EXISTS(SELECT 1 FROM wellness_records WHERE record_id = :recordId)")
    suspend fun recordExists(recordId: String): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM wellness_records
            WHERE source_identity_key = :sourceIdentityKey
        )
        """,
    )
    suspend fun sourceIdentityExists(sourceIdentityKey: String): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM secure_cleanup_state
            WHERE state_key = 1
        )
        """,
    )
    suspend fun hasPendingSecureCleanup(): Boolean

    @Query("SELECT generation FROM secure_cleanup_state WHERE state_key = 1")
    suspend fun pendingSecureCleanupGeneration(): Long?

    @Query(
        """
        DELETE FROM secure_cleanup_state
        WHERE state_key = 1 AND generation = :generation
        """,
    )
    suspend fun clearPendingSecureCleanup(generation: Long): Int

    @Query("SELECT * FROM record_audit_events ORDER BY occurred_at, event_id")
    suspend fun auditEvents(): List<AuditEventEntity>
}

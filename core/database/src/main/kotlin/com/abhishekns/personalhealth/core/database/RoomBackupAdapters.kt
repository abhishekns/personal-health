package com.abhishekns.personalhealth.core.database

import androidx.room.withTransaction
import com.abhishekns.personalhealth.core.backup.BackupAuditMetadata
import com.abhishekns.personalhealth.core.backup.BackupAuditSink
import com.abhishekns.personalhealth.core.backup.BackupCategoryId
import com.abhishekns.personalhealth.core.backup.BackupCategoryReader
import com.abhishekns.personalhealth.core.backup.BackupCategorySnapshot
import com.abhishekns.personalhealth.core.backup.BackupSnapshotSource

class RoomBackupSnapshotSource(
    private val database: WellnessDatabase,
    readers: Collection<BackupCategoryReader>,
) : BackupSnapshotSource {
    private val readersByCategory = readers.associateBy { it.category.id }

    init {
        require(readersByCategory.size == readers.size) { "Duplicate backup category reader" }
    }

    override suspend fun snapshot(
        selected: Set<BackupCategoryId>,
        consume: suspend (BackupCategorySnapshot) -> Unit,
    ) {
        database.withTransaction {
            selected.sortedBy { it.value }.forEach { category ->
                consume(
                    requireNotNull(readersByCategory[category]) { "Unknown backup category" }.read(),
                )
            }
        }
    }
}

class RoomBackupAuditSink(
    private val database: WellnessDatabase,
    private val auditIds: AuditEventIdGenerator = RandomAuditEventIdGenerator,
) : BackupAuditSink {
    override suspend fun append(metadata: BackupAuditMetadata) {
        database.withTransaction {
            database.wellnessRecords().insertAuditEvent(
                AuditEventEntity(
                    eventId = auditIds.generate(),
                    eventType = AuditEventType.BACKUP.name,
                    occurredAt = metadata.occurredAt.toStorageText(),
                    result = metadata.result.name,
                    appSchemaVersion = WellnessDatabase.VERSION,
                    recordId = null,
                ),
            )
        }
    }
}

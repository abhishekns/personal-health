package com.abhishekns.personalhealth

import android.content.Context
import com.abhishekns.personalhealth.core.backup.AndroidBackupStagingArea
import com.abhishekns.personalhealth.core.backup.AndroidRestoreStagingArea
import com.abhishekns.personalhealth.core.backup.EncryptedBackupService
import com.abhishekns.personalhealth.core.backup.EncryptedRestoreService
import com.abhishekns.personalhealth.core.backup.RepositoryBackupCategoryReader
import com.abhishekns.personalhealth.core.data.WellnessRecordRepository
import com.abhishekns.personalhealth.core.database.RoomBackupAuditSink
import com.abhishekns.personalhealth.core.database.RoomBackupSnapshotSource
import com.abhishekns.personalhealth.core.database.RoomRestoreAuditSink
import com.abhishekns.personalhealth.core.database.RoomRestoreCategory
import com.abhishekns.personalhealth.core.database.RoomRestoreGateway
import com.abhishekns.personalhealth.core.database.RoomWellnessRecordRepository
import com.abhishekns.personalhealth.core.database.WellnessDatabase
import com.abhishekns.personalhealth.core.domain.CommonRecordValidator

internal class WellnessRuntime(
    context: Context,
    database: WellnessDatabase,
) {
    private val validator = CommonRecordValidator { type, version ->
        type == HydrationBackupContract.recordType &&
            version == HydrationBackupContract.schemaVersion
    }

    val hydrationRepository: WellnessRecordRepository<HydrationPayload> =
        RoomWellnessRecordRepository(
            database = database,
            recordType = HydrationBackupContract.recordType,
            schemaVersion = HydrationBackupContract.schemaVersion,
            codec = HydrationPayloadCodec,
            validator = validator,
        )

    private val categoryReader = RepositoryBackupCategoryReader(
        category = HydrationBackupContract.released,
        repository = hydrationRepository,
        payloadMapper = HydrationBackupContract.mapper,
    )

    val backup = EncryptedBackupService(
        knownCategories = setOf(HydrationBackupContract.categoryId),
        snapshotSource = RoomBackupSnapshotSource(database, listOf(categoryReader)),
        auditSink = RoomBackupAuditSink(database),
        appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0",
        stagingArea = AndroidBackupStagingArea(context),
    )

    private val restoreCategory = RoomRestoreCategory(
        contract = HydrationBackupContract.restore,
        payloadCodec = HydrationPayloadCodec,
    )

    val restore = EncryptedRestoreService(
        restoreCategories = listOf(HydrationBackupContract.restore),
        gateway = RoomRestoreGateway(database, listOf(restoreCategory)),
        auditSink = RoomRestoreAuditSink(database),
        stagingArea = AndroidRestoreStagingArea(context),
    )
}

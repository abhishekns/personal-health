package com.abhishekns.personalhealth

import android.app.Application
import com.abhishekns.personalhealth.core.backup.AndroidBackupDocumentGateway
import com.abhishekns.personalhealth.core.backup.AndroidRestoreStagingArea
import com.abhishekns.personalhealth.core.backup.BACKUP_CONTAINER_VERSION
import com.abhishekns.personalhealth.core.database.EncryptedDatabaseBootstrap
import com.abhishekns.personalhealth.core.database.WellnessDatabase
import com.abhishekns.personalhealth.core.foundation.AggregateRecordCounter
import com.abhishekns.personalhealth.core.foundation.ApplicationStartupOrchestrator
import com.abhishekns.personalhealth.core.foundation.CompleteLocalDataDeletionService
import com.abhishekns.personalhealth.core.foundation.DiagnosticVersion
import com.abhishekns.personalhealth.core.foundation.LocalDiagnosticsProvider
import com.abhishekns.personalhealth.core.security.AndroidDatabaseKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PersonalHealthApplication : Application() {
    lateinit var backupDocumentGateway: AndroidBackupDocumentGateway
        private set
    lateinit var startup: ApplicationStartupOrchestrator
        private set
    lateinit var diagnostics: LocalDiagnosticsProvider
        private set
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var encryptedStorage: AndroidEncryptedStorageSession

    override fun onCreate() {
        super.onCreate()
        val keyManager = AndroidDatabaseKeyManager(this)
        encryptedStorage = AndroidEncryptedStorageSession(
            EncryptedDatabaseBootstrap(
                this,
                keyManager,
            ),
        )
        val restoreStagingArea = AndroidRestoreStagingArea(this)
        val deletionService = CompleteLocalDataDeletionService(
            stateStore = AndroidDeletionStateStore(this),
            databaseAccessStopper = encryptedStorage,
            cleaners = AndroidOwnedArtifactCleaners.create(this, keyManager),
        )
        startup = ApplicationStartupOrchestrator(
            deletionService = deletionService,
            restoreStagingRecovery = AndroidRestoreStagingRecovery(restoreStagingArea),
            encryptedStorageGateway = encryptedStorage,
        )
        diagnostics = LocalDiagnosticsProvider(
            appVersion = DiagnosticVersion.parse(
                packageManager.getPackageInfo(packageName, 0).versionName ?: "0",
            ),
            schemaVersion = WellnessDatabase.VERSION,
            backupContainerVersion = BACKUP_CONTAINER_VERSION,
            deviceApiLevel = android.os.Build.VERSION.SDK_INT,
            startupState = { startup.state.value },
            recordCounter = AggregateRecordCounter {
                encryptedStorage.aggregateRecordCount()
            },
        )
        applicationScope.launch {
            startup.start()
        }
        backupDocumentGateway = AndroidBackupDocumentGateway(contentResolver)
    }

    internal suspend fun wellnessRuntime(): WellnessRuntime =
        WellnessRuntime(this, encryptedStorage.requireOpenDatabase())
}

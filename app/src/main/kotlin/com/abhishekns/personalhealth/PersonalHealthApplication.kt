package com.abhishekns.personalhealth

import android.app.Application
import com.abhishekns.personalhealth.core.database.EncryptedDatabaseBootstrap
import com.abhishekns.personalhealth.core.backup.AndroidBackupDocumentGateway
import com.abhishekns.personalhealth.core.security.AndroidDatabaseKeyManager

class PersonalHealthApplication : Application() {
    lateinit var encryptedDatabaseBootstrap: EncryptedDatabaseBootstrap
        private set
    lateinit var backupDocumentGateway: AndroidBackupDocumentGateway
        private set

    override fun onCreate() {
        super.onCreate()
        encryptedDatabaseBootstrap = EncryptedDatabaseBootstrap(
            this,
            AndroidDatabaseKeyManager(this),
        )
        backupDocumentGateway = AndroidBackupDocumentGateway(contentResolver)
    }
}

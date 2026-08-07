package com.abhishekns.personalhealth.core.backup

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidBackupStagingAreaInstrumentedTest {
    @Test
    fun stagingUsesRecoverableNoBackupFiles() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val staging = AndroidBackupStagingArea(context)
        staging.recover()
        val interrupted = staging.create()
        interrupted.openOutput().use { it.write("temporary plaintext".toByteArray()) }
        assertEquals(19, interrupted.length())

        staging.recover()

        assertFailsWith<FileNotFoundException> {
            interrupted.openInput()
        }
    }

    @Test
    fun restoreRecoveryRemovesInterruptedPlaintextWithoutTouchingBackupStaging() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val backup = AndroidBackupStagingArea(context)
        val restore = AndroidRestoreStagingArea(context)
        backup.recover()
        assertEquals(RestoreStagingRecoveryState.Clean, restore.recoverAtStartup())
        val backupArtifact = backup.create()
        val restoreArtifact = restore.create()
        backupArtifact.openOutput().use { it.write("backup zip".toByteArray()) }
        restoreArtifact.openOutput().use { it.write("decrypted wellness data".toByteArray()) }

        restore.recover()

        assertEquals(10, backupArtifact.length())
        assertFailsWith<FileNotFoundException> { restoreArtifact.openInput() }
        backup.recover()
    }
}

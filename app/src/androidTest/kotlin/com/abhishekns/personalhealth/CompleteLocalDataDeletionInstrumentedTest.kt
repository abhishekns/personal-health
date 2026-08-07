package com.abhishekns.personalhealth

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.abhishekns.personalhealth.core.foundation.ApplicationStartupState
import com.abhishekns.personalhealth.core.foundation.CompleteResetActionResult
import com.abhishekns.personalhealth.core.foundation.DestructiveActionDecision
import com.abhishekns.personalhealth.core.foundation.DeletionOperationState
import com.abhishekns.personalhealth.core.foundation.DeletionStateFailureReason
import com.abhishekns.personalhealth.core.foundation.StorageInitialization
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class CompleteLocalDataDeletionInstrumentedTest {
    @Test
    fun completeDeletionRemovesOwnedArtifactsButNotUserSelectedBackup() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PersonalHealthApplication>()
        withTimeout(30_000) {
            while (app.startup.state.value == ApplicationStartupState.Loading) {
                delay(10)
            }
        }
        val envelope = File(
            app.noBackupFilesDir,
            "cryptographic/database-key-envelope.v1",
        )
        val priorEnvelope = envelope.readBytes()
        val ownedArtifacts = listOf(
            File(app.noBackupFilesDir, "backup-staging/pending.tmp").apply {
                parentFile?.mkdirs()
                writeText("sensitive")
            },
            File(app.noBackupFilesDir, "restore-staging/pending.tmp").apply {
                parentFile?.mkdirs()
                writeText("sensitive")
            },
            File(app.filesDir, "private-wellness.tmp").apply {
                parentFile?.mkdirs()
                writeText("sensitive")
            },
            File(app.cacheDir, "private-wellness.tmp").apply {
                parentFile?.mkdirs()
                writeText("sensitive")
            },
            File(app.applicationInfo.dataDir, "shared_prefs/private.xml").apply {
                parentFile?.mkdirs()
                writeText("sensitive")
            },
        )
        val externalBackup = File(
            requireNotNull(app.getExternalFilesDir(null)),
            "user-selected.phbackup",
        ).apply {
            writeText("encrypted external backup")
        }

        val attempted = assertIs<CompleteResetActionResult.Attempted>(
            app.startup.completeReset(DestructiveActionDecision.CONFIRM),
        )

        val ready = assertIs<ApplicationStartupState.Ready>(attempted.state)
        assertTrue(ready.initialization == StorageInitialization.FIRST_USE)
        ownedArtifacts.forEach { assertFalse(it.exists()) }
        assertTrue(envelope.isFile)
        assertFalse(priorEnvelope.contentEquals(envelope.readBytes()))
        assertTrue(externalBackup.isFile)
        assertTrue(externalBackup.delete())
    }

    @Test
    fun deletionControlStatePersistsPendingFailedAndCompletedAttempts() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PersonalHealthApplication>()
        val store = AndroidDeletionStateStore(app)

        store.write(DeletionOperationState.Pending(10))
        assertTrue(store.read() == DeletionOperationState.Pending(10))
        store.write(DeletionOperationState.Failed(10))
        assertTrue(store.read() == DeletionOperationState.Failed(10))
        File(app.noBackupFilesDir, "deletion-control/state.v1")
            .writeText("corrupt")
        assertTrue(
            store.read() == DeletionOperationState.Failed(
                attempt = 0,
                reason = DeletionStateFailureReason.CONTROL_STATE_CORRUPT,
            ),
        )
        store.write(DeletionOperationState.Completed(11))
        assertTrue(store.read() == DeletionOperationState.Completed(11))
    }
}

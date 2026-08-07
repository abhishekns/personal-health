package com.abhishekns.personalhealth.core.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class AndroidDatabaseKeyManagerInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun cleanStorage() {
        deleteStorage()
    }

    @After
    fun tearDown() {
        deleteStorage()
    }

    @Test
    fun createsEnvelopeInNoBackupStorageThenReopensIt() {
        val first = assertIs<DatabaseKeyState.FirstUse>(
            AndroidDatabaseKeyManager(context).acquire(),
        )
        first.material.close()

        val envelope = File(
            File(context.noBackupFilesDir, NoBackupEnvelopeStore.CRYPTOGRAPHIC_DIRECTORY),
            NoBackupEnvelopeStore.ENVELOPE_FILE_NAME,
        )
        assertTrue(envelope.isFile)
        assertEquals(
            WrappedKeyEnvelopeCodec.ENVELOPE_SIZE_BYTES.toLong(),
            envelope.length(),
        )

        val available = assertIs<DatabaseKeyState.Available>(
            AndroidDatabaseKeyManager(context).acquire(),
        )
        available.material.close()
    }

    @Test
    fun deletedKeystoreKeyIsUnavailableAndIsNotSilentlyReplaced() {
        assertIs<DatabaseKeyState.FirstUse>(
            AndroidDatabaseKeyManager(context).acquire(),
        ).material.close()
        keyStore().deleteEntry(KEY_ALIAS)

        val unavailable = assertIs<DatabaseKeyState.Unavailable>(
            AndroidDatabaseKeyManager(context).acquire(),
        )

        assertEquals(KeyUnavailableReason.WRAPPING_KEY_MISSING, unavailable.reason)
        assertFalse(keyStore().containsAlias(KEY_ALIAS))
    }

    @Test
    fun completeKeyRemovalDeletesEnvelopeStagingAndUnknownCryptographicArtifacts() {
        val manager = AndroidDatabaseKeyManager(context)
        assertIs<DatabaseKeyState.FirstUse>(manager.acquire()).material.close()
        val cryptographicDirectory = File(
            context.noBackupFilesDir,
            NoBackupEnvelopeStore.CRYPTOGRAPHIC_DIRECTORY,
        )
        File(cryptographicDirectory, NoBackupEnvelopeStore.STAGING_FILE_NAME)
            .writeText("interrupted")
        File(cryptographicDirectory, "future-sensitive-artifact")
            .writeText("sensitive")

        assertTrue(manager.removeWrappedKeyEnvelopeArtifacts())
        assertTrue(manager.removeWrappingKey())
        assertFalse(manager.hasWrappedKeyEnvelopeArtifacts())
        assertFalse(manager.hasWrappingKey())
        assertTrue(manager.removeWrappedKeyEnvelopeArtifacts())
        assertTrue(manager.removeWrappingKey())
    }

    private fun deleteStorage() {
        File(
            context.noBackupFilesDir,
            NoBackupEnvelopeStore.CRYPTOGRAPHIC_DIRECTORY,
        ).deleteRecursively()
        val keyStore = keyStore()
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply {
        load(null)
    }

    private companion object {
        const val KEY_ALIAS = "personal-health.database-key-wrapping.v1"
    }
}

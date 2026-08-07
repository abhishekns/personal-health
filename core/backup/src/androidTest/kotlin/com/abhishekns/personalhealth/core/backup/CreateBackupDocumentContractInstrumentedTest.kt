package com.abhishekns.personalhealth.core.backup

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith

class CreateBackupDocumentContractInstrumentedTest {
    @Test
    fun createDocumentIntentIsProviderNeutralAndRequestsNoPersistedPermission() {
        val contract = CreateBackupDocumentContract()
        val intent = contract.createIntent(
            ApplicationProvider.getApplicationContext(),
            "wellness-backup",
        )

        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertTrue(intent.categories.orEmpty().contains(Intent.CATEGORY_OPENABLE))
        assertEquals(BACKUP_MIME_TYPE, intent.type)
        assertEquals("wellness-backup.phbackup", intent.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    @Test
    fun cancellationAndSelectedUriAreTyped() {
        val contract = CreateBackupDocumentContract()

        assertIs<BackupDocumentSelection.Cancelled>(
            contract.parseResult(Activity.RESULT_CANCELED, null),
        )
        assertIs<BackupDocumentSelection.Selected>(
            contract.parseResult(
                Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://provider/document/1")),
            ),
        )
    }

    @Test
    fun deleteReturnsProviderResultAndPropagatesProviderFailure() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val uri = Uri.parse("content://provider/document/1")

        assertFalse(
            ContentResolverBackupDocument(context.contentResolver, uri) { _, _ -> false }.delete(),
        )
        assertFailsWith<UnsupportedOperationException> {
            ContentResolverBackupDocument(context.contentResolver, uri) { _, _ ->
                throw UnsupportedOperationException("provider rejected delete")
            }.delete()
        }
    }

    @Test
    fun openRestoreIntentIsProviderNeutralReadOnlyAndTyped() {
        val contract = OpenRestoreDocumentContract()
        val intent = contract.createIntent(ApplicationProvider.getApplicationContext(), Unit)

        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertTrue(intent.categories.orEmpty().contains(Intent.CATEGORY_OPENABLE))
        assertEquals(BACKUP_MIME_TYPE, intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        assertIs<RestoreDocumentSelection.Cancelled>(
            contract.parseResult(Activity.RESULT_CANCELED, null),
        )
        assertIs<RestoreDocumentSelection.Selected>(
            contract.parseResult(
                Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://provider/document/restore")),
            ),
        )
    }
}

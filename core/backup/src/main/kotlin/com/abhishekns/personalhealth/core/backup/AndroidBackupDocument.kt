package com.abhishekns.personalhealth.core.backup

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContract
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

const val BACKUP_MIME_TYPE = "application/vnd.personal-health.backup"
const val BACKUP_FILE_EXTENSION = ".phbackup"

class CreateBackupDocumentContract :
    ActivityResultContract<String, BackupDocumentSelection>() {
    override fun createIntent(context: Context, input: String): Intent {
        val title = if (input.endsWith(BACKUP_FILE_EXTENSION)) input else input + BACKUP_FILE_EXTENSION
        return Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(BACKUP_MIME_TYPE)
            .putExtra(Intent.EXTRA_TITLE, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): BackupDocumentSelection {
        if (resultCode != Activity.RESULT_OK) return BackupDocumentSelection.Cancelled
        val uri = intent?.data ?: return BackupDocumentSelection.Cancelled
        return BackupDocumentSelection.Selected(UnboundAndroidBackupDocument(uri))
    }
}

class OpenRestoreDocumentContract :
    ActivityResultContract<Unit, RestoreDocumentSelection>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(BACKUP_MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    override fun parseResult(resultCode: Int, intent: Intent?): RestoreDocumentSelection {
        if (resultCode != Activity.RESULT_OK) return RestoreDocumentSelection.Cancelled
        val uri = intent?.data ?: return RestoreDocumentSelection.Cancelled
        return RestoreDocumentSelection.Selected(UnboundAndroidRestoreDocument(uri))
    }
}

class AndroidBackupDocumentGateway(
    private val resolver: ContentResolver,
) {
    fun bind(selection: BackupDocumentSelection): BackupDocumentSelection = when (selection) {
        BackupDocumentSelection.Cancelled -> selection
        is BackupDocumentSelection.Selected -> {
            val unbound = selection.document as? UnboundAndroidBackupDocument
                ?: return selection
            BackupDocumentSelection.Selected(ContentResolverBackupDocument(resolver, unbound.uri))
        }
    }

    fun bind(selection: RestoreDocumentSelection): RestoreDocumentSelection = when (selection) {
        RestoreDocumentSelection.Cancelled -> selection
        is RestoreDocumentSelection.Selected -> {
            val unbound = selection.document as? UnboundAndroidRestoreDocument
                ?: return selection
            RestoreDocumentSelection.Selected(ContentResolverRestoreDocument(resolver, unbound.uri))
        }
    }
}

private class UnboundAndroidBackupDocument(
    val uri: Uri,
) : BackupDocument {
    override fun openOutput(): OutputStream = error("Document must be bound to ContentResolver")

    override fun openInput(): InputStream = error("Document must be bound to ContentResolver")

    override fun persistedLength(): Long? = error("Document must be bound to ContentResolver")

    override fun delete(): Boolean = error("Document must be bound to ContentResolver")
}

private class UnboundAndroidRestoreDocument(
    val uri: Uri,
) : RestoreDocument {
    override fun openInput(): InputStream = error("Document must be bound to ContentResolver")

    override fun persistedLength(): Long? = error("Document must be bound to ContentResolver")
}

internal class ContentResolverBackupDocument(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val deleteDocument: (ContentResolver, Uri) -> Boolean =
        DocumentsContract::deleteDocument,
) : BackupDocument {
    override fun openOutput(): OutputStream =
        resolver.openOutputStream(uri, "wt")
            ?: throw FileNotFoundException("Selected document cannot be opened for writing")

    override fun openInput(): InputStream =
        resolver.openInputStream(uri)
            ?: throw FileNotFoundException("Selected document cannot be reopened for verification")

    override fun persistedLength(): Long? {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                return cursor.getLong(index).takeIf { it >= 0 }
            }
        }
        resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            return descriptor.length.takeIf { it >= 0 }
        }
        return null
    }

    override fun delete(): Boolean = deleteDocument(resolver, uri)
}

internal class ContentResolverRestoreDocument(
    private val resolver: ContentResolver,
    private val uri: Uri,
) : RestoreDocument {
    override fun openInput(): InputStream =
        resolver.openInputStream(uri)
            ?: throw FileNotFoundException("Selected restore document cannot be opened")

    override fun persistedLength(): Long? = resolver.documentLength(uri)
}

private fun ContentResolver.documentLength(uri: Uri): Long? {
    query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
            return cursor.getLong(index).takeIf { it >= 0 }
        }
    }
    openAssetFileDescriptor(uri, "r")?.use { descriptor ->
        return descriptor.length.takeIf { it >= 0 }
    }
    return null
}

package com.abhishekns.personalhealth.core.backup

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

class AndroidBackupStagingArea(context: Context) : BackupStagingArea {
    private val delegate = FileBackupStagingArea(
        File(context.noBackupFilesDir, STAGING_DIRECTORY),
    )

    override fun recover() = delegate.recover()

    override fun create(): BackupStagedFile = delegate.create()

    private companion object {
        const val STAGING_DIRECTORY = "backup-staging"
    }
}

class AndroidRestoreStagingArea(context: Context) : BackupStagingArea {
    private val delegate = FileBackupStagingArea(
        File(context.noBackupFilesDir, STAGING_DIRECTORY),
    )

    override fun recover() = delegate.recover()

    fun recoverAtStartup(): RestoreStagingRecoveryState =
        try {
            recover()
            RestoreStagingRecoveryState.Clean
        } catch (failure: Exception) {
            RestoreStagingRecoveryState.Failed(failure)
        }

    override fun create(): BackupStagedFile = delegate.create()

    private companion object {
        const val STAGING_DIRECTORY = "restore-staging"
    }
}

sealed interface RestoreStagingRecoveryState {
    data object Clean : RestoreStagingRecoveryState

    data class Failed(val cause: Exception) : RestoreStagingRecoveryState
}

internal class FileBackupStagingArea(
    private val directory: File,
) : BackupStagingArea {
    override fun recover() {
        ensureDirectory()
        var deleted = true
        directory.listFiles().orEmpty().forEach { artifact ->
            deleted = artifact.isFile && artifact.delete() && deleted
        }
        require(deleted) { "Unable to remove an interrupted backup staging artifact" }
    }

    override fun create(): BackupStagedFile {
        ensureDirectory()
        return FileBackupStagedFile(
            File.createTempFile("pending-", ".tmp", directory),
        )
    }

    private fun ensureDirectory() {
        require(
            directory.isDirectory || (!directory.exists() && directory.mkdirs()),
        ) {
            "Unable to create backup staging directory"
        }
    }
}

private class FileBackupStagedFile(
    private val file: File,
) : BackupStagedFile {
    override fun openOutput(): OutputStream = FileOutputStream(file, false)

    override fun openInput(): InputStream = FileInputStream(file)

    override fun length(): Long = file.length()

    override fun delete(): Boolean = !file.exists() || file.delete()
}

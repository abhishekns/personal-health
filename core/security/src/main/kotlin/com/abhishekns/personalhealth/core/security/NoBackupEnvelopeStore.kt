package com.abhishekns.personalhealth.core.security

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class NoBackupEnvelopeStore(
    context: Context,
) : WrappedKeyEnvelopeStore {
    private val directory = File(context.noBackupFilesDir, CRYPTOGRAPHIC_DIRECTORY)
    private val envelopeFile = File(directory, ENVELOPE_FILE_NAME)
    private val stagingFile = File(directory, STAGING_FILE_NAME)

    override fun exists(): Boolean = envelopeFile.isFile

    override fun read(): ByteArray {
        val boundedSize = envelopeFile.length()
            .coerceAtMost(WrappedKeyEnvelopeCodec.ENVELOPE_SIZE_BYTES + 1L)
            .toInt()
        return FileInputStream(envelopeFile).use { input ->
            ByteArray(boundedSize).also { bytes ->
                var offset = 0
                while (offset < bytes.size) {
                    val read = input.read(bytes, offset, bytes.size - offset)
                    if (read < 0) {
                        throw IOException("Truncated wrapped-key envelope")
                    }
                    offset += read
                }
            }
        }
    }

    override fun writeAtomically(bytes: ByteArray) {
        if (envelopeFile.exists()) {
            throw IOException("Wrapped-key envelope already exists")
        }

        if (stagingFile.exists()) {
            throw IOException("Stale wrapped-key envelope staging file exists")
        }
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create cryptographic storage directory")
        }

        try {
            FileOutputStream(stagingFile).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            Files.move(
                stagingFile.toPath(),
                envelopeFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (error: IOException) {
            if (stagingFile.exists() && !stagingFile.delete()) {
                error.addSuppressed(IOException("Unable to remove envelope staging file"))
            }
            throw error
        }
    }

    fun hasArtifacts(): Boolean =
        when {
            !directory.exists() -> false
            !directory.isDirectory -> true
            else -> directory.listFiles()?.isNotEmpty() != false
        }

    fun removeArtifacts(): Boolean {
        return removeRecursively(directory) && !hasArtifacts()
    }

    private fun removeRecursively(file: File): Boolean {
        if (!file.exists()) return true
        if (Files.isSymbolicLink(file.toPath())) return file.delete()
        if (file.isDirectory) {
            val children = file.listFiles() ?: return file.delete()
            children.forEach { child ->
                if (!removeRecursively(child)) return false
            }
        }
        return file.delete()
    }

    internal companion object {
        const val CRYPTOGRAPHIC_DIRECTORY = "cryptographic"
        const val ENVELOPE_FILE_NAME = "database-key-envelope.v1"
        const val STAGING_FILE_NAME = "database-key-envelope.staging"
    }
}

package com.abhishekns.personalhealth.core.database

import android.database.sqlite.SQLiteException
import java.io.File
import java.nio.file.Files
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DatabaseRecoveryClassificationTest {
    @Test
    fun existingKeyRequiresPrimaryDatabaseButNotAuxiliaryFiles() {
        val directory = Files.createTempDirectory("database-artifacts").toFile()
        try {
            val database = File(directory, EncryptedDatabaseFactory.DATABASE_NAME)

            assertEquals(
                StorageRecoveryReason.DatabaseMissing,
                DatabaseArtifactPolicy.validate(
                    database,
                    DatabaseInitialization.EXISTING,
                ),
            )
            assertFalse(database.exists())

            database.createNewFile()
            assertEquals(
                StorageRecoveryReason.DatabaseMissing,
                DatabaseArtifactPolicy.validate(
                    database,
                    DatabaseInitialization.EXISTING,
                ),
            )

            database.writeBytes(byteArrayOf(1))
            assertNull(
                DatabaseArtifactPolicy.validate(
                    database,
                    DatabaseInitialization.EXISTING,
                ),
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun firstUseRejectsOrphanedAuxiliaryArtifacts() {
        val directory = Files.createTempDirectory("database-artifacts").toFile()
        try {
            val database = File(directory, EncryptedDatabaseFactory.DATABASE_NAME)
            File(database.path + "-wal").createNewFile()

            assertEquals(
                StorageRecoveryReason.UnexpectedDatabaseArtifacts,
                DatabaseArtifactPolicy.validate(
                    database,
                    DatabaseInitialization.FIRST_USE,
                ),
            )
            assertFalse(database.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun migrationFailureIsDistinctFromUnreadableDatabase() {
        assertEquals(
            StorageRecoveryReason.MigrationOrSchemaInvalid,
            classifyOpenFailure(
                MigrationOrSchemaException(SQLiteException("migration failed")),
            ),
        )
        assertEquals(
            StorageRecoveryReason.DatabaseUnreadable,
            classifyOpenFailure(SQLiteException("file is not a database")),
        )
    }
}

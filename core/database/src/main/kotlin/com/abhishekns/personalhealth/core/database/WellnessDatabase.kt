package com.abhishekns.personalhealth.core.database

import android.database.sqlite.SQLiteException
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.abhishekns.personalhealth.core.security.DatabaseKeyMaterial

@Database(
    entities = [StorageMetadata::class],
    version = 2,
    exportSchema = true,
)
abstract class WellnessDatabase : RoomDatabase() {
    private var retainedKeyMaterial: DatabaseKeyMaterial? = null

    abstract fun storageMetadata(): StorageMetadataDao

    internal fun retainKeyMaterial(material: DatabaseKeyMaterial) {
        check(retainedKeyMaterial == null) { "Database key material already retained" }
        retainedKeyMaterial = material
    }

    override fun close() {
        try {
            super.close()
        } finally {
            retainedKeyMaterial?.close()
            retainedKeyMaterial = null
        }
    }

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                try {
                    db.execSQL(
                        """
                        ALTER TABLE storage_metadata
                        ADD COLUMN updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0
                        """.trimIndent(),
                    )
                } catch (error: SQLiteException) {
                    throw MigrationOrSchemaException(error)
                }
            }
        }

        internal val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2)
    }
}

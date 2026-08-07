package com.abhishekns.personalhealth.core.database

import android.database.sqlite.SQLiteException
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabase.Callback
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.abhishekns.personalhealth.core.security.DatabaseKeyMaterial

@Database(
    entities = [
        StorageMetadata::class,
        RecordEntity::class,
        RecordRevisionEntity::class,
        AcquisitionEntity::class,
        TransformationEntity::class,
        ChangedFieldEntity::class,
        AuditEventEntity::class,
        SecureCleanupStateEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class WellnessDatabase : RoomDatabase() {
    private var retainedKeyMaterial: DatabaseKeyMaterial? = null

    abstract fun storageMetadata(): StorageMetadataDao

    internal abstract fun wellnessRecords(): WellnessRecordDao

    suspend fun aggregateRecordCount(): Long = wellnessRecords().countAllRecords()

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
        const val VERSION = 4

        internal val SCHEMA_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("PRAGMA secure_delete = ON")
                db.execSQL(CREATE_REVISION_ORDER_TRIGGER)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                db.execSQL("PRAGMA secure_delete = ON")
                db.execSQL(CREATE_REVISION_ORDER_TRIGGER)
            }
        }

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

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                RECORD_SCHEMA_V3.forEach(db::execSQL)
                db.execSQL(CREATE_REVISION_ORDER_TRIGGER)
                db.execSQL(
                    """
                    INSERT INTO record_audit_events (
                        event_id,
                        event_type,
                        occurred_at,
                        result,
                        app_schema_version,
                        record_id
                    ) VALUES (
                        'migration-2-3-' || lower(hex(randomblob(16))),
                        'MIGRATION',
                        strftime('%Y-%m-%dT%H:%M:%f', 'now') || '000000Z',
                        'SUCCESS',
                        3,
                        NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_SECURE_CLEANUP_STATE)
                db.execSQL(
                    """
                    INSERT INTO record_audit_events (
                        event_id,
                        event_type,
                        occurred_at,
                        result,
                        app_schema_version,
                        record_id
                    ) VALUES (
                        'migration-3-4-' || lower(hex(randomblob(16))),
                        'MIGRATION',
                        strftime('%Y-%m-%dT%H:%M:%f', 'now') || '000000Z',
                        'SUCCESS',
                        4,
                        NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        internal val ALL_MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
        )

        private val RECORD_SCHEMA_V3 = arrayOf(
            """
            CREATE TABLE IF NOT EXISTS wellness_records (
                record_id TEXT NOT NULL,
                record_type TEXT NOT NULL,
                schema_version INTEGER NOT NULL,
                status TEXT NOT NULL,
                event_time_kind TEXT NOT NULL,
                event_time_value TEXT NOT NULL,
                event_time_offset_seconds INTEGER,
                event_time_precision TEXT NOT NULL,
                created_at TEXT NOT NULL,
                modified_at TEXT NOT NULL,
                current_revision_number INTEGER NOT NULL,
                source_identity_key TEXT,
                PRIMARY KEY(record_id)
            )
            """.trimIndent(),
            """
            CREATE UNIQUE INDEX IF NOT EXISTS index_wellness_records_source_identity_key
            ON wellness_records(source_identity_key)
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_wellness_records_record_type_status_created_at
            ON wellness_records(record_type, status, created_at)
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS record_revisions (
                revision_id TEXT NOT NULL,
                record_id TEXT NOT NULL,
                revision_number INTEGER NOT NULL,
                payload_bytes BLOB NOT NULL,
                created_at TEXT NOT NULL,
                change_kind TEXT NOT NULL,
                previous_revision_id TEXT,
                change_reason TEXT,
                origin_type TEXT NOT NULL,
                source_application TEXT,
                source_device TEXT,
                external_record_id TEXT,
                external_version TEXT,
                original_value TEXT,
                original_unit TEXT,
                PRIMARY KEY(revision_id),
                FOREIGN KEY(record_id) REFERENCES wellness_records(record_id)
                    ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(previous_revision_id) REFERENCES record_revisions(revision_id)
                    ON UPDATE NO ACTION ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED
            )
            """.trimIndent(),
            """
            CREATE UNIQUE INDEX IF NOT EXISTS index_record_revisions_record_id_revision_number
            ON record_revisions(record_id, revision_number)
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_record_revisions_previous_revision_id
            ON record_revisions(previous_revision_id)
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS record_acquisitions (
                revision_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                method TEXT NOT NULL,
                acquired_at TEXT NOT NULL,
                PRIMARY KEY(revision_id, position),
                FOREIGN KEY(revision_id) REFERENCES record_revisions(revision_id)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_record_acquisitions_revision_id
            ON record_acquisitions(revision_id)
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS record_transformations (
                revision_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                identifier TEXT NOT NULL,
                version TEXT NOT NULL,
                applied_at TEXT NOT NULL,
                PRIMARY KEY(revision_id, position),
                FOREIGN KEY(revision_id) REFERENCES record_revisions(revision_id)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_record_transformations_revision_id
            ON record_transformations(revision_id)
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS revision_changed_fields (
                revision_id TEXT NOT NULL,
                field_path TEXT NOT NULL,
                PRIMARY KEY(revision_id, field_path),
                FOREIGN KEY(revision_id) REFERENCES record_revisions(revision_id)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_revision_changed_fields_revision_id
            ON revision_changed_fields(revision_id)
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS record_audit_events (
                event_id TEXT NOT NULL,
                event_type TEXT NOT NULL,
                occurred_at TEXT NOT NULL,
                result TEXT NOT NULL,
                app_schema_version INTEGER NOT NULL,
                record_id TEXT,
                PRIMARY KEY(event_id),
                FOREIGN KEY(record_id) REFERENCES wellness_records(record_id)
                    ON UPDATE NO ACTION ON DELETE SET NULL
            )
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_record_audit_events_record_id
            ON record_audit_events(record_id)
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS index_record_audit_events_occurred_at
            ON record_audit_events(occurred_at)
            """.trimIndent(),
        )

        private val CREATE_SECURE_CLEANUP_STATE =
            """
            CREATE TABLE IF NOT EXISTS secure_cleanup_state (
                state_key INTEGER NOT NULL,
                generation INTEGER NOT NULL,
                PRIMARY KEY(state_key)
            )
            """.trimIndent()

        private val CREATE_REVISION_ORDER_TRIGGER =
            """
            CREATE TRIGGER IF NOT EXISTS enforce_record_revision_order
            BEFORE INSERT ON record_revisions
            FOR EACH ROW
            WHEN NEW.revision_number != COALESCE(
                (
                    SELECT MAX(revision_number) + 1
                    FROM record_revisions
                    WHERE record_id = NEW.record_id
                ),
                1
            )
            BEGIN
                SELECT RAISE(ABORT, 'record revision number is out of order');
            END
            """.trimIndent()
    }
}

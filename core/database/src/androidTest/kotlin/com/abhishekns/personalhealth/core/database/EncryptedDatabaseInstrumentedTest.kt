package com.abhishekns.personalhealth.core.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.abhishekns.personalhealth.core.data.CreateRecordResult
import com.abhishekns.personalhealth.core.data.DeleteRecordCommand
import com.abhishekns.personalhealth.core.data.DeleteRecordResult
import com.abhishekns.personalhealth.core.data.PersistenceFailure
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.data.SecureCleanupResult
import com.abhishekns.personalhealth.core.data.expectedVersion
import com.abhishekns.personalhealth.core.domain.CommonRecordValidator
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.security.AndroidDatabaseKeyManager
import com.abhishekns.personalhealth.core.security.DatabaseKeyState
import kotlinx.coroutines.runBlocking
import net.zetetic.database.Logger
import net.zetetic.database.NoopTarget
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseInstrumentedTest {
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
    fun createsOpensAndReopensEncryptedDatabase() {
        val first = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        assertEquals(DatabaseInitialization.FIRST_USE, first.initialization)
        first.database.storageMetadata().put(
            StorageMetadata("schema", "seed-value-not-plaintext", 123L),
        )
        first.database.close()

        val reopened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        assertEquals(DatabaseInitialization.EXISTING, reopened.initialization)
        assertEquals(
            StorageMetadata("schema", "seed-value-not-plaintext", 123L),
            reopened.database.storageMetadata().find("schema"),
        )
        reopened.database.close()

        assertArtifactsDoNotContain("seed-value-not-plaintext".toByteArray())
    }

    @Test
    fun recordPersistsAcrossEncryptedReopenWithoutPlaintextArtifact() = runBlocking {
        val payloadSeed = "wellness-payload-not-plaintext"
        val first = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        val created = assertIs<CreateRecordResult.Created<EncryptedTestPayload>>(
            encryptedRepository(first.database).create(encryptedCommand(payloadSeed)),
        ).record
        first.database.close()

        val reopened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        assertEquals(
            payloadSeed,
            encryptedRepository(reopened.database)
                .read(created.recordId)
                ?.currentRevision
                ?.payload
                ?.value,
        )
        reopened.database.close()

        assertArtifactsDoNotContain(payloadSeed.toByteArray())
    }

    @Test
    fun permanentDeleteEnablesSecureDeleteAndTruncatesEncryptedWal() = runBlocking {
        val payloadSeed = "deleted-payload-residue-seed"
        val opened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        val repository = encryptedRepository(opened.database)
        val created = assertIs<CreateRecordResult.Created<EncryptedTestPayload>>(
            repository.create(encryptedCommand(payloadSeed)),
        ).record

        assertEquals(
            DeleteRecordResult.Deleted,
            repository.permanentlyDelete(
                DeleteRecordCommand(
                    recordId = created.recordId,
                    expectedVersion = created.expectedVersion(),
                    deletedAt = created.modifiedAt.plusSeconds(1),
                ),
            ),
        )
        val secureDelete = opened.database.openHelper.readableDatabase
            .query("PRAGMA secure_delete")
            .use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
        assertEquals(1, secureDelete)
        val wal = File(context.getDatabasePath(DATABASE_NAME).path + "-wal")
        assertTrue(!wal.exists() || wal.length() == 0L, "WAL was not truncated")
        opened.database.close()

        assertArtifactsDoNotContain(payloadSeed.toByteArray())
    }

    @Test
    fun pendingSecureCleanupSurvivesReopenAndCanBeRetried() = runBlocking {
        val first = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        val failingRepository = encryptedRepository(
            first.database,
            deletionFinalizer = DeletionFinalizer { false },
        )
        val created = assertIs<CreateRecordResult.Created<EncryptedTestPayload>>(
            failingRepository.create(encryptedCommand("pending-across-reopen")),
        ).record
        assertEquals(
            DeleteRecordResult.Failed(PersistenceFailure.SecureDeletionIncomplete),
            failingRepository.permanentlyDelete(
                DeleteRecordCommand(
                    recordId = created.recordId,
                    expectedVersion = created.expectedVersion(),
                    deletedAt = created.modifiedAt.plusSeconds(1),
                ),
            ),
        )
        assertTrue(failingRepository.hasPendingSecureCleanup())
        first.database.close()

        val reopened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        val retryRepository = encryptedRepository(
            reopened.database,
            cleanupTimeSource = CleanupTimeSource { encryptedTime.plusSeconds(2) },
        )
        assertTrue(retryRepository.hasPendingSecureCleanup())
        assertEquals(
            SecureCleanupResult.Completed,
            retryRepository.retryPendingSecureCleanup(),
        )
        assertTrue(!retryRepository.hasPendingSecureCleanup())
        assertEquals(
            listOf(
                "DELETE" to "FAILURE",
                "SECURE_CLEANUP" to "SUCCESS",
            ),
            reopened.database.wellnessRecords().auditEvents()
                .filter { it.eventType == "DELETE" || it.eventType == "SECURE_CLEANUP" }
                .map { it.eventType to it.result },
        )
        reopened.database.close()
    }

    @Test
    fun wrongDatabaseKeyFailsClosed() {
        val opened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        opened.database.storageMetadata().put(
            StorageMetadata("proof", "ciphertext", 0L),
        )
        opened.database.close()

        val wrongKey = ByteArray(32).also(SecureRandom()::nextBytes)
        val result = EncryptedDatabaseFactory.open(context, wrongKey)
        wrongKey.fill(0)

        val failure = assertIs<Result.Failure<DatabaseOpenFailure>>(result)
        assertEquals(StorageRecoveryReason.DatabaseUnreadable, failure.error.reason)
    }

    @Test
    fun opensWalReaderConnectionAfterBootstrapReturns() {
        val opened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        opened.database.storageMetadata().put(
            StorageMetadata("reader-pool", "available", 0L),
        )
        val writerStarted = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            val writer = executor.submit {
                opened.database.runInTransaction {
                    writerStarted.countDown()
                    check(releaseWriter.await(5, TimeUnit.SECONDS))
                }
            }
            assertTrue(writerStarted.await(5, TimeUnit.SECONDS))

            val reader = executor.submit {
                opened.database.storageMetadata().find("reader-pool")
            }
            assertEquals(
                StorageMetadata("reader-pool", "available", 0L),
                reader.get(5, TimeUnit.SECONDS),
            )
            releaseWriter.countDown()
            writer.get(5, TimeUnit.SECONDS)
        } finally {
            releaseWriter.countDown()
            executor.shutdownNow()
            opened.database.close()
        }
    }

    @Test
    fun tamperedDatabaseHeaderFailsClosed() {
        val opened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        opened.database.storageMetadata().put(
            StorageMetadata("tamper-proof", "ciphertext", 0L),
        )
        opened.database.close()
        RandomAccessFile(context.getDatabasePath(DATABASE_NAME), "rw").use { file ->
            val firstByte = file.read()
            file.seek(0)
            file.write(firstByte xor 1)
        }

        val recovery = assertIs<EncryptedDatabaseState.RecoveryRequired>(
            bootstrap().open(),
        )

        assertEquals(StorageRecoveryReason.DatabaseUnreadable, recovery.reason)
    }

    @Test
    fun existingKeyWithMissingDatabaseRequiresRecoveryWithoutCreatingDatabase() {
        val opened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        opened.database.storageMetadata().put(
            StorageMetadata("must-not-disappear", "preserved", 0L),
        )
        opened.database.close()
        assertTrue(context.deleteDatabase(DATABASE_NAME))
        val databaseFile = context.getDatabasePath(DATABASE_NAME)

        val recovery = assertIs<EncryptedDatabaseState.RecoveryRequired>(
            bootstrap().open(),
        )

        assertEquals(StorageRecoveryReason.DatabaseMissing, recovery.reason)
        kotlin.test.assertFalse(databaseFile.exists())
    }

    @Test
    fun existingKeyWithEmptyDatabaseRequiresRecoveryWithoutInitializingIt() {
        val opened = assertIs<EncryptedDatabaseState.Ready>(bootstrap().open())
        opened.database.close()
        assertTrue(context.deleteDatabase(DATABASE_NAME))
        val databaseFile = context.getDatabasePath(DATABASE_NAME)
        assertTrue(databaseFile.createNewFile())

        val recovery = assertIs<EncryptedDatabaseState.RecoveryRequired>(
            bootstrap().open(),
        )

        assertEquals(StorageRecoveryReason.DatabaseMissing, recovery.reason)
        assertEquals(0L, databaseFile.length())
    }

    @Test
    fun migrationPreservesSeededMetadata() {
        val manager = AndroidDatabaseKeyManager(context)
        val firstUse = assertIs<DatabaseKeyState.FirstUse>(manager.acquire())
        firstUse.material.withBytes { key -> createVersionOneDatabase(key) }
        firstUse.material.close()

        val opened = assertIs<EncryptedDatabaseState.Ready>(
            EncryptedDatabaseBootstrap(context, manager).open(),
        )

        assertEquals(
            StorageMetadata("migration-seed", "preserved", 0L),
            opened.database.storageMetadata().find("migration-seed"),
        )
        assertEquals(
            listOf("MIGRATION", "MIGRATION"),
            runBlocking {
                opened.database.wellnessRecords().auditEvents().map { it.eventType }
            },
        )
        assertRevisionOrderTriggerExists(opened.database)
        opened.database.close()
    }

    @Test
    fun migrationFromVersionTwoPreservesDataAndProducesVersionThreeSchema() {
        val manager = AndroidDatabaseKeyManager(context)
        val firstUse = assertIs<DatabaseKeyState.FirstUse>(manager.acquire())
        firstUse.material.withBytes { key -> createVersionTwoDatabase(key) }
        firstUse.material.close()

        val opened = assertIs<EncryptedDatabaseState.Ready>(
            EncryptedDatabaseBootstrap(context, manager).open(),
        )

        assertEquals(
            StorageMetadata("version-two-seed", "preserved", 42L),
            opened.database.storageMetadata().find("version-two-seed"),
        )
        assertEquals(
            listOf("MIGRATION", "MIGRATION"),
            runBlocking {
                opened.database.wellnessRecords().auditEvents().map { it.eventType }
            },
        )
        assertRevisionOrderTriggerExists(opened.database)
        opened.database.close()
    }

    @Test
    fun migrationSqlFailureIsClassifiedAsMigrationOrSchemaInvalid() {
        val manager = AndroidDatabaseKeyManager(context)
        val firstUse = assertIs<DatabaseKeyState.FirstUse>(manager.acquire())
        firstUse.material.withBytes { key ->
            createVersionOneDatabase(key, includeMigrationTargetColumn = true)
        }
        firstUse.material.close()

        val recovery = assertIs<EncryptedDatabaseState.RecoveryRequired>(
            EncryptedDatabaseBootstrap(context, manager).open(),
        )

        assertEquals(
            StorageRecoveryReason.MigrationOrSchemaInvalid,
            recovery.reason,
        )
        assertTrue(context.getDatabasePath(DATABASE_NAME).isFile)
    }

    private fun createVersionOneDatabase(
        key: ByteArray,
        includeMigrationTargetColumn: Boolean = false,
    ) {
        System.loadLibrary("sqlcipher")
        Logger.setTarget(NoopTarget())
        val migrationTargetColumn = if (includeMigrationTargetColumn) {
            ", updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0"
        } else {
            ""
        }
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(context.getDatabasePath(DATABASE_NAME).absolutePath)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS storage_metadata (
                                name TEXT NOT NULL PRIMARY KEY,
                                value TEXT NOT NULL
                                $migrationTargetColumn
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            """
                            INSERT INTO storage_metadata(name, value)
                            VALUES('migration-seed', 'preserved')
                            """.trimIndent(),
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = error("Unexpected test database upgrade")
                },
            )
            .build()
        SupportOpenHelperFactory(key).create(configuration).use {
            it.writableDatabase
        }
    }

    private fun createVersionTwoDatabase(key: ByteArray) {
        System.loadLibrary("sqlcipher")
        Logger.setTarget(NoopTarget())
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(context.getDatabasePath(DATABASE_NAME).absolutePath)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS storage_metadata (
                                name TEXT NOT NULL PRIMARY KEY,
                                value TEXT NOT NULL,
                                updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            """
                            INSERT INTO storage_metadata(name, value, updated_at_epoch_millis)
                            VALUES('version-two-seed', 'preserved', 42)
                            """.trimIndent(),
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = error("Unexpected test database upgrade")
                },
            )
            .build()
        SupportOpenHelperFactory(key).create(configuration).use {
            it.writableDatabase
        }
    }

    private fun encryptedRepository(
        database: WellnessDatabase,
        deletionFinalizer: DeletionFinalizer = TruncateWalDeletionFinalizer,
        cleanupTimeSource: CleanupTimeSource = SystemCleanupTimeSource,
    ): RoomWellnessRecordRepository<EncryptedTestPayload> =
        RoomWellnessRecordRepository(
            database = database,
            recordType = encryptedRecordType,
            schemaVersion = encryptedSchemaVersion,
            codec = EncryptedTestPayloadCodec,
            validator = encryptedValidator,
            deletionFinalizer = deletionFinalizer,
            cleanupTimeSource = cleanupTimeSource,
        )

    private fun encryptedCommand(value: String): CreateRecordCommand<EncryptedTestPayload> =
        CreateRecordCommand(
            recordType = encryptedRecordType,
            schemaVersion = encryptedSchemaVersion,
            eventTime = RecordTime.instant(encryptedTime, TimePrecision.SECOND).validValue(),
            provenance = Provenance(
                originType = OriginType.MANUAL,
                acquisitionHistory = listOf(
                    AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, encryptedTime),
                ),
            ),
            payload = EncryptedTestPayload(value),
            committedAt = encryptedTime,
        )

    private fun assertRevisionOrderTriggerExists(database: WellnessDatabase) {
        val count = database.openHelper.readableDatabase.query(
            """
            SELECT COUNT(*)
            FROM sqlite_master
            WHERE type = 'trigger' AND name = 'enforce_record_revision_order'
            """.trimIndent(),
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }
        assertEquals(1, count)
    }

    private fun bootstrap(): EncryptedDatabaseBootstrap =
        EncryptedDatabaseBootstrap(context, AndroidDatabaseKeyManager(context))

    private fun assertArtifactsDoNotContain(seed: ByteArray) {
        val candidates = buildList {
            context.getDatabasePath(DATABASE_NAME).parentFile?.listFiles()?.let(::addAll)
            File(context.noBackupFilesDir, "cryptographic")
                .listFiles()
                ?.let(::addAll)
        }
        assertTrue(candidates.isNotEmpty())
        candidates.filter(File::isFile).forEach { file ->
            assertNull(file.readBytes().indexOf(seed).takeIf { it >= 0 }, file.path)
        }
    }

    private fun deleteStorage() {
        context.deleteDatabase(DATABASE_NAME)
        File(context.noBackupFilesDir, "cryptographic").deleteRecursively()
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
            if (containsAlias(KEY_ALIAS)) {
                deleteEntry(KEY_ALIAS)
            }
        }
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        for (start in 0..size - needle.size) {
            if (needle.indices.all { this[start + it] == needle[it] }) return start
        }
        return -1
    }

    private companion object {
        const val DATABASE_NAME = "personal-health.db"
        const val KEY_ALIAS = "personal-health.database-key-wrapping.v1"
        val encryptedTime: Instant = Instant.parse("2026-08-06T07:00:00Z")
        val encryptedRecordType: RecordType =
            RecordType.parse("foundation.encrypted-test").validValue()
        val encryptedSchemaVersion: SchemaVersion = SchemaVersion.of(1).validValue()
        val encryptedValidator = CommonRecordValidator { type, version ->
            type == encryptedRecordType && version == encryptedSchemaVersion
        }
    }
}

private data class EncryptedTestPayload(
    val value: String,
) : RecordPayload

private object EncryptedTestPayloadCodec : RecordPayloadCodec<EncryptedTestPayload> {
    override fun encode(payload: EncryptedTestPayload): ByteArray =
        payload.value.toByteArray(Charsets.UTF_8)

    override fun decode(bytes: ByteArray): EncryptedTestPayload =
        EncryptedTestPayload(bytes.toString(Charsets.UTF_8))
}

private fun <T, E> ValidationOutcome<T, E>.validValue(): T = when (this) {
    is ValidationOutcome.Valid -> value
    is ValidationOutcome.Invalid -> error("Expected valid value, got $errors")
}

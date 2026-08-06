package com.abhishekns.personalhealth.core.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.abhishekns.personalhealth.core.security.AndroidDatabaseKeyManager
import com.abhishekns.personalhealth.core.security.DatabaseKeyState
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
    }
}

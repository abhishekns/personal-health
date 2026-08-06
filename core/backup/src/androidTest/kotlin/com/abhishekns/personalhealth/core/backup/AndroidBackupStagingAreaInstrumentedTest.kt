package com.abhishekns.personalhealth.core.backup

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidBackupStagingAreaInstrumentedTest {
    @Test
    fun stagingUsesRecoverableNoBackupFiles() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val staging = AndroidBackupStagingArea(context)
        staging.recover()
        val interrupted = staging.create()
        interrupted.openOutput().use { it.write("temporary plaintext".toByteArray()) }
        assertEquals(19, interrupted.length())

        staging.recover()

        assertFailsWith<FileNotFoundException> {
            interrupted.openInput()
        }
    }
}

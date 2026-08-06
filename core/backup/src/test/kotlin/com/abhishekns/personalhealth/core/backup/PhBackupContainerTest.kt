package com.abhishekns.personalhealth.core.backup

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PhBackupContainerTest {
    @Test
    fun `round trip authenticates header and exact bytes`() {
        val plaintext = "portable payload Καλημέρα नमस्ते".toByteArray()
        val encrypted = encrypt(plaintext, "correct horse".toCharArray())

        val restored = container().decryptAndAuthenticate(
            encrypted.inputStream(),
            encrypted.size.toLong(),
            "correct horse".toCharArray(),
        )

        assertContentEquals(plaintext, restored)
    }

    @Test
    fun `fresh salt and nonce produce distinct containers`() {
        val plaintext = "same".toByteArray()

        val first = encrypt(plaintext, "passphrase".toCharArray())
        val second = encrypt(plaintext, "passphrase".toCharArray())

        assertFalse(first.contentEquals(second))
        assertFalse(
            first.copyOfRange(39, PhBackupContainer.HEADER_LENGTH)
                .contentEquals(second.copyOfRange(39, PhBackupContainer.HEADER_LENGTH)),
        )
    }

    @Test
    fun `authenticated readback streams bounded chunks`() {
        val plaintext = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val encrypted = encrypt(plaintext, "streaming passphrase".toCharArray())
        val input = ChunkTrackingInputStream(encrypted.inputStream())
        val output = ChunkTrackingOutputStream()

        val restoredLength = container().decryptAndAuthenticate(
            input,
            encrypted.size.toLong(),
            "streaming passphrase".toCharArray(),
            output,
        )

        assertEquals(plaintext.size.toLong(), restoredLength)
        assertContentEquals(plaintext, output.toByteArray())
        assertTrue(input.maximumRequestedBytes <= 8 * 1024)
        assertTrue(output.maximumWrittenBytes <= 8 * 1024)
    }
    @Test
    fun `wrong passphrase and all persisted tampering fail`() {
        val original = encrypt("payload".toByteArray(), "right".toCharArray())
        assertFailsWith<BackupAuthenticationException> {
            decrypt(original, "wrong".toCharArray())
        }

        val headerTamper = original.copyOf().also { it[39] = (it[39].toInt() xor 1).toByte() }
        assertFailsWith<BackupAuthenticationException> {
            decrypt(headerTamper, "right".toCharArray())
        }
        val ciphertextTamper = original.copyOf().also {
            it[PhBackupContainer.HEADER_LENGTH] =
                (it[PhBackupContainer.HEADER_LENGTH].toInt() xor 1).toByte()
        }
        assertFailsWith<BackupAuthenticationException> {
            decrypt(ciphertextTamper, "right".toCharArray())
        }
        val tagTamper = original.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertFailsWith<BackupAuthenticationException> {
            decrypt(tagTamper, "right".toCharArray())
        }
        assertFailsWith<IllegalArgumentException> {
            decrypt(original.copyOf(original.size - 1), "right".toCharArray())
        }
        assertFailsWith<IllegalArgumentException> {
            decrypt(original + 0, "right".toCharArray())
        }
    }

    @Test
    fun `weak and unknown suites are rejected before expensive derivation`() {
        val original = encrypt("payload".toByteArray(), "right".toCharArray())
        val weakMemory = original.copyOf().also {
            it[9] = 0
            it[10] = 0
            it[11] = 0
            it[12] = 1
        }
        assertFailsWith<IllegalArgumentException> {
            productionHeaderVerifier().decryptAndAuthenticate(
                weakMemory.inputStream(),
                weakMemory.size.toLong(),
                "right".toCharArray(),
            )
        }
        val unknownKdf = original.copyOf().also { it[7] = 99 }
        assertFailsWith<IllegalArgumentException> {
            decrypt(unknownKdf, "right".toCharArray())
        }
        val unknownCipher = original.copyOf().also { it[8] = 99 }
        assertFailsWith<IllegalArgumentException> {
            decrypt(unknownCipher, "right".toCharArray())
        }
    }

    @Test
    fun `production policy cannot be constructed below OWASP floor`() {
        assertFailsWith<IllegalArgumentException> {
            PhBackupContainer(
                Argon2idParameters(
                    PhBackupContainer.OWASP_MINIMUM_MEMORY_KIBIBYTES - 1,
                    PhBackupContainer.OWASP_MINIMUM_ITERATIONS,
                    PhBackupContainer.OWASP_MINIMUM_PARALLELISM,
                ),
                PhBackupContainer.PRODUCTION_POLICY,
                FastTestKeyDeriver,
                SecureRandom(),
                BackupLimits(),
            )
        }
    }

    @Test
    fun `creation readback rejects changed KDF profile before derivation`() {
        val deriver = CountingKeyDeriver()
        val container = PhBackupContainer(
            TEST_PARAMETERS,
            TEST_POLICY,
            deriver,
            SecureRandom(),
            BackupLimits(),
        )
        val output = ByteArrayOutputStream()
        val receipt = container.encrypt(7, "right".toCharArray(), output) {
            it.write("payload".toByteArray())
        }
        val hostile = output.toByteArray().also { it[12] = 9 }

        assertFailsWith<IllegalArgumentException> {
            container.decryptAndAuthenticate(
                hostile.inputStream(),
                hostile.size.toLong(),
                "right".toCharArray(),
                receipt.parameters,
            )
        }
        assertEquals(1, deriver.calls)
    }

    @Test
    fun `operational KDF ceiling rejects hostile header before derivation`() {
        val deriver = CountingKeyDeriver()
        val container = PhBackupContainer(
            Argon2idParameters(
                PhBackupContainer.OWASP_MINIMUM_MEMORY_KIBIBYTES,
                PhBackupContainer.OWASP_MINIMUM_ITERATIONS,
                PhBackupContainer.OWASP_MINIMUM_PARALLELISM,
            ),
            PhBackupContainer.PRODUCTION_POLICY,
            deriver,
            SecureRandom(),
            BackupLimits(),
        )
        val original = encrypt("payload".toByteArray(), "right".toCharArray())
        val hostile = original.copyOf().also {
            val memory = KdfPolicy.OPERATIONAL_MAXIMUM_MEMORY_KIBIBYTES + 1
            it[9] = (memory ushr 24).toByte()
            it[10] = (memory ushr 16).toByte()
            it[11] = (memory ushr 8).toByte()
            it[12] = memory.toByte()
        }

        assertFailsWith<IllegalArgumentException> {
            container.decryptAndAuthenticate(
                hostile.inputStream(),
                hostile.size.toLong(),
                "right".toCharArray(),
            )
        }
        assertEquals(0, deriver.calls)
    }

    @Test
    fun `Bouncy Castle Argon2id derives a 256 bit key`() {
        val first = ByteArray(32)
        val second = ByteArray(32)
        val parameters = Argon2idParameters(8, 1, 1)

        BouncyCastleArgon2id.derive("secret".toCharArray(), ByteArray(16) { 1 }, parameters, first)
        BouncyCastleArgon2id.derive("secret".toCharArray(), ByteArray(16) { 2 }, parameters, second)

        assertTrue(first.any { it.toInt() != 0 })
        assertFalse(first.contentEquals(second))
    }

    private fun encrypt(plaintext: ByteArray, passphrase: CharArray): ByteArray {
        val output = ByteArrayOutputStream()
        val receipt = container().encrypt(plaintext.size.toLong(), passphrase, output) {
            it.write(plaintext)
        }
        assertNotEquals(0, receipt.containerLength)
        return output.toByteArray()
    }

    private fun decrypt(bytes: ByteArray, passphrase: CharArray): ByteArray =
        container().decryptAndAuthenticate(bytes.inputStream(), bytes.size.toLong(), passphrase)

    private fun container(): PhBackupContainer = PhBackupContainer(
        TEST_PARAMETERS,
        TEST_POLICY,
        FastTestKeyDeriver,
        SecureRandom(),
        BackupLimits(),
    )

    private fun productionHeaderVerifier(): PhBackupContainer = PhBackupContainer(
        Argon2idParameters(
            PhBackupContainer.OWASP_MINIMUM_MEMORY_KIBIBYTES,
            PhBackupContainer.OWASP_MINIMUM_ITERATIONS,
            PhBackupContainer.OWASP_MINIMUM_PARALLELISM,
        ),
        PhBackupContainer.PRODUCTION_POLICY,
        FastTestKeyDeriver,
        SecureRandom(),
        BackupLimits(),
    )
}

private class ChunkTrackingInputStream(input: InputStream) : FilterInputStream(input) {
    var maximumRequestedBytes = 0
        private set

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        maximumRequestedBytes = maxOf(maximumRequestedBytes, length)
        return super.read(buffer, offset, length)
    }
}

private class ChunkTrackingOutputStream : OutputStream() {
    private val output = ByteArrayOutputStream()
    var maximumWrittenBytes = 0
        private set

    override fun write(value: Int) {
        maximumWrittenBytes = maxOf(maximumWrittenBytes, 1)
        output.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        maximumWrittenBytes = maxOf(maximumWrittenBytes, length)
        output.write(buffer, offset, length)
    }

    fun toByteArray(): ByteArray = output.toByteArray()
}

private fun PhBackupContainer.decryptAndAuthenticate(
    input: java.io.InputStream,
    actualLength: Long,
    passphrase: CharArray,
    expectedParameters: Argon2idParameters? = null,
): ByteArray = ByteArrayOutputStream().also { output ->
    decryptAndAuthenticate(input, actualLength, passphrase, output, expectedParameters)
}.toByteArray()

internal val TEST_PARAMETERS = Argon2idParameters(8, 1, 1)
internal val TEST_POLICY = KdfPolicy(8, 1, 1)

internal object FastTestKeyDeriver : KeyDeriver {
    override fun derive(
        passphrase: CharArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
        destination: ByteArray,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        passphrase.forEach {
            digest.update((it.code ushr 8).toByte())
            digest.update(it.code.toByte())
        }

        digest.update(salt)
        digest.digest().copyInto(destination)
    }
}

private class CountingKeyDeriver : KeyDeriver {
    var calls: Int = 0

    override fun derive(
        passphrase: CharArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
        destination: ByteArray,
    ) {
        calls++
        FastTestKeyDeriver.derive(passphrase, salt, parameters, destination)
    }
}

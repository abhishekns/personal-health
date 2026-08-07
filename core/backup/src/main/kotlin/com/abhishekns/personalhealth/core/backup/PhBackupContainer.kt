package com.abhishekns.personalhealth.core.backup

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class Argon2idParameters(
    val memoryKibibytes: Int,
    val iterations: Int,
    val parallelism: Int,
)

internal data class KdfPolicy(
    val minimumMemoryKibibytes: Int,
    val minimumIterations: Int,
    val minimumParallelism: Int,
    val maximumMemoryKibibytes: Int = OPERATIONAL_MAXIMUM_MEMORY_KIBIBYTES,
    val maximumIterations: Int = OPERATIONAL_MAXIMUM_ITERATIONS,
    val maximumParallelism: Int = OPERATIONAL_MAXIMUM_PARALLELISM,
) {
    fun requireAllowed(parameters: Argon2idParameters) {
        require(parameters.memoryKibibytes >= minimumMemoryKibibytes) {
            "Argon2id memory is below policy"
        }
        require(parameters.iterations >= minimumIterations) {
            "Argon2id iterations are below policy"
        }
        require(parameters.parallelism >= minimumParallelism) {
            "Argon2id parallelism is below policy"
        }
        require(parameters.memoryKibibytes <= maximumMemoryKibibytes) {
            "Argon2id memory exceeds operational bound"
        }
        require(parameters.iterations <= maximumIterations) {
            "Argon2id iterations exceed operational bound"
        }
        require(parameters.parallelism <= maximumParallelism) {
            "Argon2id parallelism exceeds operational bound"
        }
    }

    companion object {
        const val OPERATIONAL_MAXIMUM_MEMORY_KIBIBYTES = 64 * 1024
        const val OPERATIONAL_MAXIMUM_ITERATIONS = 4
        const val OPERATIONAL_MAXIMUM_PARALLELISM = 2
    }
}

internal fun interface KeyDeriver {
    fun derive(
        passphrase: CharArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
        destination: ByteArray,
    )
}

internal object BouncyCastleArgon2id : KeyDeriver {
    override fun derive(
        passphrase: CharArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
        destination: ByteArray,
    ) {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(parameters.memoryKibibytes)
                .withIterations(parameters.iterations)
                .withParallelism(parameters.parallelism)
                .build(),
        )
        generator.generateBytes(passphrase, destination)
    }
}

internal data class ContainerWriteReceipt(
    val containerLength: Long,
    val parameters: Argon2idParameters,
)

internal class PhBackupContainer internal constructor(
    private val parameters: Argon2idParameters,
    private val policy: KdfPolicy,
    private val keyDeriver: KeyDeriver,
    private val secureRandom: SecureRandom,
    private val limits: BackupLimits,
) {
    init {
        policy.requireAllowed(parameters)
    }

    fun encrypt(
        plaintextLength: Long,
        passphrase: CharArray,
        output: OutputStream,
        writePlaintext: (OutputStream) -> Unit,
    ): ContainerWriteReceipt {
        require(plaintextLength in 1..(limits.maximumExpandedBytes)) {
            "Invalid plaintext length"
        }
        val ciphertextLength = Math.addExact(plaintextLength, GCM_TAG_BYTES.toLong())
        val containerLength = Math.addExact(HEADER_LENGTH.toLong(), ciphertextLength)
        require(containerLength <= limits.maximumContainerBytes) { "Container size limit exceeded" }
        val salt = ByteArray(SALT_LENGTH).also(secureRandom::nextBytes)
        val nonce = ByteArray(NONCE_LENGTH).also(secureRandom::nextBytes)
        val header = encodeHeader(parameters, salt, nonce, ciphertextLength, containerLength)
        val key = ByteArray(KEY_LENGTH)
        try {
            keyDeriver.derive(passphrase, salt, parameters, key)
            output.write(header)
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, nonce),
            )
            cipher.updateAAD(header)
            val encrypting = CipherFinalizingOutputStream(output, cipher)
            writePlaintext(encrypting)
            encrypting.finish()
            return ContainerWriteReceipt(containerLength, parameters)
        } finally {
            key.fill(0)
            salt.fill(0)
            nonce.fill(0)
            header.fill(0)
        }
    }

    fun decryptAndAuthenticate(
        input: InputStream,
        actualLength: Long,
        passphrase: CharArray,
        output: OutputStream,
        expectedParameters: Argon2idParameters? = null,
    ): Long {
        require(actualLength in HEADER_LENGTH.toLong()..limits.maximumContainerBytes) {
            "Container length is outside bounds"
        }
        val header = input.readExactly(HEADER_LENGTH)
        val decoded = decodeHeader(header)
        if (expectedParameters != null) {
            require(decoded.parameters == expectedParameters) {
                "Persisted KDF parameters differ from creation parameters"
            }
        }
        require(decoded.containerLength == actualLength) { "Container length mismatch" }
        require(decoded.ciphertextLength == actualLength - HEADER_LENGTH) {
            "Ciphertext length mismatch"
        }
        val key = ByteArray(KEY_LENGTH)
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        val plaintextBuffer = ByteArray(STREAM_BUFFER_BYTES + GCM_TAG_BYTES)
        try {
            keyDeriver.derive(passphrase, decoded.salt, decoded.parameters, key)
            val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
            cipher.init(
                false,
                AEADParameters(
                    KeyParameter(key),
                    GCM_TAG_BITS,
                    decoded.nonce,
                    header,
                ),
            )
            var remaining = decoded.ciphertextLength
            var plaintextLength = 0L
            while (remaining > 0) {
                val requested = minOf(buffer.size.toLong(), remaining).toInt()
                val count = input.read(buffer, 0, requested)
                require(count >= 0) { "Truncated container" }
                if (count == 0) continue
                remaining -= count
                val produced = cipher.processBytes(buffer, 0, count, plaintextBuffer, 0)
                if (produced > 0) {
                    output.write(plaintextBuffer, 0, produced)
                    plaintextBuffer.fill(0, 0, produced)
                    plaintextLength += produced
                }
            }
            require(input.read() == -1) { "Appended container bytes" }
            val finalLength = try {
                cipher.doFinal(plaintextBuffer, 0)
            } catch (authentication: InvalidCipherTextException) {
                throw BackupAuthenticationException(authentication)
            }
            output.write(plaintextBuffer, 0, finalLength)
            plaintextLength += finalLength
            require(plaintextLength == decoded.ciphertextLength - GCM_TAG_BYTES) {
                "Plaintext length mismatch"
            }
            return plaintextLength
        } finally {
            key.fill(0)
            buffer.fill(0)
            plaintextBuffer.fill(0)
            header.fill(0)
            decoded.salt.fill(0)
            decoded.nonce.fill(0)
        }
    }

    private fun decodeHeader(header: ByteArray): DecodedHeader {
        require(header.size == HEADER_LENGTH) { "Invalid header length" }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size).also(buffer::get)
        require(magic.contentEquals(MAGIC)) { "Invalid backup magic" }
        require(buffer.get().toInt() and 0xff == VERSION) { "Unsupported container version" }
        require(buffer.short.toInt() and 0xffff == HEADER_LENGTH) { "Invalid header length field" }
        require(buffer.get().toInt() and 0xff == KDF_ARGON2ID) { "Unknown KDF identifier" }
        require(buffer.get().toInt() and 0xff == CIPHER_AES_256_GCM) {
            "Unknown cipher identifier"
        }
        val decodedParameters = Argon2idParameters(
            memoryKibibytes = buffer.int,
            iterations = buffer.int,
            parallelism = buffer.short.toInt() and 0xffff,
        )
        policy.requireAllowed(decodedParameters)
        require(buffer.get().toInt() and 0xff == SALT_LENGTH) { "Invalid salt length" }
        require(buffer.get().toInt() and 0xff == NONCE_LENGTH) { "Invalid nonce length" }
        require(buffer.short.toInt() == 0) { "Header reserved bytes must be zero" }
        val ciphertextLength = buffer.long
        val containerLength = buffer.long
        require(ciphertextLength in GCM_TAG_BYTES.toLong()..limits.maximumContainerBytes) {
            "Ciphertext length is outside bounds"
        }
        require(containerLength == HEADER_LENGTH + ciphertextLength) {
            "Inconsistent header lengths"
        }
        val salt = ByteArray(SALT_LENGTH).also(buffer::get)
        val nonce = ByteArray(NONCE_LENGTH).also(buffer::get)
        require(!buffer.hasRemaining()) { "Unexpected header bytes" }
        return DecodedHeader(
            decodedParameters,
            salt,
            nonce,
            ciphertextLength,
            containerLength,
        )
    }

    private class CipherFinalizingOutputStream(
        private val output: OutputStream,
        private val cipher: Cipher,
    ) : OutputStream() {
        private var finished = false

        override fun write(value: Int) {
            write(byteArrayOf(value.toByte()))
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            check(!finished) { "Encryption stream already finalized" }
            cipher.update(buffer, offset, length)?.let(output::write)
        }

        fun finish() {
            check(!finished) { "Encryption stream already finalized" }
            finished = true
            output.write(cipher.doFinal())
        }

        override fun close() {
            finish()
        }
    }

    private data class DecodedHeader(
        val parameters: Argon2idParameters,
        val salt: ByteArray,
        val nonce: ByteArray,
        val ciphertextLength: Long,
        val containerLength: Long,
    )

    companion object {
        const val VERSION = BACKUP_CONTAINER_VERSION
        const val HEADER_LENGTH = 67
        const val OWASP_MINIMUM_MEMORY_KIBIBYTES = 19 * 1024
        const val OWASP_MINIMUM_ITERATIONS = 2
        const val OWASP_MINIMUM_PARALLELISM = 1

        val production: PhBackupContainer
            get() = PhBackupContainer(
                parameters = Argon2idParameters(
                    memoryKibibytes = OWASP_MINIMUM_MEMORY_KIBIBYTES,
                    iterations = OWASP_MINIMUM_ITERATIONS,
                    parallelism = OWASP_MINIMUM_PARALLELISM,
                ),
                policy = PRODUCTION_POLICY,
                keyDeriver = BouncyCastleArgon2id,
                secureRandom = SecureRandom(),
                limits = BackupLimits(),
            )

        val restore: PhBackupContainer
            get() = PhBackupContainer(
                parameters = Argon2idParameters(
                    memoryKibibytes = OWASP_MINIMUM_MEMORY_KIBIBYTES,
                    iterations = OWASP_MINIMUM_ITERATIONS,
                    parallelism = OWASP_MINIMUM_PARALLELISM,
                ),
                policy = RESTORE_POLICY,
                keyDeriver = BouncyCastleArgon2id,
                secureRandom = SecureRandom(),
                limits = BackupLimits(),
            )

        internal val PRODUCTION_POLICY = KdfPolicy(
            minimumMemoryKibibytes = OWASP_MINIMUM_MEMORY_KIBIBYTES,
            minimumIterations = OWASP_MINIMUM_ITERATIONS,
            minimumParallelism = OWASP_MINIMUM_PARALLELISM,
        )
        internal val RESTORE_POLICY = KdfPolicy(
            minimumMemoryKibibytes = 1,
            minimumIterations = 1,
            minimumParallelism = 1,
        )

        private val MAGIC = byteArrayOf('P'.code.toByte(), 'H'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
        private const val KDF_ARGON2ID = 1
        private const val CIPHER_AES_256_GCM = 1
        private const val SALT_LENGTH = 16
        private const val NONCE_LENGTH = 12
        private const val KEY_LENGTH = 32
        private const val GCM_TAG_BYTES = 16
        private const val GCM_TAG_BITS = GCM_TAG_BYTES * 8
        private const val STREAM_BUFFER_BYTES = 8 * 1024
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

        private fun encodeHeader(
            parameters: Argon2idParameters,
            salt: ByteArray,
            nonce: ByteArray,
            ciphertextLength: Long,
            containerLength: Long,
        ): ByteArray = ByteBuffer.allocate(HEADER_LENGTH).order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC)
            .put(VERSION.toByte())
            .putShort(HEADER_LENGTH.toShort())
            .put(KDF_ARGON2ID.toByte())
            .put(CIPHER_AES_256_GCM.toByte())
            .putInt(parameters.memoryKibibytes)
            .putInt(parameters.iterations)
            .putShort(parameters.parallelism.toShort())
            .put(SALT_LENGTH.toByte())
            .put(NONCE_LENGTH.toByte())
            .putShort(0)
            .putLong(ciphertextLength)
            .putLong(containerLength)
            .put(salt)
            .put(nonce)
            .array()
    }
}

class BackupAuthenticationException(cause: Throwable) :
    GeneralSecurityException("Backup authentication failed", cause)

private fun InputStream.readExactly(length: Int): ByteArray {
    val result = ByteArray(length)
    var offset = 0
    while (offset < length) {
        val count = read(result, offset, length - offset)
        require(count >= 0) { "Truncated container" }
        offset += count
    }
    return result
}

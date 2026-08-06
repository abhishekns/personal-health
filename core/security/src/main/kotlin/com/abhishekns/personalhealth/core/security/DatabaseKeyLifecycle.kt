package com.abhishekns.personalhealth.core.security

import java.io.IOException
import java.security.SecureRandom

internal interface WrappedKeyEnvelopeStore {
    fun exists(): Boolean

    @Throws(IOException::class)
    fun read(): ByteArray

    @Throws(IOException::class)
    fun writeAtomically(bytes: ByteArray)
}

internal data class WrappedPayload(
    val nonce: ByteArray,
    val ciphertextAndTag: ByteArray,
)

internal interface WrappingKey {
    val securityLevel: KeySecurityLevel

    @Throws(WrappingKeyException::class)
    fun wrap(plaintext: ByteArray, associatedData: ByteArray): WrappedPayload

    @Throws(WrappingKeyException::class, EnvelopeAuthenticationException::class)
    fun unwrap(
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
    ): ByteArray
}

internal interface WrappingKeyProvider {
    @Throws(WrappingKeyException::class)
    fun load(): WrappingKey?

    @Throws(WrappingKeyException::class)
    fun generate(): WrappingKey
}

internal class WrappingKeyException(
    val reason: KeyUnavailableReason,
    cause: Throwable? = null,
) : Exception(cause)

internal class EnvelopeAuthenticationException(
    cause: Throwable,
) : Exception(cause)

internal class DefaultDatabaseKeyManager(
    private val envelopeStore: WrappedKeyEnvelopeStore,
    private val wrappingKeyProvider: WrappingKeyProvider,
    private val secureRandom: SecureRandom = SecureRandom(),
) : DatabaseKeyManager {
    @Synchronized
    override fun acquire(): DatabaseKeyState {
        val envelopeExists = envelopeStore.exists()
        val wrappingKey = try {
            wrappingKeyProvider.load()
        } catch (error: WrappingKeyException) {
            return DatabaseKeyState.Unavailable(error.reason, error.cause)
        }

        if (envelopeExists && wrappingKey == null) {
            return DatabaseKeyState.Unavailable(KeyUnavailableReason.WRAPPING_KEY_MISSING)
        }
        if (!envelopeExists && wrappingKey != null) {
            return DatabaseKeyState.Unavailable(
                KeyUnavailableReason.WRAPPED_KEY_ENVELOPE_MISSING,
            )
        }

        return if (envelopeExists) {
            openExisting(requireNotNull(wrappingKey))
        } else {
            initialize()
        }
    }

    private fun initialize(): DatabaseKeyState {
        val wrappingKey = try {
            wrappingKeyProvider.generate()
        } catch (error: WrappingKeyException) {
            return DatabaseKeyState.Unavailable(error.reason, error.cause)
        }

        val databaseKey = ByteArray(DATABASE_KEY_SIZE_BYTES)
        secureRandom.nextBytes(databaseKey)
        return try {
            val wrapped = wrappingKey.wrap(
                databaseKey,
                WrappedKeyEnvelopeCodec.associatedData(),
            )
            val envelope = WrappedKeyEnvelope(
                version = WrappedKeyEnvelopeCodec.CURRENT_VERSION,
                nonce = wrapped.nonce,
                ciphertextAndTag = wrapped.ciphertextAndTag,
            )
            envelopeStore.writeAtomically(WrappedKeyEnvelopeCodec.encode(envelope))
            DatabaseKeyState.FirstUse(
                DatabaseKeyMaterial(databaseKey),
                wrappingKey.securityLevel,
            )
        } catch (error: WrappingKeyException) {
            databaseKey.fill(0)
            DatabaseKeyState.Unavailable(error.reason, error.cause)
        } catch (error: IOException) {
            databaseKey.fill(0)
            DatabaseKeyState.Unavailable(
                KeyUnavailableReason.STORAGE_UNAVAILABLE,
                error,
            )
        }
    }

    private fun openExisting(wrappingKey: WrappingKey): DatabaseKeyState {
        val encodedEnvelope = try {
            envelopeStore.read()
        } catch (error: IOException) {
            return DatabaseKeyState.Unavailable(
                KeyUnavailableReason.STORAGE_UNAVAILABLE,
                error,
            )
        }

        val envelope = try {
            WrappedKeyEnvelopeCodec.decode(encodedEnvelope)
        } catch (error: EnvelopeFormatException) {
            return DatabaseKeyState.CorruptEnvelope(error.reason, error)
        }

        val databaseKey = try {
            wrappingKey.unwrap(
                envelope.nonce,
                envelope.ciphertextAndTag,
                WrappedKeyEnvelopeCodec.associatedData(envelope.version),
            )
        } catch (error: EnvelopeAuthenticationException) {
            return DatabaseKeyState.CorruptEnvelope(
                CorruptEnvelopeReason.AUTHENTICATION_FAILED,
                error.cause,
            )
        } catch (error: WrappingKeyException) {
            return DatabaseKeyState.Unavailable(error.reason, error.cause)
        }

        if (databaseKey.size != DATABASE_KEY_SIZE_BYTES) {
            databaseKey.fill(0)
            return DatabaseKeyState.CorruptEnvelope(
                CorruptEnvelopeReason.INVALID_FORMAT,
            )
        }

        return DatabaseKeyState.Available(
            DatabaseKeyMaterial(databaseKey),
            wrappingKey.securityLevel,
        )
    }

    private companion object {
        const val DATABASE_KEY_SIZE_BYTES = 32
    }
}

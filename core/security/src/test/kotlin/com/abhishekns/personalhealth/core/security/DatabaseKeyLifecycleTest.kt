package com.abhishekns.personalhealth.core.security

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DatabaseKeyLifecycleTest {
    @Test
    fun transitionsFromFirstUseToAvailableWithoutReplacingKey() {
        val store = InMemoryEnvelopeStore()
        val provider = TestWrappingKeyProvider()
        val manager = DefaultDatabaseKeyManager(store, provider)

        val first = assertIs<DatabaseKeyState.FirstUse>(manager.acquire())
        first.material.close()
        val available = assertIs<DatabaseKeyState.Available>(manager.acquire())
        available.material.close()

        assertEquals(1, provider.generationCount)
    }

    @Test
    fun missingWrappingKeyIsUnavailableAndNeverRegenerated() {
        val store = InMemoryEnvelopeStore()
        val provider = TestWrappingKeyProvider()
        val manager = DefaultDatabaseKeyManager(store, provider)
        assertIs<DatabaseKeyState.FirstUse>(manager.acquire()).material.close()
        provider.key = null

        val state = assertIs<DatabaseKeyState.Unavailable>(manager.acquire())

        assertEquals(KeyUnavailableReason.WRAPPING_KEY_MISSING, state.reason)
        assertEquals(1, provider.generationCount)
    }

    @Test
    fun missingEnvelopeWithExistingWrappingKeyIsUnavailable() {
        val store = InMemoryEnvelopeStore()
        val provider = TestWrappingKeyProvider().apply { generate() }
        val manager = DefaultDatabaseKeyManager(store, provider)

        val state = assertIs<DatabaseKeyState.Unavailable>(manager.acquire())

        assertEquals(
            KeyUnavailableReason.WRAPPED_KEY_ENVELOPE_MISSING,
            state.reason,
        )
        assertEquals(1, provider.generationCount)
    }

    @Test
    fun tamperedCiphertextIsReportedAsCorruptEnvelope() {
        val store = InMemoryEnvelopeStore()
        val provider = TestWrappingKeyProvider()
        val manager = DefaultDatabaseKeyManager(store, provider)
        assertIs<DatabaseKeyState.FirstUse>(manager.acquire()).material.close()
        store.bytes = requireNotNull(store.bytes).also {
            it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
        }

        val state = assertIs<DatabaseKeyState.CorruptEnvelope>(manager.acquire())

        assertEquals(CorruptEnvelopeReason.AUTHENTICATION_FAILED, state.reason)
    }

    @Test
    fun keyMaterialIsZeroizedAfterUse() {
        val material = DatabaseKeyMaterial(ByteArray(32) { 7 })
        lateinit var observedBytes: ByteArray

        material.withBytes { observedBytes = it }
        material.close()

        assertTrue(observedBytes.all { it == 0.toByte() })
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun wrappingUsesUniqueNinetySixBitNonces() {
        val key = TestWrappingKeyProvider().generate()
        val nonces = buildSet {
            repeat(128) {
                val wrapped = key.wrap(
                    ByteArray(32),
                    WrappedKeyEnvelopeCodec.associatedData(),
                )
                assertEquals(12, wrapped.nonce.size)
                add(Base64.encode(wrapped.nonce))
            }
        }

        assertEquals(128, nonces.size)
    }
}

private class InMemoryEnvelopeStore : WrappedKeyEnvelopeStore {
    var bytes: ByteArray? = null

    override fun exists(): Boolean = bytes != null

    override fun read(): ByteArray = requireNotNull(bytes)

    override fun writeAtomically(bytes: ByteArray) {
        check(this.bytes == null)
        this.bytes = bytes
    }
}

private class TestWrappingKeyProvider : WrappingKeyProvider {
    var key: SecretKey? = null
    var generationCount = 0

    override fun load(): WrappingKey? = key?.let(::SoftwareWrappingKey)

    override fun generate(): WrappingKey {
        check(key == null)
        key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        generationCount += 1
        return SoftwareWrappingKey(requireNotNull(key))
    }
}

private class SoftwareWrappingKey(
    private val key: SecretKey,
) : WrappingKey {
    override val securityLevel = KeySecurityLevel.SOFTWARE
    private val secureRandom = SecureRandom()

    override fun wrap(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): WrappedPayload {
        val nonce = ByteArray(12).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        cipher.updateAAD(associatedData)
        return WrappedPayload(nonce, cipher.doFinal(plaintext))
    }

    override fun unwrap(
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        cipher.updateAAD(associatedData)
        return try {
            cipher.doFinal(ciphertextAndTag)
        } catch (error: AEADBadTagException) {
            throw EnvelopeAuthenticationException(error)
        }
    }
}

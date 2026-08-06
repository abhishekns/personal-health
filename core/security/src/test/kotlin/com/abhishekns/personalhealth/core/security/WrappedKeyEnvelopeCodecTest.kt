package com.abhishekns.personalhealth.core.security

import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WrappedKeyEnvelopeCodecTest {
    @Test
    fun roundTripsCurrentEnvelope() {
        val envelope = WrappedKeyEnvelope(
            version = 1,
            nonce = ByteArray(12) { it.toByte() },
            ciphertextAndTag = ByteArray(48) { (it + 12).toByte() },
        )

        val decoded = WrappedKeyEnvelopeCodec.decode(
            WrappedKeyEnvelopeCodec.encode(envelope),
        )

        assertEquals(envelope.version, decoded.version)
        assertContentEquals(envelope.nonce, decoded.nonce)
        assertContentEquals(envelope.ciphertextAndTag, decoded.ciphertextAndTag)
    }

    @Test
    fun rejectsUnsupportedVersion() {
        val encoded = WrappedKeyEnvelopeCodec.encode(
            WrappedKeyEnvelope(1, ByteArray(12), ByteArray(48)),
        )
        encoded[8] = 2

        val error = assertFailsWith<EnvelopeFormatException> {
            WrappedKeyEnvelopeCodec.decode(encoded)
        }

        assertEquals(CorruptEnvelopeReason.UNSUPPORTED_VERSION, error.reason)
    }

    @Test
    fun rejectsMalformedLengths() {
        val encoded = WrappedKeyEnvelopeCodec.encode(
            WrappedKeyEnvelope(1, ByteArray(12), ByteArray(48)),
        )
        encoded[9] = 11

        val error = assertFailsWith<EnvelopeFormatException> {
            WrappedKeyEnvelopeCodec.decode(encoded)
        }

        assertEquals(CorruptEnvelopeReason.INVALID_FORMAT, error.reason)
    }
}

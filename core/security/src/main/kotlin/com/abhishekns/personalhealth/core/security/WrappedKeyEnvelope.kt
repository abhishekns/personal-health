package com.abhishekns.personalhealth.core.security

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

internal data class WrappedKeyEnvelope(
    val version: Int,
    val nonce: ByteArray,
    val ciphertextAndTag: ByteArray,
)

internal class EnvelopeFormatException(
    val reason: CorruptEnvelopeReason,
    message: String,
) : IllegalArgumentException(message)

internal object WrappedKeyEnvelopeCodec {
    const val CURRENT_VERSION = 1
    const val NONCE_SIZE_BYTES = 12
    const val CIPHERTEXT_AND_TAG_SIZE_BYTES = 48

    private val magic = byteArrayOf(
        'P'.code.toByte(),
        'H'.code.toByte(),
        'D'.code.toByte(),
        'B'.code.toByte(),
        'K'.code.toByte(),
        'E'.code.toByte(),
        'Y'.code.toByte(),
        0,
    )
    private const val HEADER_SIZE_BYTES = 12
    const val ENVELOPE_SIZE_BYTES =
        HEADER_SIZE_BYTES + NONCE_SIZE_BYTES + CIPHERTEXT_AND_TAG_SIZE_BYTES

    fun associatedData(version: Int = CURRENT_VERSION): ByteArray =
        "com.abhishekns.personalhealth/database-key-envelope/v$version"
            .toByteArray(StandardCharsets.US_ASCII)

    fun encode(envelope: WrappedKeyEnvelope): ByteArray {
        require(envelope.version == CURRENT_VERSION)
        require(envelope.nonce.size == NONCE_SIZE_BYTES)
        require(envelope.ciphertextAndTag.size == CIPHERTEXT_AND_TAG_SIZE_BYTES)

        return ByteBuffer.allocate(ENVELOPE_SIZE_BYTES)
            .put(magic)
            .put(envelope.version.toByte())
            .put(NONCE_SIZE_BYTES.toByte())
            .putShort(CIPHERTEXT_AND_TAG_SIZE_BYTES.toShort())
            .put(envelope.nonce)
            .put(envelope.ciphertextAndTag)
            .array()
    }

    fun decode(bytes: ByteArray): WrappedKeyEnvelope {
        if (bytes.size != ENVELOPE_SIZE_BYTES) {
            throw EnvelopeFormatException(
                CorruptEnvelopeReason.INVALID_FORMAT,
                "Unexpected wrapped-key envelope size",
            )
        }

        val buffer = ByteBuffer.wrap(bytes)
        for (expected in magic) {
            if (buffer.get() != expected) {
                throw EnvelopeFormatException(
                    CorruptEnvelopeReason.INVALID_FORMAT,
                    "Invalid wrapped-key envelope magic",
                )
            }
        }

        val version = buffer.get().toInt() and 0xff
        if (version != CURRENT_VERSION) {
            throw EnvelopeFormatException(
                CorruptEnvelopeReason.UNSUPPORTED_VERSION,
                "Unsupported wrapped-key envelope version",
            )
        }

        val nonceSize = buffer.get().toInt() and 0xff
        val ciphertextSize = buffer.short.toInt() and 0xffff
        if (
            nonceSize != NONCE_SIZE_BYTES ||
            ciphertextSize != CIPHERTEXT_AND_TAG_SIZE_BYTES
        ) {
            throw EnvelopeFormatException(
                CorruptEnvelopeReason.INVALID_FORMAT,
                "Invalid wrapped-key envelope field lengths",
            )
        }

        val nonce = ByteArray(nonceSize)
        val ciphertext = ByteArray(ciphertextSize)
        buffer.get(nonce)
        buffer.get(ciphertext)
        return WrappedKeyEnvelope(version, nonce, ciphertext)
    }
}

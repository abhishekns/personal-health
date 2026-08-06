package com.abhishekns.personalhealth.core.security

import java.io.Closeable

interface DatabaseKeyManager {
    fun acquire(): DatabaseKeyState
}

sealed interface DatabaseKeyState {
    data class FirstUse(
        val material: DatabaseKeyMaterial,
        val securityLevel: KeySecurityLevel,
    ) : DatabaseKeyState

    data class Available(
        val material: DatabaseKeyMaterial,
        val securityLevel: KeySecurityLevel,
    ) : DatabaseKeyState

    data class Unavailable(
        val reason: KeyUnavailableReason,
        val cause: Throwable? = null,
    ) : DatabaseKeyState

    data class CorruptEnvelope(
        val reason: CorruptEnvelopeReason,
        val cause: Throwable? = null,
    ) : DatabaseKeyState
}

enum class KeySecurityLevel {
    STRONGBOX,
    TRUSTED_ENVIRONMENT,
    HARDWARE_BACKED,
    SOFTWARE,
    UNKNOWN,
}

enum class KeyUnavailableReason {
    WRAPPING_KEY_MISSING,
    WRAPPED_KEY_ENVELOPE_MISSING,
    WRAPPING_KEY_INVALIDATED,
    KEYSTORE_UNAVAILABLE,
    STORAGE_UNAVAILABLE,
}

enum class CorruptEnvelopeReason {
    INVALID_FORMAT,
    UNSUPPORTED_VERSION,
    AUTHENTICATION_FAILED,
}

class DatabaseKeyMaterial internal constructor(
    private val bytes: ByteArray,
) : Closeable {
    private var closed = false

    @Synchronized
    fun <T> withBytes(block: (ByteArray) -> T): T {
        check(!closed) { "Database key material is already closed" }
        return block(bytes)
    }

    @Synchronized
    override fun close() {
        if (!closed) {
            bytes.fill(0)
            closed = true
        }
    }

    override fun toString(): String = "DatabaseKeyMaterial([REDACTED])"
}

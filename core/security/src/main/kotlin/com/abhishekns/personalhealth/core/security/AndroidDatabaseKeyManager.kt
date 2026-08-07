package com.abhishekns.personalhealth.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.IOException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.NoSuchProviderException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateException
import java.security.spec.InvalidKeySpecException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.NoSuchPaddingException
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

private const val DATABASE_WRAPPING_KEY_ALIAS =
    "personal-health.database-key-wrapping.v1"

class AndroidDatabaseKeyManager(
    context: Context,
) : DatabaseKeyManager {
    private val envelopeStore = NoBackupEnvelopeStore(context.applicationContext)
    private val delegate = DefaultDatabaseKeyManager(
        envelopeStore = envelopeStore,
        wrappingKeyProvider = AndroidKeystoreWrappingKeyProvider(
            context.applicationContext,
        ),
    )

    override fun acquire(): DatabaseKeyState = delegate.acquire()

    fun removeWrappedKeyEnvelopeArtifacts(): Boolean = envelopeStore.removeArtifacts()

    fun hasWrappedKeyEnvelopeArtifacts(): Boolean = envelopeStore.hasArtifacts()

    fun removeWrappingKey(): Boolean {
        val keyStore = androidKeyStore()
        if (keyStore.containsAlias(DATABASE_WRAPPING_KEY_ALIAS)) {
            keyStore.deleteEntry(DATABASE_WRAPPING_KEY_ALIAS)
        }
        return !keyStore.containsAlias(DATABASE_WRAPPING_KEY_ALIAS)
    }

    fun hasWrappingKey(): Boolean =
        androidKeyStore().containsAlias(DATABASE_WRAPPING_KEY_ALIAS)

    private fun androidKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply {
        load(null)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

private class AndroidKeystoreWrappingKeyProvider(
    private val context: Context,
) : WrappingKeyProvider {
    override fun load(): WrappingKey? {
        val keyStore = openKeyStore()
        val key = try {
            keyStore.getKey(DATABASE_WRAPPING_KEY_ALIAS, null)
        } catch (error: UnrecoverableKeyException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: KeyStoreException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: NoSuchAlgorithmException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } ?: return null

        if (key !is SecretKey) {
            throw WrappingKeyException(KeyUnavailableReason.KEYSTORE_UNAVAILABLE)
        }
        return AndroidWrappingKey(key, securityLevel(key))
    }

    override fun generate(): WrappingKey {
        val useStrongBox = context.packageManager.hasSystemFeature(
            PackageManager.FEATURE_STRONGBOX_KEYSTORE,
        )
        val key = if (useStrongBox) {
            try {
                generateKey(strongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                generateKey(strongBox = false)
            }
        } else {
            generateKey(strongBox = false)
        }
        return AndroidWrappingKey(key, securityLevel(key))
    }

    private fun openKeyStore(): KeyStore {
        val keyStore = try {
            KeyStore.getInstance(ANDROID_KEYSTORE)
        } catch (error: KeyStoreException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }
        try {
            keyStore.load(null)
        } catch (error: IOException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: NoSuchAlgorithmException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: CertificateException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }
        return keyStore
    }

    @Throws(StrongBoxUnavailableException::class)
    private fun generateKey(strongBox: Boolean): SecretKey {
        val generator = try {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        } catch (error: NoSuchAlgorithmException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: NoSuchProviderException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }

        val builder = KeyGenParameterSpec.Builder(
            DATABASE_WRAPPING_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(KEY_SIZE_BITS)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
        if (strongBox) {
            builder.setIsStrongBoxBacked(true)
        }

        try {
            generator.init(builder.build())
        } catch (error: InvalidAlgorithmParameterException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }
        return try {
            generator.generateKey()
        } catch (error: StrongBoxUnavailableException) {
            throw error
        } catch (error: ProviderException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }
    }

    private fun securityLevel(key: SecretKey): KeySecurityLevel {
        val factory = try {
            SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
        } catch (_: NoSuchAlgorithmException) {
            return KeySecurityLevel.UNKNOWN
        } catch (_: NoSuchProviderException) {
            return KeySecurityLevel.UNKNOWN
        }
        val info = try {
            factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
        } catch (_: InvalidKeySpecException) {
            return KeySecurityLevel.UNKNOWN
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeySecurityLevel.STRONGBOX
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ->
                    KeySecurityLevel.TRUSTED_ENVIRONMENT
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeySecurityLevel.SOFTWARE
                else -> KeySecurityLevel.UNKNOWN
            }
        } else if (info.isInsideSecureHardware) {
            KeySecurityLevel.HARDWARE_BACKED
        } else {
            KeySecurityLevel.SOFTWARE
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_SIZE_BITS = 256
    }

}

private class AndroidWrappingKey(
    private val key: SecretKey,
    override val securityLevel: KeySecurityLevel,
) : WrappingKey {
    override fun wrap(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): WrappedPayload {
        val cipher = cipher()
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw WrappingKeyException(
                KeyUnavailableReason.WRAPPING_KEY_INVALIDATED,
                error,
            )
        } catch (error: InvalidKeyException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }

        val nonce = cipher.iv
        if (nonce.size != WrappedKeyEnvelopeCodec.NONCE_SIZE_BYTES) {
            throw WrappingKeyException(KeyUnavailableReason.KEYSTORE_UNAVAILABLE)
        }
        cipher.updateAAD(associatedData)
        val ciphertext = try {
            cipher.doFinal(plaintext)
        } catch (error: IllegalBlockSizeException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: BadPaddingException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }
        return WrappedPayload(nonce, ciphertext)
    }

    override fun unwrap(
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        val cipher = cipher()
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_SIZE_BITS, nonce))
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw WrappingKeyException(
                KeyUnavailableReason.WRAPPING_KEY_INVALIDATED,
                error,
            )
        } catch (error: InvalidKeyException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        } catch (error: InvalidAlgorithmParameterException) {
            throw WrappingKeyException(
                KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
                error,
            )
        }
        cipher.updateAAD(associatedData)
        return try {
            cipher.doFinal(ciphertextAndTag)
        } catch (error: AEADBadTagException) {
            throw EnvelopeAuthenticationException(error)
        } catch (error: BadPaddingException) {
            throw EnvelopeAuthenticationException(error)
        } catch (error: IllegalBlockSizeException) {
            throw EnvelopeAuthenticationException(error)
        }
    }

    private fun cipher(): Cipher = try {
        Cipher.getInstance(TRANSFORMATION)
    } catch (error: NoSuchAlgorithmException) {
        throw WrappingKeyException(
            KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
            error,
        )
    } catch (error: NoSuchPaddingException) {
        throw WrappingKeyException(
            KeyUnavailableReason.KEYSTORE_UNAVAILABLE,
            error,
        )
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_SIZE_BITS = 128
    }
}

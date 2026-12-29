package com.pauselet.pauselet

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.pauselet.core.SecretStoreException
import com.pauselet.core.SecretStoring
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets encrypted with a key that never leaves the phone's own keystore. The
 * file they sit in is not part of any backup, and would be unreadable on
 * another phone anyway.
 */
class KeystoreSecretStore(context: Context) : SecretStoring {
    private val preferences = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    override fun exists(account: String): Boolean = preferences.contains(account)

    override fun read(account: String): String? {
        val stored = preferences.getString(account, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES),
            )
            cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES).toString(Charsets.UTF_8)
        } catch (error: Exception) {
            throw SecretStoreException(
                "The stored key could not be read. Remove it in Settings and add it again.", error,
            )
        }
    }

    override fun write(value: String?, account: String) {
        if (value.isNullOrEmpty()) {
            preferences.edit { remove(account) }
            return
        }
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val bytes = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            preferences.edit {
                putString(account, Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
        } catch (error: Exception) {
            throw SecretStoreException("The key could not be stored on this phone.", error)
        }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "pauselet.secrets"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.dhivalabs.aquascan.core.vault.KeyWrapper
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small secrets with an AES-256-GCM key named [alias] that is made
 * in the Android Keystore and never leaves it, so a copy of the app's files
 * is useless on any other device.
 */
class KeystoreBox(private val alias: String) : KeyWrapper {
    private fun existing(): SecretKey? =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as? SecretKey

    private fun create(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        // Not tied to the lock screen: changing or removing the PIN would
        // destroy such a key, and every document with it.
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun wrap(secret: ByteArray): ByteArray {
        val c = Cipher.getInstance(CIPHER)
        c.init(Cipher.ENCRYPT_MODE, existing() ?: create())
        check(c.iv.size == IV)
        return c.iv + c.doFinal(secret)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        val c = Cipher.getInstance(CIPHER)
        c.init(Cipher.DECRYPT_MODE, existing() ?: throw KeyStoreException("the key is gone"), GCMParameterSpec(128, wrapped, 0, IV))
        return c.doFinal(wrapped, IV, wrapped.size - IV)
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

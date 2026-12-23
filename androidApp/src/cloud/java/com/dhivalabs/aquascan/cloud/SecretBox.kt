// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import com.dhivalabs.aquascan.data.KeystoreBox
import java.security.KeyStoreException
import java.util.Base64
import javax.crypto.AEADBadTagException

/** Encrypts the Google sign-in, as text that fits in the app's preferences. */
internal object SecretBox : TextSealer {
    private const val TRIES = 4
    private const val BUSY = "This phone's secure storage does not respond"
    private val box = KeystoreBox("aquascan-cloud-")

    override fun seal(key: String, plain: String): String {
        repeat(TRIES) { attempt ->
            try {
                return wrap(key, plain)
            } catch (_: Exception) {
                if (attempt < TRIES - 1) Thread.sleep(50L shl attempt)
            }
        }
        // Some phones keep a key that never works again. Only the value that is
        // being replaced depends on this one.
        try {
            box.delete(key)
            return wrap(key, plain)
        } catch (_: Exception) {
            throw TransientException(BUSY)
        }
    }

    private fun wrap(key: String, plain: String) = Base64.getEncoder().encodeToString(box.wrap(key, plain.toByteArray()))

    override fun open(key: String, sealed: String): String? {
        val data = try {
            Base64.getDecoder().decode(sealed)
        } catch (_: IllegalArgumentException) {
            return null
        }
        var gone = false
        repeat(TRIES) { attempt ->
            try {
                return String(box.unwrap(key, data))
            } catch (_: AEADBadTagException) {
                return null  // sealed with another key
            } catch (e: Exception) {
                gone = e is KeyStoreException
            }
            if (attempt < TRIES - 1) Thread.sleep(50L shl attempt)
        }
        if (gone) return null
        throw TransientException(BUSY)
    }
}

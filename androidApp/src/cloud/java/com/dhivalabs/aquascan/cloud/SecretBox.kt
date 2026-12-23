// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.util.Base64
import com.dhivalabs.aquascan.data.KeystoreBox

/** Encrypts the Google sign-in, as text that fits in the app's preferences. */
internal object SecretBox {
    private val box = KeystoreBox("aquascan-cloud-")

    fun seal(plain: String): String = Base64.encodeToString(box.wrap("token", plain.toByteArray()), Base64.NO_WRAP)

    /** null when the data can't be opened (e.g. the key was reset). */
    fun open(sealed: String): String? = runCatching { String(box.unwrap("token", Base64.decode(sealed, Base64.NO_WRAP))) }.getOrNull()
}

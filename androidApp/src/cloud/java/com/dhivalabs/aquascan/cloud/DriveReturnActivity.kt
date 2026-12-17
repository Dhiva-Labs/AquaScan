// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.app.Activity
import android.os.Bundle

/**
 * Target of the "Return to AquaScan" link on the sign-in page. It opens in
 * AquaScan's own task, which brings the app back to the front, and closes.
 */
class DriveReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}

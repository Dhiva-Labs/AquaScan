// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.dhivalabs.aquascan.MainActivity

/**
 * Target of the "Return to AquaScan" link on the sign-in page. It brings the
 * app back to the front, just as its icon does, and closes. Any app or web page
 * can open it, so it takes nothing from the link.
 */
class DriveReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}

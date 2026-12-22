// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.app.Application
import android.content.Context
import android.system.Os

class AquaScanApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Runs before anything else in the app, content providers included.
        // ONNX Runtime reads this once, before it starts, and then creates no
        // uploader, no events and no device identifier. The manifest also
        // removes its telemetry component; either one is enough.
        Os.setenv("ORT_DISABLE_TELEMETRY", "1", true)
    }
}

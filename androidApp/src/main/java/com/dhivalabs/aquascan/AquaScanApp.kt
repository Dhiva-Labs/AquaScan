// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.app.Application
import android.content.Context
import android.system.Os
import com.dhivalabs.aquascan.data.Storage
import kotlin.concurrent.thread

class AquaScanApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Runs before anything else in the app, content providers included.
        // ONNX Runtime reads this once, before it starts, and then creates no
        // uploader, no events and no device identifier. The manifest also
        // removes its telemetry component; either one is enough.
        Os.setenv("ORT_DISABLE_TELEMETRY", "1", true)
        storage = Storage(this)
    }

    override fun onCreate() {
        super.onCreate()
        // Getting the key can take the secure storage a moment: have it ready before the first photo.
        thread(name = "protect documents", priority = Thread.MIN_PRIORITY) { storage.protectDocuments() }
    }

    companion object {
        /** The app's private files. There is one, whoever asks first: a screen, an upload or another app opening a shared PDF. */
        lateinit var storage: Storage
            private set
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.dhivalabs.aquascan.AquaScanApp
import com.dhivalabs.aquascan.BuildConfig
import java.io.File

private var instance: DriveSync? = null

/** One upload service per process, shared by every screen. */
fun createCloudSync(app: Application): CloudSync? = synchronized(DriveSync::class.java) {
    instance ?: run {
        val prefs = app.getSharedPreferences("cloud_drive", Context.MODE_PRIVATE)
        val auth = DriveAuth(prefs, OAuthClient(BuildConfig.GOOGLE_CLIENT_ID, BuildConfig.GOOGLE_CLIENT_SECRET))
        val storage = AquaScanApp.storage
        val sync = DriveSync(prefs, storage.documents, File(app.filesDir, "cloud/drive-uploads.json"), storage.vault, auth, DriveApi(auth))
        app.registerActivityLifecycleCallbacks(WhenInFront(sync::resumed))
        sync.also { instance = it }
    }
}

private class WhenInFront(private val action: () -> Unit) : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) = action()
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

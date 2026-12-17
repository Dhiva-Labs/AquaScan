// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.app.Application

private var instance: DriveSync? = null

/** One upload service per process, shared by every screen. */
fun createCloudSync(app: Application): CloudSync? = synchronized(DriveSync::class.java) {
    instance ?: DriveSync(app).also { instance = it }
}

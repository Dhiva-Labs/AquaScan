// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.app.Application

/** The offline build has no cloud upload and no network access at all. */
@Suppress("UNUSED_PARAMETER")
fun createCloudSync(app: Application): CloudSync? = null

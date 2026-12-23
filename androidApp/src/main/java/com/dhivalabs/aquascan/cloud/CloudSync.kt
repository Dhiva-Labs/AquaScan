// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** Where a document is in its trip to the user's own cloud. */
enum class UploadState { Queued, Uploading, Uploaded, Failed }

/** One row of a document's menu. */
class CloudMenuItem(val label: String, @DrawableRes val icon: Int, val action: () -> Unit)

/**
 * Optional upload of finished PDFs to the user's own cloud.
 *
 * Only the "cloud" build has an implementation (see src/cloud). The "offline"
 * build has none and no INTERNET permission, so nothing can leave the device.
 * Uploads never delete anything in the cloud.
 */
interface CloudSync {
    /** Upload state by document file name. */
    val states: StateFlow<Map<String, UploadState>>

    /** A new PDF was saved: uploads it when auto-upload is on. */
    fun documentSaved(file: File)

    /** Uploads (or re-checks) one document now. */
    fun upload(file: File)

    /** The document stays on the phone after all, unless its upload is complete. */
    fun cancel(file: File)

    /** The local copy was deleted. Its cloud copy stays where it is. */
    fun forget(file: File)

    /** The document has a new name on this phone. A copy that was uploaded keeps the old one. */
    fun renamed(from: File, to: File)

    /** Top bar entry that opens the cloud settings. */
    @Composable
    fun TopBarAction()

    /** A short status for a document row ("Uploaded to Drive"), or null. */
    @Composable
    fun statusText(file: File): String?

    /** What a document's menu offers: [upload], [cancel] or both. */
    @Composable
    fun menu(file: File): List<CloudMenuItem>
}

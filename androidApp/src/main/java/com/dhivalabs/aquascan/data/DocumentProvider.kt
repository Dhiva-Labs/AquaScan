// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.dhivalabs.aquascan.AquaScanApp
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Hands a saved PDF to the app the user picked in Share or Open. It is not
 * exported: another app can only read the one document it was given, only
 * while it holds that grant, and can never change it. Photos of scans in
 * progress have no address here at all.
 */
class DocumentProvider : ContentProvider() {
    override fun onCreate() = true

    private fun find(uri: Uri): File? {
        val path = uri.pathSegments
        // Looked up in the list of documents, so no path can lead anywhere else.
        return if (path.size == 2 && path[0] == FOLDER) AquaScanApp.storage.document(path[1]) else null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val f = find(uri) ?: throw FileNotFoundException("No such document")
        try {
            return AquaScanApp.storage.openPlain(f)
        } catch (e: IOException) {
            throw FileNotFoundException("Cannot open the document").apply { initCause(e) }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = (projection ?: DEFAULT).filter { it in DEFAULT }.toTypedArray()
        val cursor = MatrixCursor(columns, 1)
        val f = find(uri) ?: return cursor
        cursor.addRow(
            columns.map {
                if (it == OpenableColumns.DISPLAY_NAME) f.name
                else runCatching { AquaScanApp.storage.vault.open(f).use { s -> s.size } }.getOrNull()
            },
        )
        return cursor
    }

    override fun getType(uri: Uri) = "application/pdf"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        private const val FOLDER = "documents"
        private val DEFAULT = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)

        fun uri(context: Context, document: File): Uri =
            Uri.Builder().scheme("content").authority("${context.packageName}.files")
                .appendPath(FOLDER).appendPath(document.name).build()
    }
}

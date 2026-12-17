// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import java.io.File
import java.util.UUID

/**
 * App-private folders. Originals are the photos of the scan in progress;
 * documents are finished PDFs. Nothing is written to shared storage unless
 * the user picks "Save to device".
 */
class Storage(root: File) {
    val originals = File(root, "originals").apply { mkdirs() }
    val documents = File(root, "documents").apply { mkdirs() }

    fun newOriginal(): File = File(originals, "${UUID.randomUUID()}.jpg")

    fun original(key: String): File = File(originals, key)

    fun deleteOriginals(keys: Collection<String>) {
        keys.forEach { File(originals, it).delete() }
    }

    fun listDocuments(): List<File> =
        documents.listFiles { f -> f.isFile && f.name.endsWith(".pdf") }.orEmpty().sortedByDescending { it.lastModified() }

    /** A file name for a new PDF, made safe and unique. */
    fun newDocument(title: String): File {
        val base = safeName(title)
        var f = File(documents, "$base.pdf")
        var i = 2
        while (f.exists()) f = File(documents, "$base ($i).pdf").also { i++ }
        return f
    }

    companion object {
        /** The file name (without .pdf) a title becomes. */
        fun safeName(title: String): String =
            title.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "Scan" }.take(80)
    }
}

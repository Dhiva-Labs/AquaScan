// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels

/** The few Drive v3 calls AquaScan needs. All blocking; call off the main thread. */
internal class DriveApi(private val auth: DriveAuth) {
    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        const val FOLDER_NAME = "AquaScan"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"

        /** Chunk size: a multiple of 256 KiB, as Drive requires. */
        const val CHUNK = 8L * 1024 * 1024
    }

    /** Drive's answer about an uploaded file. */
    data class Uploaded(val id: String, val md5: String, val size: Long)

    sealed interface Progress {
        /** The session has [received] bytes; send the rest. */
        data class Partial(val received: Long) : Progress
        data class Done(val file: Uploaded) : Progress

        /** The session expired; start a new one. */
        data object Expired : Progress
    }

    /** Calls Drive with a fresh token; refreshes once on 401 and maps errors. */
    private suspend fun call(block: (token: String) -> HttpResult): HttpResult {
        var r = block(auth.token())
        if (r.code == 401) r = block(auth.token(forceRefresh = true))
        if (r.code == 401) throw SignInNeededException("Google Drive refused the sign-in. Connect again.")
        if (r.code == 429 || r.code >= 500) throw TransientException("Google Drive is busy (${r.code})")
        if (r.code == 403 && (r.body.contains("rateLimitExceeded") || r.body.contains("userRateLimitExceeded"))) {
            throw TransientException("Google Drive rate limit")
        }
        return r
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    /** The id of My Drive/AquaScan, created on first use. */
    suspend fun folder(cachedId: String?): String {
        if (cachedId != null) {
            val r = call { Http.request("GET", "$API/files/$cachedId?fields=id,trashed", bearer(it)) }
            if (r.code == 200 && !JSONObject(r.body).optBoolean("trashed")) return cachedId
        }
        val q = "name = '$FOLDER_NAME' and mimeType = '$FOLDER_MIME' and 'root' in parents and trashed = false"
        val found = call {
            Http.request("GET", "$API/files?spaces=drive&fields=files(id)&q=${Http.enc(q)}", bearer(it))
        }
        if (found.code != 200) throw IOException("Cannot list Google Drive (${found.code})")
        JSONObject(found.body).optJSONArray("files")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotEmpty() }
            ?.let { return it }
        val meta = JSONObject().put("name", FOLDER_NAME).put("mimeType", FOLDER_MIME).put("parents", org.json.JSONArray().put("root"))
        val made = call {
            Http.request(
                "POST", "$API/files?fields=id",
                bearer(it) + ("Content-Type" to "application/json; charset=UTF-8"),
                meta.toString().toByteArray(),
            )
        }
        if (made.code !in 200..299) throw IOException("Cannot create the AquaScan folder (${made.code})")
        return JSONObject(made.body).getString("id")
    }

    /** Opens a resumable upload session for a new file; returns the session URL. */
    suspend fun startUpload(name: String, folderId: String, size: Long, mime: String = "application/pdf"): String {
        val meta = JSONObject().put("name", name).put("parents", org.json.JSONArray().put(folderId))
        val r = call {
            Http.request(
                "POST", "$UPLOAD/files?uploadType=resumable&fields=id,md5Checksum,size",
                bearer(it) + mapOf(
                    "Content-Type" to "application/json; charset=UTF-8",
                    "X-Upload-Content-Type" to mime,
                    "X-Upload-Content-Length" to size.toString(),
                ),
                meta.toString().toByteArray(),
            )
        }
        if (r.code == 404) throw FolderGoneException()
        if (r.code !in 200..299) throw IOException("Google Drive refused the upload (${r.code})")
        return r.header("Location") ?: throw TransientException("Google Drive did not return an upload session")
    }

    /** Asks a session how much it already has. */
    suspend fun query(session: String, total: Long): Progress =
        progress(call { Http.request("PUT", session, bearer(it) + ("Content-Range" to "bytes */$total")) })

    /** Sends one chunk starting at [from]. */
    suspend fun sendChunk(session: String, file: File, from: Long, total: Long): Progress {
        val len = minOf(CHUNK, total - from)
        val r = call { token ->
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(from)
                Http.request(
                    "PUT", session,
                    bearer(token) + ("Content-Range" to "bytes $from-${from + len - 1}/$total"),
                    bodyStream = Channels.newInputStream(raf.channel) to len,
                )
            }
        }
        return progress(r)
    }

    private fun progress(r: HttpResult): Progress = when (r.code) {
        200, 201 -> {
            val j = JSONObject(r.body)
            Progress.Done(Uploaded(j.getString("id"), j.optString("md5Checksum"), j.optString("size").toLongOrNull() ?: -1))
        }
        308 -> {
            // "Range: bytes=0-N" (absent = nothing received yet).
            val last = r.header("Range")?.substringAfter('-')?.toLongOrNull()
            Progress.Partial(if (last == null) 0 else last + 1)
        }
        404, 410 -> Progress.Expired
        else -> throw IOException("Google Drive upload failed (${r.code})")
    }

    /** Whether a file we uploaded is still there, not trashed, with this checksum. */
    suspend fun stillThere(id: String, md5: String): Boolean {
        val r = call { Http.request("GET", "$API/files/$id?fields=id,md5Checksum,trashed", bearer(it)) }
        if (r.code == 404) return false
        if (r.code != 200) throw IOException("Cannot check Google Drive (${r.code})")
        val j = JSONObject(r.body)
        return !j.optBoolean("trashed") && j.optString("md5Checksum").equals(md5, ignoreCase = true)
    }
}

/** The AquaScan folder was deleted in Drive while we cached its id. */
internal class FolderGoneException : IOException("The AquaScan folder is gone")

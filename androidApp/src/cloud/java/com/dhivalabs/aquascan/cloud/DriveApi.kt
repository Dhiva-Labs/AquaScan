// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import com.dhivalabs.aquascan.core.vault.DocumentSource
import com.dhivalabs.aquascan.core.vault.SourceInputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URL

/** The few Drive v3 calls AquaScan needs. They block the thread: call off the main thread. */
internal class DriveApi(private val auth: DriveAuth, private val google: Google = Google()) {
    companion object {
        const val FOLDER_NAME = "AquaScan"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private val JSON = mapOf("Content-Type" to "application/json; charset=UTF-8")

        /** Chunk size: a multiple of 256 KiB, as Drive requires. */
        const val CHUNK = 8L * 1024 * 1024
    }

    /** Drive's answer about an uploaded file. */
    data class Uploaded(val id: String, val md5: String)

    sealed interface Progress {
        /** The session has [received] bytes; send the rest. */
        data class Partial(val received: Long) : Progress
        data class Done(val file: Uploaded) : Progress

        /** The session is no longer usable; start a new one. */
        data object Expired : Progress
    }

    /**
     * Calls Drive with a fresh token; refreshes once on 401 and maps errors.
     * An upload that was stopped sends nothing more, not even with the token
     * of the next sign-in: [Http.request] looks at its job after the token is there.
     * [atSession]: a session address can also refuse a good sign-in, when it was
     * opened with one that has ended. That says nothing about the sign-in.
     */
    private suspend fun call(atSession: Boolean = false, block: suspend (token: String) -> HttpResult): HttpResult {
        var token = auth.token()
        var r = block(token)
        if (r.code == 401) {
            token = auth.token(rejected = token)
            r = block(token)
        }
        if (r.code == 401 && !atSession) {
            auth.refused(token)
            throw SignInNeededException("Google Drive refused the sign-in. Connect again.")
        }
        if (r.code == 429 || r.code >= 500) throw TransientException("Google Drive is busy (${r.code})")
        if (r.code == 403) {
            if (r.body.contains("LimitExceeded")) throw TransientException("Google Drive is busy")
            if (r.body.contains("storageQuotaExceeded")) throw DriveException("Your Google Drive is full")
        }
        return r
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun json(r: HttpResult): JSONObject = try {
        JSONObject(r.body)
    } catch (_: JSONException) {
        throw TransientException("Google Drive's answer was not complete")
    }

    /** An id that stays the same for one Google account; it says nothing else about it. */
    suspend fun account(tokens: Tokens): String = account(Http.request("GET", aboutMe, bearer(tokens.access)))

    /** The same for the sign-in that is in use. */
    suspend fun account(): String = account(call { Http.request("GET", aboutMe, bearer(it)) })

    private val aboutMe = "${google.drive}/about?fields=user(permissionId)"

    private fun account(r: HttpResult): String {
        if (r.code != 200) throw DriveException("Cannot open Google Drive (${r.code})")
        return json(r).optJSONObject("user")?.optString("permissionId").orEmpty()
    }

    /** The id of My Drive/AquaScan, created on first use. */
    suspend fun folder(cachedId: String?): String {
        if (cachedId != null) {
            val r = call { Http.request("GET", "${google.drive}/files/${Http.enc(cachedId)}?fields=id,trashed", bearer(it)) }
            if (r.code == 200 && !json(r).optBoolean("trashed")) return cachedId
        }
        val q = "name = '$FOLDER_NAME' and mimeType = '$FOLDER_MIME' and 'root' in parents and trashed = false"
        val found = call {
            Http.request("GET", "${google.drive}/files?spaces=drive&fields=files(id)&q=${Http.enc(q)}", bearer(it))
        }
        if (found.code != 200) throw DriveException("Cannot open Google Drive (${found.code})")
        json(found).optJSONArray("files")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotEmpty() }?.let { return it }
        val meta = JSONObject().put("name", FOLDER_NAME).put("mimeType", FOLDER_MIME).put("parents", JSONArray().put("root"))
        val made = call { Http.request("POST", "${google.drive}/files?fields=id", bearer(it) + JSON, meta.toString().toByteArray()) }
        val id = if (made.code in 200..299) json(made).optString("id") else ""
        return id.ifEmpty { throw DriveException("Cannot create the AquaScan folder (${made.code})") }
    }

    /** Opens a resumable upload session for a new file; returns the session URL. */
    suspend fun startUpload(name: String, folderId: String, size: Long, mime: String = "application/pdf"): String {
        val meta = JSONObject().put("name", name).put("parents", JSONArray().put(folderId))
        val r = call {
            Http.request(
                "POST", "${google.upload}/files?uploadType=resumable&fields=id,md5Checksum",
                bearer(it) + JSON + mapOf("X-Upload-Content-Type" to mime, "X-Upload-Content-Length" to size.toString()),
                meta.toString().toByteArray(),
            )
        }
        if (r.code == 404) throw FolderGoneException()
        if (r.code !in 200..299) throw DriveException("Google Drive refused the upload (${r.code})")
        val session = r.header("Location") ?: throw TransientException("Google Drive did not start the upload")
        if (!trusted(session)) throw DriveException("Google Drive's answer was not valid")
        return session
    }

    /** The sign-in is sent to session addresses, so they must be at Google. */
    fun trusted(session: String): Boolean = runCatching {
        val a = URL(session)
        val b = URL(google.upload)
        a.protocol == b.protocol && a.host == b.host && a.port == b.port && a.userInfo == null
    }.getOrDefault(false)

    /** Asks a session how much it already has. */
    suspend fun query(session: String, total: Long): Progress =
        progress(call(atSession = true) { Http.request("PUT", session, bearer(it) + ("Content-Range" to "bytes */$total")) })

    /** Sends one chunk starting at [from]. */
    suspend fun sendChunk(session: String, doc: DocumentSource, from: Long): Progress {
        val len = minOf(CHUNK, doc.size - from)
        return progress(
            call(atSession = true) { token ->
                Http.request(
                    "PUT", session,
                    bearer(token) + ("Content-Range" to "bytes $from-${from + len - 1}/${doc.size}"),
                    bodyStream = SourceInputStream(doc, from, len) to len,
                )
            },
        )
    }

    private fun progress(r: HttpResult): Progress = when (r.code) {
        200, 201 -> {
            val j = json(r)
            Progress.Done(Uploaded(j.optString("id"), j.optString("md5Checksum")))
        }
        308 -> {
            // "Range: bytes=0-N" (absent = nothing received yet).
            val last = r.header("Range")?.substringAfter('-')?.toLongOrNull()
            Progress.Partial(if (last == null) 0 else last + 1)
        }
        // Google's guide: after any other 4xx, start the upload over.
        in 400..499 -> Progress.Expired
        else -> throw TransientException("Google Drive upload failed (${r.code})")
    }

    /** Whether a file we uploaded is still there, not trashed, with this checksum. */
    suspend fun stillThere(id: String, md5: String): Boolean {
        val r = call { Http.request("GET", "${google.drive}/files/${Http.enc(id)}?fields=id,md5Checksum,trashed", bearer(it)) }
        // The second: it was uploaded through another OAuth client (the user's own or the built-in one).
        if (r.code == 404 || (r.code == 403 && r.body.contains("appNotAuthorizedToFile"))) return false
        if (r.code != 200) throw TransientException("Cannot check Google Drive (${r.code})")
        val j = json(r)
        return !j.optBoolean("trashed") && j.optString("md5Checksum").equals(md5, ignoreCase = true)
    }
}

/** The AquaScan folder was deleted in Drive while we cached its id. */
internal class FolderGoneException : DriveException("The AquaScan folder is gone")

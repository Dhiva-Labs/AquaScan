// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.dhivalabs.aquascan.BuildConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Google sign-in for an installed app, the same way CloudDrop does it:
 * the system browser, a loopback redirect to 127.0.0.1 and PKCE. No Google
 * Play Services and no Google libraries. The only scope is drive.file, so
 * AquaScan can see the files it uploaded and nothing else in the Drive.
 */
internal class DriveAuth(private val prefs: SharedPreferences) {
    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"
        private const val SIGN_IN_TIMEOUT_MS = 5 * 60 * 1000
        const val RETURN_URI = "com.dhivalabs.aquascan://drive-connected"
    }

    /** The OAuth client: the user's own if they entered one, else the one built in. */
    val clientId: String get() = prefs.getString("client_id", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.GOOGLE_CLIENT_ID
    private val clientSecret: String
        get() = if (prefs.getString("client_id", null).isNullOrBlank()) BuildConfig.GOOGLE_CLIENT_SECRET
        else prefs.getString("client_secret", "").orEmpty()

    val hasClient: Boolean get() = clientId.isNotBlank()
    val usesOwnClient: Boolean get() = !prefs.getString("client_id", null).isNullOrBlank()

    fun setOwnClient(id: String, secret: String) {
        prefs.edit().putString("client_id", id.trim()).putString("client_secret", secret.trim()).apply()
    }

    val signedIn: Boolean get() = prefs.contains("refresh_token")

    private val lock = Mutex()
    private var accessToken: String? = null
    private var expiresAt = 0L

    // Sign-in ----------------------------------------------------------------

    /** A sign-in in progress: open [url] in a browser, then call [finish]. */
    inner class Pending internal constructor(
        val url: String,
        private val server: ServerSocket,
        private val redirect: String,
        private val verifier: String,
        private val state: String,
    ) {
        /** Waits for the browser redirect and swaps the code for tokens. Blocking. */
        fun finish() {
            val code = server.use { waitForCode(it, state) }
            val r = Http.request(
                "POST", TOKEN_URL,
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                Http.form(
                    "code" to code,
                    "client_id" to clientId,
                    "client_secret" to clientSecret,
                    "redirect_uri" to redirect,
                    "grant_type" to "authorization_code",
                    "code_verifier" to verifier,
                ).toByteArray(),
            )
            if (r.code !in 200..299) throw IOException("Google sign-in failed (${r.code}): ${errorOf(r.body)}")
            val j = JSONObject(r.body)
            val refresh = j.optString("refresh_token")
            if (refresh.isEmpty()) {
                throw IOException("Google did not return a refresh token. Remove AquaScan at myaccount.google.com/permissions and connect again.")
            }
            prefs.edit().putString("refresh_token", SecretBox.seal(refresh)).apply()
            accessToken = j.getString("access_token")
            expiresAt = System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000
        }

        fun cancel() = runCatching { server.close() }
    }

    fun begin(): Pending {
        check(hasClient) { "no OAuth client" }
        val verifier = randomB64(48)
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomB64(16)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = SIGN_IN_TIMEOUT_MS
        val redirect = "http://127.0.0.1:${server.localPort}"
        val url = Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", redirect)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .build().toString()
        return Pending(url, server, redirect, verifier, state)
    }

    /** Serves the loopback redirect until a request carries our state. */
    private fun waitForCode(server: ServerSocket, state: String): String {
        val deadline = System.currentTimeMillis() + SIGN_IN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val sock = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                break
            }
            sock.use { s ->
                s.soTimeout = 10_000
                val line = s.getInputStream().bufferedReader().readLine().orEmpty() // GET /?code=…&state=… HTTP/1.1
                val target = line.split(' ').getOrNull(1).orEmpty()
                val q = Uri.parse("http://127.0.0.1$target")
                val ok = q.getQueryParameter("state") == state
                val code = q.getQueryParameter("code")
                val error = q.getQueryParameter("error")
                val (title, text) = when {
                    ok && code != null -> "Connected" to "AquaScan can now upload your scans to your Google Drive."
                    ok && error != null -> "Not connected" to "Google said: ${error.take(80)}"
                    else -> null to null
                }
                if (title == null) {
                    // Something else (a favicon request): answer and keep waiting.
                    respond(s, 404, "Not found", "")
                    return@use
                }
                respond(
                    s, 200, title,
                    "<p>$text</p><p><a class=b href=\"$RETURN_URI\">Return to AquaScan</a></p>",
                )
                if (code != null) return code
                throw IOException("Google sign-in was cancelled ($error)")
            }
        }
        throw IOException("Timed out waiting for the Google sign-in")
    }

    private fun respond(s: java.net.Socket, status: Int, title: String, body: String) {
        val html = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>AquaScan</title><style>body{font-family:sans-serif;margin:2em;line-height:1.5}
            .b{display:inline-block;padding:.8em 1.4em;background:#0b6e8a;color:#fff;border-radius:2em;text-decoration:none}</style>
            </head><body><h2>${title.ifEmpty { "AquaScan" }}</h2>$body</body></html>""".trimIndent()
        val bytes = html.toByteArray()
        val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply {
            write(head.toByteArray())
            write(bytes)
            flush()
        }
    }

    // Tokens ------------------------------------------------------------------

    /** A valid access token, refreshed when about to expire. Blocking. */
    suspend fun token(forceRefresh: Boolean = false): String = lock.withLock {
        val now = System.currentTimeMillis()
        accessToken?.takeIf { !forceRefresh && now < expiresAt - 60_000 }?.let { return it }
        val sealed = prefs.getString("refresh_token", null) ?: throw SignInNeededException("Not connected to Google Drive")
        val refresh = SecretBox.open(sealed) ?: run {
            signOutLocally()
            throw SignInNeededException("Connect to Google Drive again")
        }
        val r = Http.request(
            "POST", TOKEN_URL,
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            Http.form(
                "client_id" to clientId,
                "client_secret" to clientSecret,
                "refresh_token" to refresh,
                "grant_type" to "refresh_token",
            ).toByteArray(),
        )
        when {
            r.code in 200..299 -> {
                val j = JSONObject(r.body)
                accessToken = j.getString("access_token")
                expiresAt = now + j.optLong("expires_in", 3600) * 1000
                accessToken!!
            }
            r.code == 400 || r.code == 401 -> {
                // invalid_grant: revoked at myaccount.google.com or expired.
                signOutLocally()
                throw SignInNeededException("Google Drive access was removed. Connect again.")
            }
            else -> throw TransientException("Google sign-in server answered ${r.code}")
        }
    }

    /** Forgets the tokens and tells Google to revoke them. Blocking. */
    fun signOut() {
        val sealed = prefs.getString("refresh_token", null)
        signOutLocally()
        val refresh = sealed?.let { SecretBox.open(it) } ?: return
        runCatching {
            Http.request(
                "POST", REVOKE_URL,
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                Http.form("token" to refresh).toByteArray(),
            )
        }
    }

    internal fun signOutLocally() {
        accessToken = null
        expiresAt = 0
        prefs.edit().remove("refresh_token").remove("folder_id").apply()
    }

    private fun errorOf(body: String): String = runCatching {
        val j = JSONObject(body)
        j.optString("error_description").ifEmpty { j.optString("error") }
    }.getOrDefault(body.take(200))

    private fun randomB64(n: Int): String = ByteArray(n).also { SecureRandom().nextBytes(it) }.let(::b64)
    private fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}

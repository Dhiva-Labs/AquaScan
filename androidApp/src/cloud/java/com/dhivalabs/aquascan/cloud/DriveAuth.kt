// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.content.SharedPreferences
import com.dhivalabs.aquascan.BuildConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** The OAuth client built into this app; both empty when there is none. */
internal class OAuthClient(val id: String, val secret: String)

/** Encrypts text for the preferences. */
internal interface TextSealer {
    /** Each stored value needs a [key] name of its own: making it again may cost the key, and all that it sealed. */
    fun seal(key: String, plain: String): String

    /** Null when it can never be opened again; a [TransientException] when it may open later. */
    fun open(key: String, sealed: String): String?
}

/** The result of a sign-in, not in use until [DriveAuth.accept]. */
internal class Tokens(val refresh: String, val access: String, val expiresAt: Long)

/**
 * Google sign-in for an installed app, the same way CloudDrop does it:
 * the system browser, a loopback redirect to 127.0.0.1 and PKCE. No Google
 * Play Services and no Google libraries. The only scope is drive.file, so
 * AquaScan can see the files it uploaded and nothing else in the Drive.
 */
internal class DriveAuth(
    private val prefs: SharedPreferences,
    private val builtIn: OAuthClient,
    private val sealer: TextSealer = SecretBox,
    private val google: Google = Google(),
) {
    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"

        /** Opens this very app: the beta and the normal one can both be installed. */
        const val RETURN_LINK = "${BuildConfig.APPLICATION_ID}://drive-connected"
        private const val SIGN_IN_KEY = "token"
        private const val CLIENT_KEY = "client"
        private const val SIGN_IN_TIMEOUT_MS = 5 * 60 * 1000L

        /** Google's codes are good for about 10 minutes. */
        private const val EXCHANGE_TIMEOUT_MS = 5 * 60 * 1000L

        /** A browser sends its request at once; a socket that stays silent is one it opened ahead of need. */
        private const val REQUEST_TIMEOUT_MS = 2_000
        private const val MAX_REQUEST_LINE = 8 * 1024
    }

    // The OAuth client ----------------------------------------------------------

    /** The user's own client if they entered one, else the one built in. */
    val clientId: String get() = prefs.getString("client_id", null)?.takeIf { it.isNotBlank() } ?: builtIn.id
    private val clientSecret: String
        get() = if (!usesOwnClient) builtIn.secret
        else (
            prefs.getString("own_secret", null)?.let { sealer.open(CLIENT_KEY, it) }
                // Earlier versions sealed it with the key of the sign-in.
                ?: prefs.getString("client_secret_sealed", null)?.let { sealer.open(SIGN_IN_KEY, it) }
            ).orEmpty()

    val hasClient: Boolean get() = clientId.isNotBlank()
    val hasBuiltInClient: Boolean get() = builtIn.id.isNotBlank()
    val usesOwnClient: Boolean get() = !prefs.getString("client_id", null).isNullOrBlank()

    /**
     * Encrypts the user's own client, which can take a moment; the result stores it.
     * An empty [secret] keeps the one stored for the same [id].
     */
    fun ownClient(id: String, secret: String): () -> Unit {
        val sealed = if (secret.isNotBlank()) sealer.seal(CLIENT_KEY, secret.trim()) else null
        return {
            val same = id.trim() == prefs.getString("client_id", null)
            prefs.edit().apply {
                putString("client_id", id.trim())
                if (sealed != null || !same) putString("own_secret", sealed).remove("client_secret_sealed")
            }.apply()
        }
    }

    fun useBuiltInClient() {
        prefs.edit().remove("client_id").remove("own_secret").remove("client_secret_sealed").apply()
    }

    // Tokens ------------------------------------------------------------------

    /** Guards the fields below and the stored sign-in. Never held during a request. */
    private val state = Any()
    private var accessToken: String? = null
    private var expiresAt = 0L

    /** Grows with every sign-in and sign-out, so that a late answer cannot touch the next one. */
    private var generation = 0
    private val refreshing = Mutex()

    init {
        // Earlier versions kept the user's own client secret as plain text.
        prefs.getString("client_secret", null)?.let { old ->
            runCatching {
                prefs.edit().apply { if (old.isNotEmpty()) putString("own_secret", sealer.seal(CLIENT_KEY, old)) }.remove("client_secret").apply()
            }
        }
    }

    val signedIn: Boolean get() = prefs.contains("refresh_token")

    /** Starts using a sign-in. [ready] runs before that, but only once it is certain that it can be stored. */
    fun accept(t: Tokens, ready: () -> Unit = {}) = synchronized(state) {
        val sealed = sealer.seal(SIGN_IN_KEY, t.refresh)
        ready()
        generation++
        accessToken = t.access
        expiresAt = t.expiresAt
        prefs.edit().putString("refresh_token", sealed).apply()
    }

    /** A valid access token, refreshed when about to expire. */
    suspend fun token(rejected: String? = null): String = refreshing.withLock {
        val now = System.currentTimeMillis()
        val (sealed, mine) = synchronized(state) {
            accessToken?.takeIf { it != rejected && now < expiresAt - 60_000 }?.let { return it }
            prefs.getString("refresh_token", null) to generation
        }
        if (sealed == null) throw SignInNeededException("Not connected to Google Drive")
        val refresh = sealer.open(SIGN_IN_KEY, sealed) ?: run {
            forget(mine)
            throw SignInNeededException("Connect to Google Drive again")
        }
        val r = post(
            google.token,
            "client_id" to clientId, "client_secret" to clientSecret,
            "refresh_token" to refresh, "grant_type" to "refresh_token",
        )
        if (r.code in 200..299) {
            val j = json(r.body)
            val token = j.optString("access_token").ifEmpty { throw TransientException("Google's answer was incomplete") }
            synchronized(state) {
                if (mine != generation) throw SignInNeededException("Not connected to Google Drive")
                accessToken = token
                expiresAt = now + j.optLong("expires_in", 3600) * 1000
            }
            return token
        }
        if (r.code == 400 || r.code == 401) {
            val error = json(r.body).optString("error")
            // Revoked at myaccount.google.com, expired, or the OAuth client is gone.
            if (error in setOf("invalid_grant", "invalid_client", "unauthorized_client", "deleted_client")) {
                forget(mine)
                throw SignInNeededException("Google Drive access was removed. Connect again.")
            }
        }
        throw TransientException("Google's sign-in server answered ${r.code}")
    }

    /** Drive refuses even a fresh [token]: that sign-in is over. */
    fun refused(token: String) = synchronized(state) { if (accessToken == token) forget() }

    private fun forget(only: Int) = synchronized(state) { if (only == generation) forget() }

    /** Forgets the sign-in on this phone. Returns what [revoke] needs, or null when there is nothing or it does not open. */
    fun forget(): String? = synchronized(state) {
        val sealed = prefs.getString("refresh_token", null)
        generation++
        accessToken = null
        expiresAt = 0
        prefs.edit().remove("refresh_token").apply()
        sealed?.let { runCatching { sealer.open(SIGN_IN_KEY, it) }.getOrNull() }
    }

    /** Ends the access at Google; false when Google did not confirm it. */
    suspend fun revoke(refresh: String): Boolean = try {
        val r = Http.request(
            "POST", google.revoke, mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            Http.form("token" to refresh).toByteArray(), timeoutMs = 15_000,
        )
        // 400 with invalid_token: it was over already.
        r.code in 200..299 || (r.code == 400 && json(r.body).optString("error") == "invalid_token")
    } catch (_: IOException) {
        false
    }

    // Sign-in ----------------------------------------------------------------

    /** A sign-in in progress: open [url] in a browser, then call [finish]. */
    inner class Pending internal constructor(
        val url: String,
        private val server: ServerSocket,
        private val redirect: String,
        private val verifier: String,
        private val state: String,
    ) {
        /** Waits for the browser to come back and swaps its code for tokens. Blocking until [cancel]. */
        suspend fun finish(): Tokens {
            val code = server.use { waitForCode(it, state, System.currentTimeMillis() + SIGN_IN_TIMEOUT_MS) }
            return whenOnline { exchange(code) }
        }

        /**
         * The browser is still in front, and Android 15 and later keep apps in the
         * background off the network. [request] works once AquaScan is back.
         */
        suspend fun <T> whenOnline(request: suspend () -> T): T {
            val deadline = System.currentTimeMillis() + EXCHANGE_TIMEOUT_MS
            while (!cancelled) {
                try {
                    return request()
                } catch (e: NetworkException) {
                    if (System.currentTimeMillis() > deadline) throw e
                    delay(1_000)
                }
            }
            throw DriveException("The Google sign-in was cancelled")
        }

        private suspend fun exchange(code: String): Tokens {
            val r = post(
                google.token,
                "code" to code, "client_id" to clientId, "client_secret" to clientSecret,
                "redirect_uri" to redirect, "grant_type" to "authorization_code", "code_verifier" to verifier,
            )
            val j = json(r.body)
            if (r.code !in 200..299) {
                val why = j.optString("error_description").ifEmpty { j.optString("error") }.take(200)
                throw DriveException("Google sign-in failed (${r.code}) $why".trim())
            }
            val refresh = j.optString("refresh_token")
            val access = j.optString("access_token")
            if (refresh.isEmpty() || access.isEmpty()) {
                throw DriveException("Google did not return a lasting sign-in. Remove AquaScan at myaccount.google.com/permissions and connect again.")
            }
            return Tokens(refresh, access, System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
        }

        @Volatile private var cancelled = false

        fun cancel() {
            cancelled = true
            runCatching { server.close() }
        }
    }

    fun begin(): Pending {
        if (!hasClient) throw DriveException("This build has no Google sign-in client")
        val verifier = randomB64(48)
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomB64(16)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val redirect = "http://127.0.0.1:${server.localPort}"
        val url = google.consent + "?" + Http.form(
            "client_id" to clientId,
            "redirect_uri" to redirect,
            "response_type" to "code",
            "scope" to SCOPE,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "state" to state,
            "access_type" to "offline",
            "prompt" to "consent",
        )
        return Pending(url, server, redirect, verifier, state)
    }

    /**
     * Serves the loopback redirect until a request carries our [state].
     * Browsers open spare connections that stay silent, so each one gets
     * little time. Another app on the phone could keep the port busy and so
     * prevent the sign-in, but it cannot read it or take part in it.
     */
    private suspend fun waitForCode(server: ServerSocket, state: String, deadline: Long): String {
        while (true) {
            currentCoroutineContext().ensureActive()
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw DriveException("Timed out waiting for the Google sign-in")
            server.soTimeout = minOf(left, 1_000L).toInt()
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                throw DriveException("The Google sign-in was cancelled")
            }
            val query = try {
                socket.use { answer(it, state) }
            } catch (_: IOException) {
                null
            } ?: continue
            query["code"]?.let { return it }
            throw DriveException("Google sign-in was cancelled (${query["error"]?.take(80)})")
        }
    }

    /** Answers one request; returns its parameters when it is the redirect we wait for. */
    private fun answer(s: Socket, state: String): Map<String, String>? {
        val line = requestLine(s) // GET /?code=…&state=… HTTP/1.1
        val query = line?.split(' ')?.getOrNull(1)?.substringAfter('?', "").orEmpty().split('&').mapNotNull {
            runCatching { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrNull()
        }.toMap()
        val ours = MessageDigest.isEqual(query["state"].orEmpty().toByteArray(), state.toByteArray())
        if (!ours || (query["code"].isNullOrEmpty() && query["error"].isNullOrEmpty())) {
            respond(s, 404, "Not found", "")
            return null
        }
        val ok = !query["code"].isNullOrEmpty()
        val text = if (ok) "Return to AquaScan to finish connecting." else "Google did not give AquaScan access."
        // The answer is a courtesy: the code counts even if the browser is gone.
        runCatching {
            respond(
                s, 200, if (ok) "Almost done" else "Not connected",
                "<p>$text</p><p><a class=b href=\"$RETURN_LINK\">Return to AquaScan</a></p>",
            )
        }
        return if (ok) query - "error" else query - "code"
    }

    /** The first line of a request, or null when it does not come in time or never ends. */
    private fun requestLine(s: Socket): String? {
        val end = System.nanoTime() + REQUEST_TIMEOUT_MS * 1_000_000L
        val input: InputStream = s.getInputStream()
        val line = StringBuilder()
        while (line.length < MAX_REQUEST_LINE) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            s.soTimeout = left.toInt()
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return line.toString().trimEnd()
            line.append(c.toChar())
        }
        return null
    }

    private fun respond(s: Socket, status: Int, title: String, body: String) {
        val html = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>AquaScan</title><style>body{font-family:sans-serif;margin:2em;line-height:1.5}
            .b{display:inline-block;padding:.8em 1.4em;background:#0b6e8a;color:#fff;border-radius:2em;text-decoration:none}</style>
            </head><body><h2>$title</h2>$body</body></html>""".trimIndent()
        val bytes = html.toByteArray()
        val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply {
            write(head.toByteArray())
            write(bytes)
            flush()
        }
    }

    // Helpers -------------------------------------------------------------------

    private suspend fun post(url: String, vararg form: Pair<String, String>): HttpResult =
        Http.request("POST", url, mapOf("Content-Type" to "application/x-www-form-urlencoded"), Http.form(*form).toByteArray())

    private fun json(body: String): JSONObject = try {
        JSONObject(body)
    } catch (_: JSONException) {
        JSONObject()
    }

    private fun randomB64(n: Int): String = ByteArray(n).also { SecureRandom().nextBytes(it) }.let(::b64)
    private fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}

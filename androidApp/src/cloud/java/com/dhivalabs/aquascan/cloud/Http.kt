// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Where Google's servers are. Tests use their own. */
internal class Google(
    val consent: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val token: String = "https://oauth2.googleapis.com/token",
    val revoke: String = "https://oauth2.googleapis.com/revoke",
    val drive: String = "https://www.googleapis.com/drive/v3",
    val upload: String = "https://www.googleapis.com/upload/drive/v3",
)

/** A finished HTTP exchange. */
internal class HttpResult(val code: Int, val headers: Map<String, List<String>>, val body: String) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

/** A problem with a message for the user. It never holds a document's name. */
internal open class DriveException(msg: String) : IOException(msg)

/** Worth trying again later (5xx, rate limits). */
internal open class TransientException(msg: String) : DriveException(msg)

/** No usable connection. Says nothing about the document, so it is tried until it works. */
internal class NetworkException : TransientException(TEXT) {
    companion object {
        const val TEXT = "No connection to Google"
    }
}

/** The sign-in is gone (revoked, expired): the user must connect again. */
internal class SignInNeededException(msg: String) : DriveException(msg)

/** Minimal HTTPS client on HttpURLConnection: no extra libraries in the APK. */
internal object Http {
    /** No answer from Google comes near this. */
    private const val MAX_BODY = 1024 * 1024

    fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /**
     * One request. It blocks the thread, but not the caller who cancels it:
     * the connection is closed at once, whatever it is waiting for.
     */
    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        bodyStream: Pair<InputStream, Long>? = null,
        timeoutMs: Int = 60_000,
    ): HttpResult = coroutineScope {
        ensureActive()
        val c = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (_: IOException) {
            throw NetworkException()
        }
        val ended = AtomicBoolean()
        // Android does not limit how long sending takes, and a dead connection can swallow it for a quarter of an hour.
        val sendBy = AtomicLong(Long.MAX_VALUE)
        fun sending(on: Boolean) = sendBy.set(if (on) System.nanoTime() / 1_000_000 + timeoutMs else Long.MAX_VALUE)
        val closer = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
            try {
                while (System.nanoTime() / 1_000_000 < sendBy.get()) delay(minOf(1_000L, timeoutMs.toLong()))
            } finally {
                // It does nothing before there is a connection, so once can be too early.
                withContext(NonCancellable) {
                    c.disconnect()
                    while (!ended.get()) {
                        delay(20)
                        c.disconnect()
                    }
                }
            }
        }
        var readingDocument = false
        try {
            c.instanceFollowRedirects = false // resumable uploads answer 308
            c.connectTimeout = minOf(20_000, timeoutMs)
            c.readTimeout = timeoutMs
            c.useCaches = false
            c.requestMethod = method
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            when {
                bodyStream != null -> {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(bodyStream.second)
                    c.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        var left = bodyStream.second
                        while (left > 0) {
                            ensureActive()
                            readingDocument = true
                            val n = bodyStream.first.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("the document ended early")
                            readingDocument = false
                            sending(true)
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                }
                body != null -> {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use {
                        sending(true)
                        it.write(body)
                    }
                }
                method == "PUT" || method == "POST" -> {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(0)
                    c.outputStream.close()
                }
            }
            sending(false)  // from here on readTimeout counts
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.use { read(it) }.orEmpty()
            HttpResult(code, c.headerFields.filterKeys { it != null }, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpRetryException) {
            // How some systems report a refusal (401) of a request with a body.
            HttpResult(e.responseCode(), emptyMap(), "")
        } catch (e: IOException) {
            ensureActive()  // closed from here, not by the network
            // A document that cannot be read is not a network problem.
            throw if (readingDocument) e else NetworkException()
        } finally {
            ended.set(true)
            closer.cancel()
        }
    }

    private fun read(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (out.size() < MAX_BODY) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }
}

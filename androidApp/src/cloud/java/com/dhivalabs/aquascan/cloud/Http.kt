// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A finished HTTP exchange. */
internal class HttpResult(val code: Int, val headers: Map<String, List<String>>, val body: String) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

/** Errors worth retrying later (network down, 5xx, rate limits). */
internal class TransientException(msg: String) : IOException(msg)

/** The sign-in is gone (revoked, expired): the user must connect again. */
internal class SignInNeededException(msg: String) : IOException(msg)

/** Minimal HTTPS client on HttpURLConnection: no extra libraries in the APK. */
internal object Http {
    fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        bodyStream: Pair<InputStream, Long>? = null,
    ): HttpResult {
        val c = (URL(url).openConnection() as HttpURLConnection)
        try {
            c.instanceFollowRedirects = false // resumable uploads answer 308
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.useCaches = false
            // HttpURLConnection does not know PATCH; Drive accepts the override header.
            if (method == "PATCH") {
                c.requestMethod = "POST"
                c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                c.requestMethod = method
            }
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            when {
                bodyStream != null -> {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(bodyStream.second)
                    c.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        var left = bodyStream.second
                        while (left > 0) {
                            val n = bodyStream.first.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("file ended early")
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                }
                body != null -> {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use { it.write(body) }
                }
                method == "PUT" || method == "POST" -> {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(0)
                    c.outputStream.close()
                }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return HttpResult(code, c.headerFields.filterKeys { it != null }, text)
        } catch (e: IOException) {
            if (e is TransientException || e is SignInNeededException) throw e
            throw TransientException(e.message ?: e.javaClass.simpleName)
        } finally {
            c.disconnect()
        }
    }
}

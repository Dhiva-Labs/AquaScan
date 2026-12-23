// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

internal class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: ByteArray, val complete: Boolean) {
    val form: Map<String, String> get() = params(String(body))
    override fun toString() = "$method $path${headers["content-range"]?.let { " $it" }.orEmpty()}"
}

internal class Reply(val code: Int, val body: String = "{}", val headers: Map<String, String> = emptyMap())

private fun params(s: String): Map<String, String> = s.split('&').filter { '=' in it }.associate {
    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
}

/** Google's sign-in and Drive, as far as AquaScan uses them. */
internal class FakeGoogle : AutoCloseable {
    class DriveFile(val id: String, val name: String, val account: String, val content: ByteArray)
    private class Session(val name: String, val size: Int, val account: String, val received: ByteArrayOutputStream = ByteArrayOutputStream(), var done: DriveFile? = null)

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val base = "http://127.0.0.1:${server.localPort}"
    val google = Google("$base/consent", "$base/token", "$base/revoke", "$base/drive/v3", "$base/upload/drive/v3")

    val requests = CopyOnWriteArrayList<Request>()
    val files = ConcurrentHashMap<String, DriveFile>()
    private val sessions = ConcurrentHashMap<String, Session>()
    private var folder: String? = null
    private var counter = 0

    /** The account that signs in next. Tokens end in it. */
    @Volatile var account = "alice"

    /** Answers instead of the normal reply when it returns one. An IOException drops the connection. */
    @Volatile var intercept: (Request) -> Reply? = { null }

    /** Drops the connection after the request took effect, instead of answering. */
    @Volatile var loseAnswer: (Request) -> Boolean = { false }

    /** Runs before a request is answered, and does not hold up the others. */
    @Volatile var before: (Request) -> Unit = {}

    /** Drops the connection after this many bytes of a body. */
    @Volatile var cutBodyAt = Int.MAX_VALUE

    /** Waits this long after each 64 KB of a body, like a slow connection. */
    @Volatile var slowMs = 0L

    init {
        thread(isDaemon = true) {
            while (true) {
                val s = try { server.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) { runCatching { s.use { serve(it) } } }
            }
        }
    }

    override fun close() = server.close()

    fun namesOf(account: String) = files.values.filter { it.account == account }.map { it.name }.sorted()

    private fun line(input: InputStream): String {
        val b = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r')
            b.append(c.toChar())
        }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered()
        val (method, target) = line(input).split(' ')
        val headers = generateSequence { line(input).ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toInt() ?: 0
        val body = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        val end = minOf(length, cutBodyAt)
        while (body.size() < end) {
            val n = input.read(buf, 0, minOf(buf.size, end - body.size()))
            if (n < 0) break
            body.write(buf, 0, n)
            if (slowMs > 0) Thread.sleep(slowMs)
        }
        val r = Request(method, target.substringBefore('?'), params(target.substringAfter('?', "")), headers, body.toByteArray(), body.size() == length)
        requests += r
        before(r)
        val reply = synchronized(this) { intercept(r) ?: route(r) } ?: return
        if (!r.complete || loseAnswer(r)) return
        val bytes = reply.body.toByteArray()
        val head = "HTTP/1.1 ${reply.code} X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n" +
            reply.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n"
        s.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    }

    private fun route(r: Request): Reply? {
        if (r.path == "/token") return when (r.form["grant_type"]) {
            "authorization_code" -> Reply(200, """{"access_token":"access-$account","refresh_token":"refresh-$account","expires_in":3600}""")
            else -> Reply(200, """{"access_token":"${r.form["refresh_token"]!!.replace("refresh", "access")}","expires_in":3600}""")
        }
        if (r.path == "/revoke") return Reply(200)
        val user = r.headers["authorization"]?.removePrefix("Bearer access-") ?: return Reply(401)
        return when {
            r.path == "/drive/v3/about" -> Reply(200, """{"user":{"permissionId":"id-$user"}}""")
            r.path == "/drive/v3/files" && r.method == "GET" ->
                Reply(200, JSONObject().put("files", JSONArray().apply { folder?.let { put(JSONObject().put("id", it)) } }).toString())
            r.path == "/drive/v3/files" -> Reply(200, """{"id":"${"folder".also { folder = it }}"}""")
            r.path == "/drive/v3/files/folder" -> Reply(if (folder == null) 404 else 200, """{"id":"folder"}""")
            r.path.startsWith("/drive/v3/files/") -> files[r.path.substringAfterLast('/')]?.takeIf { it.account == user }
                ?.let { Reply(200, """{"id":"${it.id}","md5Checksum":"${md5(it.content)}","trashed":false}""") } ?: Reply(404)
            r.path == "/upload/drive/v3/files" && r.method == "POST" -> {
                val id = "s${++counter}"
                sessions[id] = Session(JSONObject(String(r.body)).getString("name"), r.headers["x-upload-content-length"]!!.toInt(), user)
                Reply(200, "", mapOf("Location" to "$base/upload/drive/v3/files?upload_id=$id"))
            }
            r.method == "PUT" -> chunk(sessions[r.query["upload_id"]] ?: return Reply(404), r)
            else -> Reply(500)
        }
    }

    private fun chunk(s: Session, r: Request): Reply? {
        val range = r.headers["content-range"]!!.removePrefix("bytes ")
        if (!range.startsWith("*")) {
            check(range.substringBefore('-').toInt() == s.received.size()) { "gap in the upload" }
            s.received.write(r.body)
        }
        if (s.received.size() == s.size) {
            val f = s.done ?: DriveFile("f${++counter}", s.name, s.account, s.received.toByteArray()).also { s.done = it; files[it.id] = it }
            return Reply(200, """{"id":"${f.id}","md5Checksum":"${md5(f.content)}"}""")
        }
        return Reply(308, "", if (s.received.size() == 0) emptyMap() else mapOf("Range" to "bytes=0-${s.received.size() - 1}"))
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }
}

/** Preferences in memory. */
internal class FakePreferences : SharedPreferences {
    val map = ConcurrentHashMap<String, Any>()
    override fun getAll(): Map<String, *> = map
    override fun getString(key: String, def: String?) = map[key] as String? ?: def
    override fun getStringSet(key: String, def: Set<String>?) = def
    override fun getInt(key: String, def: Int) = map[key] as Int? ?: def
    override fun getLong(key: String, def: Long) = map[key] as Long? ?: def
    override fun getFloat(key: String, def: Float) = map[key] as Float? ?: def
    override fun getBoolean(key: String, def: Boolean) = map[key] as Boolean? ?: def
    override fun contains(key: String) = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun edit() = object : SharedPreferences.Editor {
        private fun set(key: String, v: Any?) = also { if (v == null) map.remove(key) else map[key] = v }
        override fun putString(key: String, v: String?) = set(key, v)
        override fun putStringSet(key: String, v: Set<String>?) = set(key, v)
        override fun putInt(key: String, v: Int) = set(key, v)
        override fun putLong(key: String, v: Long) = set(key, v)
        override fun putFloat(key: String, v: Float) = set(key, v)
        override fun putBoolean(key: String, v: Boolean) = set(key, v)
        override fun remove(key: String) = set(key, null)
        override fun clear() = also { map.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}

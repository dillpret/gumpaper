package app.gumpaper.store.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.util.TreeMap
import kotlin.concurrent.thread

/**
 * A pretend Google Drive on this machine, answering the calls [Drive] makes in the way Drive's
 * documentation describes, with faults to order: lost connections, half-taken pieces, stale
 * tokens, a full Drive, and uploads it has forgotten. Plain sockets, so the same one serves the
 * store's tests and the app's on an emulator, where Android's own HTTP code does the asking.
 */
class FakeDrive(private val clock: () -> Long) : DriveTokens, AutoCloseable {
    class Stored(val id: String, val name: String, val parent: String?, val props: Map<String, String>, val createdAt: Long, var data: ByteArray, var trashed: Boolean = false)
    private class Upload(val name: String, val parent: String?, val props: Map<String, String>, val total: Long) { val got = ByteArrayOutputStream(); var done: Stored? = null }

    val files = TreeMap<String, Stored>()
    private val uploads = HashMap<String, Upload>()
    private var next = 1
    var goodToken = "token-1"; private var given = "token-1"
    var signedOut = false
    /** Names of files whose upload was opened, in order. */
    val started = ArrayList<String>()
    /** Bytes of file content that came in. */
    var received = 0L
    /** Called with each request ("PUT upload" and so on); return a fault or null. */
    var fault: (String) -> Fault? = { null }

    sealed interface Fault {
        /** The connection drops with nothing answered. */
        data object Drop : Fault
        /** Half of an upload's piece arrives, then the connection drops. */
        data object HalfThenDrop : Fault
        class Says(val code: Int, val reason: String) : Fault
        data object ForgetUpload : Fault
    }

    /** Few enough that every page has to be read. */
    private val page = 5
    private val door = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${door.localPort}"
    init { thread(isDaemon = true, name = "fake-drive") { while (!door.isClosed) { val s = try { door.accept() } catch (e: Exception) { break }; thread(isDaemon = true) { serve(s) } } } }
    override fun close() = door.close()

    /** One request and its answer; every connection is used once. */
    private class Exchange(val method: String, val path: String, val query: String, val headers: Map<String, String>, val body: ByteArray, private val out: OutputStream) {
        val answerHeaders = LinkedHashMap<String, String>()
        fun send(code: Int, body: ByteArray, declared: Int = body.size) {
            val head = StringBuilder("HTTP/1.1 $code Said\r\nConnection: close\r\nContent-Length: $declared\r\n")
            answerHeaders.forEach { (k, v) -> head.append("$k: $v\r\n") }
            out.write(head.append("\r\n").toString().encodeToByteArray()); out.write(body); out.flush()
        }
    }

    private fun serve(s: Socket) = s.use {
        try {
            val i = it.getInputStream().buffered()
            val first = line(i).split(' '); if (first.size < 3) return@use
            val headers = HashMap<String, String>()
            while (true) { val l = line(i); if (l.isEmpty()) break; headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0); var n = 0
            while (n < body.size) { val k = i.read(body, n, body.size - n); if (k < 0) return@use; n += k }
            answer(Exchange(first[0], first[1].substringBefore('?'), first[1].substringAfter('?', ""), headers, body, it.getOutputStream()))
        } catch (e: java.io.IOException) { /* the other side left */ }
    }

    private fun line(i: InputStream): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }

    override fun token(): String { if (signedOut) throw BackupException(Problem.SIGN_IN, "signed out"); return given }
    override fun forget(token: String) { if (token == given) given = goodToken }

    fun named(ending: String) = files.values.filter { !gone(it) && it.name.endsWith(ending) }
    fun kinds(kind: String) = files.values.filter { !gone(it) && it.props["kind"] == kind }
    private fun gone(f: Stored): Boolean = f.trashed || (f.parent?.let { p -> files[p]?.let(::gone) ?: true } ?: false)

    @Synchronized private fun answer(x: Exchange) {
        val path = x.path
        val q = x.query.split('&').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val what = x.method + " " + when { path.startsWith("/session/") -> "upload"; path.startsWith("/upload/") -> "start"; path.endsWith("/about") -> "about"; q["alt"] == "media" -> "content"; else -> "files" }
        val f = fault(what)
        if (f is Fault.Drop) return
        if (f is Fault.Says) { say(x, f.code, """{"error":{"code":${f.code},"errors":[{"reason":"${f.reason}"}]}}"""); return }
        if (!path.startsWith("/session/") && x.headers["authorization"] != "Bearer $goodToken") { say(x, 401, "{}"); return }
        when {
            path.startsWith("/session/") -> piece(x, path.removePrefix("/session/"), f)
            path.startsWith("/upload/") -> {
                val o = body(x); val id = "u${next++}"
                uploads[id] = Upload(o.name(), o.parent(), o.props(), x.headers.getValue("x-upload-content-length").toLong())
                started += o.name()
                x.answerHeaders["Location"] = "$url/session/$id"; say(x, 200, "")
            }
            path.endsWith("/about") -> say(x, 200, """{"user":{"emailAddress":"someone@example.com"},"storageQuota":{"limit":"1000","usage":"400"}}""")
            x.method == "POST" -> { val o = body(x); say(x, 200, show(keep(o.name(), o.parent(), o.props(), ByteArray(0))).toString()) }
            x.method == "DELETE" -> if (files.remove(path.substringAfterLast('/')) != null) say(x, 204, "") else say(x, 404, "{}")
            q["alt"] == "media" -> {
                val s = files[path.substringAfterLast('/')]
                if (s == null) say(x, 404, "{}") else {
                    val from = x.headers["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                    val out = s.data.copyOfRange(from, s.data.size)
                    x.send(if (from > 0) 206 else 200, if (f is Fault.HalfThenDrop) out.copyOf(out.size / 2) else out, out.size)
                }
            }
            else -> {
                val (k, v) = Regex("key='(.*?)' and value='(.*?)'").find(q.getValue("q"))!!.destructured
                val all = files.values.filter { !gone(it) && it.props[k] == v }
                // A few to a page, so that reading every page is tested too.
                val from = q["pageToken"]?.toInt() ?: 0
                say(x, 200, buildJsonObject { put("files", buildJsonArray { all.drop(from).take(page).forEach { add(show(it)) } }); if (from + page < all.size) put("nextPageToken", "${from + page}") }.toString())
            }
        }
    }

    private fun piece(x: Exchange, id: String, f: Fault?) {
        val sent = x.body
        if (f is Fault.ForgetUpload) uploads.remove(id)
        val u = uploads[id] ?: return say(x, 404, "{}")
        u.done?.let { return say(x, 200, show(it).toString()) }
        val range = x.headers.getValue("content-range").removePrefix("bytes ")
        check(range.substringAfter('/').toLong() == u.total)
        if (!range.startsWith("*")) {
            val at = range.substringBefore('-').toLong()
            check(at == u.got.size().toLong()) { "a piece at $at after ${u.got.size()}" }
            check(sent.size % (256 * 1024) == 0 || at + sent.size == u.total) { "a piece of ${sent.size}" }
            val n = if (f is Fault.HalfThenDrop) sent.size / 2 else sent.size
            u.got.write(sent, 0, n); received += n
            if (f is Fault.HalfThenDrop) return
        }
        if (u.got.size().toLong() == u.total) { val s = keep(u.name, u.parent, u.props, u.got.toByteArray()); u.done = s; return say(x, 200, show(s).toString()) }
        if (u.got.size() > 0) x.answerHeaders["Range"] = "bytes=0-${u.got.size() - 1}"
        x.send(308, ByteArray(0))
    }

    private fun keep(name: String, parent: String?, props: Map<String, String>, data: ByteArray): Stored {
        props.forEach { (k, v) -> check((k + v).encodeToByteArray().size <= 124) { "Drive refuses the label $k" } }
        check(parent == null || parent in files) { "no such folder" }
        return Stored("f%04d".format(next++), name, parent, props, clock(), data).also { files[it.id] = it }
    }

    private fun show(s: Stored) = buildJsonObject {
        put("id", s.id); put("name", s.name); put("size", "${s.data.size}"); put("createdTime", Instant.ofEpochMilli(s.createdAt).toString())
        put("sha256Checksum", MessageDigest.getInstance("SHA-256").digest(s.data).joinToString("") { "%02x".format(it) })
        put("appProperties", buildJsonObject { s.props.forEach { (k, v) -> put(k, v) } })
    }

    private fun body(x: Exchange) = Json.parseToJsonElement(x.body.decodeToString()).jsonObject
    private fun JsonObject.name() = getValue("name").jsonPrimitive.content
    private fun JsonObject.parent() = this["parents"]?.jsonArray?.single()?.jsonPrimitive?.content
    private fun JsonObject.props() = getValue("appProperties").jsonObject.mapValues { it.value.jsonPrimitive.content }

    private fun say(x: Exchange, code: Int, text: String) = x.send(code, text.encodeToByteArray())
}

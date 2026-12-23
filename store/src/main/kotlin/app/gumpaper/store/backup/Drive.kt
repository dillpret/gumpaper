package app.gumpaper.store.backup

import app.gumpaper.store.SaveQueue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** Where Drive's short-lived access tokens come from. Both calls may block; neither may be made on the UI thread. */
interface DriveTokens {
    /** A usable token, or a [BackupException] with [Problem.SIGN_IN] when the owner has to agree first. */
    fun token(): String
    /** Drive refused [token]: the next [token] must be a new one. */
    fun forget(token: String)
}

/**
 * The few Google Drive calls backups need, over plain HTTPS (Drive API v3, `drive.file` access:
 * GumPaper sees only files it made itself). Not thread-safe.
 */
class Drive(
    private val tokens: DriveTokens,
    private val api: String = "https://www.googleapis.com",
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /** A file or folder; [props] are GumPaper's own labels on it, which nobody sees in Drive. */
    class Item(val id: String, val name: String, val bytes: Long, val createdAt: Long, val sha256: String?, val props: Map<String, String>)

    class About(val email: String?, val freeBytes: Long?)

    /** Whose Drive it is, and what is left of its room (null when Google sets no limit). */
    fun about(): About {
        val o = json(call("GET", "$api/drive/v3/about?fields=user(emailAddress),storageQuota(limit,usage)"))
        val q = o["storageQuota"] as? JsonObject
        val limit = q?.text("limit")?.toLongOrNull(); val used = q?.text("usage")?.toLongOrNull()
        return About((o["user"] as? JsonObject)?.text("emailAddress"), if (limit != null && used != null) (limit - used).coerceAtLeast(0) else null)
    }

    /** Everything not in Drive's bin that carries the label [key] = [value]. */
    fun find(key: String, value: String): List<Item> {
        val q = enc("appProperties has { key='${quoted(key)}' and value='${quoted(value)}' } and trashed = false")
        val out = ArrayList<Item>(); var page: String? = null
        do {
            val o = json(call("GET", "$api/drive/v3/files?q=$q&spaces=drive&pageSize=1000&fields=${enc("nextPageToken,files($FIELDS)")}" + (page?.let { "&pageToken=${enc(it)}" } ?: "")))
            o["files"]?.jsonArray?.forEach { out += item(it.jsonObject) }
            page = o.text("nextPageToken")
        } while (page != null)
        return out
    }

    fun createFolder(name: String, parent: String?, props: Map<String, String>): Item =
        item(json(call("POST", "$api/drive/v3/files?fields=${enc(FIELDS)}", metadata(name, FOLDER, parent, props))))

    fun delete(id: String) { call("DELETE", "$api/drive/v3/files/$id", gone = true) }

    // Uploads: one resumable session per file, so a dropped connection carries on where it stopped.

    /** Opens an upload of [bytes] bytes and returns its address, good for about a week. */
    fun startUpload(name: String, mime: String, parent: String, props: Map<String, String>, bytes: Long): String {
        val r = call("POST", "$api/upload/drive/v3/files?uploadType=resumable&fields=${enc(FIELDS)}", metadata(name, mime, parent, props),
            mapOf("X-Upload-Content-Type" to mime, "X-Upload-Content-Length" to "$bytes"))
        return r.header("Location") ?: throw BackupException(Problem.BUSY, "Drive gave no upload address")
    }

    /**
     * Sends [f] to the upload at [session] from wherever it got to, and returns the finished file,
     * or null when Drive no longer knows the upload and it has to be started again. [pause] runs
     * before every piece, [progress] after it.
     */
    fun upload(session: String, f: File, resumed: Boolean, pause: () -> Unit, progress: (Long) -> Unit): Item? {
        val total = f.length()
        var at = 0L; var ask = resumed; var tries = 0
        RandomAccessFile(f, "r").use { raf ->
            while (true) {
                pause()
                val r = try {
                    if (ask) send("PUT", session, ByteArray(0), mapOf("Content-Range" to "bytes */$total"), auth = false)
                    else {
                        val n = minOf(PIECE.toLong(), total - at).toInt()
                        val piece = ByteArray(n); raf.seek(at); raf.readFully(piece)
                        send("PUT", session, piece, mapOf("Content-Range" to if (total == 0L) "bytes */0" else "bytes $at-${at + n - 1}/$total"), auth = false)
                    }
                } catch (e: IOException) {
                    if (++tries > TRIES) throw BackupException(Problem.OFFLINE, "the connection dropped", e)
                    sleep(wait(tries)); ask = true; continue
                }
                when {
                    r.code == 200 || r.code == 201 -> { progress(total); return item(json(r)) }
                    r.code == 308 -> {
                        // Only what Drive says it has counts, not what was sent.
                        val has = r.header("Range")?.substringAfterLast('-')?.toLongOrNull()?.plus(1) ?: 0L
                        if (has > at) tries = 0 else if (!ask && ++tries > TRIES) throw BackupException(Problem.BUSY, "Drive takes no more of the file")
                        at = has; ask = false; progress(at)
                    }
                    r.code >= 500 || r.code == 429 || r.busy -> {
                        if (++tries > TRIES) throw BackupException(Problem.BUSY, "Drive answered ${r.code}")
                        sleep(wait(tries)); ask = true
                    }
                    r.reason == "storageQuotaExceeded" -> throw problem(r)
                    else -> return null
                }
            }
        }
    }

    /** Reads file [id] into [to], carrying on after the bytes already there. */
    fun download(id: String, to: File, bytes: Long, pause: () -> Unit, progress: (Long) -> Unit) {
        if (to.length() > bytes) to.delete()
        var tries = 0; var renewed = false
        while (to.length() < bytes || !to.exists()) {
            pause()
            val from = to.length()
            var token: String? = null
            try {
                token = tokens.token()
                val c = open("GET", "$api/drive/v3/files/$id?alt=media", if (from > 0) mapOf("Range" to "bytes=$from-") else emptyMap(), token)
                try {
                    val code = c.responseCode
                    if (code == 401 && !renewed) { renewed = true; tokens.forget(token); continue }
                    if (code !in 200..299) throw problem(answer(c, code))
                    RandomAccessFile(to, "rw").use { out ->
                        // An answer of 200 to a request for the rest is the whole file again.
                        if (code == 200) out.setLength(0) else out.seek(from)
                        val buf = ByteArray(1 shl 16); var since = 0
                        c.inputStream.use { i ->
                            while (true) {
                                val n = i.read(buf); if (n < 0) break
                                out.write(buf, 0, n); since += n
                                if (out.filePointer > bytes) throw BackupException(Problem.DAMAGED, "a file in Drive is longer than it was")
                                if (since >= PIECE) { since = 0; progress(out.filePointer); pause() }
                            }
                        }
                        progress(out.filePointer)
                    }
                    if (to.length() < bytes) throw IOException("cut short")
                } finally { c.disconnect() }
            } catch (e: IOException) {
                if (to.length() > from) tries = 0
                if (SaveQueue.isDiskFull(e)) throw BackupException(Problem.TABLET_FULL, "no room", e)
                if (++tries > TRIES) throw BackupException(Problem.OFFLINE, "the connection dropped", e)
                sleep(wait(tries))
            } catch (e: BackupException) {
                if (e.problem != Problem.BUSY || ++tries > TRIES) throw e
                sleep(wait(tries))
            }
        }
    }

    // Plumbing

    private class Answer(val code: Int, val body: String, val headers: Map<String, String>) {
        fun header(k: String) = headers[k.lowercase()]
        /** Google's one-word reason for a refusal. */
        val reason: String? by lazy {
            try {
                val e = Json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
                (e?.get("errors")?.jsonArray?.firstOrNull() as? JsonObject)?.text("reason") ?: e?.text("status")
            } catch (x: Exception) { null }
        }
        val busy get() = code == 403 && reason in setOf("userRateLimitExceeded", "rateLimitExceeded", "dailyLimitExceeded", "sharingRateLimitExceeded")
    }

    /** One call with a token; a stale token is renewed once, and a busy Drive tried a few times. */
    private fun call(method: String, url: String, body: ByteArray? = null, headers: Map<String, String> = emptyMap(), gone: Boolean = false): Answer {
        var renewed = false; var tries = 0
        while (true) {
            val token = tokens.token()
            val r = try { send(method, url, body, headers, auth = true, token = token) } catch (e: IOException) {
                if (++tries > TRIES) throw BackupException(Problem.OFFLINE, "no connection to Drive", e)
                sleep(wait(tries)); continue
            }
            when {
                r.code in 200..299 -> return r
                r.code == 404 && gone -> return r
                r.code == 401 && !renewed -> { renewed = true; tokens.forget(token) }
                (r.code >= 500 || r.code == 429 || r.busy) && ++tries <= TRIES -> sleep(wait(tries))
                else -> throw problem(r)
            }
        }
    }

    private fun problem(r: Answer): BackupException = when {
        r.code == 401 -> BackupException(Problem.SIGN_IN, "Drive refused the sign-in")
        r.reason == "storageQuotaExceeded" -> BackupException(Problem.DRIVE_FULL, "Drive is full")
        r.reason in setOf("accessNotConfigured", "SERVICE_DISABLED") -> BackupException(Problem.SETUP, "the Drive API is off for this app")
        r.reason in setOf("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT") -> BackupException(Problem.SIGN_IN, "Drive access was not granted")
        r.code >= 500 || r.code == 429 || r.busy -> BackupException(Problem.BUSY, "Drive answered ${r.code}")
        r.code == 404 -> BackupException(Problem.DAMAGED, "a file is no longer in Drive")
        else -> BackupException(Problem.OTHER, "Drive answered ${r.code} ${r.reason ?: ""}".trim())
    }

    private fun open(method: String, url: String, headers: Map<String, String>, token: String?): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 20_000; readTimeout = 60_000; useCaches = false
            // Drive answers a resumable upload with 308, which is not a redirect here.
            instanceFollowRedirects = method == "GET"
            setRequestProperty("Accept-Encoding", "identity")
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }

    private fun send(method: String, url: String, body: ByteArray?, headers: Map<String, String>, auth: Boolean, token: String? = null): Answer {
        val c = open(method, url, headers, if (auth) token else null)
        try {
            if (body != null) {
                c.doOutput = true
                if (auth) c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            return answer(c, c.responseCode)
        } finally { c.disconnect() }
    }

    private fun answer(c: HttpURLConnection, code: Int): Answer {
        val text = (if (code >= 400) c.errorStream else if (code == 308) null else c.inputStream)?.use { it.readBytes().decodeToString() } ?: ""
        return Answer(code, text, c.headerFields.filterKeys { it != null }.entries.associate { it.key.lowercase() to it.value.first() })
    }

    private fun metadata(name: String, mime: String, parent: String?, props: Map<String, String>): ByteArray = buildJsonObject {
        put("name", name); put("mimeType", mime)
        parent?.let { put("parents", buildJsonArray { add(it) }) }
        put("appProperties", buildJsonObject { props.forEach { (k, v) -> put(k, v) } })
    }.toString().encodeToByteArray()

    private fun json(r: Answer): JsonObject = try { Json.parseToJsonElement(r.body).jsonObject } catch (e: Exception) { throw BackupException(Problem.BUSY, "Drive's answer made no sense", e) }

    private fun item(o: JsonObject) = Item(o.text("id") ?: "", o.text("name") ?: "", o.text("size")?.toLongOrNull() ?: 0L,
        o.text("createdTime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L, o.text("sha256Checksum"),
        (o["appProperties"] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: "" } ?: emptyMap())

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        /** One piece of an upload: a multiple of 256 KB, small enough to stop quickly when the pen comes down. */
        const val PIECE = 1 shl 20
        private const val TRIES = 4
        private const val FIELDS = "id,name,size,createdTime,sha256Checksum,appProperties"
        private fun wait(tries: Int) = 1000L shl (tries - 1)
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun quoted(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
        private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}

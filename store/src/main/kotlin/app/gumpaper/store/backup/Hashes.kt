package app.gumpaper.store.backup

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

object Hashes {
    private val HASH = Regex("[0-9a-f]{64}")
    fun isHash(s: String) = HASH.matches(s)

    internal fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

    fun ofText(s: String): String = hex(MessageDigest.getInstance("SHA-256").apply { update(s.encodeToByteArray()) })

    /** SHA-256 of [f]; [pause] is called every megabyte or so, so hashing gives way to writing (BACKUP-04). */
    fun of(f: File, pause: () -> Unit = {}): String = of(f.inputStream(), pause)

    /** The same for a whole stream, which is closed. */
    fun of(from: InputStream, pause: () -> Unit = {}): String {
        val d = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16); var since = 0
        from.use { i ->
            while (true) {
                val n = i.read(buf); if (n < 0) break
                d.update(buf, 0, n)
                since += n; if (since >= 1 shl 20) { since = 0; pause() }
            }
        }
        return hex(d)
    }
}

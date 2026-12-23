package app.gumpaper.store.backup

import app.gumpaper.core.Id
import app.gumpaper.store.Db
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.Schema
import app.gumpaper.store.Store
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** What a restore needs from the app around it. */
interface RestoreHost {
    fun open(db: File): Db
    fun picture(bag: Id, hash: String): File
    fun pause()
    /** Free room on the tablet, in bytes. */
    fun room(): Long
}

/**
 * Takes a backup file as far as it can go without touching the bag in use (BACKUP-07): copies it
 * into [swap]'s waiting place, checks everything in it against its list, opens the database, checks
 * and upgrades it there, and makes sure every picture is at hand. Only then can it be handed to
 * [DataSwap], which trades it for the bag in use at the next start. Anything wrong before that
 * throws, with nothing changed.
 */
class RestoreFile(private val host: RestoreHost, private val swap: DataSwap) {
    /** Reads and checks the backup in [from], of [size] bytes when that is known. */
    fun read(from: () -> InputStream, size: Long?, progress: (Long, Long) -> Unit = { _, _ -> }): Manifest {
        val dir = swap.waiting
        dir.deleteRecursively(); dir.mkdirs()
        var whole = false
        try {
            if (size != null && host.room() < size * 2 + BackupFile.SPARE) throw BackupException(Problem.TABLET_FULL, "no room for the backup")
            val file = File(dir, "backup.zip")
            fetch(from, file, size, progress)
            val m = try { ZipFile(file).use { unpack(it, dir) } } catch (e: ZipException) { throw BackupException(Problem.DAMAGED, "the file does not open as a backup", e) }
            file.delete()
            whole = true
            return m
        } catch (e: IOException) {
            throw BackupException(if (SaveQueue.isDiskFull(e)) Problem.TABLET_FULL else Problem.OTHER, "cannot keep the backup", e)
        } finally { if (!whole) dir.deleteRecursively() }
    }

    private fun fetch(from: () -> InputStream, to: File, size: Long?, progress: (Long, Long) -> Unit) {
        val i = try { from() } catch (e: Exception) { throw BackupException(Problem.PLACE, "the file cannot be opened", e) }
        i.use { to.outputStream().use { o ->
            val buf = ByteArray(1 shl 16); var all = 0L; var since = 0
            while (true) {
                val n = try { i.read(buf) } catch (e: IOException) { throw BackupException(Problem.PLACE, "the file stopped halfway", e) }
                if (n < 0) break
                o.write(buf, 0, n); all += n; since += n
                if (since >= 1 shl 20) { since = 0; progress(all, size ?: 0); host.pause() }
            }
        } }
    }

    /** Takes entries only by the names it expects, so nothing in the file can land anywhere else. */
    private fun unpack(zip: ZipFile, dir: File): Manifest {
        fun entry(name: String, limit: Long) = zip.getEntry(name)?.also { if (it.size > limit) throw BackupException(Problem.DAMAGED, "$name is not the size it should be") }
            ?: throw BackupException(Problem.DAMAGED, "there is no $name in the file")
        fun text(name: String) = zip.getInputStream(entry(name, 64L shl 20)).use { it.readBytes().decodeToString() }
        fun take(name: String, to: File, bytes: Long, sha: String) {
            val e = entry(name, bytes)
            to.outputStream().use { o -> zip.getInputStream(e).use { i ->
                val buf = ByteArray(1 shl 16); var all = 0L
                while (true) { val n = i.read(buf); if (n < 0) break; all += n; if (all > bytes) throw BackupException(Problem.DAMAGED, "$name is too long"); o.write(buf, 0, n) }
            } }
            if (Hashes.of(to, host::pause) != sha) throw BackupException(Problem.DAMAGED, "$name is not what was backed up")
        }

        val m = Manifest.decode(text(BackupFile.LIST))
        if (m.schema > Schema.migrator.latest) throw BackupException(Problem.NEWER, "schema ${m.schema}")
        host.pause()
        val db = File(dir, DataSwap.DATABASE)
        take(BackupFile.DATABASE, db, m.dbBytes, m.dbSha)
        val settings = text(BackupFile.SETTINGS)
        if (Hashes.ofText(settings) != m.settingsSha) throw BackupException(Problem.DAMAGED, "the settings are not what was backed up")
        File(dir, DataSwap.SETTINGS).writeText(settings)

        val listed = check(db)
        val missing = m.missing.toHashSet()
        val known = m.pictures.associateBy { it.hash }
        // One picture may be in several bags: each bag has its own file.
        for ((hash, bags) in listed.distinct().groupBy({ it.second }, { it.first })) {
            host.pause()
            if (hash in missing) continue
            val p = known[hash] ?: throw BackupException(Problem.DAMAGED, "a picture is not in the list")
            val lacking = bags.filter { b -> host.picture(b, hash).let { f -> !(f.isFile && f.length() == p.bytes && Hashes.of(f, host::pause) == hash) } }
            if (lacking.isEmpty()) continue
            val first = swap.waitingPicture(lacking.first(), hash).also { it.parentFile!!.mkdirs() }
            take(BackupFile.PICTURES + p.name, first, p.bytes, hash)
            DataSwap.sync(first)
            for (b in lacking.drop(1)) first.copyTo(swap.waitingPicture(b, hash).also { it.parentFile!!.mkdirs() })
        }
        return m
    }

    /** Opens the database, checks and upgrades it where it lies, and lists its pictures. */
    private fun check(file: File): List<Pair<Id, String>> {
        val db = try { host.open(file) } catch (e: Exception) { throw BackupException(Problem.DAMAGED, "the database does not open", e) }
        try {
            if (db.query("PRAGMA integrity_check(1)") { it.string(0) }.firstOrNull() != "ok") throw BackupException(Problem.DAMAGED, "the database fails its check")
            Schema.migrator.migrate(db) { from -> File(swap.waiting, "before-v$from.db").apply { delete() }.path }
            swap.waiting.listFiles { f -> f.name.startsWith("before-v") }?.forEach { it.delete() }
            val store = Store(db)
            return store.bags().flatMap { b -> store.pictures(b.id).map { b.id to it.hash } }.onEach { if (!Hashes.isHash(it.second)) throw BackupException(Problem.DAMAGED, "a picture has no proper name") }
        } catch (e: BackupException) { throw e } catch (e: Exception) { throw BackupException(Problem.DAMAGED, "the database cannot be read", e) } finally { db.close() }
    }
}

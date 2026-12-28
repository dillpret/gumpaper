package app.gumpaper.store.backup

import app.gumpaper.core.Id
import app.gumpaper.core.model.Picture
import app.gumpaper.store.Db
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.Store
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.time.ZoneId
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What a backup needs from the app around it. */
interface BackupHost {
    val app: String
    val appVersion: String
    /** What the owner calls this tablet. */
    val device: String
    val zone: ZoneId get() = ZoneId.systemDefault()

    /** Saves what is waiting, then writes a consistent copy of the database to [to] while the app stays usable (BACKUP-04). */
    fun copyDatabase(to: File)
    fun open(db: File): Db
    /** The app-wide choices kept outside the database. */
    fun settings(): String
    fun picture(bag: Id, hash: String): File
    /** Free room on the tablet, in bytes. */
    fun room(): Long

    /** Called between small steps of work: waits while the owner is writing, and throws [BackupStopped] when it is time to stop. */
    fun pause()
}

/**
 * Makes a backup (BACKUP-02): one ordinary zip file with the whole bag in it. It is put together
 * and finished on the tablet first, in [work], so that whatever goes wrong while reading the bag
 * never reaches the place where backups are kept.
 */
class BackupFile(private val host: BackupHost, private val work: File, private val clock: () -> Long = System::currentTimeMillis) {
    /** A finished backup in [file]; [sha] is of the whole file, to see that it arrives whole. */
    class Made(val file: File, val sha: String, val manifest: Manifest)

    /**
     * Puts the backup together, or answers null when the bag is just as it was in the backup whose
     * [Manifest.content] was [last]. [progress] gets bytes done and bytes to do.
     */
    fun make(last: String? = null, progress: (Long, Long) -> Unit = { _, _ -> }): Made? {
        host.pause()
        clear(); work.mkdirs()
        val now = clock()
        val db = File(work, "gumpaper.db"); val zip = File(work, "backup.zip")
        var whole = false
        try {
            host.copyDatabase(db)
            host.pause()
            val schema: Int; val listed: List<Picture>
            val store = Store(host.open(db))
            try {
                // A damaged database must never take the place of a good backup.
                val check = store.db.query("PRAGMA quick_check(1)") { it.string(0) }.firstOrNull()
                if (check != "ok") throw BackupException(Problem.BAG_DAMAGED, "the saved data fails its check: $check")
                schema = store.db.userVersion
                listed = store.bags().flatMap { store.pictures(it.id) }
            } finally { store.db.close() }
            val settings = host.settings()
            val dbSha = Hashes.of(db, host::pause)
            // The same picture may be in several bags, and goes in once (IMPORT-02).
            val files = listed.groupBy({ it.hash }, { host.picture(it.bag, it.hash) })
            val pictures = listed.distinctBy { it.hash }
            val total = db.length() + pictures.sumOf { it.bytes }
            if (host.room() < total + SPARE) throw BackupException(Problem.TABLET_FULL, "no room for the backup")

            var done = 0L
            val here = ArrayList<Manifest.Pic>(); val missing = ArrayList<String>()
            // Its name is its content, so a file that was swapped or damaged is never kept as this picture.
            val good = pictures.associate { p -> p.hash to files.getValue(p.hash).firstOrNull { it.isFile && it.length() == p.bytes && Hashes.of(it, host::pause) == p.hash } }
            for (p in pictures) if (good[p.hash] == null) missing += p.hash else here += Manifest.Pic(p.hash, p.bytes, Manifest.pictureName(p.hash, p.addedAt, p.mime, host.zone))
            val m = Manifest(now, host.app, host.appVersion, host.device, schema, dbSha, db.length(), Hashes.ofText(settings), here, missing)
            if (m.content == last) return null

            val digest = MessageDigest.getInstance("SHA-256")
            ZipOutputStream(java.security.DigestOutputStream(zip.outputStream().buffered(), digest)).use { z ->
                z.setLevel(Deflater.BEST_SPEED + 2)
                fun add(name: String, f: File) {
                    z.putNextEntry(ZipEntry(name))
                    copy(f, z, host::pause) { progress(done + it, total) }
                    z.closeEntry(); done += f.length()
                }
                add(DATABASE, db)
                z.putNextEntry(ZipEntry(SETTINGS)); z.write(settings.encodeToByteArray()); z.closeEntry()
                // Photos are packed already: doing it again costs time and gains nothing.
                z.setLevel(Deflater.NO_COMPRESSION)
                for (p in here) add(PICTURES + p.name, good.getValue(p.hash)!!)
                z.putNextEntry(ZipEntry(LIST)); z.write(m.encode().encodeToByteArray()); z.closeEntry()
            }
            whole = true
            return Made(zip, Hashes.hex(digest), m)
        } catch (e: BackupException) { throw e } catch (e: BackupStopped) { throw e } catch (e: Exception) {
            throw BackupException(if (SaveQueue.isDiskFull(e)) Problem.TABLET_FULL else Problem.OTHER, "cannot make the backup", e)
        } finally {
            listOf("", "-wal", "-shm", "-journal").forEach { File(work, "gumpaper.db$it").delete() }
            if (!whole) zip.delete()
        }
    }

    fun clear() { work.deleteRecursively() }

    companion object {
        const val DATABASE = "gumpaper.db"
        const val SETTINGS = "settings.json"
        const val PICTURES = "pictures/"
        const val LIST = "gumpaper-backup.json"
        internal const val SPARE = 50L shl 20

        /** Copies [f] to [to] in small steps with [pause] between them; [progress] gets the bytes copied so far. */
        @Throws(IOException::class)
        fun copy(f: File, to: OutputStream, pause: () -> Unit = {}, progress: (Long) -> Unit = {}) = f.inputStream().use { i ->
            val buf = ByteArray(1 shl 16); var all = 0L; var since = 0
            while (true) {
                val n = i.read(buf); if (n < 0) break
                to.write(buf, 0, n); all += n; since += n
                if (since >= 1 shl 20) { since = 0; progress(all); pause() }
            }
            progress(all)
        }
    }
}

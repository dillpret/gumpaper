package app.gumpaper.store.backup

import app.gumpaper.core.Id
import app.gumpaper.store.Db
import app.gumpaper.store.Schema
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.Store
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/** What a restore needs from the app around it. */
interface RestoreHost {
    val app: String
    fun open(db: File): Db
    fun picture(bag: Id, hash: String): File
    fun pause()
    /** Free room on the tablet, in bytes. */
    fun room(): Long
}

/**
 * Brings a restore point back as far as it can go without touching the bag in use (BACKUP-07):
 * downloads it into [swap]'s waiting place, checks every byte against its list, opens the
 * database, checks and upgrades it there, and makes sure every picture is at hand. Only then is
 * it handed to [DataSwap], which trades it for the bag in use at the next start. Anything wrong
 * before that throws, with nothing changed.
 */
class RestoreRun(private val drive: Drive, private val host: RestoreHost, private val swap: DataSwap) {
    /** Every complete restore point, newest first, of this and any other tablet (BACKUP-06). */
    fun points(): List<RestorePoint> = DriveShelf(drive, host.app).points

    /** Downloads and checks [p]. What an earlier, stopped try already fetched is used again. */
    fun fetch(p: RestorePoint, progress: (Long, Long) -> Unit = { _, _ -> }) {
        if (p.schema > Schema.migrator.latest) throw BackupException(Problem.NEWER, "schema ${p.schema}")
        val dir = swap.waiting
        val tag = File(dir, "point.txt")
        if (!tag.isFile || tag.readText() != p.point) { dir.deleteRecursively(); dir.mkdirs(); tag.writeText(p.point) }
        try {
            val list = File(dir, "list.json").apply { delete() }
            drive.download(p.list.id, list, p.list.bytes, host::pause) {}
            val m = Manifest.decode(list.readText())
            if (m.point != p.point || m.archiveBytes != p.archive.bytes) throw BackupException(Problem.DAMAGED, "the list and the archive do not belong together")
            if (m.schema > Schema.migrator.latest) throw BackupException(Problem.NEWER, "schema ${m.schema}")
            val zip = File(dir, "archive.zip")
            val pictures = m.pictures.sumOf { it.bytes }
            val total = m.archiveBytes + pictures
            val have = zip.length() + File(dir, DataSwap.PICTURES).walk().filter { it.isFile }.sumOf { it.length() }
            if (host.room() < total - have + m.dbBytes * 2 + SPARE) {
                // Pictures already on the tablet are not fetched again, so count exactly before giving up.
                if (host.room() < m.archiveBytes - zip.length() + m.dbBytes * 2 + SPARE) throw BackupException(Problem.TABLET_FULL, "no room for the restore point")
            }
            drive.download(p.archive.id, zip, m.archiveBytes, host::pause) { progress(it, total) }
            if (Hashes.of(zip, host::pause) != m.archiveSha) { zip.delete(); throw BackupException(Problem.DAMAGED, "the archive is not what was backed up") }
            unpack(zip, dir)
            val db = File(dir, DataSwap.DATABASE)
            if (Hashes.of(db, host::pause) != m.dbSha) throw BackupException(Problem.DAMAGED, "the database is not what was backed up")
            if (Hashes.ofText(File(dir, DataSwap.SETTINGS).readText()) != m.settingsSha) throw BackupException(Problem.DAMAGED, "the settings are not what was backed up")

            val listed = check(db)
            val missing = m.missing.toHashSet()
            val files = lazy { DriveShelf(drive, host.app).whole() }
            val sizes = m.pictures.associate { it.hash to it.bytes }
            var done = m.archiveBytes
            // One picture may be in several bags: each bag has its own file, fetched only once.
            for ((hash, bags) in listed.distinct().groupBy({ it.second }, { it.first })) {
                host.pause()
                if (hash in missing) continue
                val bytes = sizes[hash] ?: throw BackupException(Problem.DAMAGED, "a picture is not in the list")
                val lacking = bags.filter { b -> !same(host.picture(b, hash), bytes, hash) }
                val first = lacking.firstOrNull()?.let { swap.waitingPicture(it, hash) }
                if (first != null) {
                    first.parentFile!!.mkdirs()
                    if (!same(first, bytes, hash)) {
                        first.delete()
                        val part = File(dir, "picture.part").apply { delete() }
                        val remote = files.value[hash] ?: throw BackupException(Problem.DAMAGED, "a picture is no longer in Drive")
                        drive.download(remote.id, part, bytes, host::pause) { progress(done + it, total) }
                        if (Hashes.of(part) != hash) { part.delete(); throw BackupException(Problem.DAMAGED, "a picture is not what was backed up") }
                        DataSwap.sync(part)
                        if (!part.renameTo(first)) throw BackupException(Problem.TABLET_FULL, "cannot keep a picture")
                    }
                    for (b in lacking.drop(1)) swap.waitingPicture(b, hash).let { f -> f.parentFile!!.mkdirs(); if (!same(f, bytes, hash)) first.copyTo(f, overwrite = true) }
                }
                done += bytes
                progress(done, total)
            }
            zip.delete(); list.delete()
        } catch (e: BackupException) {
            // A bad download is not worth carrying on from; a dropped one is.
            if (e.problem == Problem.DAMAGED || e.problem == Problem.NEWER) dir.deleteRecursively()
            throw e
        } catch (e: IOException) {
            throw BackupException(if (SaveQueue.isDiskFull(e)) Problem.TABLET_FULL else Problem.OTHER, "cannot keep the restore point", e)
        }
    }

    /** Opens the fetched database, checks and upgrades it where it lies, and lists its pictures. */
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

    private fun same(f: File, bytes: Long, hash: String) = f.isFile && f.length() == bytes && Hashes.of(f, host::pause) == hash

    /** Takes only the two files an archive has, by name, so nothing in it can land anywhere else. */
    private fun unpack(zip: File, dir: File) {
        val want = mapOf(BackupRun.DATABASE to DataSwap.DATABASE, BackupRun.SETTINGS to DataSwap.SETTINGS)
        DataSwap.DB_FILES.forEach { File(dir, it).delete() }
        try {
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = want[e.name] ?: continue
                    File(dir, name).outputStream().use { z.copyTo(it) }
                }
            }
        } catch (e: java.util.zip.ZipException) { throw BackupException(Problem.DAMAGED, "the archive does not open", e) }
        if (want.values.any { !File(dir, it).isFile }) throw BackupException(Problem.DAMAGED, "the archive is incomplete")
    }

    private companion object { const val SPARE = 50L shl 20 }
}

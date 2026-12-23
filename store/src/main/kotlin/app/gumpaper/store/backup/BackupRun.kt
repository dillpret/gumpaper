package app.gumpaper.store.backup

import app.gumpaper.core.Id
import app.gumpaper.store.Db
import app.gumpaper.store.Store
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.ZoneId
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What a backup needs from the app around it. */
interface BackupHost {
    /** The application id: each app has its own folder in Drive. */
    val app: String
    val appVersion: String
    /** What the owner calls this tablet, shown beside its restore points. */
    val device: String
    /** This installation, made up once and never backed up. */
    val set: String
    val zone: ZoneId get() = ZoneId.systemDefault()

    /** Saves what is waiting, then writes a consistent copy of the database to [to] while the app stays usable (BACKUP-04). */
    fun copyDatabase(to: File)
    fun open(db: File): Db
    /** The app-wide choices kept outside the database. */
    fun settings(): String
    fun picture(bag: Id, hash: String): File

    /** Called between small steps of work: waits while the owner is writing, and throws [BackupStopped] when it is time to stop. */
    fun pause()
}

sealed interface BackupResult {
    /** A new restore point is complete in Drive. [missing] pictures were already gone from the tablet. */
    class Done(val manifest: Manifest, val uploadedPictures: Int, val missing: Int) : BackupResult
    /** The newest restore point already holds everything as it is now; it is from [since]. */
    class NothingNew(val since: Long) : BackupResult
}

/**
 * Makes one restore point (BACKUP-02): a consistent copy of the database and settings in one
 * archive, the pictures Drive does not have yet, then the archive, and last of all its list,
 * which is what makes it count. Old restore points are tidied away only after that (BACKUP-07).
 *
 * The archive being sent and the address it is sent to are kept in [work], so after the app is
 * closed, or the Wi-Fi drops, the next run carries on with the same copy. Not thread-safe, and
 * only one may use [work] at a time.
 */
class BackupRun(private val drive: Drive, private val host: BackupHost, private val work: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val archive = File(work, "archive.zip")
    private val listFile = File(work, "list.json")
    private val session = File(work, "upload.json")

    /** True while a copy that was not completely sent is waiting. */
    val unfinished: Boolean get() = listFile.isFile && archive.isFile

    /**
     * Runs to the end or throws. A waiting copy younger than [carryOnMs] is sent rather than a new
     * one made. [progress] gets bytes sent and bytes to send.
     */
    fun run(carryOnMs: Long, progress: (Long, Long) -> Unit = { _, _ -> }): BackupResult {
        host.pause()
        val shelf = DriveShelf(drive, host.app)
        val kept = waiting()?.takeIf { clock() - it.createdAt in 0..carryOnMs && it.set == host.set }
        val m = kept ?: run {
            val fresh = copy()
            shelf.points.firstOrNull { it.set == host.set }?.let { last ->
                if (last.content == fresh.content && fresh.missing.isEmpty() && fresh.pictures.all { it.hash in shelf.whole() }) { forget(); return BackupResult.NothingNew(last.createdAt) }
            }
            fresh
        }
        // Already complete when only the word of it was lost last time.
        shelf.points.firstOrNull { it.point == m.point }?.let { tidy(shelf, m); forget(); return BackupResult.Done(m, 0, m.missing.size) }

        val there = shelf.whole()
        val send = m.pictures.filter { it.hash !in there }
        val needsArchive = shelf.archives.none { it.props[Labels.POINT] == m.point }
        val total = send.sumOf { it.bytes } + if (needsArchive) m.archiveBytes else 0L
        var sent = 0L
        progress(0, total)
        val gone = ArrayList<String>()
        for (p in send) {
            host.pause()
            // Its name is its content, so a file that was swapped or damaged is never sent as this picture.
            val f = files[p.hash]?.firstOrNull { it.isFile && it.length() == p.bytes && Hashes.of(it, host::pause) == p.hash }
            if (f == null) gone += p.hash
            else put(f, p.hash, p.name, mimeOf(p.name), shelf.pictureFolder, p.hash, mapOf(Labels.KIND to Labels.PICTURE, Labels.HASH to p.hash)) { progress(sent + it, total) }
            sent += p.bytes
        }
        if (needsArchive) {
            if (Hashes.of(archive, host::pause) != m.archiveSha) { forget(); throw BackupException(Problem.OTHER, "the waiting copy was damaged") }
            put(archive, m.point, "${m.name}.zip", "application/zip", shelf.home, m.archiveSha,
                mapOf(Labels.KIND to Labels.ARCHIVE, Labels.POINT to m.point, Labels.SET to host.set)) { progress(sent + it, total) }
        }
        val done = if (gone.isEmpty()) m else m.copy(pictures = m.pictures.filter { it.hash !in gone }, missing = m.missing + gone)
        val list = File(work, "list-to-send.json").apply { writeText(done.encode()) }
        put(list, m.point + "-list", "${m.name}.json", "application/json", shelf.home, Hashes.of(list), mapOf(
            Labels.KIND to Labels.LIST, Labels.POINT to m.point, Labels.SET to host.set, Labels.AT to "${m.createdAt}", Labels.DEVICE to short(m.device),
            Labels.SCHEMA to "${m.schema}", Labels.CONTENT to m.content, Labels.COUNT to "${done.pictures.size}", Labels.ROOM to "${m.archiveBytes + done.pictures.sumOf { it.bytes }}")) {}
        forget()
        // The backup is made; a hiccup while tidying up is put right by the next one.
        try { tidy(DriveShelf(drive, host.app), done) } catch (e: BackupException) { }
        return BackupResult.Done(done, send.size - gone.size, done.missing.size)
    }

    /** Where each picture of the copy lies on the tablet: the same picture may be in several bags. */
    private var files: Map<String, List<File>> = emptyMap()

    private fun waiting(): Manifest? {
        if (!unfinished) return null
        val m = try { Manifest.decode(listFile.readText()) } catch (e: BackupException) { return null }
        val bags = File(work, "places.txt").takeIf { it.isFile }?.readLines() ?: return null
        files = bags.mapNotNull { l -> l.split(' ').takeIf { it.size == 2 } }.groupBy({ it[1] }, { host.picture(Id.parse(it[0]), it[1]) })
        return m
    }

    /** Copies everything as it is now into [work]. */
    private fun copy(): Manifest {
        forget(); work.mkdirs()
        val now = clock()
        val db = File(work, "gumpaper.db")
        try {
            try { host.copyDatabase(db) } catch (e: BackupException) { throw e } catch (e: Exception) { throw full(e) }
            host.pause()
            val store = Store(host.open(db))
            val schema: Int; val listed: List<app.gumpaper.core.model.Picture>
            try {
                // A damaged database must never push the good restore points out.
                val check = store.db.query("PRAGMA quick_check(1)") { it.string(0) }.firstOrNull()
                if (check != "ok") throw BackupException(Problem.UNSAVED, "the saved data fails its check: $check")
                schema = store.db.userVersion
                listed = store.bags().flatMap { store.pictures(it.id) }
            } finally { store.db.close() }
            files = listed.groupBy({ it.hash }, { host.picture(it.bag, it.hash) })
            File(work, "places.txt").writeText(listed.joinToString("\n") { "${it.bag} ${it.hash}" })
            val (here, missing) = listed.distinctBy { it.hash }.partition { p -> files.getValue(p.hash).any { it.isFile && it.length() == p.bytes } }
            val settings = host.settings()
            val dbSha = Hashes.of(db, host::pause); val dbBytes = db.length()
            try { zip(db, settings) } catch (e: java.io.IOException) { throw full(e) }
            val m = Manifest(UUID.randomUUID().toString(), host.set, Manifest.nameAt(now, host.zone), now, host.app, host.appVersion, host.device, schema,
                Hashes.of(archive, host::pause), archive.length(), dbSha, dbBytes, Hashes.ofText(settings),
                here.map { Manifest.Pic(it.hash, it.bytes, Manifest.pictureName(it.hash, it.addedAt, it.mime, host.zone)) }, missing.map { it.hash })
            // Written last and whole: a copy with its list is a finished copy.
            val part = File(work, "list.part"); part.writeText(m.encode())
            if (!part.renameTo(listFile)) throw BackupException(Problem.TABLET_FULL, "cannot keep the copy")
            return m
        } finally { listOf("", "-wal", "-shm", "-journal").forEach { File(work, "gumpaper.db$it").delete() } }
    }

    private fun full(e: Exception) = if (app.gumpaper.store.SaveQueue.isDiskFull(e)) BackupException(Problem.TABLET_FULL, "no room for the copy", e) else BackupException(Problem.OTHER, "cannot copy the database", e)

    private fun zip(db: File, settings: String) {
        ZipOutputStream(archive.outputStream().buffered()).use { z ->
            z.setLevel(Deflater.BEST_SPEED + 2)
            z.putNextEntry(ZipEntry(DATABASE)); val buf = ByteArray(1 shl 16); var since = 0
            db.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; z.write(buf, 0, n); since += n; if (since >= 1 shl 20) { since = 0; host.pause() } } }
            z.closeEntry()
            z.putNextEntry(ZipEntry(SETTINGS)); z.write(settings.encodeToByteArray()); z.closeEntry()
        }
    }

    /** Uploads [f], carrying on the upload it was in the middle of, and checks that Drive has it whole. */
    private fun put(f: File, key: String, name: String, mime: String, parent: String, sha: String, props: Map<String, String>, progress: (Long) -> Unit) {
        var address = session.takeIf { it.isFile }?.let { s ->
            try { Json.parseToJsonElement(s.readText()).jsonObject.takeIf { it["key"]?.jsonPrimitive?.content == key }?.get("address")?.jsonPrimitive?.content } catch (e: Exception) { null }
        }
        var resumed = address != null
        repeat(3) {
            val to = address ?: drive.startUpload(name, mime, parent, props + (Labels.APP to host.app), f.length()).also { a ->
                session.writeText(buildJsonObject { put("key", key); put("address", a) }.toString()); resumed = false
            }
            val made = drive.upload(to, f, resumed, host::pause, progress)
            if (made != null) {
                session.delete()
                if (made.bytes == f.length() && (made.sha256 == null || made.sha256 == sha)) return
                drive.delete(made.id)
            }
            address = null
        }
        throw BackupException(Problem.BUSY, "Drive did not keep $name whole")
    }

    private fun forget() { listOf(archive, listFile, session, File(work, "places.txt"), File(work, "list-to-send.json"), File(work, "list.part")).forEach { it.delete() } }

    /**
     * BACKUP-07: this installation's older restore points beyond the ones to keep, then whatever
     * no restore point of any installation needs. Things less than a week old stay, as they may
     * belong to a backup still on its way from another tablet.
     */
    private fun tidy(shelf: DriveShelf, latest: Manifest) {
        val mine = shelf.points.filter { it.set == host.set }
        val keep = Retention.keep(mine.map { it.createdAt } + latest.createdAt, host.zone)
        val drop = mine.filter { it.createdAt !in keep && it.point != latest.point }
        // The list goes first: without it the rest is not a restore point any more.
        for (p in drop) { host.pause(); drive.delete(p.list.id); drive.delete(p.archive.id) }

        val old = clock() - UNCLAIMED_MS
        val left = shelf.points - drop.toSet()
        val points = left.mapTo(HashSet()) { it.point } + latest.point
        // An archive whose list is there but could not be matched is left alone.
        val listed = shelf.lists.mapNotNullTo(HashSet()) { it.props[Labels.POINT] }
        for (a in shelf.archives) if (a.createdAt < old && a.props[Labels.POINT] !in points && a.props[Labels.POINT] !in listed) { host.pause(); drive.delete(a.id) }

        val now = latest.pictures.mapTo(HashSet()) { it.hash }
        val spare = shelf.pictures.filter { it.createdAt < old && it.props[Labels.HASH] !in now }
        if (spare.isEmpty()) return
        val needed = HashSet(now)
        // Every remaining list is read; if one can't be, nothing is thrown away.
        for (l in shelf.lists) if (drop.none { it.list.id == l.id } && l.props[Labels.POINT] != latest.point) {
            val f = File(work.apply { mkdirs() }, "other-list.json").apply { delete() }
            try {
                drive.download(l.id, f, l.bytes, host::pause) {}
                Manifest.decode(f.readText()).pictures.forEach { needed += it.hash }
            } finally { f.delete() }
        }
        for (p in spare) if (p.props[Labels.HASH] !in needed) { host.pause(); drive.delete(p.id) }
    }

    companion object {
        internal const val DATABASE = "gumpaper.db"
        internal const val SETTINGS = "settings.json"
        private const val UNCLAIMED_MS = 7 * 24 * 3_600_000L

        private fun mimeOf(name: String) = when (name.substringAfterLast('.')) { "jpg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; else -> "application/octet-stream" }

        /** Drive allows 124 bytes for a label and its value together. */
        private fun short(s: String): String { var t = s.take(80); while (t.encodeToByteArray().size > 100) t = t.dropLast(1); return t }
    }
}

package app.gumpaper.store.backup

import app.gumpaper.core.Id
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Trades the data in use for a checked copy waiting beside it (BACKUP-07), when the app starts and
 * before anything has opened the database. Files are only ever renamed, one at a time, and a small
 * note says how far the trade has come, so being killed at any point is put right at the next
 * start: either the restore is complete or everything is back as it was.
 *
 * What was in use becomes the safety copy, with the same shape, so it can be traded back later.
 * Pictures are never moved out: they are named by content and never change, so both copies share
 * the ones already here, and [sweep] removes what neither lists once the safety copy is gone.
 */
class DataSwap(private val live: File, private val picture: (Id, String) -> File) {
    private val home = File(live, "restore")
    /** Where a backup is unpacked and checked. */
    val waiting = File(home, "waiting")
    private val safety = File(home, "safety")
    private val note = File(home, "step.txt")

    fun waitingPicture(bag: Id, hash: String) = File(waiting, "$PICTURES/$bag/$hash")

    sealed interface Outcome {
        /** There was nothing to trade. */
        data object None : Outcome
        data object Restored : Outcome
        /** The copy did not open, or the app was stopped while trying it; everything is as it was before. */
        class PutBack(val why: String) : Outcome
    }

    /**
     * Asks for the trade at the next start. [settings] are the app-wide choices in use now and
     * [pictures] those the bag in use lists, kept with the safety copy. The last safety copy goes.
     * [offer] is false when what was in use is an empty bag nobody will want back.
     */
    fun ready(settings: String, pictures: Collection<String>, now: Long, offer: Boolean = true) {
        check(File(waiting, DATABASE).isFile) { "nothing is waiting" }
        sync(File(waiting, DATABASE))
        home.mkdirs(); safety.deleteRecursively(); safety.mkdirs()
        File(safety, SETTINGS).writeText(settings)
        File(safety, "pictures.txt").writeText(pictures.joinToString("\n"))
        if (offer) File(safety, "made.txt").writeText("$now")
        step(READY)
    }

    /** Asks for the safety copy back, in the same way. */
    fun readyToGoBack(settings: String, pictures: Collection<String>, now: Long) {
        check(safetyMadeAt != null) { "there is no safety copy" }
        waiting.deleteRecursively()
        check(safety.renameTo(waiting)) { "cannot take the safety copy" }
        ready(settings, pictures, now)
    }

    /** When the safety copy was made, or null when there is none. */
    val safetyMadeAt: Long? get() = if (!note.exists() && File(safety, DATABASE).isFile) File(safety, "made.txt").takeIf { it.isFile }?.readText()?.toLongOrNull() else null

    /** The pictures the safety copy needs: their files must not be deleted while it exists (IMPORT-05). */
    val safetyPictures: Set<String> get() = if (safetyMadeAt == null) emptySet() else File(safety, "pictures.txt").takeIf { it.isFile }?.readLines()?.toSet() ?: emptySet()

    fun dropSafety() { if (!note.exists()) safety.deleteRecursively() }

    val pending: Boolean get() = note.exists()

    /**
     * Carries out or finishes a trade. [tryOut] opens the database now in use, checks it and closes
     * it again, or throws; [settings] applies a set of app-wide choices, and may be called twice.
     */
    fun finish(tryOut: (File) -> Unit, settings: (String) -> Unit): Outcome {
        // A backup that was read but never agreed to is not kept.
        if (!note.exists()) { waiting.deleteRecursively(); return Outcome.None }
        var why = "GumPaper was closed while it was opening the restored bag"
        while (true) when (val at = note.readText()) {
            READY -> {
                for (n in DB_FILES) move(File(live, n), File(safety, n))
                step(OUT)
            }
            OUT -> {
                File(waiting, PICTURES).walk().filter { it.isFile }.forEach { f ->
                    val to = picture(Id.parse(f.parentFile!!.name), f.name)
                    to.parentFile!!.mkdirs(); move(f, to)
                }
                for (n in DB_FILES) move(File(waiting, n), File(live, n))
                step(IN)
            }
            IN -> {
                step(TRYING)
                try {
                    tryOut(File(live, DATABASE))
                    File(waiting, SETTINGS).takeIf { it.isFile }?.let { settings(it.readText()) }
                    done()
                    waiting.deleteRecursively()
                    return Outcome.Restored
                } catch (e: Exception) { why = e.message ?: e.javaClass.simpleName; step(CLEAR) }
            }
            // Still trying at a start: the last try never came back.
            TRYING -> step(CLEAR)
            CLEAR -> {
                for (n in DB_FILES) if (!File(safety, n).exists()) File(live, n).delete()
                step(BACK)
            }
            BACK -> {
                for (n in DB_FILES) move(File(safety, n), File(live, n))
                File(safety, SETTINGS).takeIf { it.isFile }?.let { settings(it.readText()) }
                safety.deleteRecursively(); waiting.deleteRecursively()
                done()
                return Outcome.PutBack(why)
            }
            else -> error("unknown step $at")
        }
    }

    /**
     * Deletes picture files that nothing lists, left by a safety copy that is gone. Only files at
     * rest for a day, as a new picture's file is written just before it is listed.
     */
    fun sweep(root: File, listed: Set<Pair<String, String>>, now: Long): Int {
        if (pending || safetyMadeAt != null) return 0
        return root.walk().filter { it.isFile && it.lastModified() < now - 86_400_000L && (it.parentFile!!.name to it.name) !in listed }.toList().count { it.delete() }
    }

    private fun move(from: File, to: File) {
        if (!from.exists()) return
        replace(from, to)
    }

    /** Written whole beside its place, so the note is never half a word. */
    private fun step(s: String) {
        val part = File(home, "step.part")
        FileOutputStream(part).use { it.write(s.encodeToByteArray()); it.fd.sync() }
        replace(part, note)
    }

    /** File.renameTo does not take the place of another file everywhere: not on Windows, where the tests run too. */
    private fun replace(from: File, to: File) { Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }

    private fun done() { note.delete() }

    companion object {
        const val DATABASE = "gumpaper.db"
        const val SETTINGS = "settings.json"
        const val PICTURES = "pictures"
        val DB_FILES = listOf(DATABASE, "$DATABASE-wal", "$DATABASE-shm")

        /** Makes sure [f] is really on the disk, not only on its way there. */
        internal fun sync(f: File) = RandomAccessFile(f, "rw").use { it.fd.sync() }

        private const val READY = "ready"; private const val OUT = "out"; private const val IN = "in"
        private const val TRYING = "trying"; private const val CLEAR = "clear"; private const val BACK = "back"
    }
}

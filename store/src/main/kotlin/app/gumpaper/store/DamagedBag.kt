package app.gumpaper.store

import app.gumpaper.store.backup.DataSwap
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * What is done about a damaged database: it is never deleted. One that opens no more is set aside
 * whole under [home], so a new bag can be started and a backup restored. One with damage somewhere
 * inside stays in use, and a mark is left so the owner is told at the next start.
 */
class DamagedBag(private val live: File) {
    private val home = File(live, "damaged")
    private val mark = File(home, "found.txt")

    /** Damage was met while reading or writing, on whatever thread that was. */
    // expected: on storage this bad the mark may not be written either, and the caller reports the damage itself.
    fun found() { runCatching { home.mkdirs(); mark.createNewFile() } }

    /** Damage was met since the bag was last found whole, or since the owner chose to go on with it. */
    val suspected: Boolean get() = mark.exists()
    fun cleared() { mark.delete() }

    /** Moves the database, which nothing has open, to a folder of its own named after [stamp]. */
    fun setAside(stamp: String): File {
        val name = "gumpaper-damaged-$stamp"
        val to = generateSequence(1) { it + 1 }.map { File(home, if (it == 1) name else "$name-$it") }.first { !it.exists() }
        to.mkdirs()
        for (n in DataSwap.DB_FILES) File(live, n).takeIf { it.exists() }?.let { Files.move(it.toPath(), File(to, n).toPath(), StandardCopyOption.ATOMIC_MOVE) }
        cleared()
        return to
    }

    /** A bag has been set aside. Its pictures are still where they were, listed only by it, so none may be cleared away. */
    val any: Boolean get() = home.listFiles().orEmpty().any { it.isDirectory }
}

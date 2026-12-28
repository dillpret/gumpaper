package app.gumpaper.app.pictures

import app.gumpaper.app.AppGraph
import app.gumpaper.core.Id

/**
 * How much of the tablet a bag takes and how much of that is pictures (IMPORT-04), and the
 * cleanup that frees pictures nothing uses any more (IMPORT-05). A picture is in use while a
 * placed object, sticker, tape pattern or decoration shows it, or undo or the wastebasket could
 * bring it back; [inHand] adds those still being placed.
 */
class BagStorage(private val graph: AppGraph, private val bag: Id, private val inHand: () -> Set<String>) {
    class Use(val totalBytes: Long, val pictureBytes: Long, val pictures: Int, val unused: Int, val unusedBytes: Long)

    fun read(): Use {
        val s = graph.reader
        val all = s.pictures(bag); val spare = s.unusedPictures(bag).filter { it.hash !in inHand() }
        val pictures = all.sumOf { it.bytes }
        return Use(pictures + s.writingBytes(bag), pictures, all.size, spare.size, spare.sumOf { it.bytes })
    }

    /** Frees every unused picture, listed afresh after everything waiting is saved; returns how many, or null when it could not be done. */
    fun free(): Int? {
        val held = inHand()
        // Off the list first, then its file: a file without a listing is only wasted space, never a missing photo.
        val gone = graph.change { s ->
            s.unusedPictures(bag).filter { it.hash !in held }.onEach { s.deletePicture(bag, it.hash) }
        } ?: return null
        // A restore's safety copy may still show one: its file goes when that copy does.
        val safety = graph.swap.safetyPictures
        gone.forEach { if (it.hash !in safety) graph.pictures.delete(bag, it.hash) }
        return gone.size
    }

    companion object {
        /** "3.4 MB", as a person reads it. */
        fun words(bytes: Long): String = when {
            bytes < 1_000_000 -> "${(bytes + 999) / 1000} KB"
            bytes < 10_000_000 -> "%.1f MB".format(bytes / 1e6)
            bytes < 1_000_000_000 -> "${bytes / 1_000_000} MB"
            else -> "%.1f GB".format(bytes / 1e9)
        }
    }
}

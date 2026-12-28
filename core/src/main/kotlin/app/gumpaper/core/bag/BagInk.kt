package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.model.Coded

/** A kind of thing kept for a part of the bag. Its code is what the store and the undo log name it by. */
enum class Kept(override val code: String) : Coded {
    /** That it is written on, or was, and which way ([LabelInk.Space]'s code; TOOL-05, BAG-02, BAG-17). The strokes are kept one by one ([BagStroke]). */
    LABEL("label"),
    /** The stickers, tape, photos and lettering on it (the text module's Decor; BAG-17, LETTER-01). */
    LAID("laid"),
    /** What was taken off it and waits in the wastebasket (DecorBin; SAFE-08). */
    TAKEN_OFF("taken-off"),
    /** Whether a book stands spine out (BAG-03): there when it does. */
    SPINE_OUT("spine-out"),
    /** Where a book was put, once it was moved or turned ([BookPlace]; BAG-02). */
    PLACE("place"),
}

/** What is kept under one key: [what] of the part of the bag called [wearer]. */
data class KeptOn(val wearer: Id, val what: Kept)

/**
 * Who wears ink written on the bag (owner, 2026-12-19): a tab goes by its divider's id, a name
 * tape by its tool's id, a cover by its book's id, the flap by the bag's id, a divider's face by
 * [faceOf] that divider and a book's spine by [spineOf] that book.
 */
object BagInk {
    private const val FACE_SALT = 0x0FAC_E000_0000_0000L
    private const val SPINE_SALT = 0x0591_7E00_0000_0000L

    /** The wearer id of [divider]'s face, distinct from its tab's. */
    fun faceOf(divider: Id): Id = Id.of(divider.hi xor FACE_SALT, divider.lo)

    /** The wearer id of [book]'s spine, distinct from its cover's (BAG-17). */
    fun spineOf(book: Id): Id = Id.of(book.hi xor SPINE_SALT, book.lo)

    /** The parts of a book that wear things: they go when it does. */
    fun ofBook(book: Id): List<Id> = listOf(book, spineOf(book))

    /** The parts of a divider that wear things. */
    fun ofDivider(divider: Id): List<Id> = listOf(divider, faceOf(divider))
}

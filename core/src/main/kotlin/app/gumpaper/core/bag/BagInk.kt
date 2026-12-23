package app.gumpaper.core.bag

import app.gumpaper.core.Id

/**
 * Who wears ink written on the bag (owner, 2026-12-19). Ink is kept in the label table keyed by
 * its wearer: a tab by its divider's id, a name tape by its tool's id, a cover by its book's id,
 * the flap by the bag's id, a divider's face by [faceOf] that divider and a book's spine by
 * [spineOf] that book. The table holds more than ink: what is laid on a wearer (the text module's
 * Decor) is kept under [decorOf] it, what was taken off it into the wastebasket under [binOf] it,
 * whether a book stands spine out under [standOf] the book, and where it was put under [placeOf] it.
 * Only the wearers' own ids name ink.
 */
object BagInk {
    private const val FACE_SALT = 0x0FAC_E000_0000_0000L
    private const val SPINE_SALT = 0x0591_7E00_0000_0000L
    private const val DECOR_SALT = 0x1E77_E400_0000_0000L
    private const val BIN_SALT = 0x0B17_5A00_0000_0000L
    private const val STAND_SALT = 0x57A7_D000_0000_0000L
    private const val PLACE_SALT = 0x7A1A_CE00_0000_0000L

    /** The wearer id of [divider]'s face, distinct from its tab's. */
    fun faceOf(divider: Id): Id = Id.of(divider.hi xor FACE_SALT, divider.lo)

    /** The wearer id of [book]'s spine, distinct from its cover's (BAG-17). */
    fun spineOf(book: Id): Id = Id.of(book.hi xor SPINE_SALT, book.lo)

    /** Where the stickers, tape, photos and lettering on [wearer] are kept (BAG-17, LETTER-01). */
    fun decorOf(wearer: Id): Id = Id.of(wearer.hi xor DECOR_SALT, wearer.lo)

    /** Where what was taken off [wearer] waits in the wastebasket (SAFE-08). */
    fun binOf(wearer: Id): Id = Id.of(wearer.hi xor BIN_SALT, wearer.lo)

    /** Where it is kept that [book] stands spine out (BAG-03). */
    fun standOf(book: Id): Id = Id.of(book.hi xor STAND_SALT, book.lo)

    /** Where it is kept that [book] was moved or turned, as [BookPlace] bytes (BAG-02). */
    fun placeOf(book: Id): Id = Id.of(book.hi xor PLACE_SALT, book.lo)

    /** Every key a book has in the table: they go when it does. */
    fun ofBook(book: Id): List<Id> = spineOf(book).let { listOf(book, it, decorOf(book), decorOf(it), binOf(book), binOf(it), standOf(book), placeOf(book)) }

    /** Every key a divider has in the table. */
    fun ofDivider(divider: Id): List<Id> = faceOf(divider).let { listOf(divider, it, decorOf(it), binOf(it)) }
}

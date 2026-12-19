package app.gumpaper.core.bag

import app.gumpaper.core.Id

/**
 * Who wears ink written on the bag (owner, 2026-12-19). Ink is kept in the label table keyed by
 * its wearer: a tab by its divider's id, a name tape by its tool's id, a cover by its book's id,
 * the flap by the bag's id, and a divider's face by [faceOf] that divider.
 */
object BagInk {
    private const val FACE_SALT = 0x0FAC_E000_0000_0000L

    /** The wearer id of [divider]'s face, distinct from its tab's. */
    fun faceOf(divider: Id): Id = Id.of(divider.hi xor FACE_SALT, divider.lo)
}

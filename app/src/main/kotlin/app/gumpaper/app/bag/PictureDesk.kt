package app.gumpaper.app.bag

import android.graphics.Bitmap
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.pictures.StartingLooks
import app.gumpaper.core.Id
import app.gumpaper.core.model.Picture

/** What the workshop needs to make things from pictures (Section 9.2): the study screen provides it. */
interface PictureDesk {
    /** The bag whose pictures these are. */
    val bag: Id
    val art: ObjectArt
    /** The edge and frame new photos start with (OBJECT-28). */
    val starting: StartingLooks
    /** Asks for a picture from the tablet and keeps it in the bag; not called back when none is chosen. */
    fun pick(got: (Picture) -> Unit)
    /** Brings in the picture that was copied in another app (BAG-14), or null when none is. */
    fun copied(): (((Picture) -> Unit) -> Unit)? = null
    /** Keeps a drawn picture in the bag. */
    fun keep(drawn: Bitmap, got: (Picture) -> Unit)
    /** The edge of the solid part of [picture], as rings in shares of its width and height; empty when it has no clear part. */
    fun outline(picture: Picture, got: (List<DoubleArray>) -> Unit)
}

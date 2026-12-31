package app.gumpaper.app.bag

import android.graphics.RectF
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider

/**
 * A divider lifted out of the bag onto the desk (BAG-22): its tab, its cloth and what is sewn on it.
 * Loose tools and books stay behind in the bag to be used, so here faint outlines show where they lie
 * (the outlines are [BagFace.alone]); their name tapes come along, because those can be written on.
 */
internal class DividerPiece(private val shop: WorkshopView, private val divider: Divider) {
    private val face = BagFace(shop.art).also { it.prints = shop.prints; it.alone = true }
    /** The holder lying open on it. The one open in the bag beside it is another matter. */
    private var open: Id? = null
    private val spots = TableSpots(face, { shop.contents }, { divider.id }, { open }) { emptyList() }
    private var written: Id? = null

    fun wearer(): DecorBoard.Wearer {
        val w = BagFace.FACE_W.toFloat(); val h = BagFace.FACE_H.toFloat(); val own = BagInk.faceOf(divider.id)
        return DecorBoard.Wearer(own, DecorBoard.Kind.FACE, w, h, RectF(4f, 4f, w - 4f, h - 4f), divider.argb, divider.id, BagFace.TAB_H.toFloat(),
            covered = { x, y -> spots.itemAt(x, y) != null || spots.holderAt(x, y) != null || shop.booksOn(divider.id).any { it.contains(x, y) } },
            tapped = ::tap, busy = { face.animating != null },
            ink = DecorBoard.Ink(shop.art.meshes, ::inkAt) { owner, base, line, decor -> written = owner; face.showWorking(owner, base, line, decor) }) { c, k, laid ->
            face.pxPerMm = k; face.things = if (written == own) null else laid
            face.draw(c, shop.contents, divider.id, open = open, books = shop.booksOn(divider.id))
        }
    }

    /** Above its edge only its own tab takes ink. */
    private fun inkAt(x: Float, y: Float): DecorBoard.Spot? = spots.inkAt(x, y).takeIf { y >= 0f || it?.owner == divider.id }

    /** A finger's tap opens the holder there or shuts it, or leafs through an open sticker book. */
    private fun tap(x: Float, y: Float, view: View): Boolean {
        if (y < 0) return false
        if (face.leafAt(shop.contents, divider.id, open, x, y)) return true
        val h = spots.holderAt(x, y)?.container?.takeIf { it.kind.opens && it.kind != ContainerKind.KEEPSAKE } ?: return false
        val was = open; open = h.id.takeIf { it != was }
        face.animate(view, open ?: h.id, open != null)
        return true
    }
}

package app.gumpaper.app.bag

import android.graphics.RectF
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk

/** The cover of [b], or its [spine], to decorate up close. */
internal fun WorkshopView.boardFor(b: BookCover, spine: Boolean): DecorBoard.Wearer {
    val h = BookArt.H; val face = BagFace(art)
    // As it is now: its colour or ink may have changed since it was drawn.
    // Written on up close, its ink changes while it is shown.
    val id = if (spine) BagInk.spineOf(b.book.id) else b.book.id
    fun label(): LabelInk = contents.label(id)
    var working = false
    val local = { x: Float, y: Float -> floatArrayOf(x, y) }
    val ink = DecorBoard.Ink(art.meshes, { _, _ -> DecorBoard.Spot(id, if (spine) label().toObject(1f, 1f, 2f, 2f) else BookArt.inkOn(label()), local) }) { owner, base, line, decor -> working = owner != null; face.setWorking(owner, base, line, decor) }
    return if (spine) DecorBoard.Wearer(id, DecorBoard.Kind.SPINE, BookArt.SPINE_W, h, RectF(0f, 14f, BookArt.SPINE_W, h - 14f), b.coverArgb, ink = ink) { c, k, d ->
            face.pxPerMm = k; BookArt.spine(c, b.wearing(b.label, b.decor, label(), contents.decorOn(id)), 0f, 0f, art.decor, face, if (working) null else d)
        }
        else DecorBoard.Wearer(id, DecorBoard.Kind.COVER, BookArt.W, h, RectF(6.5f, 3f, BookArt.W - 1.5f, h - 3f), b.coverArgb, ink = ink) { c, k, d ->
            face.pxPerMm = k; BookArt.front(c, b.wearing(label(), contents.decorOn(id)), 0f, 0f, art.decor, face, if (working) null else d)
        }
}

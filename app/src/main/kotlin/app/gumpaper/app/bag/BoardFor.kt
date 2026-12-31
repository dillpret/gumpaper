package app.gumpaper.app.bag

import app.gumpaper.core.Id
import app.gumpaper.core.model.Place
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
    val ink = DecorBoard.Ink(art.meshes, { _, _ -> DecorBoard.Spot(id, if (spine) label().toObject(1f, 1f, 2f, 2f) else BookArt.inkOn(label()), local) }) { owner, base, line, decor -> working = owner != null; face.showWorking(owner, base, line, decor) }
    return if (spine) DecorBoard.Wearer(id, DecorBoard.Kind.SPINE, BookArt.SPINE_W, h, RectF(0f, 14f, BookArt.SPINE_W, h - 14f), b.coverArgb, b.book.id, ink = ink) { c, k, d ->
            face.pxPerMm = k; BookArt.spine(c, b.wearing(b.label, b.decor, label(), contents.decorOn(id)), 0f, 0f, art.decor, face, if (working) null else d)
        }
        else DecorBoard.Wearer(id, DecorBoard.Kind.COVER, BookArt.W, h, RectF(6.5f, 3f, BookArt.W - 1.5f, h - 3f), b.coverArgb, b.book.id, ink = ink) { c, k, d ->
            face.pxPerMm = k; BookArt.front(c, b.wearing(label(), contents.decorOn(id)), 0f, 0f, art.decor, face, if (working) null else d)
        }
}

/** How the divider or book [id] shows on the worktable now, to be lifted from there and put back (BAG-22), or null when it doesn't; a book lies with its [spine] up or not. */
internal fun Worktable.seenAt(id: Id, spine: Boolean = false): Seen? {
    if (width == 0) return null
    val w: Float; val h: Float; val place: Place
    if (id == shop.divider) { w = BagFace.FACE_W.toFloat(); h = BagFace.FACE_H.toFloat(); place = Place(id, BagFace.FACE_W / 2, 0.0) }
    else { val b = shop.booksOn(shop.divider).firstOrNull { it.id == id && it.cover.spineOut == spine } ?: return null; w = b.wMm; h = BookArt.H; place = b.place }
    val top = toView(place.xMm.toFloat(), place.yMm.toFloat())
    // The board lies over all of the workshop, also where it keeps clear of Android's bars.
    return Seen(w / 2, 0f, top[0] + left, top[1] + this.top, camera.k, place.rotDeg).let { s -> s.toView(w / 2.0, h / 2.0).let { (x, y) -> Seen(w / 2, h / 2, x, y, s.k, s.turn) } }
}

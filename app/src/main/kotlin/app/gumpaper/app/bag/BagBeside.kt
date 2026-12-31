package app.gumpaper.app.bag

import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import kotlin.math.min

/**
 * How the bag lies open beside what is being worked on (BAG-22), instead of over a page: where it
 * stands and what of it can be used there. It is smaller than in study, and hangs from the top edge
 * like the satchel it came out of.
 */
class BagBeside internal constructor(
    /** The tool in hand stands at its left edge, towards the work, when it lies on the right for the left hand. */
    val leftHanded: Boolean,
    /** The part of a view this wide and high that it may take. */
    private val region: (w: Int, h: Int) -> RectF,
    /** The divider or book lying on the desk, whose place in it is empty now. */
    val lifted: Id? = null,
    /** Why a tool can't be used here, or null when it can: it is faint, and says so when it is tapped. */
    val whyNot: (BagContents.Item) -> String? = { null },
    private val say: (String) -> Unit = {},
) {
    /** Its scale and the corner of its face, in the view's pixels. */
    class Stand(val k: Float, val x: Float, val y: Float)

    fun stand(w: Int, h: Int): Stand {
        val r = region(w, h)
        val k = min(r.width() / (BagFace.FACE_W.toFloat() + SIDE_MM + 2 * EDGE_MM), r.height() / (HIGH_MM + EDGE_MM))
        val x = if (leftHanded) r.right - (BagFace.FACE_W.toFloat() + EDGE_MM) * k else r.left + EDGE_MM * k
        return Stand(k, x, r.top + TOP_MM * k)
    }

    /** What it leaves free of a view [w] by [h]. */
    fun leaves(w: Int, h: Int): RectF {
        val s = stand(w, h); val r = region(w, h)
        return if (r.width() >= w * 0.9f) RectF(0f, s.y + (BagFace.FACE_H.toFloat() + EDGE_MM) * s.k, w.toFloat(), h.toFloat())
            else if (leftHanded) RectF(0f, 0f, s.x - SIDE_MM * s.k, h.toFloat())
            else RectF(s.x + (BagFace.FACE_W.toFloat() + SIDE_MM) * s.k, 0f, w.toFloat(), h.toFloat())
    }

    /** Whether a point in face millimetres is on the bag or the tool standing beside it; touches elsewhere go to the work. */
    fun holds(mx: Float, my: Float): Boolean {
        val left = if (leftHanded) -SIDE_MM else -2f; val right = BagFace.FACE_W.toFloat() + if (leftHanded) 2f else SIDE_MM
        return mx in left..right && my in -TOP_MM - 6f..BagFace.FACE_H.toFloat() + 2f
    }

    /** What is faint in it: what can't be used here, and every book, which stay put while one works (BAG-22). */
    fun faint(c: BagContents, books: List<BookCover>): Set<Id> =
        c.items.filter { whyNot(it) != null }.mapTo(HashSet()) { it.stationery.id }.apply { books.mapTo(this) { it.book.id } }

    /** Says why [item] can't be used here; false when it can. */
    fun refuses(item: BagContents.Item): Boolean { say(whyNot(item) ?: return false); return true }
    /** A book was tapped. */
    fun refusesBook(id: Id) = say(if (id == lifted) "This is the book on your desk." else "Books stay in the bag while you work here. Tap Done to go back to them.")

    companion object {
        /** From the top of the raised flap down to the face, and the whole of it, in millimetres. */
        private const val TOP_MM = CoverFlap.H + OpenBagView.GAP + BagFace.TAB_H.toFloat()
        private const val HIGH_MM = TOP_MM + BagFace.FACE_H.toFloat()
        private const val EDGE_MM = 4f
        private const val SIDE_MM = OpenBagView.SIDE_MM

        /** One side of the screen, that of the hand that doesn't write; the upper half of an upright one. Below [top], where the status bar ends. */
        fun half(leftHanded: Boolean, top: () -> Int): (Int, Int) -> RectF = { w, h ->
            val t = top().toFloat()
            if (h > w) RectF(0f, t, w.toFloat(), t + (h - t) / 2) else if (leftHanded) RectF(w / 2f, t, w.toFloat(), h.toFloat()) else RectF(0f, t, w / 2f, h.toFloat())
        }
    }
}

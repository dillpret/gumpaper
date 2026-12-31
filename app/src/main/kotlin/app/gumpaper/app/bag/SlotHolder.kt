package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.app.ui.StatusBarInk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import kotlin.math.min

/**
 * The holders in the closed [satchel]'s quick slots (BAG-21): tapping one opens it alone under the
 * flap, over [over], just as it opens in the bag. The satchel stays above it, so another slot is
 * one tap away. Nothing about the bag is changed or remembered: it opens where it was left (BAG-05).
 */
internal class SlotHolder(private val over: FrameLayout, private val satchel: SatchelView, private val contents: () -> BagContents, private val art: BagArt, private val onPick: (BagContents.Item) -> Unit) {
    /** The open holder (test hook), or null. */
    var view: SlotHolderView? = null
        private set

    /** Opens holder [id], closing any other, or closes it when it is the one open. */
    fun toggle(id: Id) {
        val again = view?.holder == id
        close()
        if (again) return
        view = SlotHolderView(over.context, contents, art, id, satchel, onPick) { close() }.also { v ->
            v.elevation = Ui.dp(over.context, OVER_DP)
            over.addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            satchel.elevation = v.elevation + Ui.dp(over.context, 1f)
        }
    }

    /** Closes it. False when none is open. */
    fun close(): Boolean {
        val v = view ?: return false
        view = null
        over.removeView(v)
        satchel.elevation = Ui.dp(over.context, SATCHEL_DP)
        return true
    }

    companion object {
        /** The satchel's height over the page, and that of a holder open under it. */
        const val SATCHEL_DP = 3f
        private const val OVER_DP = 30f
    }
}

/** One [holder] open under the [satchel] over a shaded page: a tap picks from it, and one outside only closes it (BAG-08). */
@SuppressLint("ViewConstructor")
internal class SlotHolderView(
    context: Context, private val contents: () -> BagContents, private val art: BagArt, val holder: Id,
    private val satchel: SatchelView, private val onPick: (BagContents.Item) -> Unit, private val onDismiss: () -> Unit,
) : View(context), StatusBarInk.Sheet {
    override val sheetArgb get() = SHADE
    private val face = BagFace(art)
    /** Screen pixels per bag millimetre, and where the bag's corner would be, here. */
    private var k = 1f; private var x0 = 0f; private var y0 = 0f
    private val b = RectF()

    init { face.animate(this, holder, true) }

    private fun held() = contents().container(holder)

    /** As large as in the open bag, below its slot as far as the screen has room. */
    private fun place(h: BagContents.Holder) {
        val margin = Ui.dp(context, 12f); val top = satchel.bottom + margin / 2
        face.bounds(contents(), h, true, b)
        k = min(OpenBagView.scaleIn(width, height), min((width - 2 * margin) / b.width(), (height - top - margin) / b.height()))
        val slot = satchel.toolCentreX(holder) ?: 0f
        val under = if (satchel.scaleX < 0) satchel.right - slot else satchel.left + slot
        x0 = (under - b.width() * k / 2).coerceIn(margin, (width - margin - b.width() * k).coerceAtLeast(margin)) - b.left * k
        y0 = top - b.top * k
    }

    private fun inView(r: RectF) = RectF(x0 + r.left * k, y0 + r.top * k, x0 + r.right * k, y0 + r.bottom * k)

    /** What is in it, for screen readers. */
    val spoken = SpokenParts(this) {
        val h = held() ?: return@SpokenParts emptyList()
        place(h)
        BagWords.face(contents(), face, null, holder, emptyList(), art.styleOf, satchel.chosen, addTab = false, ::inView)
    }

    override fun onDraw(canvas: Canvas) = Watch.time(What.DRAW_BAG) {
        spoken.drawn()
        canvas.drawColor(SHADE)
        held()?.let { h ->
            place(h)
            face.pxPerMm = k; face.ghosts = setOfNotNull(satchel.chosen, satchel.out)
            canvas.save(); canvas.translate(x0, y0); canvas.scale(k, k)
            face.drawOpened(canvas, contents(), null, holder)
            canvas.restore()
        }
        Unit
    }

    @SuppressLint("ClickableViewAccessibility") // [spoken] gives screen readers each thing to press.
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        val h = held() ?: run { onDismiss(); return true }
        place(h)
        val c = contents(); val mx = (e.x - x0) / k; val my = (e.y - y0) / k
        if (face.leafAt(c, null, holder, mx, my)) { invalidate(); return true }
        val item = face.itemInOpen(c, null, holder, mx, my)
        if (item != null) onPick(item) else onDismiss()
        return true
    }

    private companion object { const val SHADE = 0x33000000 }
}

package app.gumpaper.app.notebook

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.gumpaper.app.ui.Ui
import kotlin.math.abs
import kotlin.math.sign

/**
 * Pages shown one at a time lie side by side while one is turned (NOTE-11): a finger that pulls on
 * past a page's side edge brings the next one in with it, and let go it slides the rest of the way,
 * flat, with no curl. The arrows at the top slide pages in the same way. Only what is drawn moves;
 * the page turned to is in its place at once, so a pen can start on it at any time.
 */
internal class PageSlide(private val view: View, private val book: Book) {
    interface Book {
        /** The page there now, and how many there are. */
        val at: Int
        val count: Int
        /** Draws page [i] where it was left. */
        fun draw(canvas: Canvas, i: Int)
        fun turnTo(i: Int)
    }

    /** How far the page there now stands from its place, in pixels, and the page beside it. */
    private var shift = 0f
    private var beside = -1
    private var toward = 0
    private var glide: ValueAnimator? = null
    /** The page is being pulled, or slides. */
    val moving: Boolean get() = shift != 0f

    /** The finger pulls [dx] pixels further than the paper goes. */
    fun pull(dx: Float) {
        glide?.cancel()
        val by = if (shift + dx < 0) 1 else -1
        beside = (book.at + by).takeIf { it in 0 until book.count } ?: -1; toward = by
        // With no page there it gives a little, and no more.
        shift = if (beside >= 0) (shift + dx).coerceIn(-view.width.toFloat(), view.width.toFloat()) else (shift + dx / 4).coerceIn(-view.width / 12f, view.width / 12f)
        view.invalidate()
    }

    /** The finger lets go at [vx] pixels a second: turns the page if it was pulled far or flicked on, else it goes back. False when nothing was pulled. */
    fun letGo(vx: Float): Boolean {
        if (!moving) return false
        val flicked = abs(vx) > Ui.dp(view.context, FLICK_DP) && sign(vx) == sign(shift)
        val back = abs(vx) > Ui.dp(view.context, FLICK_DP) && !flicked
        if (beside >= 0 && !back && (flicked || abs(shift) > view.width * FAR)) book.turnTo(beside) else run(beside, toward)
        return true
    }

    /** Page [from] is turned over to the one there now, [by] of 1 for the next: it slides in from as far as it was pulled. */
    fun turned(from: Int, by: Int) {
        val pulled = shift
        settle()
        if (view.width == 0 || !ValueAnimator.areAnimatorsEnabled()) return
        shift = pulled + by * view.width
        run(from, -by)
    }

    /** Slides the page there now into its place, with page [with] on the side [on] of it. */
    private fun run(with: Int, on: Int) {
        val from = shift
        if (!ValueAnimator.areAnimatorsEnabled()) { settle(); return }
        beside = with; toward = on
        glide = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = MS; interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { shift = from * (it.animatedValue as Float); view.invalidate() }
            start()
        }
    }

    /** Everything in its place at once. */
    fun settle() { glide?.cancel(); glide = null; if (moving) { shift = 0f; view.invalidate() }; beside = -1 }

    fun draw(canvas: Canvas) {
        if (!moving) { book.draw(canvas, book.at); return }
        canvas.drawColor(Ui.DESK)
        piece(canvas, book.at, shift)
        if (beside in 0 until book.count) piece(canvas, beside, shift + toward * view.width)
    }

    private fun piece(canvas: Canvas, i: Int, x: Float) {
        canvas.save()
        canvas.translate(x, 0f); canvas.clipRect(0, 0, view.width, view.height)
        book.draw(canvas, i)
        canvas.restore()
    }

    private companion object {
        const val MS = 240L
        const val FLICK_DP = 500f
        /** Pulled this share of the screen, the page turns. */
        const val FAR = 0.22f
    }
}

/** Tells a pull past a page's side edge from moving about on the page, for one touch of the fingers. */
internal class EdgePull {
    private var x = 0f; private var y = 0f
    private var pulling = false; private var other = false

    fun lands() { x = 0f; y = 0f; pulling = false; other = false }
    /** Two fingers pinch; they turn no page until all are lifted. */
    fun pinches() { other = true }

    /**
     * The finger moved by [dx] and [dy], of which the paper went only [went] sideways: what is left
     * for the page to be turned by. A touch that first moved the paper itself, or went up or down,
     * never turns a page, so the edge has to be there when it begins.
     */
    fun left(dx: Float, dy: Float, went: Float, slop: Float): Float {
        if (other) return 0f
        if (pulling) return dx - went
        x += dx; y += dy
        if (abs(went) > 1f || abs(y) > slop && abs(y) > abs(x)) { other = true; return 0f }
        if (abs(x) < slop || abs(x) < SIDEWAYS * abs(y)) return 0f
        pulling = true
        return x
    }

    private companion object { const val SIDEWAYS = 1.5f }
}

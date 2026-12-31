package app.gumpaper.app.bag

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.bag.Arrange
import kotlin.math.min

/**
 * How the piece lying on the desk is seen (BAG-23): how close, how it is turned, and where on [view]
 * it lies. Two fingers do all three in one movement. It is a way of looking only: nothing is saved,
 * and it is no step to undo.
 */
internal class PieceCamera(
    private val view: View,
    private val on: DecorBoard.Wearer,
    /** Whether all of it is seen lying on its side: a spine with words along it. */
    private val lying: () -> Boolean,
    /** The part of [view] nothing stands over. */
    private val free: () -> RectF,
    /** Told when [isWhole] changes. */
    private val onWhole: () -> Unit,
) {
    var seen = Seen(on.widthMm / 2, on.heightMm / 2, 0f, 0f, 1f, 0f)
        private set
    /** All of it is in sight, straight: it stays so when the desk grows or shrinks. */
    var isWhole = true
        private set(v) { if (field != v) { field = v; onWhole() } }
    /** Fingers or a glide are moving it now. */
    val moving get() = glide != null || fingers != null
    private var glide: ValueAnimator? = null
    /** The free desk as it was last looked at. */
    private var desk = RectF()

    fun turnFor(lying: Boolean) = if (lying) -90f else 0f

    fun whole(): Seen {
        val r = free(); val turn = turnFor(lying()); val flat = turn != 0f
        val wide = if (flat) on.heightMm else on.widthMm; val high = (if (flat) on.widthMm else on.heightMm) + on.aboveMm
        val k = minOf(r.width() * 0.9f / wide, r.height() / high, Ui.dp(view.context, 15f)).coerceAtLeast(0.1f)
        return Seen(on.widthMm / 2, on.heightMm / 2, r.centerX(), r.centerY() + on.aboveMm * k / 2, k, turn)
    }

    /** As close as it comes: a tab then fills the desk, for very small writing. */
    private fun closest() = maxOf(Ui.dp(view.context, CLOSEST_DP), whole().k)

    /** Glides to [to], turning the short way round, then does [then]; at once with animations off. */
    fun look(to: Seen, glide: Boolean = true, then: () -> Unit = {}) {
        finish()
        if (!glide || !ValueAnimator.areAnimatorsEnabled()) { seen = to; view.invalidate(); then(); return }
        val a = seen; val from = Seen(a.xMm, a.yMm, a.x, a.y, a.k, to.turn + short(a.turn - to.turn))
        this.glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GLIDE_MS; interpolator = DecelerateInterpolator()
            addUpdateListener { seen = from.toward(to, it.animatedValue as Float); view.invalidate() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(x: Animator) { this@PieceCamera.glide = null; seen = to; view.invalidate(); then() } })
            start()
        }
    }

    /** It is where it was gliding to. */
    fun finish() { glide?.end(); glide = null }

    fun lookWhole(glide: Boolean = true) { isWhole = true; desk = free(); look(whole(), glide) }

    /** Lies at [from] to begin with. */
    fun start(from: Seen) { finish(); seen = from; desk = free() }

    /**
     * The free desk has changed: the bag opened or shut, or the screen turned. All of it stays in
     * sight if it was; otherwise it keeps its closeness and angle, with the same spot in the middle.
     */
    fun fit(glide: Boolean = true) {
        finish()
        val was = desk; val now = free(); desk = now
        if (isWhole || was.isEmpty) { look(whole(), glide); return }
        val (x, y) = seen.toMm(was.centerX(), was.centerY())
        look(Seen(x.toFloat(), y.toFloat(), now.centerX(), now.centerY(), seen.k, seen.turn), glide)
    }

    // ---- Fingers on it ----

    private class Hold(val from: TwoFingers, val xMm: Float, val yMm: Float, val k: Float, val turn: Float)
    private var fingers: Hold? = null
    private var square = true

    /** Two fingers have landed on it. */
    fun hold(e: MotionEvent) {
        finish()
        val at = TwoFingers(e); val (x, y) = seen.toMm(at.x, at.y)
        fingers = Hold(at, x.toFloat(), y.toFloat(), seen.k, seen.turn); square = seen.turn % 90f == 0f
    }

    /** They moved: what lay between them stays between them, with a slight pull straight at each quarter turn (BAG-20). */
    fun spread(e: MotionEvent) {
        val h = fingers ?: return; if (e.pointerCount < 2) return
        val at = TwoFingers(e)
        val turn = Arrange.snapAngle(h.turn + at.angleDeg - h.from.angleDeg)
        val straight = turn % 90f == 0f
        if (straight && !square) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        square = straight
        val k = (h.k * at.apart / h.from.apart.coerceAtLeast(1f)).coerceIn(whole().k * LEAST, closest())
        go(Seen(h.xMm, h.yMm, at.x, at.y, k, turn))
    }

    /** They lifted. Straight and hardly closer than all of it, it is all of it. */
    fun letGo() {
        if (fingers == null) return
        fingers = null
        val w = whole()
        if (seen.k <= w.k * 1.05f && short(seen.turn - w.turn) == 0f) lookWhole()
        view.invalidate()
    }

    /** One finger slides it. */
    fun slide(dx: Float, dy: Float) = go(Seen(seen.xMm, seen.yMm, seen.x + dx, seen.y + dy, seen.k, seen.turn))

    /** To [s], but never off the desk: the middle of the free part stays on it. */
    private fun go(s: Seen) {
        val r = free(); val (x, y) = s.toMm(r.centerX(), r.centerY())
        seen = Seen(x.toFloat().coerceIn(0f, on.widthMm), y.toFloat().coerceIn(-on.aboveMm, on.heightMm), r.centerX(), r.centerY(), s.k, s.turn)
        isWhole = false; desk = r; view.invalidate()
    }

    // ---- Typing on it ----

    private var before: Seen? = null

    /** Close in on ([xMm], [yMm]) to type there, turned to [turn]; the keyboard takes the lower half. */
    fun closeOn(yMm: Double, turn: Float): Seen {
        val w = view.width; val flat = turn != 0f
        val k = min(Ui.dp(view.context, 15f), w * 0.8f / (if (flat) on.heightMm else on.widthMm)).coerceAtLeast(whole().k)
        return Seen(on.widthMm / 2, if (flat) on.heightMm / 2 else yMm.toFloat(), w / 2f, view.height * 0.36f, k, turn)
    }
    /** Remembers how it is seen now, for [resume]. */
    fun leaveOff() { finish(); before = seen }
    fun resume() { val s = before; before = null; if (isWhole || s == null) lookWhole() else look(s) }
    /** As the words being typed ask for it: at once, [dy] further down. */
    fun nudge(dy: Float) { finish(); seen = Seen(seen.xMm, seen.yMm, seen.x, seen.y + dy, seen.k, seen.turn); view.invalidate() }

    private companion object {
        const val GLIDE_MS = 280L
        const val CLOSEST_DP = 24f
        /** How small it goes, of what all of it is upright: enough to have all of it in sight turned any way. */
        const val LEAST = 0.6f
        /** [deg] as the shortest way round. */
        fun short(deg: Float) = ((deg % 360f) + 540f) % 360f - 180f
    }
}

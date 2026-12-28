package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.PointF
import android.view.MotionEvent
import app.gumpaper.app.surface.StillScene
import app.gumpaper.core.Id
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * What one touch of the worktable is doing, from the first finger or the pen landing until the last one
 * lifts. What it began on decides which gesture it is, and each keeps what it knows to itself, so nothing
 * is left over for the next. One also says how it shows while it goes on.
 */
internal abstract class TableGesture {
    open fun move(e: MotionEvent) {}
    /** The last finger, or the pen, lifted: what was done is kept. */
    open fun up(e: MotionEvent) {}
    /** Called off, by Android or by a second finger: all is as it was before. */
    open fun cancel() {}

    /** A second finger landed: true when this takes it, false to call this off and pinch instead. */
    open fun secondFinger(e: MotionEvent): Boolean = false
    /** One finger lifted and another is still down: what goes on. */
    open fun fingerUp(e: MotionEvent): TableGesture = this

    /** The worktable kept as it was while only this changes, or null to draw all of it each time. */
    open val scene: StillScene? get() = null
    /** What is off its place, left out of the scene. */
    open val lifted: Id? get() = null
    /** Drawn over the scene, beneath the wastebasket or over that too. */
    open fun drawUnderBasket(canvas: Canvas) {}
    open fun draw(canvas: Canvas) {}
    /** How far the wastebasket's lid is lifted, 1 when letting go drops something in (SAFE-15). */
    open fun lid(): Float = 0f
}

/**
 * Hands the worktable's touches to the gesture going on; [begin] says which one a first touch starts.
 * Two fingers pinch, unless the gesture has its own use for the second (BAG-20).
 */
internal class TableTouch(private val table: Worktable, private val begin: (MotionEvent) -> TableGesture) {
    var now: TableGesture? = null
        private set

    fun onTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { cancel(); now = begin(e) }
            MotionEvent.ACTION_MOVE -> now?.move(e)
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && now?.secondFinger(e) == false) { cancel(); now = Pinch(table, e) }
            MotionEvent.ACTION_POINTER_UP -> now = now?.fingerUp(e)
            MotionEvent.ACTION_UP -> { val was = now; now = null; was?.up(e); table.invalidate() }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
    }

    private fun cancel() { val was = now ?: return; now = null; was.cancel(); table.invalidate() }
}

/** Two fingers bring the worktable closer and slide it about. With one of them up the other does nothing, until a second lands again. */
internal class Pinch private constructor(private val table: Worktable, private var fingers: TwoFingers?) : TableGesture() {
    constructor(table: Worktable, e: MotionEvent) : this(table, null as TwoFingers?) { secondFinger(e) }

    private var zoomWas = 1f
    private var under = PointF()

    override fun secondFinger(e: MotionEvent): Boolean {
        table.layoutTable()
        fingers = TwoFingers(e).also { under = table.camera.toMm(it.x, it.y) }
        zoomWas = table.camera.zoom
        return true
    }

    override fun move(e: MotionEvent) {
        val from = fingers ?: return
        val at = TwoFingers(e)
        table.camera.zoomAbout(zoomWas * at.apart / from.apart.coerceAtLeast(1f), under, at.x, at.y)
        table.refresh()
    }

    override fun fingerUp(e: MotionEvent): TableGesture { fingers = null; return this }
    override fun up(e: MotionEvent) = cancel()
    /** Nearly the whole bag is the whole bag. */
    override fun cancel() { if (table.camera.zoom < 1.05f) table.resetZoom() }

    companion object {
        /** What is left of a gesture that ended with a finger still down. */
        fun over(table: Worktable) = Pinch(table, null as TwoFingers?)
    }
}

/** Where the first two fingers of [e] are: their middle, how far apart, and which way the second lies from the first. */
internal class TwoFingers(e: MotionEvent) {
    val x = (e.getX(0) + e.getX(1)) / 2
    val y = (e.getY(0) + e.getY(1)) / 2
    val apart = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))
    val angleDeg = Math.toDegrees(atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
}

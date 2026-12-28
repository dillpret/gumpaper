package app.gumpaper.app.bag

import android.graphics.Matrix
import android.view.MotionEvent
import app.gumpaper.app.surface.Pen
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.text.decor.Decor
import kotlin.math.hypot

/** A line written or rubbed out on [on], a part of the open bag, through the pages' own pen pipeline (BAG-19). */
internal class BagWriting(private val mode: Decorating, private val on: DecorBoard.Spot, e: MotionEvent) : TableGesture() {
    private val table = mode.table
    private val face = table.face
    private val downX = e.x; private val downY = e.y; private val downAt = e.eventTime

    /** Puts the pen down: false when what is in hand leaves no ink. */
    fun begin(e: MotionEvent, pen: Pen?, rubbing: Boolean): Boolean {
        if (!mode.writer.down(table, e, Target(pen), pen, rubbing, mode.shop.eraser.px())) return false
        table.parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    /** The worktable under the line, which alone is drawn again for each point. */
    override val scene get() = table.written

    override fun move(e: MotionEvent) = mode.writer.move(e)

    override fun up(e: MotionEvent) {
        if (isTap(e)) { cancel(); mode.tap(e); return }
        mode.writer.up(e); end()
        mode.wrote(on.owner, e.eventTime)
    }

    /**
     * A quick tap turns to another tab, takes a tool or opens a holder. The pen's leaves a dot
     * anywhere else, and always just after a line there, as over an i.
     */
    private fun isTap(e: MotionEvent): Boolean {
        if (e.eventTime - downAt >= TAP_MS || hypot(e.x - downX, e.y - downY) >= TAP_MM * table.camera.k) return false
        return e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER || !mode.dots(on.owner, downAt) && mode.tapActs(table.camera.toMm(e.x, e.y))
    }

    /** A pen's line goes on when another finger lands: that is the hand coming to rest. */
    override fun secondFinger(e: MotionEvent) = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS

    override fun cancel() { mode.writer.cancel(); end() }

    private fun end() { face.setWorking(null, null, null); table.written.release(); face.moving.release(); table.invalidate() }

    private inner class Target(pen: Pen?) : BagInkTarget(mode.shop.workshop, on.owner, on.base, mode.live, pen, cover = table.books.any { it.id == on.owner }) {
        override val pxPerMm get() = table.camera.k
        override val view get() = table
        // The wearer's own millimetres may be turned (a tool's name tape): three points fix the map.
        private val toLocal = Matrix().apply {
            val src = floatArrayOf(0f, 0f, 100f, 0f, 0f, 100f)
            val dst = FloatArray(6)
            for (i in 0 until 3) { val p = table.camera.toMm(src[i * 2], src[i * 2 + 1]); val q = on.local(p.x, p.y); dst[i * 2] = q[0]; dst[i * 2 + 1] = q[1] }
            setPolyToPoly(src, 0, dst, 0, 3)
        }
        override fun viewToSurface() = Matrix(toLocal)
        override fun eraserCursor(at: Triple<Float, Float, Float>?) = table.invalidate()
        override fun show(base: LabelInk, stroke: Pair<LabelInk.Stroke, BrushStyle>?, decor: Decor?) {
            val same = decor == null && face.working(on.owner, line = stroke != null)
            face.setWorking(on.owner, base, stroke, decor)
            if (same) face.moving.again() else table.written.invalidate()
            table.invalidate()
        }
        override fun ended() = end()
    }

    private companion object {
        const val TAP_MS = 250
        const val TAP_MM = 1.5f
    }
}

package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import app.gumpaper.core.Id
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.model.Divider
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * [thing] carried about the bag from where it was pressed: it lines up gently with its neighbours, a
 * second finger turns it (BAG-20), and it stays where it is let go, or goes into the loop, holder, tab or
 * wastebasket there. A press that doesn't move is a tap on it.
 */
internal class Lift(private val table: Worktable, private val thing: Carried, e: MotionEvent, at: PointF) : TableGesture() {
    private val face = table.face
    private val camera = table.camera
    private val downX = e.x; private val downY = e.y
    private var x = e.x; private var y = e.y
    /** Where on it the finger holds it, in face millimetres from its own point. */
    private var holdX = at.x - thing.xMm; private var holdY = at.y - thing.yMm
    private var rot = thing.rotDeg
    /** Once it is really dragged: a tap never lifts the picture (owner, 2026-12-20: tapping a slotted pen to edit it flashed the whole pen). */
    private var moved = false
    private var overBasket = false
    /** The quick slot it is over, lit as the drop target. */
    private var overSlot: Int? = null
    /** The gentle pull lining it up with its neighbours, in face millimetres, and its guides. */
    private var snapX = 0.0; private var snapY = 0.0
    private var guides: List<Arrange.Guide> = emptyList()
    private var turning: Turning? = null

    /** Two fingers turning it: which way they lay, and how it was held, when the second one landed. */
    private class Turning(val angleDeg: Float, val rot: Float, val holdX: Float, val holdY: Float)

    override fun move(e: MotionEvent) {
        turning?.let { if (e.pointerCount >= 2) turn(e, it); return }
        if (abs(e.x - downX) + abs(e.y - downY) > WOBBLE_PX) moved = true
        x = e.x; y = e.y; overBasket = moved && table.basket.contains(x, y)
        val at = camera.toMm(x, y)
        overSlot = if (moved && thing.fitsSlots) table.spots.dropSlotAt(at.x, at.y) else null
        // Dragged up onto another divider's tab, it moves to that divider.
        val tab = if (moved) (table.spots.tabAt(at.x, at.y, addTab = true) as? Divider)?.id?.takeIf { it != table.shop.divider } else null
        if (tab != face.hoverTab) { face.hoverTab = tab; table.still.invalidate() }
        align(at)
        table.invalidate()
    }

    override fun secondFinger(e: MotionEvent): Boolean {
        if (!thing.turns) return false
        moved = true
        turning = Turning(TwoFingers(e).angleDeg, rot, holdX, holdY)
        return true
    }

    /** Turns it about the first finger, with a gentle pull to upright and sideways: its place swings round with it. */
    private fun turn(e: MotionEvent, from: Turning) {
        val to = Arrange.snapAngle(from.rot + (TwoFingers(e).angleDeg - from.angleDeg))
        if (to != rot && to % 90f == 0f) table.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val a = Math.toRadians((to - from.rot).toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        holdX = from.holdX * c - from.holdY * s; holdY = from.holdX * s + from.holdY * c; rot = to
        x = e.getX(0); y = e.getY(0)
        align(camera.toMm(x, y)); table.invalidate()
    }

    override fun fingerUp(e: MotionEvent): TableGesture {
        if (turning == null) return this
        turning = null
        if (e.actionIndex != 0) return this
        // The dragging finger lifted first: it stays where it is.
        drop(e.getX(0), e.getY(0)); end()
        return Pinch.over(table)
    }

    override fun up(e: MotionEvent) {
        if (moved) drop(e.x, e.y) else thing.tap(e.x, e.y)
        end()
    }

    override fun cancel() = end()

    private fun drop(x: Float, y: Float) {
        val at = camera.toMm(x, y).apply { offset(snapX.toFloat(), snapY.toFloat()) }
        thing.drop(Drop(at, at.x - holdX, at.y - holdY, rot, table.spots.dropSlotAt(at.x, at.y), table.basket.contains(x, y), face.hoverTab))
    }

    private fun end() { face.hoverTab = null; table.still.release() }

    /**
     * A gentle pull lining it up with what else is on the face: tops, centres and ends, and even gaps in
     * a row (owner, 2026-12-20: slight, never eager). Not while it is over a drop target (a loop, a
     * holder, a tab, the bin).
     */
    private fun align(at: PointF) {
        val was = guides.isNotEmpty()
        snapX = 0.0; snapY = 0.0; guides = emptyList()
        if (!moved || overBasket || overSlot != null || face.hoverTab != null || thing.goesInto(at) != null) return
        val box = thing.outline((at.x - holdX).toDouble(), (at.y - holdY).toDouble(), rot) ?: return
        // About a fingertip's wobble on screen, and never more than 2.5 mm.
        val pull = (SNAP_DP * table.resources.displayMetrics.density / camera.k).toDouble().coerceAtMost(2.5)
        val snap = Arrange.snap(box, table.spots.outlines(but = thing.id), pull)
        snapX = snap.dx; snapY = snap.dy; guides = snap.guides
        if (!was && guides.isNotEmpty()) table.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    // ---- How it shows ----

    override val lifted: Id? get() = thing.id.takeIf { moved }
    override val scene get() = table.still.takeIf { moved }

    /** SAFE-15: the lid lifts as it comes toward the bin, fully open over it. */
    override fun lid(): Float {
        if (!moved) return 0f
        if (overBasket) return 1f
        val b = table.basket
        return (1f - (hypot(x - b.centerX(), y - b.centerY()) - b.width()) / (b.width() * 5f)).coerceIn(0f, 0.8f)
    }

    override fun drawUnderBasket(canvas: Canvas) = camera.inMm(canvas) {
        overSlot?.let { canvas.save(); canvas.translate(0f, WorkshopView.HINGE); CoverFlap.dropHighlight(canvas, it); canvas.restore() }
        for (g in guides) {
            val a = g.atMm.toFloat()
            if (g.vertical) canvas.drawLine(a, -PAST_MM, a, BagFace.FACE_H.toFloat() + PAST_MM, guide) else canvas.drawLine(-PAST_MM, a, BagFace.FACE_W.toFloat() + PAST_MM, a, guide)
        }
    }

    override fun draw(canvas: Canvas) {
        if (!moved) return
        val at = camera.toMm(x, y)
        camera.inMm(canvas) { thing.draw(canvas, (at.x - holdX + snapX).toFloat(), (at.y - holdY + snapY).toFloat(), rot) }
    }

    private companion object {
        /** How near, in dp on screen, it must come to line up with another. */
        const val SNAP_DP = 6f
        /** How far a guide runs past the face. */
        const val PAST_MM = 4f
        val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.35f; color = 0xCCFFF3D6.toInt(); pathEffect = DashPathEffect(floatArrayOf(1.6f, 1.2f), 0f) }
    }
}

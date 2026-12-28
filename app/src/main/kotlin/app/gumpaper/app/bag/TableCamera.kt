package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import kotlin.math.min

/**
 * How the worktable is seen: how close, and where on [view] a face point lies (BAG-20). Every touch and
 * everything drawn there asks this and works out no places for itself, so another way of seeing the
 * bag or a piece of it, such as one that also turns (BAG-23), is a change here only.
 */
internal class TableCamera(private val view: View) {
    /** 1 for the whole bag (owner, 2026-12-20: zoom in to write small). */
    var zoom = 1f
        private set
    /** Screen pixels per face millimetre, and what that is with the whole bag in sight. */
    var k = 1f
        private set
    var wholeK = 1f
        private set
    private var left = 0f; private var top = 0f
    private var wholeLeft = 0f; private var wholeTop = 0f
    private var panX = 0f; private var panY = 0f

    /** Fits the bag to the view as it is now; before anything is drawn or placed. */
    fun layout() {
        val above = -WorkshopView.HINGE + CoverFlap.H
        val high = above + FACE_H
        wholeK = min(view.width * 0.86f / (FACE_W + 2 * WorkshopView.SIDE_MM), view.height * 0.74f / high)
        wholeLeft = (view.width - FACE_W * wholeK) / 2
        wholeTop = (view.height - high * wholeK) / 2 + above * wholeK
        k = wholeK * zoom; left = wholeLeft * zoom + panX; top = wholeTop * zoom + panY
    }

    /** The face point under the view's pixel ([x], [y]). */
    fun toMm(x: Float, y: Float) = PointF((x - left) / k, (y - top) / k)
    /** A face point in the view's pixels. */
    fun toView(mx: Float, my: Float): FloatArray = floatArrayOf(left + mx * k, top + my * k)
    fun toView(r: RectF) = RectF(left + r.left * k, top + r.top * k, left + r.right * k, top + r.bottom * k)

    /** Draws in face millimetres. */
    inline fun inMm(canvas: Canvas, draw: () -> Unit) { canvas.save(); place(canvas); draw(); canvas.restore() }
    fun place(canvas: Canvas) { canvas.translate(left, top); canvas.scale(k, k) }

    /** Zooms to [z] with the face point [mm] under the view's pixel ([x], [y]). */
    fun zoomAbout(z: Float, mm: PointF, x: Float, y: Float) {
        zoom = z.coerceIn(1f, WorkshopView.MAX_ZOOM)
        if (zoom <= 1.001f) { whole(); return }
        panX = x - zoom * (wholeLeft + mm.x * wholeK); panY = y - zoom * (wholeTop + mm.y * wholeK)
        // Keep some of the bag on screen.
        val cx = (wholeLeft + FACE_W / 2 * wholeK) * zoom; val cy = (wholeTop + FACE_H / 2 * wholeK) * zoom
        panX = panX.coerceIn(-cx + view.width * 0.1f, view.width * 0.9f - cx)
        panY = panY.coerceIn(-cy + view.height * 0.1f, view.height * 0.9f - cy)
    }

    /** Back to the whole bag. */
    fun whole() { zoom = 1f; panX = 0f; panY = 0f }

    private companion object {
        const val FACE_W = BagFace.FACE_W.toFloat()
        const val FACE_H = BagFace.FACE_H.toFloat()
    }
}

package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.View
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import kotlin.math.abs

/**
 * The slight pull toward the middle of a cover or spine for what is moved about on it (LETTER-01;
 * owner, 2026-12-30) or a sticker being made, across it and up and down it each on its own, as weak as the one that lines
 * things up in the bag (BAG-20). A dashed line shows the middle it has caught. A divider has none.
 */
internal class CentrePull(private val view: View, kind: DecorBoard.Kind, private val area: RectF) {
    private val pulls = kind != DecorBoard.Kind.FACE
    /** How near the middle words that were just typed must stand to be put there. */
    private val wordsMm = if (kind == DecorBoard.Kind.SPINE) 3.0 else 1.6
    private var across = false; private var along = false

    /** [p] as it shows while it is moved, at [k] pixels per millimetre. */
    fun pulled(p: Placed, k: Float): Placed {
        val near = (Ui.dp(view.context, NEAR_DP) / k).toDouble().coerceAtMost(MOST_MM)
        val dx = area.centerX() - p.centre.x; val dy = area.centerY() - p.centre.y
        val was = across to along
        across = pulls && abs(dx) <= near; along = pulls && abs(dy) <= near
        if (across && !was.first || along && !was.second) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        return if (across || along) p.placedAt(xMm = p.xMm + if (across) dx else 0.0, yMm = p.yMm + if (along) dy else 0.0) else p
    }

    /** Nothing is being moved any more. */
    fun release() { across = false; along = false }

    /** Words just typed close to the middle stand in the middle. */
    fun settled(o: PlacedObject): PlacedObject {
        val off = area.centerX() - o.centre.x
        return if (pulls && o.letters != null && abs(off) < wordsMm) o.placedAt(xMm = o.xMm + off) else o
    }

    /** The middle it has caught, on a canvas in millimetres. */
    fun draw(canvas: Canvas) {
        if (across) canvas.drawLine(area.centerX(), area.top, area.centerX(), area.bottom, guide)
        if (along) canvas.drawLine(area.left, area.centerY(), area.right, area.centerY(), guide)
    }

    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.3f; color = (if (kind == DecorBoard.Kind.CARD) 0xCC5B4632 else 0xCCFFF3D6).toInt(); pathEffect = DashPathEffect(floatArrayOf(1.6f, 1.2f), 0f) }

    private companion object {
        const val NEAR_DP = 8f
        const val MOST_MM = 2.5
    }
}

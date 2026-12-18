package app.gumpaper.ink

import androidx.ink.brush.Brush
import androidx.ink.brush.BrushBehavior
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.BrushPaint
import androidx.ink.brush.BrushTip
import androidx.ink.brush.SelfOverlap
import androidx.ink.brush.StockBrushes
import androidx.ink.brush.behavior.SourceNode
import androidx.ink.brush.behavior.TargetNode
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType

/**
 * Jetpack Ink brushes from immutable brush-style snapshots. Strokes are built in surface
 * millimetres, so brush sizes are millimetres too. Families are built once and shared.
 *
 * Ink draws pens and highlighters. Pencil and wax are drawn by [GrainRenderer] for wet and dry
 * ink alike (Ink's software-canvas path drops per-vertex opacity, ADR 0017), so their Ink brush
 * is only the wet-ink preview shape.
 */
object Brushes {
    /** Mesh tolerance in millimetres: well under a pixel at the deepest zoom. */
    const val EPSILON_MM = 0.01f

    private val fixedPen by lazy { StockBrushes.marker() }
    private val pressurePen by lazy { StockBrushes.pressurePen() }
    private val roundHighlighter by lazy { StockBrushes.highlighter(SelfOverlap.DISCARD) }

    /** Square-cornered horizontal nib fixed to the paper (Section 9.2, highlighter). */
    private val rectHighlighter by lazy {
        BrushFamily(
            tip = BrushTip(scaleX = 0.25f, scaleY = 1f, cornerRounding = 0f, rotationDegrees = 0f),
            paint = BrushPaint(selfOverlap = SelfOverlap.DISCARD),
        )
    }

    private fun pressureOpacity(lo: Float) = BrushBehavior(
        TargetNode(TargetNode.Target.OPACITY_MULTIPLIER, lo, 1f, SourceNode(SourceNode.Source.NORMALIZED_PRESSURE, 0f, 1f)),
    )

    private val pencilPreview by lazy {
        BrushFamily(tip = BrushTip(behaviors = listOf(pressureOpacity(0.3f))), paint = BrushPaint(selfOverlap = SelfOverlap.DISCARD))
    }

    private val waxPreview by lazy {
        BrushFamily(tip = BrushTip(behaviors = listOf(pressureOpacity(0.35f))), paint = BrushPaint(selfOverlap = SelfOverlap.DISCARD))
    }

    private val chiselCache = HashMap<Int, BrushFamily>()

    /** Calligraphy nib: a thin flat tip at a fixed angle, so width follows direction. */
    private fun chisel(angleDeg: Float): BrushFamily = synchronized(chiselCache) {
        chiselCache.getOrPut(Math.round(angleDeg)) {
            BrushFamily(tip = BrushTip(scaleX = 1f, scaleY = 0.18f, cornerRounding = 0.3f, rotationDegrees = angleDeg), paint = BrushPaint(selfOverlap = SelfOverlap.DISCARD))
        }
    }

    fun family(s: BrushStyle): BrushFamily = when (s.tool) {
        ToolType.PEN -> when {
            s.nib == Nib.CHISEL -> chisel(s.nibAngleDeg)
            s.pressureWidth -> pressurePen
            else -> fixedPen
        }
        ToolType.HIGHLIGHTER -> if (s.nib == Nib.RECTANGLE) rectHighlighter else roundHighlighter
        ToolType.PENCIL -> pencilPreview
        ToolType.WAX -> waxPreview
        else -> error("${s.tool.code} leaves no ink")
    }

    /** Colour with the style's opacity applied. */
    fun argb(s: BrushStyle): Int {
        val a = ((s.argb ushr 24) * s.opacity).toInt().coerceIn(0, 255)
        return (s.argb and 0x00FFFFFF) or (a shl 24)
    }

    fun brush(s: BrushStyle): Brush = Brush.createWithColorIntArgb(family(s), argb(s), s.sizeMm, EPSILON_MM)

    /**
     * The same stroke shape with no visible colour: tints on printed text are drawn wet by the
     * page itself, under the text, so the wet layer above everything must not show them.
     */
    fun invisible(s: BrushStyle): Brush = Brush.createWithColorIntArgb(family(s), 0x01000000, s.sizeMm, EPSILON_MM)

    /** Half of the widest mark the style can make, in millimetres (stored bounds padding). */
    fun reachMm(s: BrushStyle): Double = s.sizeMm.toDouble() * (if (s.pressureWidth) 0.75 else 0.5) + 0.1
}

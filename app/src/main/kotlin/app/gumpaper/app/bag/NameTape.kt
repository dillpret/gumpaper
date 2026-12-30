package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.ToolType

/** The strip of masking tape wrapped round a tool with its name on it (TOOL-05), the same wherever the tool is drawn. */
object NameTape {
    private val tape = RectF()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * The tape of [tool], if [label] is one, in the tool's own millimetres: written straight on with real
     * ink, which [ink] draws, and shaded across the barrel after the ink so tape and writing both wrap
     * round it (owner, 2026-12-19: the flat label looked stuck on the picture, not on the pen).
     */
    fun draw(canvas: Canvas, tool: ToolType, label: LabelInk, ink: () -> Unit) {
        val s = ToolSize.of(tool)
        if (label.space != LabelInk.Space.OBJECT) { LabelArt.nameTape(canvas, label, s.widthMm, s.lengthMm); return }
        val t = s.nameTape(tape)
        val curve = t.width() * 0.12f
        path.reset()
        path.moveTo(t.left, t.top); path.quadTo(t.centerX(), t.top + curve, t.right, t.top)
        path.lineTo(t.right, t.bottom); path.quadTo(t.centerX(), t.bottom + curve, t.left, t.bottom); path.close()
        paint.shader = null; paint.color = 0x30000000
        canvas.save(); canvas.translate(0.25f, 0.4f); canvas.drawPath(path, paint); canvas.restore()
        paint.color = LabelArt.TAPE; canvas.drawPath(path, paint)
        canvas.save(); canvas.clipPath(path)
        ink()
        // Light from the upper left: a bright band, then the barrel turning away into shade.
        paint.shader = LinearGradient(t.left, 0f, t.right, 0f,
            intArrayOf(0x40000000, 0x00000000, 0x30FFFFFF, 0x00000000, 0x48000000), floatArrayOf(0f, 0.18f, 0.32f, 0.62f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(path, paint); paint.shader = null
        canvas.restore()
    }

    /** What is written on the tools of a flap drawn at [pxPerMm]. [mirrored]: the flap hangs mirrored for the left hand, and the writing must not. */
    class Names(private val of: (Id) -> LabelInk, private val pxPerMm: Float, private val mirrored: Boolean = false) {
        /** [item] with its tape and a Keepsake's ribbon, in its own millimetres. */
        fun draw(canvas: Canvas, item: BagContents.Item, art: BagArt) {
            val tool = item.stationery.tool; val label = of(item.stationery.id)
            art.tools.draw(canvas, tool, item.stationery.style?.let(art.styleOf))
            canvas.save(); if (mirrored) canvas.scale(-1f, 1f)
            draw(canvas, tool, label) { art.decor.ink.draw(canvas, label, pxPerMm) }
            canvas.restore()
            if (item.stationery.keepsake != null) KeepsakeArt.ribbon(canvas, tool, KeepsakeArt.FLAP_RIBBON_AT)
        }
    }
}

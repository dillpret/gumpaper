package app.gumpaper.app.pictures

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.TapeShape
import app.gumpaper.ink.toPath
import kotlin.math.hypot
import kotlin.math.max

/**
 * A torn edge (OBJECT-18), the same on photos, scraps and clippings: the printed face gives way
 * before the paper does, so a rough, paler strip of the paper's own core shows beside it, broad in
 * some stretches and gone in others (owner, 2026-12-30, after his reference picture; the soft fade
 * of version 0.3.1 looked airbrushed).
 * In the piece's own millimetres; nothing is kept between calls, so tile threads can share it.
 */
object TornEdge {
    /**
     * Lets [face] draw the piece, and where [look] is torn draws the core beside it. [c] must be
     * clipped to the piece's shape [shape]. [paperArgb]: its paper, where it has no frame.
     */
    fun draw(c: Canvas, shape: Path, size: MmSize, look: ObjectLook, k: Double, paperArgb: Int, face: () -> Unit) {
        if (!look.tears) { face(); return }
        val ring = ObjectShape.tornFace(size, look); val inside = ring.toPath()
        val argb = if (look.frame != FrameStyle.NONE && look.frameMm > 0) look.frameArgb else paperArgb
        val dark = SheetArt.luma(argb) < 0.35f
        // The core goes under the face: drawn over it, a hairline of the face's colour would show along the outer edge.
        c.drawColor(SheetArt.blend(argb, CORE, if (dark) 0.3f else 0.62f))
        SheetArt.pulp(c, shape, k)
        c.save(); c.clipPath(inside); face(); c.restore()
        drawRip(c, ring, inside, k, dark)
    }

    /**
     * The ends of a strip torn off by hand (Section 9.2): frayed and paler, as washi and masking
     * tape bare their fibres and plastic turns white where it is stretched. [c] must be clipped to the strip.
     */
    fun drawTapeEnds(c: Canvas, size: MmSize, look: ObjectLook) {
        val whole = TapeShape.torn(size, look.seed, face = true).toPath()
        c.save(); c.clipOutPath(whole)
        c.drawColor(if (look.material.plastic) 0x59FFFFFF else 0x94FBF8F1.toInt())
        c.restore()
    }

    /** The shade the face throws on the core beside it, and loose fibres where it gave way. */
    private fun drawRip(c: Canvas, ring: Outline, face: Path, k: Double, dark: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.save()
        c.clipOutPath(face)
        if (k > 2.5) {
            // The face stands a hair above the core and shades it; the light comes from the top, as for every shadow.
            p.color = if (dark) 0x70000000 else 0x4A3A2A1A
            p.maskFilter = BlurMaskFilter(max(0.22f, (0.6 / k).toFloat()), BlurMaskFilter.Blur.NORMAL)
            c.save(); c.translate(0.05f, 0.14f); c.drawPath(face, p); c.restore()
            p.maskFilter = null
        }
        c.restore()
        if (k < 4) return
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 0.05f
        val threads = fibres(ring)
        p.color = if (dark) 0x20FFFFFF else 0x48FFFFFF; c.drawLines(threads, 0, threads.size / 2 / 4 * 4, p)
        p.color = if (dark) 0x30000000 else 0x14402E1C; c.drawLines(threads, threads.size / 2 / 4 * 4, threads.size - threads.size / 2 / 4 * 4, p)
    }

    /** Short loose fibres lying across the line where the face gave way. Seeded by the edge itself, so every tile agrees. */
    private fun fibres(outline: Outline): FloatArray {
        val ring = outline.rings.maxBy { it.size }; val n = ring.size / 2
        val out = FloatArray(n * 4)
        var seed = n * 7919L + 17
        fun next(): Double { seed = (seed * 0x5DEECE66DL + 0xB) and ((1L shl 48) - 1); return (seed ushr 22) / (1L shl 26).toDouble() }
        for (m in 0 until n) {
            // Every other one first, so the pale and the dark threads are mixed all the way round.
            val i = if (m < (n + 1) / 2) m * 2 else (m - (n + 1) / 2) * 2 + 1
            val x = ring[2 * i]; val y = ring[2 * i + 1]; val j = (i + 1) % n
            val dx = ring[2 * j] - x; val dy = ring[2 * j + 1] - y; val l = hypot(dx, dy).coerceAtLeast(1e-6)
            // A long clean side has no rip to have fibres, and elsewhere they come in tufts.
            val tuft = next(); val long = if (l > 1.2 || tuft < 0.55) 0.0 else 0.08 + 0.4 * next() * next(); val lean = (next() - 0.5) * 3
            val vx = (-dy / l + dx / l * lean) * long; val vy = (dx / l + dy / l * lean) * long
            out[4 * m] = (x - vx).toFloat(); out[4 * m + 1] = (y - vy).toFloat()
            out[4 * m + 2] = (x + vx).toFloat(); out[4 * m + 3] = (y + vy).toFloat()
        }
        return out
    }

    /** What paper is made of under its colour. */
    private const val CORE = 0xFFFBF8F1.toInt()
}

package app.gumpaper.core.bag

import kotlin.math.cos
import kotlin.math.sin

/**
 * Starter tab pictures as real, erasable ink (owner, 2026-12-19: a tab icon is fine only as a
 * starter default drawn with actual ink). The same drawings the tabs used to show, traced as pen
 * lines in tab millimetres ([LabelInk.Space.OBJECT], origin at the tab's top-left corner), so
 * they can be rubbed out and redrawn like anything else written on the bag.
 */
object TabInk {
    /** Pale thread cream, readable on every divider colour. */
    const val ARGB = 0xFFF6EEDC.toInt()
    /** A divider tab's size in millimetres (the bag face draws tabs this size). */
    const val TAB_W = 28f
    const val TAB_H = 11f

    /** The picture for [icon] on a tab [tabW] by [tabH] millimetres. Unknown names draw a star. */
    fun starter(icon: String, tabW: Float, tabH: Float): LabelInk {
        val s = 7.5f; val h = s / 2
        val w = s * 0.09f
        val b = Builder(tabW / 2, tabH / 2 + 0.6f, w)
        when (icon) {
            "book" -> {
                b.path { m(0f, -h * 0.55f); q(-h * 0.5f, -h * 0.8f, -h, -h * 0.55f); l(-h, h * 0.6f); q(-h * 0.5f, h * 0.35f, 0f, h * 0.6f); z() }
                b.path { m(0f, -h * 0.55f); q(h * 0.5f, -h * 0.8f, h, -h * 0.55f); l(h, h * 0.6f); q(h * 0.5f, h * 0.35f, 0f, h * 0.6f); z() }
            }
            "notebook" -> {
                b.roundRect(-h * 0.7f, -h, h * 0.7f, h, s * 0.08f)
                for (i in 0..3) b.dot(-h * 0.7f, -h * 0.65f + i * h * 0.43f, s * 0.1f)
                b.path { m(-h * 0.3f, -h * 0.3f); l(h * 0.45f, -h * 0.3f) }
                b.path { m(-h * 0.3f, h * 0.1f); l(h * 0.45f, h * 0.1f) }
            }
            "pen", "pencil", "highlighter", "wax" -> {
                b.rotation = -40f
                val bw = when (icon) { "highlighter" -> h * 0.42f; "wax" -> h * 0.36f; else -> h * 0.26f }
                b.roundRect(-bw, -h * 1.05f, bw, h * 0.45f, bw * 0.5f)
                if (icon == "highlighter") b.path { m(-bw, h * 0.45f); l(-bw * 0.6f, h * 0.95f); l(-bw * 0.4f, h * 1.0f); l(bw * 0.45f, h * 0.84f); l(bw * 0.6f, h * 0.72f); l(bw, h * 0.45f) }
                else b.path { m(-bw, h * 0.45f); c(-bw, h * 0.75f, -bw * 0.3f, h * 1.05f, 0f, h * 1.05f); c(bw * 0.3f, h * 1.05f, bw, h * 0.75f, bw, h * 0.45f) }
                if (icon == "pen") b.path { m(bw, -h * 0.9f); l(bw * 1.6f, -h * 0.2f) }
                if (icon == "pencil") b.path { m(-bw, h * 0.45f); l(bw, h * 0.45f) }
            }
            "tape" -> { b.circle(0f, 0f, h * 0.85f); b.circle(0f, 0f, h * 0.38f); b.path { m(h * 0.85f, 0f); l(h * 0.85f, h * 0.95f) } }
            "sticker" -> {
                b.path { m(-h * 0.8f, -h * 0.8f); l(h * 0.8f, -h * 0.8f); l(h * 0.8f, h * 0.2f); l(h * 0.2f, h * 0.8f); l(-h * 0.8f, h * 0.8f); z() }
                b.path { m(h * 0.8f, h * 0.2f); l(h * 0.2f, h * 0.2f); l(h * 0.2f, h * 0.8f) }
            }
            "heart" -> b.path { m(0f, h * 0.85f); c(-h * 1.2f, 0f, -h * 0.6f, -h * 1.1f, 0f, -h * 0.35f); c(h * 0.6f, -h * 1.1f, h * 1.2f, 0f, 0f, h * 0.85f) }
            "leaf" -> {
                b.path { m(-h * 0.8f, h * 0.8f); q(-h * 0.9f, -h * 0.7f, h * 0.85f, -h * 0.85f); q(h * 0.7f, h * 0.9f, -h * 0.8f, h * 0.8f) }
                b.path { m(-h * 0.8f, h * 0.8f); l(h * 0.3f, -h * 0.3f) }
            }
            else -> b.path {
                for (i in 0 until 10) {
                    val a = Math.toRadians(-90.0 + i * 36.0); val rr = if (i % 2 == 0) h else h * 0.45f
                    val px = (cos(a) * rr).toFloat(); val py = (sin(a) * rr).toFloat()
                    if (i == 0) m(px, py) else l(px, py)
                }
                z()
            }
        }
        return LabelInk(b.strokes, LabelInk.Space.OBJECT)
    }

    /** Traces lines and curves into strokes, around a centre and optionally turned. */
    private class Builder(val cx: Float, val cy: Float, val width: Float) {
        val strokes = ArrayList<LabelInk.Stroke>()
        var rotation = 0f

        inner class Pen {
            val pts = ArrayList<Float>()
            private var x = 0f; private var y = 0f; private var sx = 0f; private var sy = 0f
            fun m(px: Float, py: Float) { x = px; y = py; sx = px; sy = py; add(px, py) }
            fun l(px: Float, py: Float) { x = px; y = py; add(px, py) }
            fun q(ax: Float, ay: Float, px: Float, py: Float) {
                val x0 = x; val y0 = y
                for (i in 1..STEPS) { val t = i / STEPS.toFloat(); val u = 1 - t; add(u * u * x0 + 2 * u * t * ax + t * t * px, u * u * y0 + 2 * u * t * ay + t * t * py) }
                x = px; y = py
            }
            fun c(ax: Float, ay: Float, bx: Float, by: Float, px: Float, py: Float) {
                val x0 = x; val y0 = y
                for (i in 1..STEPS) {
                    val t = i / STEPS.toFloat(); val u = 1 - t
                    add(u * u * u * x0 + 3 * u * u * t * ax + 3 * u * t * t * bx + t * t * t * px, u * u * u * y0 + 3 * u * u * t * ay + 3 * u * t * t * by + t * t * t * py)
                }
                x = px; y = py
            }
            fun z() = l(sx, sy)
            private fun add(px: Float, py: Float) {
                val r = Math.toRadians(rotation.toDouble())
                val c = cos(r).toFloat(); val s = sin(r).toFloat()
                pts += cx + px * c - py * s; pts += cy + px * s + py * c
            }
        }

        fun path(draw: Pen.() -> Unit) {
            val p = Pen().apply(draw)
            if (p.pts.size >= 2) strokes += LabelInk.Stroke(ARGB, width, p.pts.toFloatArray())
        }

        fun circle(x: Float, y: Float, r: Float) = path {
            for (i in 0..24) { val a = Math.PI * 2 * i / 24; val px = x + (cos(a) * r).toFloat(); val py = y + (sin(a) * r).toFloat(); if (i == 0) m(px, py) else l(px, py) }
        }

        fun dot(x: Float, y: Float, d: Float) { path { m(x, y) }; strokes[strokes.size - 1] = LabelInk.Stroke(ARGB, d, strokes.last().xy) }

        fun roundRect(x0: Float, y0: Float, x1: Float, y1: Float, rad: Float) = path {
            m(x0 + rad, y0); l(x1 - rad, y0); q(x1, y0, x1, y0 + rad); l(x1, y1 - rad); q(x1, y1, x1 - rad, y1)
            l(x0 + rad, y1); q(x0, y1, x0, y1 - rad); l(x0, y0 + rad); q(x0, y0, x0 + rad, y0)
        }

        companion object { const val STEPS = 8 }
    }
}

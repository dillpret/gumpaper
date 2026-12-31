package app.gumpaper.app.create

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint

/** Drawn samples for a notebook's own choices, in the same 48 by 32 units as [BindSample]. */
internal object PageSample {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 1.2f }
    private val dashes = DashPathEffect(floatArrayOf(2f, 2.5f), 0f)

    /** Draws option [value] of choice [kind], or says that it is none of these. */
    fun draw(c: Canvas, kind: String, value: String, ink: Int): Boolean {
        line.color = ink; line.pathEffect = null
        when {
            kind == "structure" -> structure(c, scrolls = value == "scroll")
            kind == "size" -> size(c, value)
            kind == "turn" -> if (value == "landscape") sheet(c, 28f, 20f) else sheet(c, 20f, 28f)
            kind == "endless" -> endless(c, sideways = value.startsWith("wide"), on = value.endsWith("infinite"))
            kind == "ruling" && value == "grid" -> grid(c)
            kind == "ruling" && value == "guides" -> guides(c)
            kind == "ruling" && value == "slanted" -> slanted(c)
            else -> return false
        }
        return true
    }

    private fun sheet(c: Canvas, w: Float, h: Float) = c.drawRect(24f - w / 2, 16f - h / 2, 24f + w / 2, 16f + h / 2, line)

    /** Two pages one under the other, or one with an arrow either side. */
    private fun structure(c: Canvas, scrolls: Boolean) {
        if (!scrolls) {
            sheet(c, 18f, 25f)
            for ((x, d) in listOf(7f to 3f, 41f to -3f)) { c.drawLine(x, 16f, x + d, 12f, line); c.drawLine(x, 16f, x + d, 20f, line) }
            return
        }
        c.drawRect(15f, 2f, 33f, 14f, line); c.drawRect(15f, 18f, 33f, 30f, line)
    }

    /** Each size drawn against the next one up. */
    private fun size(c: Canvas, code: String) = when (code) {
        "a6" -> sheet(c, 9f, 12.7f)
        "a5" -> sheet(c, 12.7f, 18f)
        "a4" -> sheet(c, 16f, 22.6f)
        "a3" -> sheet(c, 20f, 28.3f)
        "screen" -> { sheet(c, 36f, 24f); sheet(c, 31f, 19f) }
        else -> { line.pathEffect = dashes; sheet(c, 18f, 24f); line.pathEffect = null }
    }

    /** Two firm sides and, where it is endless, sides that go on in dashes with an arrow. */
    private fun endless(c: Canvas, sideways: Boolean, on: Boolean) {
        if (!on) { if (sideways) sheet(c, 28f, 16f) else sheet(c, 20f, 26f); return }
        c.save()
        if (!sideways) c.rotate(90f, 24f, 16f)
        // Lying down here, and turned upright for the height.
        val y = if (sideways) 8f else 7f; val e = 32f - y
        c.drawLine(12f, y, 12f, e, line)
        c.drawLine(12f, y, 24f, y, line); c.drawLine(12f, e, 24f, e, line)
        line.pathEffect = dashes
        c.drawLine(24f, y, 36f, y, line); c.drawLine(24f, e, 36f, e, line)
        line.pathEffect = null
        c.drawLine(24f, 16f, 34f, 16f, line); c.drawLine(31f, 13f, 34f, 16f, line); c.drawLine(31f, 19f, 34f, 16f, line)
        c.restore()
    }

    private fun guides(c: Canvas) {
        BindSample.draw(c, "ruling", "blank", line.color)
        line.color = 0x663B5B8C; line.strokeWidth = 0.7f
        for (i in 1..3) {
            c.drawLine(11f, 3f + i * 7f, 37f, 3f + i * 7f, line)
            line.pathEffect = dashes; c.drawLine(11f, -0.5f + i * 7f, 37f, -0.5f + i * 7f, line); line.pathEffect = null
        }
        line.strokeWidth = 1.2f
    }

    private fun slanted(c: Canvas) {
        BindSample.draw(c, "ruling", "blank", line.color)
        line.color = 0x993B5B8C.toInt(); line.strokeWidth = 1.4f
        for (r in 0..4) for (i in 0..5) c.drawPoint(11f + i * 5f + if (r % 2 == 1) 2.5f else 0f, 7f + r * 4.4f, line)
        line.strokeWidth = 1.2f
    }

    private fun grid(c: Canvas) {
        BindSample.draw(c, "ruling", "blank", line.color)
        line.color = 0x553B5B8C
        line.strokeWidth = 0.6f
        for (i in 1..5) c.drawLine(8f, 4f + i * 4f, 40f, 4f + i * 4f, line)
        for (i in 1..7) c.drawLine(8f + i * 4f, 4f, 8f + i * 4f, 28f, line)
        line.strokeWidth = 1.2f
    }
}

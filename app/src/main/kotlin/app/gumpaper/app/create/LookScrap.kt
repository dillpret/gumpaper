package app.gumpaper.app.create

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.app.ui.Ui
import app.gumpaper.text.layout.BibleBinding

/** Scraps of paper in the light and the dark look, for the buttons that choose one. */
internal object LookScrap {
    /** A few ruled lines with some writing on them. */
    fun notebook(c: Canvas, night: Boolean, w: Float, h: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val look = notebookLook(night)
        val u = w / 44f
        p.color = look.paperArgb; c.drawRoundRect(6 * u, 0f, 38 * u, h, 3 * u, 3 * u, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.8f * u; p.color = Ui.palette.line
        c.drawRoundRect(6 * u, 0f, 38 * u, h, 3 * u, 3 * u, p)
        p.color = look.rulingArgb; p.strokeWidth = u
        for (i in 1..4) c.drawLine(7 * u, i * 7 * u, 37 * u, i * 7 * u, p)
        p.color = if (night) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt(); p.strokeWidth = 1.4f * u; p.strokeCap = Paint.Cap.ROUND
        c.drawLine(11 * u, 12.5f * u, 32 * u, 12 * u, p); c.drawLine(11 * u, 19.5f * u, 25 * u, 19.5f * u, p)
    }

    /** Paper, a few lines of print, a margin strip. */
    fun bible(c: Canvas, night: Boolean, w: Float, h: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val look = BibleBinding().withLook(night)
        val u = w / 44f
        p.color = look.paperArgb; c.drawRoundRect(0f, 0f, w * 0.66f, h, 3 * u, 3 * u, p)
        p.color = look.marginPaperArgb; c.drawRoundRect(w * 0.7f, 0f, w, h, 3 * u, 3 * u, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.8f * u; p.color = Ui.palette.line
        c.drawRoundRect(0f, 0f, w * 0.66f, h, 3 * u, 3 * u, p); c.drawRoundRect(w * 0.7f, 0f, w, h, 3 * u, 3 * u, p)
        p.strokeWidth = 2f * u; p.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 4) {
            p.color = if (i == 0) look.headingArgb else look.bodyArgb
            c.drawLine(5 * u, (8 + i * 7) * u, (if (i == 3) 18 else 25) * u, (8 + i * 7) * u, p)
        }
        p.color = if (night) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt(); p.strokeWidth = 1.2f * u
        c.drawLine(34 * u, 12 * u, 40 * u, 11 * u, p); c.drawLine(34 * u, 19 * u, 39 * u, 19 * u, p)
    }
}

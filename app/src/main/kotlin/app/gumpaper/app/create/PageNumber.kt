package app.gumpaper.app.create

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.app.notebook.NotebookArt
import app.gumpaper.app.ui.Ui
import app.gumpaper.text.layout.NotebookBinding

/** The small number at the foot of a page, as the open notebook shows it. */
internal class PageNumber(context: Context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = NotebookArt.NUMBER_SIZE_MM.toFloat(); typeface = Ui.font(context) }

    /** Draws [n] on a page of [b] that ends at [footMm]; [c] is in the page's millimetres. */
    fun draw(c: Canvas, b: NotebookBinding, n: Int, footMm: Float) {
        ink.color = NotebookArt.numberArgb(b)
        c.drawText("$n", NotebookArt.numberX(b).toFloat(), footMm - NotebookArt.NUMBER_FOOT_MM.toFloat(), ink)
    }
}

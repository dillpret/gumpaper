package app.gumpaper.app.pictures

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.StickerStart
import app.gumpaper.ink.toPath

/** A choice of what fills the inside of a drawn sticker (TOOL-15): a little heart drawn in one line, edged with [border] and filled with [inside], or see-through when that is null. */
@SuppressLint("ViewConstructor")
internal class InsideCell(context: Context, name: String, private val border: () -> Int, private val inside: () -> Int?, act: () -> Unit) : LookCell(context, name, ObjectLook(), false, act) {
    private val heart: Path = StickerStart.HEART.outline(SIZE_MM, SIZE_MM / 60).toPath()

    override fun drawSample(canvas: Canvas, paint: Paint) {
        val k = Ui.dp(context, 1.55f)
        canvas.translate(width / 2f, height * 0.39f); canvas.scale(k, k); canvas.translate(-SIZE_MM.toFloat() / 2, -SIZE_MM.toFloat() / 2)
        paint.strokeJoin = Paint.Join.ROUND; paint.style = Paint.Style.STROKE
        paint.color = (Ui.INK and 0xFFFFFF) or 0x66000000; paint.strokeWidth = 5.6f; canvas.drawPath(heart, paint)
        paint.color = border() or OPAQUE; paint.strokeWidth = 5f; canvas.drawPath(heart, paint)
        // What shows through a see-through one is the choice's own card.
        paint.style = Paint.Style.FILL; paint.color = inside()?.or(OPAQUE) ?: if (isSelected) Ui.palette.cellOn else Ui.palette.cell; canvas.drawPath(heart, paint)
        paint.style = Paint.Style.STROKE; paint.color = LINE; paint.strokeWidth = 1.8f; canvas.drawPath(heart, paint)
    }

    private companion object {
        const val SIZE_MM = 28.0
        const val LINE = 0xFFC0392B.toInt()
        const val OPAQUE = 0xFF000000.toInt()
    }
}

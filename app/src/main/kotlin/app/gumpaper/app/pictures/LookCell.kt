package app.gumpaper.app.pictures

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.ink.toPath
import kotlin.math.cos
import kotlin.math.sin

/** One choice of a shape, edge or frame: a little sheet cut or framed that way over its name. */
@SuppressLint("ViewConstructor")
internal open class LookCell(context: Context, private val name: String, sample: ObjectLook, private val traced: Boolean, act: () -> Unit) : View(context) {
    private val back = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f) }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics); textAlign = Paint.Align.CENTER }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outer: Path; private val window: Path?; private val box: MmRect; private val frame = sample.frameArgb
    private val glossy = sample.finish == Finish.GLOSSY; private val crinkled = sample.crinkled

    init {
        val sheet = MmSize(26.0, 19.0)
        val o = if (traced) Outline(listOf(DoubleArray(80) { i -> val t = i / 2 * Math.PI * 2 / 40; val r = 1 + 0.09 * sin(3 * t + 0.6) + 0.05 * cos(2 * t); if (i % 2 == 0) 13 + 11.0 * r * cos(t) else 9.5 + 8.2 * r * sin(t) }))
            else ObjectShape.outline(sheet, sample) ?: Outline.rect(sheet.width, sheet.height)
        outer = o.toPath(); box = o.bounds
        window = if (sample.frame == FrameStyle.NONE) null else ObjectShape.window(sheet, sample).toPath()
        background = back; contentDescription = name; isClickable = true
        setOnClickListener { act() }
    }

    fun on(yes: Boolean) {
        isSelected = yes
        back.setColor(if (yes) Ui.palette.cellOn else Ui.palette.cell)
        back.setStroke(Ui.dp(context, if (yes) 2f else 1f).toInt(), if (yes) Ui.ACCENT else Ui.palette.line)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save(); drawSample(canvas, paint); canvas.restore()
        words.color = Ui.INK
        canvas.drawText(name, width / 2f, height - Ui.dp(context, 10f), words)
    }

    /** What stands over the name. */
    protected open fun drawSample(canvas: Canvas, paint: Paint) {
        val k = Ui.dp(context, 1.55f)
        canvas.translate(width / 2f, height * 0.4f); canvas.scale(k, k)
        canvas.translate(-((box.minX + box.maxX) / 2).toFloat(), -((box.minY + box.maxY) / 2).toFloat())
        paint.style = Paint.Style.FILL
        paint.color = if (window == null) SAMPLE else frame; canvas.drawPath(outer, paint)
        if (window != null) { paint.color = SAMPLE; canvas.drawPath(window, paint) }
        if (glossy) SheetArt.gloss(canvas, box)
        if (crinkled) Crinkle.draw(canvas, CREASED, box, box, k.toDouble())
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.5f; paint.color = (Ui.INK and 0xFFFFFF) or 0x66000000
        if (traced) paint.pathEffect = DashPathEffect(floatArrayOf(2f, 1.6f), 0f)
        canvas.drawPath(outer, paint); paint.pathEffect = null
    }

    companion object {
        internal const val SAMPLE = 0xFF8FA9BF.toInt()
        private val CREASED = ObjectLook(crinkled = true)
    }
}

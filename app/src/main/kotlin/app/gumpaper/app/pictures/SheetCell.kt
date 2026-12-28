package app.gumpaper.app.pictures

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.Beneath
import app.gumpaper.ink.toPath

/**
 * One choice on the bench for pads and stickers: a little piece made that way, over its name. It
 * is drawn by the code that draws the pieces on a page, so it always tells the truth. A
 * see-through one lies over a few lines of writing, to show how much comes through.
 */
@SuppressLint("ViewConstructor")
class SheetCell(
    context: Context,
    val name: String,
    private val art: ObjectArt,
    private val bag: Id,
    private val kind: SurfaceKind,
    private val sample: () -> Sheet,
    /** Drawn to the scale that fits a piece this size, so sizes can be compared; null fits each. */
    private val fits: MmSize? = null,
    act: () -> Unit,
) : View(context) {
    private val back = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f) }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context); textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics)
    }
    private var picture: Bitmap? = null
    private var shown: Sheet? = null

    init { background = back; contentDescription = name; isClickable = true; setOnClickListener { act() }; on(false) }

    fun on(yes: Boolean) {
        isSelected = yes
        back.setColor(if (yes) Ui.palette.cellOn else Ui.palette.cell)
        back.setStroke(Ui.dp(context, if (yes) 2f else 1f).toInt(), if (yes) Ui.ACCENT else Ui.palette.line)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val foot = words.fontSpacing + Ui.dp(context, 7f)
        val sheet = sample()
        var p = picture
        if (p == null || sheet != shown || p.width != width) {
            p = draw(sheet, width, (height - foot).toInt().coerceAtLeast(1)); picture = p; shown = sheet
        }
        canvas.drawBitmap(p, 0f, 0f, null)
        words.color = Ui.INK
        canvas.drawText(name, width / 2f, height - Ui.dp(context, 8f), words)
    }

    private fun draw(sheet: Sheet, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val seen = (ObjectShape.outline(sheet.size, sheet.look) ?: Outline.rect(sheet.size.width, sheet.size.height)).bounds
        val pad = Ui.dp(context, 7f)
        val k = minOf((w - 2 * pad) / (fits?.width ?: seen.width), (h - 1.4 * pad) / (fits?.height ?: seen.height))
        val ox = w / 2.0 / k - (seen.minX + seen.maxX) / 2; val oy = (h / 2.0 + pad * 0.25) / k - (seen.minY + seen.maxY) / 2
        var beneath: Beneath? = null
        if (!sheet.look.opaque) {
            val under = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val u = Canvas(under); u.drawColor(WRITTEN_ON)
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3630.toInt(); strokeWidth = Ui.dp(context, 1.8f); strokeCap = Paint.Cap.ROUND }
            for (i in 0..3) { val y = h * (0.26f + 0.17f * i); u.drawLine(pad * 1.2f, y, w - pad * (if (i == 3) 4f else 1.2f), y, line) }
            val round = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(under, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            c.drawRoundRect(pad * 0.6f, pad * 0.6f, w - pad * 0.6f, h.toFloat(), pad * 0.6f, pad * 0.6f, round)
            beneath = Beneath(under, MmRect(0.0, 0.0, w / k, h / k), k)
        }
        c.scale(k.toFloat(), k.toFloat())
        if (beneath == null) { c.save(); c.translate(ox.toFloat(), oy.toFloat()); CutArt.drawShadow(c, (ObjectShape.outline(sheet.size, sheet.look) ?: Outline.rect(sheet.size.width, sheet.size.height)).toPath(), k, Ui.palette.dark, 1f, 1f, 0f); c.restore() }
        art.drawPiece(c, sheet, kind, bag, k, ox, oy, beneath, pageArgb = if (beneath == null) sheet.look.paperArgb else WRITTEN_ON)
        return out
    }

    private companion object { const val WRITTEN_ON = 0xFFFBF7EC.toInt() }
}

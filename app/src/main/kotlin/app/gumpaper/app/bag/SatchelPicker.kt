package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import app.gumpaper.app.Ui
import app.gumpaper.core.bag.SatchelLook

/**
 * Choosing the satchel's material and colour (BAG-17), with no words: three small satchel
 * swatches (leather, canvas, felt) above a row of colours. Each tap applies at once.
 */
class SatchelPicker(context: Context, initial: SatchelLook, private val onChange: (SatchelLook) -> Unit, private val onDecorateFlap: (() -> Unit)? = null, private val onWriteFlap: (() -> Unit)? = null) : LinearLayout(context) {
    var look = initial
        private set
    private val swatches = ArrayList<Swatch>()

    init {
        orientation = VERTICAL
        val pad = Ui.dp(context, 14f).toInt(); setPadding(pad, pad, pad, pad)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.palette.card) }
        elevation = Ui.dp(context, 12f)
        val materials = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        for (m in SatchelLook.Material.entries) {
            val sw = Swatch(context, m).also { swatches += it }
            sw.contentDescription = "Satchel material: ${m.code}"
            sw.setOnClickListener { set(look.copy(material = m)) }
            val s = Ui.dp(context, 64f).toInt()
            materials.addView(sw, LayoutParams(s, s).apply { setMargins(pad / 3, 0, pad / 3, 0) })
        }
        addView(materials)
        val grid = android.widget.GridLayout(context).apply { columnCount = 6 }
        for (c in SatchelLook.COLOURS) {
            val dot = View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c); setStroke(Ui.dp(context, 1f).toInt(), 0x33000000) }
                contentDescription = "Satchel colour"
                setOnClickListener { set(look.copy(argb = c)) }
            }
            val s = Ui.dp(context, 48f).toInt()
            grid.addView(dot, android.widget.GridLayout.LayoutParams().apply { width = s; height = s; setMargins(pad / 4, pad / 4, pad / 4, pad / 4) })
        }
        addView(grid, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad })
        // BAG-17: write the bag's name on its flap by hand.
        onWriteFlap?.let { write -> addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.LABEL, "Write a name on the flap") { write() },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad; gravity = Gravity.CENTER_HORIZONTAL }) }
        // BAG-17, LETTER-01: or stickers, tape, photos and lettering.
        onDecorateFlap?.let { decorate -> addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.STICKER, "Decorate the flap") { decorate() },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad / 2; gravity = Gravity.CENTER_HORIZONTAL }) }
        refresh()
    }

    private fun set(l: SatchelLook) { look = l; refresh(); onChange(l) }

    private fun refresh() = swatches.forEach { it.invalidate() }

    /** A tiny satchel in one material, in the current colour; ringed when chosen. */
    private inner class Swatch(context: Context, val material: SatchelLook.Material) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            p.style = Paint.Style.FILL; p.color = look.argb
            r.set(w * 0.12f, h * 0.28f, w * 0.88f, h * 0.88f); canvas.drawRoundRect(r, w * 0.14f, w * 0.14f, p)
            p.color = ToolArt.mix(look.argb, 0xFF000000.toInt(), 0.18f)
            r.set(w * 0.12f, h * 0.28f, w * 0.88f, h * 0.55f); canvas.drawRoundRect(r, w * 0.14f, w * 0.14f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.05f; p.color = ToolArt.mix(look.argb, 0xFF000000.toInt(), 0.3f)
            r.set(w * 0.32f, h * 0.1f, w * 0.68f, h * 0.4f); canvas.drawArc(r, 180f, 180f, false, p)
            // The material's surface, so the three read apart.
            p.strokeWidth = w * 0.012f
            when (material) {
                SatchelLook.Material.CANVAS -> { p.color = 0x30000000; var x = w * 0.16f; while (x < w * 0.86f) { canvas.drawLine(x, h * 0.3f, x, h * 0.86f, p); x += w * 0.05f } }
                SatchelLook.Material.FELT -> { p.color = 0x40FFFFFF; val rnd = java.util.Random(3); repeat(60) { val x = w * (0.16f + rnd.nextFloat() * 0.68f); val y = h * (0.32f + rnd.nextFloat() * 0.52f); canvas.drawLine(x, y, x + w * 0.03f, y + w * 0.02f, p) } }
                SatchelLook.Material.LEATHER -> {
                    p.color = 0x88F3E3C8.toInt(); p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(w * 0.04f, w * 0.03f), 0f)
                    r.set(w * 0.18f, h * 0.6f, w * 0.82f, h * 0.82f); canvas.drawRoundRect(r, w * 0.08f, w * 0.08f, p); p.pathEffect = null
                }
            }
            if (look.material == material) {
                p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.045f; p.color = Ui.ACCENT
                r.set(w * 0.03f, h * 0.03f, w * 0.97f, h * 0.97f); canvas.drawRoundRect(r, w * 0.2f, w * 0.2f, p)
            }
        }
    }

    companion object {
        /** Shows the picker with its top-left at ([x], [y]) in screen pixels over [parent]'s window. */
        fun showAt(parent: View, x: Int, y: Int, initial: SatchelLook, onChange: (SatchelLook) -> Unit, onDecorateFlap: (() -> Unit)? = null, onWriteFlap: (() -> Unit)? = null): PopupWindow {
            val picker = SatchelPicker(parent.context, initial, onChange, onDecorateFlap, onWriteFlap)
            return PopupWindow(picker, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
                elevation = Ui.dp(parent.context, 50f)
                showAtLocation(parent, android.view.Gravity.TOP or android.view.Gravity.START, x, y)
            }
        }

        fun show(anchor: View, initial: SatchelLook, onChange: (SatchelLook) -> Unit, onDecorateFlap: (() -> Unit)? = null, onWriteFlap: (() -> Unit)? = null): PopupWindow {
            val picker = SatchelPicker(anchor.context, initial, onChange, onDecorateFlap, onWriteFlap)
            return PopupWindow(picker, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
                elevation = Ui.dp(anchor.context, 50f)
                showAsDropDown(anchor)
            }
        }
    }
}

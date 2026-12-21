package app.gumpaper.app.study

import android.content.Context
import android.graphics.Bitmap
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui

/**
 * A picked cross reference waiting to be laid down (XREF-05): the clipping itself, already cut
 * from its Bible, held over the page at a slight tilt like a scrap in the hand, with its range
 * steppers (XREF-03) and a cancel cross. Tapping visible study paper places it; cancelling (the
 * cross, or Back) creates nothing. It never covers the page's centre: it hangs under the top
 * controls of the Bible panel.
 */
class PendingClipView(context: Context) : LinearLayout(context) {
    var onCancel: (() -> Unit)? = null
    /** Range change: which end (true = start) and direction (-1 earlier, +1 later). */
    var onAdjust: ((Boolean, Int) -> Unit)? = null

    private val scrap = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; rotation = -1.6f; adjustViewBounds = true }
    private val label = TextView(context).apply { typeface = Ui.font(context); textSize = 15f; setTextColor(Ui.INK); gravity = Gravity.CENTER }
    private val hint = TextView(context).apply { typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.75f; gravity = Gravity.CENTER
        text = "The arrows move the first and last verse. Tap the page, or a note in the margin, to lay it down" }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val pad = Ui.dp(context, 10f).toInt()
        setPadding(pad, pad, pad, pad)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor((Ui.palette.card and 0x00FFFFFF) or 0xF0000000.toInt()) }
        elevation = Ui.dp(context, 14f)
        addView(scrap, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun step(text: String, desc: String, start: Boolean, dir: Int) = Ui.pill(context, text) { onAdjust?.invoke(start, dir) }.apply { contentDescription = desc }
        val g = Ui.dp(context, 4f).toInt()
        fun lp() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(g, 0, g, 0) }
        row.addView(step("‹", "Start one verse earlier", true, -1), lp())
        row.addView(step("›", "Start one verse later", true, +1), lp())
        row.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(g * 3, 0, g * 3, 0) })
        row.addView(step("‹", "End one verse earlier", false, -1), lp())
        row.addView(step("›", "End one verse later", false, +1), lp())
        row.addView(Ui.iconPill(context, IconDrawable.Icon.CLOSE, "Put the clipping away") { onCancel?.invoke() }, lp().apply { leftMargin = g * 4 })
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad })
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad / 2 })
    }

    private var sendPill: android.view.View? = null

    /**
     * Offers to carry the held clipping into the notebook last open beside this Bible (reading,
     * then sending a passage to the notes in progress); [act] opens it with the clipping still held.
     */
    fun offerSend(act: () -> Unit) {
        sendPill?.let { removeView(it) }
        sendPill = Ui.pill(context, "Lay it in the notebook ›") { act() }.apply { contentDescription = "Lay it in the notebook" }
        addView(sendPill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
    }

    /** What tapping does with it (the Bible and margin, or a notebook page). */
    var hintText: CharSequence
        get() = hint.text
        set(v) { hint.text = v }

    private var bmp: Bitmap? = null

    fun show(reference: String, picture: Bitmap?) {
        label.text = reference
        val old = bmp
        bmp = picture
        scrap.setImageBitmap(picture)
        old?.takeIf { it !== picture }?.recycle()
        val maxH = (resources.displayMetrics.heightPixels * 0.26f).toInt()
        scrap.maxHeight = maxH
        scrap.maxWidth = (resources.displayMetrics.widthPixels * 0.5f).toInt()
    }

    val referenceText: String get() = label.text.toString()

    fun release() { scrap.setImageDrawable(null); bmp?.recycle(); bmp = null }
}

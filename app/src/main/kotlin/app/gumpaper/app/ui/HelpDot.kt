package app.gumpaper.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** A faint pencilled "?" in a soft ring, beside a setting whose name is not enough (UX-13). */
@SuppressLint("ViewConstructor")
class HelpDot(context: Context, about: String, act: () -> Unit) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.font(context) }

    init {
        isClickable = true; tooltipText = "What this does"; contentDescription = "What is $about?"
        setOnClickListener { act() }
    }

    override fun onDraw(canvas: Canvas) {
        val r = Ui.dp(context, 10f); val cx = width / 2f; val cy = height / 2f
        p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1.2f); p.color = Ui.INK; p.alpha = 90
        canvas.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.FILL; p.textSize = Ui.dp(context, 13f)
        canvas.drawText("?", cx, cy - (p.descent() + p.ascent()) / 2, p)
    }
}

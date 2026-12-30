package app.gumpaper.app.bag

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id

/**
 * The eraser's size (BAG-11): fixed on screen, whatever the zoom (owner, 2026-12-18), and
 * remembered. [px] is its radius now, [set] changes it and [keep] saves it.
 */
class EraserSize(val px: () -> Float, private val set: (Float) -> Unit, private val keep: () -> Unit) {
    /** A small popup with a slider under [eraser] on the [satchel] over [over], opened by tapping the eraser again while it is in hand. */
    fun offer(over: View, satchel: SatchelView, eraser: Id?, leftHanded: Boolean): PopupWindow {
        // Just under the eraser on the satchel (critique 2026-12-19: a shadowed name sent it to
        // the middle of the screen, far from the eraser it belongs to).
        val ex = eraser?.let { satchel.toolCentreX(it) } ?: 0f
        return offer(over, if (leftHanded) satchel.right - ex else satchel.left + ex, satchel.bottom.toFloat())
    }

    /** The same slider under the eraser in quick slot [slot] of the open bag on the [table]. */
    internal fun offer(over: View, table: Worktable, slot: Int): PopupWindow {
        val at = table.toView(CoverFlap.slotX(slot), WorkshopView.HINGE + CoverFlap.POKE)
        return offer(over, table.left + at[0], table.top + at[1])
    }

    /** The same slider hung from the point ([x], [y]) of [over]. */
    fun offer(over: View, x: Float, y: Float): PopupWindow {
        val context = over.context
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val p = Ui.dp(context, 12f).toInt(); setPadding(p, p / 2, p, p / 2)
            background = GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 28f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        }
        val dot = object : View(context) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Ui.ACCENT }
            override fun onDraw(c: Canvas) {
                paint.strokeWidth = Ui.dp(context, 2f)
                c.drawCircle(width / 2f, height / 2f, px().coerceAtMost(width / 2f - 2f), paint)
            }
        }
        val side = (MAX_PX * 2 + Ui.dp(context, 8f)).toInt()
        row.addView(TextView(context).apply { typeface = Ui.font(context); text = "Eraser size"; textSize = 15f; setTextColor(Ui.INK); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(context, 6f).toInt(); marginEnd = Ui.dp(context, 8f).toInt() })
        row.addView(dot, LinearLayout.LayoutParams(side, side))
        val slider = SeekBar(context).apply {
            contentDescription = "Eraser size"
            // In the chrome's own colours: the system's track can't be seen on the dark card.
            thumbTintList = ColorStateList.valueOf(Ui.ACCENT); progressTintList = thumbTintList
            progressBackgroundTintList = ColorStateList.valueOf((Ui.INK and 0x00FFFFFF) or 0x88000000.toInt())
            max = (MAX_PX - MIN_PX).toInt()
            progress = (px() - MIN_PX).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) { set(MIN_PX + v); dot.invalidate() }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = keep()
            })
        }
        row.addView(slider, LinearLayout.LayoutParams(Ui.dp(context, 220f).toInt(), Ui.dp(context, 48f).toInt()))
        return PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 6f); isOutsideTouchable = true
            setOnDismissListener { keep() }
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            showAtLocation(over, Gravity.TOP or Gravity.START, (x - row.measuredWidth / 2f).toInt().coerceIn(0, (over.width - row.measuredWidth).coerceAtLeast(0)), (y + Ui.dp(context, 6f)).toInt())
        }
    }

    private companion object {
        /** The range of its radius, in screen pixels. */
        const val MIN_PX = 6f
        const val MAX_PX = 60f
    }
}

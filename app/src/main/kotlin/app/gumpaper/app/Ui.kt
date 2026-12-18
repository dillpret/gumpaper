package app.gumpaper.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

/** Small shared look for Phase 1 controls until the visual system (WU-19) replaces it. */
object Ui {
    const val DESK = 0xFFE9E2D3.toInt()
    const val PAPER = 0xFFFBF7EC.toInt()
    const val INK = 0xFF2B2722.toInt()
    const val PILL = 0xF2FFFDF7.toInt()
    const val ACCENT = 0xFF7A3B2E.toInt()

    fun dp(ctx: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    fun pill(ctx: Context, label: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label
        setTextColor(INK)
        textSize = 16f
        gravity = Gravity.CENTER
        val h = dp(ctx, 14f).toInt(); val v = dp(ctx, 8f).toInt()
        setPadding(h, v, h, v)
        minWidth = dp(ctx, 48f).toInt(); minHeight = dp(ctx, 48f).toInt() // ACC-01
        background = GradientDrawable().apply {
            cornerRadius = dp(ctx, 20f); setColor(PILL); setStroke(dp(ctx, 1f).toInt(), 0x33000000)
        }
        elevation = dp(ctx, 3f)
        setOnClickListener { onClick() }
        isClickable = true
    }

    /**
     * A round control showing [icon] instead of a word (UX-13); [description] is read aloud by
     * TalkBack and shown on long press. At least 48 dp to touch (ACC-01).
     */
    fun iconPill(ctx: Context, icon: IconDrawable.Icon, description: String, onClick: () -> Unit): TextView = pill(ctx, "", onClick).apply {
        val s = dp(ctx, 26f).toInt()
        setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(icon, s), null, null, null)
        val pad = dp(ctx, 11f).toInt(); setPadding(pad, pad, pad, pad)
        minWidth = dp(ctx, 48f).toInt(); minHeight = dp(ctx, 48f).toInt()
        contentDescription = description
        tooltipText = description
    }

    fun selected(v: TextView, on: Boolean) {
        (v.background as? GradientDrawable)?.setColor(if (on) 0xFFF1DCC8.toInt() else PILL)
        v.setTextColor(if (on) ACCENT else INK)
    }

    fun title(ctx: Context, text: String, sizeSp: Float = 22f) = TextView(ctx).apply {
        this.text = text; textSize = sizeSp; setTextColor(INK); gravity = Gravity.CENTER
    }

    val TRANSPARENT = Color.TRANSPARENT
}

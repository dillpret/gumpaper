package app.gumpaper.app.surface

import android.R
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui
import kotlin.math.max
import kotlin.math.min

/**
 * The one menu a held thing opens, wherever it lies (owner 2026-12-21: long-press menus felt
 * fiddly). A notebook page in the overview, a heading area, a clipping and a note's ruled line
 * all show the same card, so learning one teaches them all:
 *
 * - It is a small chrome card with a soft tab pointing at the thing held, placed beside it (right,
 *   then left, then below, then above) so it never covers the thing it is about.
 * - Every row has an icon AND a word (UX-13: these actions are rare, so icons alone were guesses;
 *   on the tablet the clipping's icons read as "margin width" and similar).
 * - Rows are at least 52 dp tall, wider than a fingertip, with the action that throws something
 *   away last, set apart by a rule and in a warm red. Choices with a current value (a heading's
 *   level) are a row of chips, the current one lit.
 * - It stays open after the finger lifts. A tap outside or Back closes it; nothing under that tap
 *   reacts. When the held thing can still be dragged with the card open (a clipping), the card is
 *   not focusable, so touches pass through to it.
 */
object HoldMenu {
    /** One action. [danger] marks the one that removes something (shown last, set apart). */
    data class Item(
        val icon: IconDrawable.Icon?,
        val label: String,
        val danger: Boolean = false,
        val enabled: Boolean = true,
        val act: () -> Unit,
    )

    /** A row of chips for a choice with a current value, such as a heading's level. */
    data class Choice(val label: String, val options: List<String>, val current: Int, val pick: (Int) -> Unit)

    /** Where the card's tab points from: which side of the target it sits on. */
    enum class Side { RIGHT, LEFT, BELOW, ABOVE }

    /**
     * Shows the card for [target] (in [parent]'s coordinates) and returns it. [title] names the
     * thing held in a few words ("Page 3", "Heading"). [passThrough] keeps the held thing
     * draggable while the card is open. [top] is the lowest y the card may use (under the top
     * controls).
     */
    fun show(
        parent: View,
        target: RectF,
        title: String?,
        items: List<Item>,
        choice: Choice? = null,
        passThrough: Boolean = false,
        top: Float = 0f,
        onDismiss: (() -> Unit)? = null,
        /** Sides to try in order (a clipping keeps its right edge free for its width grip). */
        sides: List<Side> = listOf(Side.RIGHT, Side.LEFT, Side.BELOW, Side.ABOVE),
    ): PopupWindow {
        val ctx = parent.context
        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        lateinit var popup: PopupWindow
        val pad = dp(ctx, 8f).toInt()
        card.setPadding(pad, pad, pad, pad)
        if (title != null) card.addView(TextView(ctx).apply {
            typeface = Ui.font(ctx); textSize = 13f; setTextColor(Ui.INK); alpha = 0.66f
            text = title; setPadding(dp(ctx, 12f).toInt(), dp(ctx, 4f).toInt(), dp(ctx, 12f).toInt(), dp(ctx, 6f).toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        })
        if (choice != null) card.addView(choiceRow(ctx, choice) { popup.dismiss() })
        val (safe, risky) = items.partition { !it.danger }
        safe.forEach { card.addView(row(ctx, it) { popup.dismiss() }) }
        if (risky.isNotEmpty()) {
            if (safe.isNotEmpty() || choice != null) card.addView(View(ctx).apply { setBackgroundColor(Ui.palette.line) },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(ctx, 1f).toInt().coerceAtLeast(1)).apply { setMargins(pad, pad / 2, pad, pad / 2) })
            risky.forEach { card.addView(row(ctx, it) { popup.dismiss() }) }
        }
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val tab = dp(ctx, 10f)
        val cw = max(card.measuredWidth, dp(ctx, 220f).toInt())
        val ch = card.measuredHeight
        val loc = IntArray(2); parent.getLocationInWindow(loc)
        val pw = parent.width.toFloat(); val ph = parent.height.toFloat()
        val gap = dp(ctx, 6f)
        val edge = dp(ctx, 8f)
        val minTop = max(top, edge)
        // Beside the target, never over it: the first side with room wins.
        fun fits(s: Side) = when (s) {
            Side.RIGHT -> target.right + gap + tab + cw <= pw - edge
            Side.LEFT -> target.left - gap - tab - cw >= edge
            Side.BELOW -> target.bottom + gap + tab + ch <= ph - edge
            Side.ABOVE -> target.top - gap - tab - ch >= minTop
        }
        val side = sides.firstOrNull(::fits) ?: sides.first()
        val horizontal = side == Side.RIGHT || side == Side.LEFT
        // Room around the card for its shadow, and on one side for its tab.
        val inset = dp(ctx, 7f).toInt()
        val w = cw + 2 * inset + if (horizontal) tab.toInt() else 0
        val h = ch + 2 * inset + if (horizontal) 0 else tab.toInt()
        var x = when (side) {
            Side.RIGHT -> target.right + gap - inset
            Side.LEFT -> target.left - gap - w + inset
            else -> target.centerX() - w / 2f
        }
        var y = when (side) {
            Side.BELOW -> target.bottom + gap - inset
            Side.ABOVE -> target.top - gap - h + inset
            else -> (target.top + min(target.height(), dp(ctx, 120f)) / 2f) - h / 2f
        }
        // The window's shadow margin may hang past the edge; the card itself stays inside it.
        x = x.coerceIn(edge - inset, max(edge - inset, pw - edge + inset - w)); y = y.coerceIn(minTop - inset, max(minTop - inset, ph - edge + inset - h))
        // The tab points at the target's middle (or near its top for a tall one), kept on the card.
        val aim = if (horizontal) (target.top + min(target.height(), dp(ctx, 120f)) / 2f - y) else (target.centerX() - x)
        val bg = TabCard(ctx, side, tab, inset.toFloat(), aim)
        val frame = FrameLayout(ctx).apply {
            background = bg
            addView(card, FrameLayout.LayoutParams(cw, ch).apply {
                leftMargin = inset + if (side == Side.RIGHT) tab.toInt() else 0
                topMargin = inset + if (side == Side.BELOW) tab.toInt() else 0
            })
            elevation = dp(ctx, 10f)
            outlineProvider = null
        }
        popup = PopupWindow(frame, w, h, !passThrough).apply {
            isOutsideTouchable = true
            isTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (ValueAnimator.areAnimatorsEnabled()) animationStyle = R.style.Animation_Dialog else animationStyle = 0
            setOnDismissListener { onDismiss?.invoke() }
            showAtLocation(parent, Gravity.TOP or Gravity.START, (loc[0] + x).toInt(), (loc[1] + y).toInt())
        }
        return popup
    }

    private fun row(ctx: Context, item: Item, close: () -> Unit): TextView = TextView(ctx).apply {
        typeface = Ui.font(ctx); textSize = 16f
        val red = Ui.palette.danger
        val ink = if (item.danger) red else Ui.INK
        setTextColor(ink)
        text = item.label
        contentDescription = item.label
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        minHeight = dp(ctx, 52f).toInt()
        val h = dp(ctx, 12f).toInt()
        setPadding(h, 0, dp(ctx, 18f).toInt(), 0)
        if (item.icon != null) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(item.icon, dp(ctx, 24f).toInt(), ink), null, null, null)
            compoundDrawablePadding = dp(ctx, 14f).toInt()
        } else setPaddingRelative(h + dp(ctx, 38f).toInt(), 0, dp(ctx, 18f).toInt(), 0) // words line up with the rows that have icons
        background = pressable(ctx)
        isEnabled = item.enabled; alpha = if (item.enabled) 1f else 0.4f
        isClickable = item.enabled
        setOnClickListener { close(); item.act() }
    }

    private fun choiceRow(ctx: Context, c: Choice, close: () -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 12f).toInt(), dp(ctx, 2f).toInt(), dp(ctx, 4f).toInt(), dp(ctx, 6f).toInt())
        addView(TextView(ctx).apply { typeface = Ui.font(ctx); textSize = 16f; setTextColor(Ui.INK); text = c.label },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        c.options.forEachIndexed { i, label ->
            addView(TextView(ctx).apply {
                typeface = Ui.font(ctx); textSize = 16f; gravity = Gravity.CENTER; text = label
                val on = i == c.current
                setTextColor(if (on) Ui.ACCENT else Ui.INK)
                minWidth = dp(ctx, 48f).toInt(); minHeight = dp(ctx, 48f).toInt()
                background = GradientDrawable().apply {
                    cornerRadius = dp(ctx, 14f); setColor(if (on) Ui.palette.cellOn else Ui.palette.cell)
                    if (on) setStroke(dp(ctx, 1.5f).toInt(), Ui.ACCENT)
                }
                contentDescription = "${c.label} $label" + if (on) ", chosen" else ""
                isSelected = on
                setOnClickListener { close(); if (!on) c.pick(i) }
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(ctx, 6f).toInt() })
        }
    }

    private fun pressable(ctx: Context): Drawable {
        val shape = GradientDrawable().apply { cornerRadius = dp(ctx, 12f); setColor(Color.WHITE) }
        return RippleDrawable(ColorStateList.valueOf((Ui.ACCENT and 0x00FFFFFF) or 0x2E000000), null, shape)
    }

    private fun dp(ctx: Context, v: Float) = Ui.dp(ctx, v)

    /**
     * The card's paper: a soft rounded square with a rounded tab on [side] pointing at [aim] (px
     * along that edge), and a warm shadow from the upper left (DESIGN.md: no perfect points).
     */
    private class TabCard(ctx: Context, val side: Side, val tab: Float, val inset: Float, val aim: Float) : Drawable() {
        private val r = Ui.dp(ctx, 16f)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.CARD }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(ctx, 1f); color = Ui.palette.line }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (Ui.palette.dark) 0x88000000.toInt() else 0x40301E0C
            maskFilter = BlurMaskFilter(Ui.dp(ctx, 6f), BlurMaskFilter.Blur.NORMAL)
        }
        private val path = Path()
        private val d = Ui.dp(ctx, 1f)

        override fun onBoundsChange(b: Rect) {
            path.reset()
            val body = RectF(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
            when (side) {
                Side.RIGHT -> body.left += tab
                Side.LEFT -> body.right -= tab
                Side.BELOW -> body.top += tab
                Side.ABOVE -> body.bottom -= tab
            }
            path.addRoundRect(body, r, r, Path.Direction.CW)
            // A rounded nub, never a hard point.
            val half = tab * 0.95f
            val tip = Path()
            when (side) {
                Side.RIGHT, Side.LEFT -> {
                    val cy = aim.coerceIn(body.top + r + half, body.bottom - r - half)
                    val base = if (side == Side.RIGHT) body.left + 1f else body.right - 1f
                    val out = if (side == Side.RIGHT) body.left - tab else body.right + tab
                    tip.moveTo(base, cy - half)
                    tip.quadTo(base, cy - half * 0.35f, out, cy - 2f * d)
                    tip.quadTo(out + (if (side == Side.RIGHT) -1.5f else 1.5f) * d, cy, out, cy + 2f * d)
                    tip.quadTo(base, cy + half * 0.35f, base, cy + half)
                }
                Side.BELOW, Side.ABOVE -> {
                    val cx = aim.coerceIn(body.left + r + half, body.right - r - half)
                    val base = if (side == Side.BELOW) body.top + 1f else body.bottom - 1f
                    val out = if (side == Side.BELOW) body.top - tab else body.bottom + tab
                    tip.moveTo(cx - half, base)
                    tip.quadTo(cx - half * 0.35f, base, cx - 2f * d, out)
                    tip.quadTo(cx, out + (if (side == Side.BELOW) -1.5f else 1.5f) * d, cx + 2f * d, out)
                    tip.quadTo(cx + half * 0.35f, base, cx + half, base)
                }
            }
            tip.close()
            path.op(tip, Path.Op.UNION)
        }

        override fun draw(c: Canvas) {
            c.save(); c.translate(-1.5f * d, 2.5f * d); c.drawPath(path, shadow); c.restore()
            c.drawPath(path, fill)
            c.drawPath(path, line)
        }

        override fun setAlpha(alpha: Int) { fill.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { fill.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

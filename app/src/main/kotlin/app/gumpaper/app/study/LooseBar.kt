package app.gumpaper.app.study

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.animation.BounceInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.ui.Ui

/**
 * The two buttons beside an unfinished clipping (PASTE-03, CLIP-14): Done, which finishes it so it
 * takes ink, and one that changes what it says. It goes wherever the clipping goes, at its lower
 * right corner, and stays on screen while any of the clipping does.
 */
class LooseBar(context: Context, onDone: () -> Unit, onWords: () -> Unit) : LinearLayout(context) {
    internal val done = Ui.pill(context, "Done") { onDone() }.apply { contentDescription = "Done"; Ui.selected(this, true) }
    internal val words: TextView = Ui.pill(context, "") { onWords() }

    init {
        orientation = HORIZONTAL
        // Room for the buttons' shadows, and for Done to swell.
        val pad = Ui.dp(context, PAD_DP).toInt()
        setPadding(pad, pad, pad, pad); clipToPadding = false; clipChildren = false
        addView(words, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = pad })
        addView(done, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        visibility = INVISIBLE
    }

    /** What the second button does, or null when there is nothing to change. */
    fun offer(change: String?) {
        if (words.text == (change ?: "")) return
        words.text = change ?: ""; words.contentDescription = change
        words.visibility = if (change == null) GONE else VISIBLE
    }

    /** Stands just under [piece]'s right corner, or over its foot when that is off screen, always within [room]. */
    fun beside(piece: RectF, room: RectF) {
        val inset = Ui.dp(context, PAD_DP)
        x = (piece.right - width + inset).coerceIn(room.left, maxOf(room.left, room.right - width))
        y = piece.bottom.coerceIn(room.top, maxOf(room.top, room.bottom - height))
    }

    /** The pen tried to write on it: nothing is written, and Done shows the way (PASTE-03). */
    fun nudge() {
        done.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        done.animate().cancel()
        done.scaleX = SWELL; done.scaleY = SWELL
        if (ValueAnimator.areAnimatorsEnabled())
            done.animate().scaleX(1f).scaleY(1f).setDuration(NUDGE_MS).setInterpolator(BounceInterpolator()).start()
        else done.postDelayed({ done.scaleX = 1f; done.scaleY = 1f }, NUDGE_MS)
    }

    private companion object {
        const val PAD_DP = 8f
        const val SWELL = 1.35f
        const val NUDGE_MS = 520L
    }
}

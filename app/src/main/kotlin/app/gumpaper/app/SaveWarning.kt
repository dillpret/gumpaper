package app.gumpaper.app

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.SaveStatus

/**
 * The save notice (SAVE-05, SAVE-06): hidden while saving works, a small persistent card while
 * it fails or when a change was lost. It never blocks writing: touches pass through it, and all ink stays in memory while
 * the save queue retries.
 */
class SaveWarning(context: Context) : TextView(context) {
    init {
        typeface = Ui.font(context)
        // Readable at arm's length on the tablet (critique 2026-12-19: 14 sp was too small to notice).
        textSize = TEXT_SP
        setLineSpacing(0f, 1.15f)
        maxWidth = Ui.dp(context, 820f).toInt() // two lines, clear of the workshop's quick strip
        gravity = Gravity.CENTER
        setTextColor(0xFF4C4F69.toInt()) // always dark on the butter card, in light and dark chrome
        val pad = Ui.dp(context, 16f).toInt()
        setPadding(pad * 2, pad, pad * 2, pad)
        background = GradientDrawable().apply {
            cornerRadius = Ui.dp(context, 16f)
            setColor(0xFFF9E2AF.toInt()) // butter: noticeable, not alarming
            setStroke(Ui.dp(context, 1.5f).toInt(), 0xFFDF8E1D.toInt())
        }
        elevation = Ui.dp(context, 60f)
        isClickable = false; isFocusable = false
        visibility = View.GONE
    }

    /** The text shown for [s], or null when nothing is shown. */
    fun message(s: SaveStatus): String? = when (s) {
        is SaveStatus.Failing ->
            if (s.diskFull) "Storage is full, so your latest work isn't saved yet. It's safe in memory and saving keeps retrying. Free some space on the tablet."
            else "Your latest work isn't saved yet (${s.reason}). It's safe in memory and saving keeps retrying."
        is SaveStatus.Lost ->
            "${if (s.count == 1) "One change" else "${s.count} changes"} could not be saved and will be gone when GumPaper closes (${s.reason}). Everything else is saved."
        else -> null
    }

    private var status: SaveStatus = SaveStatus.Saved
    private var said: String? = null
    private val unsay = Runnable { said = null; show(status) }

    fun show(s: SaveStatus) {
        status = s
        val m = said ?: message(s)
        text = m ?: ""
        visibility = if (m == null) View.GONE else View.VISIBLE
        contentDescription = m
    }

    /** Says for a moment why something that was asked for was not done; then the card is about saving again. */
    fun say(text: String) {
        said = text; show(status)
        removeCallbacks(unsay); postDelayed(unsay, SAID_MS)
    }

    override fun onTouchEvent(event: MotionEvent?) = false

    companion object {
        const val TEXT_SP = 18f
        private const val SAID_MS = 8_000L

        /** Why something was not done, in plain words. */
        fun refusal(e: Throwable): String =
            if (SaveQueue.isDiskFull(e)) "Storage is full, so that could not be done and nothing was changed. Free some space on the tablet, then try again."
            else "That could not be saved, so nothing was changed. Try again."
    }
}

package app.gumpaper.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * The precise colour mixer (UX-14): hue, strength and lightness, starting from [start]. [preview]
 * hears every colour on the way; [keep] the one that was settled on.
 */
@SuppressLint("ViewConstructor")
internal class ColourMixer(context: Context, start: Int, private val preview: (Int) -> Unit, private val keep: (Int) -> Unit) : LinearLayout(context) {
    private val hsv = FloatArray(3).also { Color.colorToHSV(start, it) }
    private val sample = View(context)

    init {
        orientation = VERTICAL
        paint()
        listOf("Hue" to 360f, "Strength" to 1f, "Lightness" to 1f).forEachIndexed { i, (n, most) ->
            // Tracks thick enough for a finger, and a little apart.
            addView(slider(i, n, most), LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 32f).toInt()).apply { topMargin = Ui.dp(context, 8f).toInt() })
        }
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val s = Ui.dp(context, 36f).toInt()
            setPadding(0, Ui.dp(context, 8f).toInt(), 0, Ui.dp(context, 4f).toInt())
            addView(sample, LayoutParams(s, s))
            addView(View(context), LayoutParams(Ui.dp(context, 8f).toInt(), 1))
            addView(Ui.iconPill(context, IconDrawable.Icon.DONE, "Use this colour and keep it in the swatch box") { keep(Color.HSVToColor(hsv)) }.apply { elevation = 0f })
        })
        addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.72f
            text = "Your mixed colours are offered everywhere. Press and hold one to remove it."
        })
    }

    /** Moves the mixer to [argb], as the sliders do on their way (test hook). */
    internal fun show(argb: Int) { Color.colorToHSV(argb, hsv); paint(); preview(Color.HSVToColor(hsv)) }

    private fun paint() { sample.background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 10f); setColor(Color.HSVToColor(hsv)) } }

    /** What a slider's track shows is what it changes: the rainbow, grey to colour, dark to light. */
    private fun track(i: Int) = when (i) {
        0 -> IntArray(7) { h -> Color.HSVToColor(floatArrayOf(h * 60f, 0.7f, 0.95f)) }
        1 -> intArrayOf(0xFFB8B8B8.toInt(), Color.HSVToColor(floatArrayOf(hsv[0], 1f, 0.9f)))
        else -> intArrayOf(0xFF1A1A1A.toInt(), Color.HSVToColor(floatArrayOf(hsv[0], 0.6f, 1f)))
    }

    private fun slider(i: Int, name: String, most: Float) = SeekBar(context).apply {
        contentDescription = name
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, track(i)).apply { cornerRadius = Ui.dp(context, 8f) }
        max = 1000; progress = (hsv[i] / most * 1000).toInt()
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { hsv[i] = p / 1000f * most; paint(); preview(Color.HSVToColor(hsv)) } }
            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) = Unit
        })
    }
}

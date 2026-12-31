package app.gumpaper.app.bag

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.ui.IconDrawable.Icon
import app.gumpaper.app.ui.Ui

/**
 * How every bench over the workshop is laid out (TOOL-02): what is being made and its controls on
 * about 40% of the screen, the sheet to try it on in the rest; in portrait the sheet is on top.
 * The workshop around it already keeps clear of the system bars, so a bench adds no room for them.
 */
object BenchLayout {
    /** "Make it a Keepsake" beside Done, in words because it is for good (UX-13), or null without [onKeepsake]. */
    fun keepsakeButton(context: Context, onKeepsake: (() -> Unit)?): View? = onKeepsake?.let { Ui.iconTextPill(context, Icon.KEEPSAKE, "Make it a Keepsake", it) }

    fun lay(
        context: Context, title: String, note: String, preview: View?, controls: View, sheet: ScratchSheet,
        /** Undoes the last change made with the controls; null when there is nothing to undo there. */
        onUndo: (() -> Unit)?, doneLabel: String, extra: List<View> = emptyList(),
        /** What lies over the whole sheet, exactly as large as it is. */
        over: View? = null,
        /** The satchel over the sheet, and the bag that opens out of it over the controls. */
        bag: BenchBag? = null, onDone: () -> Unit,
    ): View {
        val gap = Ui.dp(context, 12f).toInt()
        val fill = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        fun space() = View(context).apply { layoutParams = LinearLayout.LayoutParams(gap, 1) }
        val left = object : LinearLayout(context) {
            override fun dispatchTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) bag?.takeOwn(); return super.dispatchTouchEvent(e) }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap * 3 / 2, gap, gap * 3 / 2, gap)
            // F9: a title names what is on the bench, and one line says how changes apply (TOOL-03).
            addView(TextView(context).apply { typeface = Ui.font(context); textSize = 24f; setTextColor(Ui.INK); text = title })
            addView(TextView(context).apply { typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.72f; text = note })
            if (preview != null) addView(preview, LinearLayout.LayoutParams(fill, Ui.dp(context, 64f).toInt()).apply { topMargin = gap / 2; bottomMargin = gap / 2 })
            addView(controls, LinearLayout.LayoutParams(fill, 0, 1f).apply { if (preview == null) topMargin = gap })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, gap, 0, 0)
                if (onUndo != null) { addView(Ui.iconPill(context, Icon.UNDO, "Undo") { onUndo() }); addView(space()) }
                addView(Ui.iconTextPill(context, Icon.DONE, doneLabel) { onDone() })
                extra.forEach { addView(space()); addView(it) }
            })
        }
        val sheetSide = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // The papers to try it on, at the top (owner, 2026-12-23).
            val spot = View(context); bag?.over(sheet, spot, left)
            sheet.papers?.let { p -> addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(spot, LinearLayout.LayoutParams(0, fill))
                addView(TestPaperRow(context, p) { sheet.paper = it }, LinearLayout.LayoutParams(0, wrap, 1f))
            }, LinearLayout.LayoutParams(fill, wrap)) }
            addView(FrameLayout(context).apply { addView(sheet, FrameLayout.LayoutParams(fill, fill)); if (over != null) addView(over, FrameLayout.LayoutParams(fill, fill)) }, LinearLayout.LayoutParams(fill, 0, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(gap, gap / 2, gap, gap / 2)
                addView(Ui.iconPill(context, Icon.UNDO, "Undo on sheet") { sheet.undo() })
                addView(space())
                addView(Ui.iconTextPill(context, Icon.SPONGE, "Wipe the sheet") { sheet.sponge() })
            }, LinearLayout.LayoutParams(fill, wrap))
        }
        return LinearLayout(context).apply {
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                orientation = LinearLayout.VERTICAL
                addView(sheetSide, LinearLayout.LayoutParams(fill, 0, 0.55f))
                addView(left, LinearLayout.LayoutParams(fill, 0, 0.45f))
            } else {
                orientation = LinearLayout.HORIZONTAL
                addView(left, LinearLayout.LayoutParams(0, fill, 0.4f))
                addView(sheetSide, LinearLayout.LayoutParams(0, fill, 0.6f))
            }
        }
    }
}

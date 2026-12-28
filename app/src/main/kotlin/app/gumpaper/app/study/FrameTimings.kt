package app.gumpaper.app.study

import android.app.Activity
import android.graphics.Typeface
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.Window
import android.widget.TextView
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.tiles.TileGrid

/** The debug overlay: frame, tile and ink timings of the Bible page. */
internal class FrameTimings(table: StudyTable) : StudyPart(table) {
    val view = TextView(context).apply {
        textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xB0202020.toInt()); val p = Ui.dp(context, 6f).toInt(); setPadding(p, p, p, p); visibility = GONE
    }
    private val frameWatcher = Window.OnFrameMetricsAvailableListener { _, m, _ -> page.stats.window(m) }
    private var watching = false

    init {
        page.onFrame = {
            if (view.visibility == VISIBLE) view.text = page.stats.summary(page.tiles.busy, graph.budget.usedBytes / 1048576.0,
                page.gestureLevel ?: TileGrid.levelFor(page.pxPerMm.toDouble()), page.pxPerMm) +
                "\n" + page.tiles.timing.summary() + "\n" + page.stats.windowSummary()
        }
    }

    fun toggle() {
        view.visibility = if (view.visibility == VISIBLE) GONE else VISIBLE
        watch(view.visibility == VISIBLE)
        page.invalidate()
    }

    /** Whole-frame timings, only while they show. */
    fun watch(on: Boolean) {
        val w = (context as? Activity)?.window ?: return
        if (on && !watching) w.addOnFrameMetricsAvailableListener(frameWatcher, screen.handler)
        else if (!on && watching) w.removeOnFrameMetricsAvailableListener(frameWatcher)
        watching = on
    }
}

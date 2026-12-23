package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import app.gumpaper.app.surface.RulerOverlay
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolLook

/**
 * A ruler of the bag lying out over the paper (RULER-01, RULER-04). It is not the tool in hand: that
 * stays as it was, and is held to the ruler until the ruler is picked again and goes back. Pages,
 * parts of the bag up close, the sticker card and the worktable each have one of these.
 */
class RulerOut(context: Context, private val contents: () -> BagContents, private val styleOf: (Id) -> ToolLook?, private val onChange: (Id?) -> Unit) {
    val overlay = RulerOverlay(context)
    /** The ruler that is out, or null. */
    var id: Id? = null
        private set

    /** Brings [item] out, or puts it back when it is the one that is out. */
    fun pick(item: BagContents.Item) {
        if (id == item.stationery.id) { putAway(); return }
        overlay.bringOut(look(item) ?: return)
        id = item.stationery.id; onChange(id)
    }

    fun putAway() { if (id == null) return; id = null; overlay.putAway(); onChange(null) }

    /** The bag has changed: the ruler follows its bench, and goes when it has left the bag. */
    fun refresh() {
        val out = id ?: return
        val now = contents().items.firstOrNull { it.stationery.id == out }?.let(::look)
        if (now == null) putAway() else overlay.bringOut(now)
    }

    private fun look(i: BagContents.Item) = i.stationery.style?.let(styleOf) as? RulerStyle

    /** Has [paper] take its touches by way of the ruler, which must lie exactly over it; a view that listens to its own hovering passes that on itself. */
    @SuppressLint("ClickableViewAccessibility")
    fun over(paper: View, hovers: Boolean = true) {
        paper.setOnTouchListener { v, e -> overlay.touch(v, e) { p, at -> p.onTouchEvent(at) } }
        if (hovers) paper.setOnHoverListener { _, e -> overlay.hover(e); false }
    }

    companion object {
        /** Half the width of what a tool leaves at [pxPerMm]: a line of ink, a strip of tape, or what the eraser clears. */
        fun halfWidth(look: ToolLook?, pxPerMm: Float, eraserPx: Float): Float = when (look) {
            is BrushStyle -> look.sizeMm / 2 * pxPerMm
            is Sheet -> look.size.height.toFloat() / 2 * pxPerMm
            else -> eraserPx
        }
    }
}

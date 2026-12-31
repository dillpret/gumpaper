package app.gumpaper.app.bag

import android.content.Context
import app.gumpaper.app.pictures.InsideCell
import app.gumpaper.app.pictures.LookCell
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.core.model.Inside
import app.gumpaper.core.model.ObjectLook

/** The choices a sticker has while it is made and on its bench after: its border, and what is inside what is drawn (TOOL-15). */
internal object StickerRows {
    /** A border [mm] wide in [argb]. */
    fun border(rows: BenchRows, box: SwatchBox, mm: () -> Double, argb: () -> Int, setMm: (Double, Boolean) -> Unit, setArgb: (Int, Boolean) -> Unit) = rows.group("Border") {
        rows.slider(null, "Width", 0f, 5f, mm().toFloat(), "%.1f mm") { v, done -> setMm(if (v < 0.1f) 0.0 else v.toDouble(), done) }
        rows.heading(null, "Colour")
        rows.colours("Border colour", box, { WHITES }, argb, setArgb)
    }

    /** See-through, the same as the border, or a colour of its own, which is offered under the three once it is chosen. */
    fun inside(context: Context, rows: BenchRows, box: SwatchBox, now: () -> Inside, borderArgb: () -> Int, argb: () -> Int, pick: (Inside) -> Unit, setArgb: (Int, Boolean) -> Unit) = rows.group("Inside the drawing") {
        val cells = ArrayList<LookCell>(); var show = {}
        fun cell(i: Inside, name: String, fill: () -> Int?) = i to InsideCell(context, name, borderArgb, fill) { pick(i); show() }.also { cells += it }
        show = rows.cells(listOf(cell(Inside.CLEAR, "See-through") { null }, cell(Inside.BORDER, "Like the border", borderArgb), cell(Inside.COLOUR, "Its own colour", argb)), 3, now) { c, on -> (c as LookCell).on(on) }
        if (now() == Inside.COLOUR) rows.colours("Colour inside", box, { emptyList() }, argb) { c, done -> setArgb(c, done); cells.forEach { it.invalidate() } }
    }

    private val WHITES = listOf(ObjectLook.WHITE)
}

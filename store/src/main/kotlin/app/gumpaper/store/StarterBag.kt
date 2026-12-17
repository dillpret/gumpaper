package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.ToolType

/**
 * The arranged starter bag (BAG-18), Phase 1 tools only: whimsy beside the practical. Tape,
 * stickers and sticky notes join when those tools arrive. Seeding is not an undoable step.
 */
object StarterBag {
    /** The swatch box's first colours (UX-14): about 24, inks first, then tints. */
    val SWATCHES = listOf(
        0xFF1F2A44, 0xFF101114, 0xFF4A4F57, 0xFF8A8F98, 0xFF7A2E2A, 0xFFC0392B, 0xFFE07A5F, 0xFFD9822B,
        0xFF6B4F2A, 0xFF2F6B4F, 0xFF3E8E7E, 0xFF2D5D8A, 0xFF4F7CC4, 0xFF6A4C93, 0xFF9B5DE5, 0xFFC0507A,
        0xFFFFDA4A, 0xFFFFB347, 0xFFFF8FA3, 0xFFE98FA8, 0xFFB8E986, 0xFF8FD3C7, 0xFF9CC6F0, 0xFFC9B6F0,
    ).map { it.toInt() }

    class Tool(val tool: ToolType, val style: BrushStyle?, val xMm: Double, val yMm: Double, val rotDeg: Float = 0f)
    class Section(val argb: Int, val icon: String, val tools: List<Tool>)

    // Tools stand upright in a row, about 22 mm apart; y is the top of the tool on the divider.
    private fun row(vararg t: Pair<ToolType, BrushStyle?>, y: Double = 30.0) = t.mapIndexed { i, (tool, st) -> Tool(tool, st, 24.0 + i * 22.0, y) }

    val SECTIONS = listOf(
        Section(0xFF7A5C3E.toInt(), "book", emptyList()),
        Section(0xFF8C6A4F.toInt(), "notebook", emptyList()),
        Section(0xFF3F5E7A.toInt(), "pen", row(
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, pressureWidth = true),
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFF101114.toInt(), 0.35f),
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFFC0392B.toInt(), 0.5f),
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFF9B5DE5.toInt(), 0.8f, finish = Finish.GLITTER),
            ToolType.PENCIL to BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f, hardness = 0.55f, grain = 0.6f),
            ToolType.PENCIL to BrushStyle(ToolType.PENCIL, 0xFF2D5D8A.toInt(), 0.7f, hardness = 0.4f, grain = 0.7f),
            ToolType.ERASER to null,
        )),
        Section(0xFFB8860B.toInt(), "highlighter", row(
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4.5f, nib = Nib.RECTANGLE),
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFB8E986.toInt(), 4.5f, nib = Nib.RECTANGLE),
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFFF8FA3.toInt(), 4.0f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFFE98FA8.toInt(), 2.5f, grain = 0.5f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFF9CC6F0.toInt(), 2.5f, grain = 0.5f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFFFFB347.toInt(), 2.5f, grain = 0.5f),
        )),
        Section(0xFF5E7A4F.toInt(), "tape", emptyList()),
    )

    /** Seeds [bag] if it has no dividers yet. Returns true if it did. Run on the writer. */
    fun seedIfEmpty(store: Store, bag: Id, newId: () -> Id, now: Long): Boolean = store.db.transaction {
        if (store.dividers(bag).isNotEmpty()) return@transaction false
        var key = ""
        for (s in SECTIONS) {
            key = OrderKeys.after(key)
            val d = Divider(newId(), bag, key, s.argb, s.icon, 0.15f + 0.17f * SECTIONS.indexOf(s), now)
            store.insertDivider(d)
            for (t in s.tools) {
                val style = t.style?.let { store.internStyle(it, newId()) }
                store.insertStationery(Stationery(newId(), bag, t.tool, style, createdAt = now), Place(d.id, t.xMm, t.yMm, t.rotDeg))
            }
        }
        SWATCHES.forEachIndexed { i, c -> store.insertSwatch(bag, i, c) }
        true
    }
}

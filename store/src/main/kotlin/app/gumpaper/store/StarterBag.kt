package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.ContainerKind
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
    /** The swatch box's first colours (UX-14): about 24, inks first, then tints, then light inks. */
    val SWATCHES = listOf(
        0xFF1F2A44, 0xFF101114, 0xFF4A4F57, 0xFF8A8F98, 0xFF7A2E2A, 0xFFC0392B, 0xFFE07A5F, 0xFFD9822B,
        0xFF6B4F2A, 0xFF2F6B4F, 0xFF3E8E7E, 0xFF2D5D8A, 0xFF4F7CC4, 0xFF6A4C93, 0xFF9B5DE5, 0xFFC0507A,
        0xFFFFDA4A, 0xFFFFB347, 0xFFFF8FA3, 0xFFE98FA8, 0xFFB8E986, 0xFF8FD3C7, 0xFF9CC6F0, 0xFFC9B6F0,
        // Light inks for night papers (owner, 2026-12-18): white gel, cream, pale gold, ice blue.
        0xFFF7F4EC, 0xFFEDE3C8, 0xFFE8CF8A, 0xFFCFE3F5,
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
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFF101114.toInt(), 0.35f, body = Body.ACADEMIA),
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFFC0392B.toInt(), 0.5f),
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFF9B5DE5.toInt(), 0.8f, finish = Finish.GLITTER, body = Body.POP),
            ToolType.PENCIL to BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f, hardness = 0.55f, grain = 0.6f),
            ToolType.PENCIL to BrushStyle(ToolType.PENCIL, 0xFF2D5D8A.toInt(), 0.7f, hardness = 0.4f, grain = 0.7f, body = Body.ACADEMIA),
            ToolType.ERASER to null,
        )),
        Section(0xFFB8860B.toInt(), "highlighter", row(
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4.5f, nib = Nib.RECTANGLE),
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFB8E986.toInt(), 4.5f, nib = Nib.RECTANGLE),
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFFF8FA3.toInt(), 4.0f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFFE98FA8.toInt(), 2.5f, grain = 0.5f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFF9CC6F0.toInt(), 2.5f, grain = 0.5f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFFFFB347.toInt(), 2.5f, grain = 0.5f, body = Body.POP),
        )),
        Section(0xFF5E7A4F.toInt(), "tape", emptyList()),
    )

    /**
     * Light inks for a bag started with the dark preset (owner, 2026-12-19: the starter pens should
     * suit the light or dark choice made when the first Bible is set up). Dark writing inks become
     * light ones; tints (highlighters, wax) already read on dark paper and stay as they are.
     */
    val NIGHT_INKS: Map<Int, Int> = mapOf(
        0xFF1F2A44 to 0xFFF7F4EC, // navy ballpoint -> white gel
        0xFF101114 to 0xFFEDE3C8, // black fineliner -> cream
        0xFFC0392B to 0xFFF0938A, // red -> coral
        0xFF9B5DE5 to 0xFFC9B6F0, // purple glitter -> lavender glitter
        0xFF3C3C40 to 0xFFC9CCD2, // graphite -> silver pencil
        0xFF2D5D8A to 0xFFCFE3F5, // blue pencil -> ice blue
        0xFF6B4F2A to 0xFFE8CF8A, // brown -> pale gold
        0xFF2F6B6B to 0xFF8FD3C7, // teal -> mint
    ).entries.associate { (k, v) -> k.toInt() to v.toInt() }

    /** [style] as it starts in a night bag. */
    fun forNight(style: BrushStyle): BrushStyle = NIGHT_INKS[style.argb]?.let { style.copy(argb = it) } ?: style

    /**
     * Seeds [bag] if it has no dividers yet. Returns true if it did. Run on the writer. [night]
     * starts the pens and pencils with light inks for dark paper (the dark preset).
     */
    fun seedIfEmpty(store: Store, bag: Id, newId: () -> Id, now: Long, night: Boolean = false): Boolean = store.db.transaction {
        if (store.dividers(bag).isNotEmpty()) return@transaction false
        var key = ""
        for (s in SECTIONS) {
            key = OrderKeys.after(key)
            val d = Divider(newId(), bag, key, s.argb, s.icon, 0.15f + 0.17f * SECTIONS.indexOf(s), now)
            store.insertDivider(d)
            for (t in s.tools) {
                val style = t.style?.let { store.internStyle(if (night) forNight(it) else it, newId()) }
                store.insertStationery(Stationery(newId(), bag, t.tool, style, createdAt = now), Place(d.id, t.xMm, t.yMm, t.rotDeg))
            }
        }
        SWATCHES.forEachIndexed { i, c -> store.insertSwatch(bag, i, c) }
        true
    }.also { seedQuickSlotsOnce(store, bag); seedPenRollOnce(store, bag, newId, now, night); seedTabInkOnce(store, bag); seedHeadingStencilOnce(store, bag, newId, now) }

    /**
     * A leather pen roll on the pen divider holding three more pens, one of them rose-gold
     * glitter (BAG-16, BAG-18: show off how lots of stuff fits). Once per bag, like quick slots.
     */
    fun seedPenRollOnce(store: Store, bag: Id, newId: () -> Id, now: Long, night: Boolean = false) = store.db.transaction {
        val key = "bag.penroll.seeded.$bag"
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val pens = store.dividers(bag).firstOrNull { it.icon == "pen" && it.trashedAt == null } ?: return@transaction
        val roll = Container(newId(), bag, ContainerKind.PEN_ROLL, "leather", 0xFF8B5A2B.toInt(), now)
        store.insertContainer(roll, Place(pens.id, 190.0, 30.0))
        ROLL_PENS.forEachIndexed { i, st ->
            val style = store.internStyle(if (night) forNight(st) else st, newId())
            store.insertStationery(Stationery(newId(), bag, ToolType.PEN, style, createdAt = now + 1 + i), Place(pens.id, i.toDouble(), 0.0, 0f, roll.id))
        }
    }

    /**
     * Tab pictures become real ink (owner, 2026-12-19): every tab without a label gets its picture
     * traced as erasable pen lines. Once per bag; tabs already labelled keep their handwriting.
     */
    fun seedTabInkOnce(store: Store, bag: Id) = store.db.transaction {
        val key = "bag.tabink.seeded.$bag"
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val labelled = store.labels(bag).keys
        for (d in store.dividers(bag)) if (d.id !in labelled)
            store.setLabel(bag, d.id, app.gumpaper.core.bag.TabInk.starter(d.icon, app.gumpaper.core.bag.TabInk.TAB_W, app.gumpaper.core.bag.TabInk.TAB_H).encode())
    }

    /**
     * A heading stencil on the notebook divider (NOTE-07): the tool that draws heading areas in
     * notebooks. Once per bag, so bags made before headings get it too.
     */
    fun seedHeadingStencilOnce(store: Store, bag: Id, newId: () -> Id, now: Long) = store.db.transaction {
        val key = "bag.heading.seeded.$bag"
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        if (store.stationery(bag).any { it.tool == ToolType.HEADING }) return@transaction
        val d = store.dividers(bag).firstOrNull { it.icon == "notebook" && it.trashedAt == null } ?: store.dividers(bag).firstOrNull { it.trashedAt == null } ?: return@transaction
        store.insertStationery(Stationery(newId(), bag, ToolType.HEADING, null, createdAt = now), Place(d.id, 24.0, 30.0))
    }

    private val ROLL_PENS = listOf(
        BrushStyle(ToolType.PEN, 0xFF6B4F2A.toInt(), 0.3f),
        BrushStyle(ToolType.PEN, 0xFF2F6B6B.toInt(), 0.4f),
        BrushStyle(ToolType.PEN, 0xFFC98A7A.toInt(), 0.6f, finish = Finish.GLITTER, body = Body.POP),
    )

    /**
     * Six starter items in the quick slots (BAG-18): the first two pens, the first pencil,
     * highlighter and wax pencil, and the eraser. Once per bag, so a bag emptied on purpose stays
     * empty; bags seeded before quick slots existed get them on first use.
     */
    fun seedQuickSlotsOnce(store: Store, bag: Id) = store.db.transaction {
        val key = "bag.quickslots.seeded.$bag"
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        val items = store.stationery(bag).filter { it.trashedAt == null }
        fun first(t: ToolType, n: Int = 1) = items.filter { it.tool == t }.take(n).map { it.id }
        val picks = first(ToolType.PEN, 2) + first(ToolType.PENCIL) + first(ToolType.HIGHLIGHTER) + first(ToolType.WAX) + first(ToolType.ERASER)
        if (store.quickSlots(bag).isEmpty()) store.setQuickSlots(bag, picks)
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
    }
}

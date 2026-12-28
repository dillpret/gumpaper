package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.bag.TabInk
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.StickerCuts
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType

/**
 * The arranged starter bag (BAG-18): whimsy beside the practical. Seeding is not an undoable step.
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
        var made = now // Each tool a moment after the last: tools are listed by age, and the first two pens go in the loops.
        for (s in SECTIONS) {
            key = OrderKeys.after(key)
            val d = Divider(newId(), bag, key, s.argb, s.icon, 0.15f + 0.17f * SECTIONS.indexOf(s), now)
            store.insertDivider(d)
            for (t in s.tools) {
                val style = t.style?.let { store.internStyle(if (night) forNight(it) else it, newId()) }
                store.insertStationery(Stationery(newId(), bag, t.tool, style, createdAt = made++), Place(d.id, t.xMm, t.yMm, t.rotDeg))
            }
        }
        SWATCHES.forEachIndexed { i, c -> store.insertSwatch(bag, i, c) }
        true
    }.also { seedQuickSlotsOnce(store, bag); seedPenRollOnce(store, bag, newId, now, night); seedTabInkOnce(store, bag); seedHeadingStencilOnce(store, bag, newId, now); makeRoomForNotebooksOnce(store, bag); seedPaperOnce(store, bag, newId, now); seedTapeOnce(store, bag, newId, now); seedLettersOnce(store, bag, newId, now); seedRulerOnce(store, bag, newId, now) }

    /**
     * A leather pen roll on the pen divider holding three more pens, one of them rose-gold
     * glitter (BAG-16, BAG-18: show off how lots of stuff fits). Once per bag, like quick slots.
     */
    fun seedPenRollOnce(store: Store, bag: Id, newId: () -> Id, now: Long, night: Boolean = false) = store.db.transaction {
        val key = Settings.seeded("penroll", bag)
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
        val key = Settings.seeded("tabink", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val labelled = store.kept(bag).keys.filter { it.what == Kept.INK }.map { it.wearer }
        for (d in store.dividers(bag)) if (d.id !in labelled)
            store.setKept(bag, KeptOn(d.id, Kept.INK), TabInk.starter(d.icon, TabInk.TAB_W, TabInk.TAB_H).encode())
    }

    /**
     * A heading stencil on the notebook divider (NOTE-07): the tool that draws heading areas in
     * notebooks. Once per bag, so bags made before headings get it too.
     */
    fun seedHeadingStencilOnce(store: Store, bag: Id, newId: () -> Id, now: Long) = store.db.transaction {
        val key = Settings.seeded("heading", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        if (store.stationery(bag).any { it.tool == ToolType.HEADING }) return@transaction
        val d = store.dividers(bag).firstOrNull { it.icon == "notebook" && it.trashedAt == null } ?: store.dividers(bag).firstOrNull { it.trashedAt == null } ?: return@transaction
        store.insertStationery(Stationery(newId(), bag, ToolType.HEADING, null, createdAt = now), Place(d.id, STENCIL_X, 30.0))
    }

    /** The stencil stands at the far end of the notebook divider: the notebooks fill it from the left (BAG-18). */
    private const val STENCIL_X = 226.0

    /**
     * Bags made when the notebooks still stood with the Bibles have the stencil where the first
     * notebook now goes. It moves to the far end, once, if it was never moved by hand.
     */
    fun makeRoomForNotebooksOnce(store: Store, bag: Id) = store.db.transaction {
        val key = Settings.seeded("notebookroom", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val d = store.dividers(bag).firstOrNull { it.icon == "notebook" && it.trashedAt == null } ?: return@transaction
        val stencil = store.stationery(bag).firstOrNull { it.tool == ToolType.HEADING } ?: return@transaction
        val at = store.place(stencil.id) ?: return@transaction
        if (at.divider == d.id && at.container == null && at.xMm == 24.0 && at.yMm == 30.0) store.setPlace(stencil.id, at.copy(xMm = STENCIL_X))
    }

    /**
     * Sticky notes, a paper pad, a sticker book and tweezers on the tape divider (BAG-18, SCRAP-02), once per
     * bag, so bags made before Phase 3 get them too.
     */
    fun seedPaperOnce(store: Store, bag: Id, newId: () -> Id, now: Long) = store.db.transaction {
        val key = Settings.seeded("paper", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val d = store.dividers(bag).firstOrNull { it.icon == "tape" && it.trashedAt == null } ?: store.dividers(bag).lastOrNull { it.trashedAt == null } ?: return@transaction
        fun add(tool: ToolType, sheet: Sheet, at: Place, i: Int) = store.insertStationery(Stationery(newId(), bag, tool, store.internStyle(sheet, newId()), createdAt = now + i), at)
        add(ToolType.STICKY_NOTE, STICKY, Place(d.id, 26.0, 12.0), 0)
        add(ToolType.SCRAP, PAPERS, Place(d.id, 27.0, 74.0), 1)
        val book = Container(newId(), bag, ContainerKind.STICKER_BOOK, "cloth", 0xFFB4637A.toInt(), now)
        store.insertContainer(book, Place(d.id, 58.0, 14.0))
        store.insertStationery(Stationery(newId(), bag, ToolType.TWEEZERS, null, createdAt = now + 2 + STICKERS.size), Place(d.id, 120.0, 14.0))
        STICKERS.forEachIndexed { i, s -> add(ToolType.STICKER, s, Place(d.id, i.toDouble(), 0.0, 0f, book.id), 2 + i) }
    }

    /**
     * A ring of tape rolls on the tape divider (BAG-16, BAG-18): washi in several patterns, and
     * one of each other kind. Once per bag, so bags made before tape get it too.
     */
    fun seedTapeOnce(store: Store, bag: Id, newId: () -> Id, now: Long) = store.db.transaction {
        val key = Settings.seeded("tape", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val d = store.dividers(bag).firstOrNull { it.icon == "tape" && it.trashedAt == null } ?: store.dividers(bag).lastOrNull { it.trashedAt == null } ?: return@transaction
        val ring = Container(newId(), bag, ContainerKind.TAPE_RING, "leather", 0xFF8A5B3C.toInt(), now)
        store.insertContainer(ring, Place(d.id, 142.0, 16.0))
        TAPES.forEachIndexed { i, s -> store.insertStationery(Stationery(newId(), bag, ToolType.TAPE, store.internStyle(s, newId()), createdAt = now + i), Place(d.id, i.toDouble(), 0.0, 0f, ring.id)) }
    }

    /**
     * A type case of lettering styles on the tape divider (LETTER-02, BAG-16, BAG-18). Once per
     * bag, so bags made before lettering get it too.
     */
    fun seedLettersOnce(store: Store, bag: Id, newId: () -> Id, now: Long) = store.db.transaction {
        val key = Settings.seeded("letters", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        val d = store.dividers(bag).firstOrNull { it.icon == "tape" && it.trashedAt == null } ?: store.dividers(bag).lastOrNull { it.trashedAt == null } ?: return@transaction
        val case = Container(newId(), bag, ContainerKind.TYPE_CASE, "wood", 0xFF9A6B42.toInt(), now)
        store.insertContainer(case, Place(d.id, 184.0, 104.0))
        LETTERS.forEachIndexed { i, s -> store.insertStationery(Stationery(newId(), bag, ToolType.LETTERING, store.internStyle(s, newId()), createdAt = now + i), Place(d.id, i.toDouble(), 0.0, 0f, case.id)) }
    }

    /**
     * The one ruler, a plain wooden one beside the highlighters (TOOL-01, BAG-18). Once per bag, so
     * bags made before it get it too, and one that had several keeps the first.
     */
    fun seedRulerOnce(store: Store, bag: Id, newId: () -> Id, now: Long) = store.db.transaction {
        val key = Settings.seeded("ruler", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        val old = store.stationery(bag).filter { it.tool == ToolType.RULER }
        val kept = old.firstOrNull { it.trashedAt == null }
        val d = store.dividers(bag).firstOrNull { it.icon == "highlighter" && it.trashedAt == null } ?: store.dividers(bag).lastOrNull { it.trashedAt == null } ?: return@transaction
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
        if (old.isNotEmpty()) {
            // The bag's undo steps may speak of the others, so they go too.
            val gone = (old - listOfNotNull(kept).toSet()).mapTo(HashSet()) { it.id }
            store.setQuickSlots(bag, store.quickSlots(bag).filter { it !in gone })
            gone.forEach(store::deleteStationery)
            store.forgetHistory(bag)
        }
        val on = Place(d.id, 172.0, 28.0)
        if (kept == null) store.insertStationery(Stationery(newId(), bag, ToolType.RULER, store.internStyle(RulerStyle(), newId()), createdAt = now), on)
        else if (store.dividers(bag).none { it.trashedAt == null && it.id == store.place(kept.id)?.divider }) store.setPlace(kept.id, on)
    }

    /** The first lettering styles: titles for covers and labels, then ones for pages, then a plain body for longer text (LETTER-05). */
    val LETTERS: List<LetterStyle> = listOf(
        LetterStyle("eb-garamond", 9f, LetterStyle.GOLD, 600, spacing = 0.04f, align = LetterAlign.CENTRE, treatment = LetterTreatment.FOIL),
        LetterStyle("eb-garamond", 9f, LetterStyle.SILVER, 500, italic = true, align = LetterAlign.CENTRE, treatment = LetterTreatment.FOIL),
        LetterStyle("eb-garamond", 10f, weight = 600, spacing = 0.05f, align = LetterAlign.CENTRE, treatment = LetterTreatment.EMBOSSED),
        LetterStyle("lexend", 9f, weight = 600, align = LetterAlign.CENTRE, treatment = LetterTreatment.DEBOSSED),
        LetterStyle("nunito", 10f, 0xFFB5523C.toInt(), 800, spacing = 0.04f, align = LetterAlign.CENTRE, treatment = LetterTreatment.STITCHED),
        LetterStyle("literata", 8f, LetterStyle.INK, 700),
        LetterStyle("eb-garamond", 7f, 0xFF7A2E2A.toInt(), 500, italic = true),
        LetterStyle("nunito", 7f, 0xFF2D5D8A.toInt(), 700),
        LetterStyle("courier-prime", 4.2f, LetterStyle.INK),
        LetterStyle("literata", 3.9f, LetterStyle.INK),
    )

    private fun tape(m: Material, argb: Long, widthMm: Double, end: TapeEnd = TapeEnd.JAGGED, pattern: SheetPattern = SheetPattern.PLAIN, patternArgb: Long = 0xFFFDFCF8, patternMm: Double = 6.0, finish: Finish = Finish.MATTE) =
        Sheet(ObjectLook(paperArgb = argb.toInt(), pattern = pattern, patternArgb = patternArgb.toInt(), patternMm = patternMm, finish = finish, tapeEnd = end).madeOf(m), MmSize(TAPE_PIECE_MM, widthMm))

    /** How long a sample of tape is, on the bench and the roll; a strip is as long as it is pulled. */
    const val TAPE_PIECE_MM = 60.0

    /** The first rolls: washi first, since it is what most people lay on a page. */
    val TAPES: List<Sheet> = listOf(
        tape(Material.WASHI, 0xFFA9CDBE, 15.0),
        tape(Material.WASHI, 0xFFF3DAD6, 15.0, pattern = SheetPattern.DOTS, patternArgb = 0xFFC9697C),
        tape(Material.WASHI, 0xFFF4EBD5, 15.0, pattern = SheetPattern.FLORAL, patternArgb = 0xFFB4637A, patternMm = 11.0),
        tape(Material.WASHI, 0xFFF7F1E3, 10.0, pattern = SheetPattern.GINGHAM, patternArgb = 0xFF6F92B0, patternMm = 4.0),
        tape(Material.WASHI, 0xFFE9C46A, 5.0),
        tape(Material.MASKING, 0xFFE8D9B4, 18.0),
        tape(Material.CLEAR, 0xFFF4F6F4, 12.0, finish = Finish.GLOSSY),
        tape(Material.CLEAR, 0xFFF3939F, 12.0, end = TapeEnd.SQUARE, finish = Finish.GLOSSY),
        tape(Material.FROSTED, 0xFFCFE1F0, 12.0),
        tape(Material.FABRIC, 0xFF3E5C86, 15.0, end = TapeEnd.SQUARE, pattern = SheetPattern.STRIPES, patternArgb = 0xFFF3EBDA, patternMm = 5.0),
    )

    /** The first sticky pad: canary yellow, 76 mm square, matte and blank. */
    val STICKY = Sheet(ObjectLook(paperArgb = 0xFFFBE58A.toInt()), MmSize(76.0, 76.0))
    /** The first paper pad: soft gingham pieces, about a playing card in size. */
    val PAPERS = Sheet(ObjectLook(paperArgb = 0xFFF7F1E3.toInt(), texture = 0.35f, pattern = SheetPattern.GINGHAM, patternArgb = 0xFF9DB7C9.toInt(), patternMm = 9.0), MmSize(70.0, 95.0))

    /** Ephemera first, then photo corners and a few cheerful shapes. */
    val STICKERS: List<Sheet> = listOf(
        StickerCuts.sheet(StickerCuts.TICKET, 0xFFEBCF9B.toInt()),
        StickerCuts.sheet(StickerCuts.TAG, 0xFFC79A63.toInt()),
        // Torn pieces: kraft paper, and a corner of an old ledger.
        Sheet(ObjectLook(paperArgb = 0xFFC9A06C.toInt(), texture = 0.8f, edge = CutEdge.TORN, seed = 41), MmSize(46.0, 30.0)),
        Sheet(ObjectLook(paperArgb = 0xFFF3E9CF.toInt(), texture = 0.5f, ruling = SheetRuling.GRID, rulingMm = 4.0, edge = CutEdge.TORN, seed = 12), MmSize(40.0, 44.0)),
        StickerCuts.sheet(StickerCuts.STAMP, 0xFF4F7C8A.toInt()),
        StickerCuts.sheet(StickerCuts.STAMP, 0xFFB5523C.toInt()),
        StickerCuts.sheet(StickerCuts.CORNER, 0xFF2B2A2C.toInt()),
        StickerCuts.sheet(StickerCuts.CORNER, 0xFFB98A56.toInt()),
        StickerCuts.sheet(StickerCuts.HEART, 0xFFE0607E.toInt(), 1.2),
        StickerCuts.sheet(StickerCuts.STAR, 0xFFF4C542.toInt(), 1.2),
        StickerCuts.sheet(StickerCuts.FLOWER, 0xFFF3EDE2.toInt()),
        StickerCuts.sheet(StickerCuts.FLOWER, 0xFFE79AB0.toInt()),
        StickerCuts.sheet(StickerCuts.LEAF, 0xFF7E9B6F.toInt()),
    )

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
        val key = Settings.seeded("quickslots", bag)
        if (store.db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) } != null) return@transaction
        val items = store.stationery(bag).filter { it.trashedAt == null }
        fun first(t: ToolType, n: Int = 1) = items.filter { it.tool == t }.take(n).map { it.id }
        val picks = first(ToolType.PEN, 2) + first(ToolType.PENCIL) + first(ToolType.HIGHLIGHTER) + first(ToolType.WAX) + first(ToolType.ERASER)
        if (store.quickSlots(bag).isEmpty()) store.setQuickSlots(bag, picks)
        store.db.exec("INSERT INTO meta(key, value) VALUES (?, '1')", key)
    }
}

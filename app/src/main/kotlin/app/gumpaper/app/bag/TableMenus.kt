package app.gumpaper.app.bag

import android.app.AlertDialog
import android.graphics.RectF
import app.gumpaper.app.ui.IconDrawable.Icon
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.ONE_OF_EACH
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.ToolType

/** The menus of what lies on the worktable (UX-15), each beside the finger at the view's pixel (x, y). */
internal class TableMenus(private val table: Worktable) {
    private val shop = table.shop
    private val context = table.context
    private val workshop get() = shop.workshop
    private val contents get() = shop.contents

    private fun menu(x: Float, y: Float, title: String, items: List<HoldMenu.Item>) {
        val r = Ui.dp(context, 26f)
        shop.menuShown = HoldMenu.show(shop, RectF(x - r, y - r, x + r, y + r), title, items)
    }
    private fun entry(icon: Icon?, label: String, danger: Boolean = false, enabled: Boolean = true, act: () -> Unit) = HoldMenu.Item(icon, label, danger, enabled, act)

    fun pickStyle(x: Float, y: Float, colours: List<Int>, current: Int, icons: List<String>? = null, icon: String? = null,
                  onIcon: ((String) -> Unit)? = null, onColour: (Int) -> Unit) {
        shop.stylePicker?.dismiss()
        val at = IntArray(2).also(table::getLocationOnScreen)
        shop.stylePicker = StylePicker.show(table, at[0] + x - Ui.dp(context, 40f), at[1] + y + Ui.dp(context, 12f),
            StylePicker(context, workshop.swatchBox(), colours, current, icons, icon, onColour = { c -> onColour(c); table.invalidate() },
                onIcon = onIcon?.let { f -> { i: String -> f(i); table.invalidate() } }))
    }

    // ---- Holders ----

    fun holder(id: Id, x: Float, y: Float) {
        val h = contents.container(id) ?: return
        val kind = h.container.kind; val kept = kind == ContainerKind.KEEPSAKE; val material = h.container.material
        val items = ArrayList<HoldMenu.Item>()
        if (kept) items += entry(Icon.KEEPSAKE, "See its clippings") { shop.onCollection(id) }
        if (shop.openContainer == id) items += entry(Icon.CLOSE, "Close it") { shop.openContainer = null }
        items += entry(Icon.COLOUR, "Colour") { pickStyle(x, y, colours(kind), h.container.argb) { c -> contents.container(id)?.let { workshop.restyleContainer(id, it.container.material, c) } } }
        if (kind == ContainerKind.POUCH) items += entry(Icon.FINISH, if (material == "mesh") "Make it canvas" else "Make it clear mesh") {
            workshop.restyleContainer(id, if (material == "mesh") "canvas" else "mesh", h.container.argb)
        }
        if (kind.fitsSlot) items += quickSlots(id)
        items += entry(Icon.THROW_AWAY, "Delete", danger = true) { if (kept) workshop.trashContainer(id) else trashHolder(h) }
        menu(x, y, titleOf(h), items)
    }

    private fun titleOf(h: BagContents.Holder): String = contents.keepsake(h.id)?.stationery?.tool?.keepsakeTitle()
        ?: with(WorkshopView) { h.container.kind.label() }.replaceFirstChar { it.uppercase() }

    /** Throws [h] away, asking first when there are things in it. */
    fun trashHolder(h: BagContents.Holder) {
        val id = h.container.id
        val n = contents.itemsIn(id).count { it.stationery.tool != ToolType.RULER } // the ruler stays
        if (n == 0) workshop.trashContainer(id)
        else askTrash("Move this ${with(WorkshopView) { h.container.kind.label() }} and the $n things in it to the wastebasket?") { workshop.trashContainer(id) }
    }

    private fun askTrash(words: String, act: () -> Unit) {
        AlertDialog.Builder(context).setMessage(words).setPositiveButton("Move to wastebasket") { _, _ -> act() }.setNegativeButton("Keep", null).show()
    }

    private fun colours(kind: ContainerKind) = when (kind) {
        ContainerKind.KEEPSAKE -> POCKET_COLOURS
        ContainerKind.PEN_ROLL, ContainerKind.LOOP, ContainerKind.TAPE_RING -> ROLL_COLOURS
        ContainerKind.TYPE_CASE -> WOOD_COLOURS
        ContainerKind.STICKER_BOOK -> BOOK_COLOURS
        ContainerKind.POUCH, ContainerKind.POCKET -> POUCH_COLOURS
    }

    // ---- Tools ----

    fun item(id: Id, x: Float, y: Float) {
        val item = contents.item(id) ?: return
        val tool = item.stationery.tool; val eraser = tool == ToolType.ERASER; val keepsake = item.stationery.keepsake
        val items = ArrayList<HoldMenu.Item>()
        if (keepsake != null) items += entry(Icon.KEEPSAKE, "See its clippings") { shop.onCollection(keepsake) }
        if ((eraser || item.stationery.style != null) && keepsake == null) items += entry(Icon.EDIT, "Edit") { shop.openBench(id) }
        if (tool !in ONE_OF_EACH) items += entry(Icon.COPY, "Duplicate") { workshop.duplicate(id) }
        if (!eraser) { items += quickSlots(id); nameTape(id, tool)?.let(items::add); items += turning(item) }
        if (tool !in ONE_OF_EACH) items += entry(Icon.THROW_AWAY, "Delete", danger = true) { workshop.trash(id) }
        menu(x, y, if (keepsake != null) tool.keepsakeTitle() else tool.title(), items)
    }

    private fun quickSlots(id: Id): HoldMenu.Item {
        val inSlots = id in contents.quickSlotIds
        return entry(Icon.SATCHEL, if (inSlots) "Take out of quick slots" else "Put in quick slots", enabled = inSlots || contents.flapHasRoom) { workshop.toggleQuickSlot(id) }
    }

    /** A name tape to write on with the pen (TOOL-05); peeling it off takes its writing too. Flat things and the ruler have none. */
    private fun nameTape(id: Id, tool: ToolType): HoldMenu.Item? {
        if (tool in SHEET_TOOLS || tool == ToolType.LETTERING || tool == ToolType.RULER) return null
        val taped = !contents.label(id).isEmpty
        return entry(Icon.LABEL, if (taped) "Peel off the name tape" else "Wrap a name tape") { workshop.setLabel(id, if (taped) LabelInk.EMPTY else LabelInk.BLANK) }
    }

    /** A loose tool turns with two fingers while dragging, or a quarter turn at a time from here. */
    private fun turning(item: BagContents.Item): List<HoldMenu.Item> {
        val id = item.stationery.id; val deg = item.place.rotDeg
        if (id in contents.quickSlotIds || item.place.container != null) return emptyList()
        return listOfNotNull(entry(Icon.REDO, "Turn a quarter") { turn(id, Arrange.snapAngle(deg + 90f)) },
            entry(Icon.UNDO, "Stand upright") { turn(id, 0f) }.takeIf { deg != 0f })
    }

    /** Turns a loose tool to [deg] about its middle, kept on the face. */
    fun turn(id: Id, deg: Float) {
        val item = contents.item(id) ?: return
        val s = ToolSize.of(item.stationery.tool)
        val w = s.widthMm.toDouble(); val h = s.lengthMm.toDouble()
        workshop.move(id, shop.onFace(Arrange.turnedAbout(item.place, w, h, deg), w, h))
    }

    // ---- Books ----

    fun book(at: BagBook, x: Float, y: Float) {
        val desk = shop.desk ?: return
        val b = at.cover
        if (b.book.kind == BookKind.NOTEBOOK) { notebook(desk, at, x, y); return }
        val isDefault = desk.defaultId() == b.book.id
        menu(x, y, "Bible", listOf(
            entry(Icon.DONE, if (isDefault) "Your default Bible" else "Make default Bible", enabled = !isDefault) { desk.setDefault(b.book.id); table.invalidate() },
            entry(Icon.EDIT, "Change this Bible") { desk.change(b.book) },
            // CREATE-07: covers stay decoratable after binding.
            cover(b, x, y) { c -> desk.restyleCover(b.book.id, coverArgb = c) },
            *standing(at),
            // WU-20: a separate Bible full of test notes, for checking speed on heavy data (PERF-11).
            entry(Icon.COPY, "Make a test copy with heavy data") { shop.confirmTestBible(b.book) },
            entry(Icon.THROW_AWAY, "Delete Bible", danger = true) { shop.confirmTrashBible(b.book) },
        ))
    }

    /** A notebook in the bag: its cover colour (CREATE-07) and deleting it (SAFE-09). */
    private fun notebook(desk: BibleDesk, at: BagBook, x: Float, y: Float) {
        val b = at.cover
        menu(x, y, "Notebook", listOf(
            entry(Icon.EDIT, "Change this notebook") { desk.change(b.book) },
            cover(b, x, y) { c -> desk.restyleNotebookCover(b.book.id, c) },
            *standing(at),
            entry(Icon.THROW_AWAY, "Delete notebook", danger = true) { shop.confirmTrashNotebook(b.book) },
        ))
    }

    private fun cover(b: BookCover, x: Float, y: Float, to: (Int) -> Unit) = entry(Icon.COLOUR, "Cover colour") {
        pickStyle(x, y, CoverPeek.COLOURS, b.coverArgb) { c -> to(c); table.postDelayed({ table.invalidate() }, 120) }
    }

    /** Decorating a book and turning it on the divider (BAG-17, LETTER-01, BAG-03). */
    private fun standing(at: BagBook) = at.cover.let { b -> listOfNotNull(
        entry(Icon.STICKER, "Decorate the cover") { shop.decorateBook(b, spine = false) },
        entry(Icon.ALONG, "Decorate the spine") { shop.decorateBook(b, spine = true) },
        entry(Icon.SPINE, if (b.spineOut) "Stand it front out" else "Stand it spine out") {
            // About its middle, and inside the edges when it grows.
            val w = if (b.spineOut) BookArt.W else BookArt.SPINE_W
            shop.placeBook(at, shop.onFace(at.place, w.toDouble(), BookArt.H.toDouble()), spineOut = !b.spineOut)
        },
        entry(Icon.REDO, "Turn a quarter") { shop.turnBook(at, Arrange.snapAngle(at.place.rotDeg + 90f)) },
        entry(Icon.UNDO, "Stand upright") { shop.turnBook(at, 0f) }.takeIf { at.place.rotDeg != 0f },
    ).toTypedArray() }

    // ---- Dividers ----

    fun divider(d: Divider, x: Float, y: Float) {
        // Tabs slide by holding and dragging them; colour and picture come from a picker card.
        val kept = shop.pictureKept(d)
        menu(x, y, "Divider", listOf(
            entry(Icon.COLOUR, if (kept) "Colour" else "Colour and tab picture") { dividerStyle(d, x, y) },
            entry(Icon.STICKER, "Decorate it") { shop.decorateDivider(d) },
            entry(Icon.THROW_AWAY, "Delete divider", danger = true) { trashDivider(d) },
        ))
    }

    /** The colour and tab-picture card of [d]. */
    fun dividerStyle(d: Divider, x: Float, y: Float) =
        pickStyle(x, y, DIVIDER_COLOURS, d.argb, if (shop.pictureKept(d)) null else TabIcons.CHOICES, d.icon,
            onIcon = { i -> workshop.restyleDivider(d.id, icon = i) }) { c -> workshop.restyleDivider(d.id, argb = c) }

    /** BAG-03: deleting a divider with contents asks first. */
    private fun trashDivider(d: Divider) {
        val n = contents.items.count { it.place.divider == d.id && it.stationery.tool !in ONE_OF_EACH } + contents.containers.count { it.place.divider == d.id }
        val books = shop.booksOn(d.id).size
        if (n == 0 && books == 0) workshop.trashDivider(d.id)
        else askTrash(shop.deleteDividerWords(n, books)) { workshop.trashDivider(d.id) }
    }

    companion object {
        private fun argb(vararg c: Long) = c.map { it.toInt() }
        private val ROLL_COLOURS = argb(0xFF8B5A2B, 0xFF5A3A22, 0xFF2F2A26, 0xFFA0522D, 0xFF6B4E3D)
        private val WOOD_COLOURS = argb(0xFF9A6B42, 0xFF6E472B, 0xFFC49A6C, 0xFF4A3527, 0xFFB5764F)
        private val BOOK_COLOURS = argb(0xFFB4637A, 0xFF5F7F6B, 0xFF4F6D8C, 0xFFC99A3F, 0xFF7A5A86, 0xFF3B3A3C)
        private val POCKET_COLOURS = argb(0xFFE9D9BC, 0xFFE8C9C4, 0xFFF0DDA0, 0xFFC5D8C2, 0xFFBFD2DE, 0xFFD3C8E0)
        private val POUCH_COLOURS = argb(0xFF6E8FA8, 0xFFD9A5B3, 0xFF9DB89A, 0xFFE3C27A, 0xFF8E7CC3, 0xFF4A4A4A)
        val DIVIDER_COLOURS = argb(0xFF7A5C3E, 0xFF8C6A4F, 0xFF3F5E7A, 0xFFB8860B, 0xFF5E7A4F, 0xFF7A3F5E, 0xFF4F4F7A)
    }
}

package app.gumpaper.app.bag

import android.graphics.Matrix
import android.graphics.RectF
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ColourName
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import java.util.Locale

/**
 * What screen readers say for the bag and everything in it. Nothing in the bag has a typed name
 * (UX-06), so each thing is said the way it looks: its kind, colour and size.
 */
object BagWords {
    /** The hint while decorating with [held] in hand. */
    fun decorating(held: ToolType?) = if (held == ToolType.ERASER) "Rub out what is written on the bag. Tap the eraser again for its size."
        else "Tap a tool, then write, tape or stick on the bag, its pockets, tabs and covers, as on a page. Nothing moves until you tap Decorate again."

    fun tool(item: BagContents.Item, look: ToolLook?): String {
        val t = item.stationery.tool
        val name = (if (item.stationery.keepsake != null) t.keepsakeTitle() else t.title()).replaceFirstChar { it.lowercase() }
        return when (look) {
            is BrushStyle -> "${ColourName.of(look.argb)} $name, ${size(look.sizeMm)}"
            is LetterStyle -> "$name, ${ColourName.of(look.argb)}, ${size(look.sizeMm)}"
            is Sheet -> look.look.let { l -> if (l.picture != null) "$name with a picture" else l.art?.let { "$name, ${it.replace('-', ' ')}" } ?: "$name, ${ColourName.of(l.paperArgb)}" }
            is RulerStyle -> "${of(look.material)} $name, ${look.lengthMm / 10} centimetres"
            is EraserStyle -> "${ColourName.of(look.argb)} $name"
            null -> name
        }.replaceFirstChar { it.uppercase() }
    }

    private fun of(m: RulerMaterial) = when (m) { RulerMaterial.WOOD -> "wood"; RulerMaterial.ACRYLIC -> "clear acrylic"; RulerMaterial.BRASS -> "brass"; RulerMaterial.PATTERN -> "patterned" }

    /** Where on a book to look for a part of it that shows. */
    private val SPOTS = listOf(0.5f, 0.2f, 0.8f).flatMap { y -> listOf(0.5f, 0.2f, 0.8f).map { x -> x to y } }

    private fun size(mm: Float): String {
        val s = "%.2f".format(Locale.ROOT, mm).trimEnd('0').trimEnd('.')
        return "$s millimetres"
    }

    fun divider(icon: String): String = when (icon) {
        "book" -> "Bibles"; "notebook" -> "Notebooks"; "pen" -> "Pens"; "pencil" -> "Pencils"; "highlighter" -> "Highlighters"
        "wax" -> "Wax pencils"; "tape" -> "Tape"; "sticker" -> "Stickers"
        else -> icon.replaceFirstChar { it.uppercase() }
    } + " divider"

    fun holder(kind: ContainerKind): String = when (kind) {
        ContainerKind.PEN_ROLL -> "Pen roll"; ContainerKind.STICKER_BOOK -> "Sticker book"; ContainerKind.TAPE_RING -> "Tape ring"
        ContainerKind.TYPE_CASE -> "Type case"; ContainerKind.POCKET -> "Pocket"; ContainerKind.LOOP -> "Loop"
        ContainerKind.POUCH -> "Pouch"; ContainerKind.KEEPSAKE -> "Clipping pocket"
    }

    /** A holder with how much is in it. */
    fun holder(h: BagContents.Holder, c: BagContents): String = c.itemsIn(h.id).size.let { n -> holder(h.container.kind) + if (n == 0) ", empty" else if (n == 1) ", 1 thing inside" else ", $n things inside" }

    /** What is in a quick slot. */
    fun slotted(s: BagContents.Slotted, c: BagContents, styleOf: (Id) -> ToolLook?): String = when (s) {
        is BagContents.Item -> tool(s, s.stationery.style?.let(styleOf))
        is BagContents.Holder -> holder(s, c)
    }

    fun book(b: BookCover): String = "${ColourName.of(b.coverArgb).replaceFirstChar { it.uppercase() }} " +
        (if (b.book.kind == BookKind.NOTEBOOK) "notebook" else "Bible") + if (b.open) ", open now" else ""

    /** Lists the bag's face: the tabs, then what lies on the open divider. [view] turns face millimetres into the view's pixels. */
    fun face(c: BagContents, face: BagFace, divider: Id?, open: Id?, books: List<BagBook>, styleOf: (Id) -> ToolLook?, chosen: Id?, addTab: Boolean, view: (RectF) -> RectF): List<SpokenParts.Part> {
        val out = ArrayList<SpokenParts.Part>()
        fun add(key: Any, label: String, b: RectF, spot: Pair<Float, Float>? = null, selected: Boolean = false, pressLabel: String? = null) {
            val at = spot?.let { (x, y) -> view(RectF(x, y, x, y)).let { it.left to it.top } }
            out += SpokenParts.Part(key, label, view(b), at, selected, pressLabel = pressLabel)
        }
        fun tab(x: Float) = ((BagFace.FACE_W - BagFace.TAB_W).toFloat() * x).let { RectF(it, -BagFace.TAB_H.toFloat(), it + BagFace.TAB_W.toFloat(), 0f) }
        if (divider != null) for (d in c.liveDividers) add("tab" to d.id, divider(d.icon), tab(d.tabX), selected = d.id == divider)
        if (addTab) add("tab+", "Add a divider", tab(BagFace.ADD_TAB_X))
        val on = divider
        for (b in books) {
            // Said where a tap reaches it, clear of what lies over it.
            val r = b.box
            val spot = SPOTS.map { (x, y) -> r.left + r.width() * x to r.top + r.height() * y }.firstOrNull { (x, y) -> face.bookAt(c, on, open, books, x, y) === b } ?: continue
            add(b.id, book(b.cover), r, spot)
        }

        // A thing is said only where a tap would reach it, never one hidden under another.
        fun items(list: List<BagContents.Item>, where: (BagContents.Item) -> Pair<Float, Float>?, hit: (Float, Float) -> Id?) {
            for (item in list) {
                val (x, y) = where(item) ?: continue
                val s = ToolSize.of(item.stationery.tool)
                val b = RectF(x - s.widthMm / 2, y, x + s.widthMm / 2, y + s.lengthMm)
                val turned = item.place.container == null && item.place.rotDeg != 0f
                if (turned) Matrix().apply { setRotate(item.place.rotDeg, x, y); mapRect(b) }
                val spot = listOf(0.5f, 0.1f, 0.9f).map { f -> if (turned) b.centerX() to b.top + b.height() * f else x to y + s.lengthMm * f }.firstOrNull { hit(it.first, it.second) == item.stationery.id } ?: continue
                add(item.stationery.id, tool(item, item.stationery.style?.let(styleOf)), b, spot, selected = item.stationery.id == chosen)
            }
        }
        val inOpen = { x: Float, y: Float -> face.itemInOpen(c, on, open, x, y)?.stationery?.id }
        for (h in face.holdersOn(c, on, open)) {
            val shown = face.showsContents(h, open)
            val b = RectF(face.bounds(c, h, h.container.id == open))
            val inside = c.itemsIn(h.container.id)
            if (shown) items(inside, { face.slotOf(c, h, it.stationery.id, open) }, inOpen)
            val label = when (h.container.kind) {
                ContainerKind.KEEPSAKE -> "Clippings made with the " + (inside.firstOrNull()?.stationery?.tool?.keepsakeTitle() ?: "Keepsake").replaceFirstChar { it.lowercase() }
                else -> holder(h, c)
            }
            val m = 2.5f
            val spot = listOf(b.centerX() to b.centerY(), b.left + m to b.top + m, b.right - m to b.top + m, b.right - m to b.bottom - m, b.left + m to b.bottom - m, b.centerX() to b.bottom - m)
                .firstOrNull { (x, y) -> inOpen(x, y) == null && face.containerAt(c, on, open, x, y)?.container?.id == h.container.id && !(h.container.kind == ContainerKind.STICKER_BOOK && shown && y > b.bottom - BagFace.LEAF_MM) }
            if (spot != null) add(h.container.id, label, b, spot, pressLabel = if (!h.container.kind.opens) null else if (h.container.id == open) "Close" else "Open")
            if (h.container.kind == ContainerKind.STICKER_BOOK && h.container.id == open) {
                val l = BagFace.LEAF_MM; val page = face.spreadOf(c, h.container.id)
                if (page > 0) add("back" to h.container.id, "Previous pages", RectF(b.left, b.bottom - l, b.left + l, b.bottom))
                if (page + 1 < face.spreadCount(c, h.container.id)) add("on" to h.container.id, "Next pages", RectF(b.right - l, b.bottom - l, b.right, b.bottom))
            }
        }
        if (on != null) items(c.itemsOn(on), { it.place.xMm.toFloat() to it.place.yMm.toFloat() }) { x, y ->
            if (face.itemInOpen(c, on, open, x, y) != null) null else face.itemAt(c, on, x, y)?.stationery?.id?.takeIf { open == null || face.containerAt(c, on, open, x, y)?.container?.id != open }
        }
        return out
    }
}

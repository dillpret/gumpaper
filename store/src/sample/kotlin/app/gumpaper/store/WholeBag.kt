package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorBin
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.TypedText

/** Reads all there is in a database the way the app does, to compare a bag before and after a backup or an update. */
object WholeBag {
    /**
     * Everything the app reads of [s], decoded, as text that says what is there: equal text means
     * nothing was lost or moved.
     */
    fun read(s: Store): String = buildString {
        val db = s.db
        fun ByteArray.sum() = contentHashCode()
        db.query("SELECT id FROM brush_style ORDER BY id") { Id.fromBytes(it.bytes(0)) }.forEach { checkNotNull(s.look(it)) }
        for (bag in s.bags()) {
            appendLine("bag ${s.stationery(bag.id)} ${s.stationery(bag.id).map { s.place(it.id) }} ${s.dividers(bag.id)} ${s.containers(bag.id)} ${s.swatches(bag.id)} ${s.quickSlots(bag.id)} ${s.pictures(bag.id)}")
            for ((on, bytes) in s.kept(bag.id).toSortedMap(compareBy({ it.wearer }, { it.what }))) appendLine("on the bag $on ${bytes.sum()}")
            val wear = s.wear(bag.id)
            val wearers = listOf(bag.id) + s.dividers(bag.id).flatMap { listOf(it.id, BagInk.faceOf(it.id)) } + s.stationery(bag.id).map { it.id } + s.books(bag.id).flatMap { listOf(it.id, BagInk.spineOf(it.id)) }
            for (w in wearers) {
                wear.label(w)
                Decor.decode(wear.laid(w), w)
                DecorBin.decode(wear.takenOff(w), w)
                for ((on, strokes) in wear.allInk(w)) appendLine("ink on the bag $on ${strokes.map { "${it.id} ${it.order} ${it.argb} ${it.widthMm} ${it.style} ${it.keepsake} ${it.origin} ${it.points.sum()}" }}")
            }
            for (k in s.stationery(bag.id).mapNotNull { it.keepsake }) appendLine("keepsake $k ${KeepsakeUses.results(s, bag.id, k).size}")
            appendLine("bin ${s.trashedThings(bag.id)} ${s.trashedPages(bag.id)} ${BibleShelf.trashedNotes(s, bag.id).map { it.id }} ${NotebookShelf.binnedPages(s, bag.id).size} ${s.wastebasketBytes(bag.id) >= 0}")
            checkNotNull(BibleShelf.defaultBible(s, bag.id))
            for (book in s.books(bag.id)) {
                appendLine("book $book ${s.binding(book.id)}")
                if (book.kind == BookKind.BIBLE) {
                    BibleShelf.binding(s, book.id)
                    val scrolls = BibleShelf.scrolls(s, book)
                    check(scrolls.isNotEmpty())
                    for (sc in scrolls) {
                        val layout = checkNotNull(BibleShelf.layout(s, sc.surface))
                        check(layout.lines.isNotEmpty() && layout.runs.isNotEmpty() && layout.widthMm > 0)
                        check(BibleShelf.chapters(s, book.textSource!!, sc.bookId).isNotEmpty())
                        appendLine("notes ${s.annotations(sc.surface.id)}")
                    }
                } else NotebookShelf.binding(s, book.id)
                val pages = s.surfaces(book.id)
                val on = pages.map { it.id } + s.trashedPages(bag.id).filter { it.first.book == book.id }.map { it.first.id }
                appendLine("surfaces ${pages.sortedBy { it.id }}")
                appendLine("headings ${s.headings(book.id).sortedBy { it.id }}")
                val things = s.clipsInBook(book.id) + s.objectsInBook(book.id)
                appendLine("things ${things.sortedBy { it.id }}")
                things.forEach { t ->
                    val words = when (t) { is ScriptureClip -> t.pasted; is PlacedObject -> t.letters; else -> null } ?: return@forEach
                    val row = checkNotNull(s.pastedText(words))
                    TypedText.decode(row.content); check(FrozenLayout.decode(row.layout).runs.isNotEmpty())
                    if (t.surface.kind == SurfaceKind.LETTERING) LetterSetting.decode(row.look) else PasteStyle.decode(row.look)
                }
                for (id in (on + things.map { it.id }).distinct().sorted()) for ((p, style) in s.inkIn(id, NotebookShelf.EVERYWHERE).sortedBy { it.first.id }) {
                    check(StrokeCodec.decode(p.points).size > 0); checkNotNull(s.style(style))
                    appendLine("ink ${p.id} ${p.mark} ${p.origin} ${p.bounds} ${p.points.sum()} $style ${s.mark(p.mark)}")
                }
            }
        }
        // Where the owner was.
        appendLine("places ${db.query("SELECT key, value FROM meta ORDER BY key") { it.string(0) to it.string(1) }}")
    }
}

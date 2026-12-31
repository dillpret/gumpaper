package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.SampleNotes
import app.gumpaper.text.layout.TextMeasurer
import java.util.Random

/**
 * A bag to try a binding in (CREATE-04, ADR 0043): a second database with the owner's stationery,
 * the text of the Bible, and a sample book bound with the choices being tried. The study screen
 * opens on it as on any bag, and it is thrown away afterwards, so nothing done in it can reach the
 * bag it was copied from.
 */
object TrialBag {
    /** What is copied of a bag, in an order that never names a row before it is there. No books, and so none of the owner's writing in them. */
    private val COPIED = listOf(
        "bag" to "id = ?",
        "brush_style" to "id IN (SELECT style_id FROM stationery WHERE bag_id = ?)",
        "keepsake" to "bag_id = ?",
        "stationery" to "bag_id = ?",
        "divider" to "bag_id = ?",
        "container" to "bag_id = ?",
        "bag_place" to "divider_id IN (SELECT id FROM divider WHERE bag_id = ?)",
        "swatch" to "bag_id = ?",
        "quick_slot" to "bag_id = ?",
        "on_bag" to "bag_id = ?",
        "picture" to "bag_id = ?",
        "picture_use" to "bag_id = ?",
    )
    /** How many chapters are held at once while the text is copied. */
    private const val AT_ONCE = 100

    /** Copies [bag] and the text of [source] from [from] into the new, empty [to]. */
    fun copy(from: Store, to: Store, bag: Id, source: Id?) = to.db.transaction {
        for ((table, where) in COPIED) rows(from.db, to.db, table, where, bag.toBytes())
        // What the bag remembers of itself, and how the owner likes to study; never which book was open.
        rows(from.db, to.db, "meta", "key LIKE 'bag.%' OR key LIKE 'paste.style.%' OR key LIKE 'study.split.%' OR key IN (?, ?)", Settings.ERASER_DP, Settings.HEADING_LEVEL)
        if (source == null) return@transaction
        rows(from.db, to.db, "text_source", "id = ?", source.toBytes())
        val last = from.db.queryOne("SELECT max(ord) FROM text_division WHERE source_id = ?", source.toBytes()) { it.longOrNull(0) } ?: -1
        for (n in 0..last step AT_ONCE.toLong()) rows(from.db, to.db, "text_division", "source_id = ? AND ord >= ? AND ord < ?", source.toBytes(), n, n + AT_ONCE)
    }

    /** Copies the rows of [table] that are [where], whatever columns it has. */
    private fun rows(from: Db, to: Db, table: String, where: String, vararg args: Any?) {
        val columns = to.query("SELECT name FROM pragma_table_info('$table')") { it.string(0) }
        val insert = "INSERT INTO $table(${columns.joinToString()}) VALUES (${columns.joinToString { "?" }})"
        val read = from.query("SELECT ${columns.joinToString { "typeof($it), $it" }} FROM $table WHERE $where", *args) { r ->
            Array(columns.size) { i ->
                when (r.string(i * 2)) {
                    "null" -> null
                    "integer" -> r.long(i * 2 + 1)
                    "real" -> r.double(i * 2 + 1)
                    "blob" -> r.bytes(i * 2 + 1)
                    else -> r.string(i * 2 + 1)
                }
            }
        }
        read.forEach { to.exec(insert, *it) }
    }

    /** Binds the sample passages of [source] in [bag] with [binding], and writes the sample notes in them. */
    fun bindSample(store: Store, bag: Id, source: Id, binding: BibleBinding, measurer: TextMeasurer, now: Long, newId: () -> Id): Book {
        val draft = BibleShelf.newDraft(store, bag, source, binding, now, newId)
        val passages = SamplePassages.of(store, source).associate { p -> p.book to p.chapters.map { it.number } }
        BibleShelf.bindDraft(store, draft.id, measurer, now, newId, only = passages)
        BibleShelf.setDefaultBible(store, bag, draft.id)
        store.db.transaction { writeNotes(store, draft, binding, now, newId) }
        return draft
    }

    /** The sample notes as real ones: a mark on the page, and a few words about it in the margin. */
    private fun writeNotes(store: Store, bible: Book, b: BibleBinding, now: Long, newId: () -> Id) {
        val pages = BibleShelf.scrolls(store, bible).mapNotNull { s -> BibleShelf.layout(store, s.surface)?.let { s to it } }
        val rnd = Random(7)
        for (n in SampleNotes.pick(pages.map { (s, l) -> l to s.bookId })) {
            val page = pages[n.sheet].first.surface
            val (style, line) = mark(n, b)
            val section = Surface(newId(), bible.id, SurfaceKind.MARGIN_SECTION, parent = page.id, orderKey = "", size = null, createdAt = now, modifiedAt = now)
            val note = Annotation(newId(), bible.id, page.id, section.id, null, style.argb, now)
            store.insertAnnotation(note, section)
            fun draw(on: Id, look: BrushStyle, points: List<Pair<Double, Double>>) {
                val m = Mark(newId(), newId(), store.internStyle(look, newId()), annotation = note.id)
                store.insertMark(m); store.insertPortion(HeavyDataset.portion(newId(), m.id, on, points, look))
            }
            draw(page.id, style, line)
            val pen = BrushStyle(ToolType.PEN, inkOn(b.marginPaperArgb), 0.4f)
            for (row in 0 until n.rows) {
                var x = 3.0
                val end = if (row == n.rows - 1) 26.0 else 46.0
                while (x < end) { val w = 4.0 + rnd.nextDouble() * 7.0; draw(section.id, pen, HeavyDataset.word(rnd, x, 6.0 + row * 7.0, w)); x += w + 2.5 }
            }
        }
    }

    /** What a sample note marks its words with: a highlighter through one word, a pencil under a line, a pen beside a block. */
    private fun mark(n: SampleNotes.Pick, b: BibleBinding): Pair<BrushStyle, List<Pair<Double, Double>>> {
        val x0 = n.box.minX; val x1 = n.box.maxX; val y0 = n.box.minY; val y1 = n.box.maxY
        return when (n.kind) {
            SampleNotes.Kind.WORD -> BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), ((y1 - y0) * 0.8).toFloat(), nib = Nib.RECTANGLE) to listOf(x0 to (y0 + y1) / 2, (x0 + x1) / 2 to (y0 + y1) / 2, x1 to (y0 + y1) / 2)
            SampleNotes.Kind.LINE -> BrushStyle(ToolType.PENCIL, if (b.night) 0xFFC9CCD2.toInt() else 0xFF5A5A60.toInt(), 0.5f) to HeavyDataset.line(Random(3), x0, x1, y1 - (y1 - y0) * 0.12)
            SampleNotes.Kind.BLOCK -> BrushStyle(ToolType.PEN, inkOn(b.paperArgb), 0.5f) to along(listOf(x0 - 1.4 to y0 + 0.6, x0 - 2.6 to y0 + 1.2, x0 - 2.8 to y1 - 1.2, x0 - 1.4 to y1 - 0.5))
        }
    }

    /** Points every half millimetre or so along [corners], as a pen leaves them. */
    private fun along(corners: List<Pair<Double, Double>>): List<Pair<Double, Double>> = corners.zipWithNext().flatMap { (a, b) ->
        val n = (Math.hypot(b.first - a.first, b.second - a.second) / 0.5).toInt().coerceAtLeast(1)
        (0 until n).map { a.first + (b.first - a.first) * it / n to a.second + (b.second - a.second) * it / n }
    } + corners.last()

    private fun inkOn(paper: Int) = if (BibleBinding.dark(paper)) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt()
}

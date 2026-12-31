package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import java.util.Random
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The heavy test dataset (PERF-11), Bible part: ten years of marks on about half the verses of a
 * bound Bible, and 3,000 notes whose margin sections hold handwriting (most about one screen
 * long, a few ten screens or more). The long canvas and the Keepsake part are separate functions below.
 *
 * Rows are written directly in a few large transactions, with no undo history, because the data
 * stands for years of past study. Deterministic for a given [Spec.seed].
 */
object HeavyDataset {
    data class Spec(
        val markedVerseShare: Double = 0.5,
        val notes: Int = 3000,
        /** Notes whose sections run to ten screens or more. */
        val longNotes: Int = 30,
        val seed: Long = 11,
        /** Section height of an ordinary note, about one screen of margin. */
        val screenMm: Double = 150.0,
    )

    data class Report(val marks: Int, val portions: Int, val notes: Int, val sectionStrokes: Int, val markedVerses: Int, val verses: Int)

    /** Adds the dataset to [bible] (bound, in [store]); returns what was written. */
    fun populate(store: Store, bible: Book, spec: Spec = Spec(), now: Long = System.currentTimeMillis(), newId: () -> Id = Id::new): Report {
        val rnd = Random(spec.seed)
        val styles = listOf(
            BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, pressureWidth = true),
            BrushStyle(ToolType.PEN, 0xFFC0392B.toInt(), 0.5f),
            BrushStyle(ToolType.HIGHLIGHTER, 0xFFF9E27A.toInt(), 3.6f),
            BrushStyle(ToolType.HIGHLIGHTER, 0xFFA6E3A1.toInt(), 3.6f),
            BrushStyle(ToolType.PENCIL, 0xFF4C4F69.toInt(), 0.5f),
            BrushStyle(ToolType.WAX, 0xFFF5A97F.toInt(), 1.6f),
        ).map { it to store.internStyle(it, newId()) }
        val ink = styles.first().second

        val scrolls = BibleShelf.scrolls(store, bible)
        // Every verse, by scroll, with the lines it sits on.
        class Verse(val scroll: Surface, val x0: Double, val x1: Double, val top: Double, val baseline: Double, val bottom: Double)
        val verses = ArrayList<Verse>()
        for (sc in scrolls) {
            val layout = BibleShelf.layout(store, sc.surface) ?: continue
            for (line in layout.lines) {
                var cur: Pair<Int, Int>? = null; var x0 = 0.0; var x1 = 0.0
                fun flush() { if (cur != null) verses += Verse(sc.surface, x0, x1, line.top, line.baseline, line.bottom) }
                for (ri in line.firstRun until line.firstRun + line.runCount) {
                    val r = layout.runs[ri]
                    if (r.verse <= 0 || r.charLength <= 0) continue
                    val key = r.chapter to r.verse
                    if (key != cur) { flush(); cur = key; x0 = r.x }
                    x1 = r.x + r.width
                }
                flush()
            }
        }
        // One mark per verse line chosen; "about half the verses" counts distinct verse lines.
        val chosen = verses.filter { rnd.nextDouble() < spec.markedVerseShare }
        val noteIds = ArrayList<Pair<Annotation, Surface>>()
        var portions = 0
        var sectionStrokes = 0
        val span = 10L * 365 * 24 * 3600 * 1000
        store.db.transaction {
            // Notes first: spread over the chosen marks, in reading order.
            val perNote = max(1, chosen.size / max(1, spec.notes))
            for (n in 0 until min(spec.notes, chosen.size)) {
                val v = chosen[n * perNote]
                val created = now - span + (span * n) / max(1, spec.notes)
                val section = Surface(newId(), bible.id, SurfaceKind.MARGIN_SECTION, parent = v.scroll.id, orderKey = "", size = null, createdAt = created, modifiedAt = created)
                val a = Annotation(newId(), bible.id, v.scroll.id, section.id, null, styles[rnd.nextInt(styles.size)].first.argb, created)
                store.insertAnnotation(a, section)
                noteIds += a to section
            }
            chosen.forEachIndexed { i, v ->
                val (style, styleId) = styles[rnd.nextInt(styles.size)]
                val note = noteIds.getOrNull(i / max(1, chosen.size / max(1, noteIds.size)))?.takeIf { rnd.nextDouble() < 0.6 }?.first?.id
                val m = Mark(newId(), newId(), styleId, annotation = note)
                store.insertMark(m)
                val y = if (style.tool == ToolType.HIGHLIGHTER || style.tool == ToolType.WAX) (v.top + v.baseline) / 2 else v.baseline + 0.6
                store.insertPortion(portion(newId(), m.id, v.scroll.id, line(rnd, v.x0, v.x1, y), style))
                portions++
            }
        }
        // Handwriting in the sections: rows of word-like squiggles, a screen deep, a few ten screens.
        store.db.transaction {
            noteIds.forEachIndexed { i, (a, section) ->
                val depth = if (i % max(1, noteIds.size / max(1, spec.longNotes)) == 0 && i / max(1, noteIds.size / max(1, spec.longNotes)) < spec.longNotes) spec.screenMm * 10 else spec.screenMm * (0.4 + rnd.nextDouble() * 0.6)
                var y = 8.0
                while (y < depth) {
                    var x = 4.0
                    while (x < 70.0) {
                        val w = 4.0 + rnd.nextDouble() * 10.0
                        val m = Mark(newId(), newId(), ink, annotation = a.id)
                        store.insertMark(m)
                        store.insertPortion(portion(newId(), m.id, section.id, word(rnd, x, y, w), styles.first().first))
                        sectionStrokes++; portions++
                        x += w + 2.5
                    }
                    y += 7.0
                }
            }
        }
        return Report(chosen.size, portions, noteIds.size, sectionStrokes, chosen.size, verses.size)
    }

    /**
     * The long-canvas part (PERF-06): handwriting filling [canvas] (a notebook's continuous
     * surface) [lengthMm] down and [widthMm] across, in rows like a long sermon or study entry,
     * with an underline and a highlight now and then. Returns the number of strokes written.
     */
    fun populateCanvas(store: Store, canvas: Surface, lengthMm: Double = 3000.0, widthMm: Double = 190.0, seed: Long = 23,
        /** What the pens write with, in turn (GATE-08). */
        finishes: List<Finish> = listOf(Finish.MATTE), newId: () -> Id = Id::new): Int {
        val rnd = Random(seed)
        val pen = BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, pressureWidth = true)
        val red = BrushStyle(ToolType.PEN, 0xFFC0392B.toInt(), 0.5f)
        val hi = BrushStyle(ToolType.HIGHLIGHTER, 0xFFF9E27A.toInt(), 3.6f)
        val pens = finishes.map { pen.copy(finish = it) }
        val ids = (pens + red + hi).associateWith { store.internStyle(it, newId()) }
        var strokes = 0
        store.db.transaction {
            var y = 12.0
            while (y < lengthMm) {
                var x = 10.0
                val action = newId()
                while (x < widthMm - 10.0) {
                    val w = 4.0 + rnd.nextDouble() * 10.0
                    val by = pens[strokes % pens.size]
                    val m = Mark(newId(), action, ids.getValue(by))
                    store.insertMark(m)
                    store.insertPortion(portion(newId(), m.id, canvas.id, word(rnd, x, y, w), by))
                    strokes++
                    x += w + 2.5
                }
                val r = rnd.nextDouble()
                if (r < 0.15) {
                    val style = if (r < 0.07) hi else red
                    val ly = if (style == hi) y - 1.6 else y + 0.8
                    val x0 = 10.0 + rnd.nextDouble() * 60.0
                    val m = Mark(newId(), newId(), ids.getValue(style))
                    store.insertMark(m)
                    store.insertPortion(portion(newId(), m.id, canvas.id, line(rnd, x0, x0 + 40.0 + rnd.nextDouble() * 60.0, ly), style))
                    strokes++
                }
                y += 8.0
            }
        }
        return strokes
    }

    /**
     * The Keepsake part (PERF-11): [uses] of [book]'s marks, spread evenly through it, become marks
     * of [keepsake], as if years of them had been made with it. Returns how many there were to take.
     */
    fun populateKeepsake(store: Store, book: Id, keepsake: Id, uses: Int = 2000): Int {
        val marks = store.db.query(
            """SELECT DISTINCT p.mark_id FROM ink_portion p JOIN surface s ON s.seq = p.surface_seq JOIN mark m ON m.id = p.mark_id
               WHERE s.book_id = ? AND s.kind <> ? AND m.keepsake_id IS NULL ORDER BY p.seq""", book.toBytes(), SurfaceKind.MARGIN_SECTION.code) { it.bytes(0) }
        val n = min(uses, marks.size)
        store.db.transaction { for (i in 0 until n) store.db.exec("UPDATE mark SET keepsake_id = ? WHERE id = ?", keepsake.toBytes(), marks[(i.toLong() * marks.size / n).toInt()]) }
        return n
    }

    /**
     * The same in a notebook: [pages] new pages after the last of [book], each with eight lines
     * of handwriting and four of them highlighted with [keepsake], far enough apart to be a
     * clipping each. Returns how many highlights there are.
     */
    fun populateKeepsakePages(store: Store, book: Id, keepsake: Id, size: MmSize, pages: Int = 500, seed: Long = 31, now: Long = 1L, newId: () -> Id = Id::new): Int {
        val rnd = Random(seed)
        val pen = BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, pressureWidth = true)
        val hi = BrushStyle(ToolType.HIGHLIGHTER, 0xFFF9E27A.toInt(), 3.6f)
        val ids = listOf(pen, hi).associateWith { store.internStyle(it, newId()) }
        val last = store.surfaces(book).filter { it.kind == SurfaceKind.PAGE }.maxOfOrNull { it.orderKey } ?: "a"
        val pitch = (size.height - 20.0) / 4
        store.db.transaction {
            for (n in 0 until pages) {
                val page = Surface(newId(), book, SurfaceKind.PAGE, orderKey = last + "k" + "%05d".format(n), size = size, createdAt = now, modifiedAt = now)
                store.insertSurface(page)
                fun add(style: BrushStyle, by: Id?, pts: List<Pair<Double, Double>>) {
                    val m = Mark(newId(), newId(), ids.getValue(style), keepsake = by)
                    store.insertMark(m); store.insertPortion(portion(newId(), m.id, page.id, pts, style))
                }
                for (k in 0 until 4) {
                    val y = 18.0 + k * pitch
                    // Left and right by turns, so neighbours never fall into one group.
                    val x = if (k % 2 == 0) 10.0 else size.width - 50.0
                    add(hi, keepsake, line(rnd, x, x + 34.0, y - 1.6))
                    for (row in 0..1) { var wx = x; while (wx < x + 34.0) { val w = 4.0 + rnd.nextDouble() * 6.0; add(pen, null, word(rnd, wx, y + row * 7.0, w)); wx += w + 2.5 } }
                }
            }
        }
        return pages * 4
    }

    /** A slightly wavering line from [x0] to [x1] at [y], sampled every half millimetre. */
    internal fun line(rnd: Random, x0: Double, x1: Double, y: Double): List<Pair<Double, Double>> {
        val n = max(2, ((x1 - x0) / 0.5).toInt())
        val wob = rnd.nextDouble() * 6.28
        return (0..n).map { k -> val x = x0 + (x1 - x0) * k / n; x to y + sin(wob + k * 0.15) * 0.25 }
    }

    /** A word-like squiggle [w] wide on the writing line at [y]. */
    internal fun word(rnd: Random, x: Double, y: Double, w: Double): List<Pair<Double, Double>> {
        val n = max(6, (w / 0.35).toInt())
        val f = 1.2 + rnd.nextDouble()
        return (0..n).map { k -> val t = k.toDouble() / n; x + w * t to y - 1.6 - sin(t * w * f) * 1.4 }
    }

    internal fun portion(id: Id, mark: Id, surface: Id, pts: List<Pair<Double, Double>>, style: BrushStyle): InkPortion {
        val ox = pts.first().first; val oy = pts.first().second
        val xs = FloatArray(pts.size) { (pts[it].first - ox).toFloat() }
        val ys = FloatArray(pts.size) { (pts[it].second - oy).toFloat() }
        val t = IntArray(pts.size) { it * 8 }
        val pad = style.sizeMm / 2.0 + 0.2
        val bounds = MmRect(pts.minOf { it.first } - pad, pts.minOf { it.second } - pad, pts.maxOf { it.first } + pad, pts.maxOf { it.second } + pad)
        return InkPortion(id, mark, surface, MmPoint(ox, oy), bounds, StrokeCodec.encode(StrokePoints(xs, ys, null, t)))
    }
}

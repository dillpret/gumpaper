package app.gumpaper.store.bench

// Spec: PERF-11, ENG-11, TAG-07

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.History
import app.gumpaper.core.notes.MarginLayout
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.Document
import app.gumpaper.store.HeavyDataset
import app.gumpaper.store.JdbcDb
import app.gumpaper.store.KeepsakeUses
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.Scheduler
import app.gumpaper.store.Schema
import app.gumpaper.store.Store
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.NoteOrder
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The repeatable JVM benchmark on the full PERF-11 Bible data (ENG-11): a Bible-shaped text
 * (66 books, 1,189 chapters, about 31,000 verses), half its verse lines marked and 3,000 notes
 * with handwritten sections, then the study screen's data paths timed on it.
 *
 * Desktop timings are not tablet timings (PERF-02), so budgets are about ten times what a
 * desktop measures (2026-12-19): they catch the kind
 * of mistake that turns a query into a table scan or a per-note loop into a per-portion one,
 * not small drifts. Results go to build/bench/heavy.md for the CI summary.
 *
 * Runs only from `./gradlew :store:bench` (about a minute); the ordinary test task skips it.
 */
class HeavyBench {
    private val enabled = System.getProperty("gumpaper.bench") == "true"

    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    private object Never : Scheduler { override fun schedule(delayMs: Long, task: () -> Unit) {} }

    /** One timed path: every run's milliseconds, with the budget for its 95th percentile. */
    private class Row(val name: String, val ms: List<Double>, val budgetMs: Double?, val note: String = "") {
        val median get() = ms.sorted()[ms.size / 2]
        val p95 get() = ms.sorted()[((ms.size - 1) * 0.95).toInt()]
        val ok get() = budgetMs == null || p95 <= budgetMs
    }

    private fun <T> time(block: () -> T): Pair<T, Double> {
        val t0 = System.nanoTime(); val r = block(); return r to (System.nanoTime() - t0) / 1e6
    }

    private fun times(n: Int, block: (Int) -> Unit): List<Double> = (0 until n).map { i -> time { block(i) }.second }

    @Test fun heavyBible() {
        if (!enabled) return
        val rows = ArrayList<Row>()
        val dir = Files.createTempDirectory("gp-bench").toFile()
        val path = File(dir, "heavy.db").path
        val writer = Store(JdbcDb(path).also { Schema.migrator.migrate(it) { error("fresh") } })

        val files = BibleShaped.files()
        val (bible, bindMs) = time {
            val source = BibleImport.import(writer, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 1)
            val bag = BibleShelf.firstBag(writer, Id::new, 1)
            BibleShelf.bind(writer, bag.id, source, BibleBinding(), HalfEm, 2, Id::new)
        }
        rows += Row("Bind a whole Bible (one-off)", listOf(bindMs), null, "${BibleShaped.VERSES} verses")
        val (report, popMs) = time { HeavyDataset.populate(writer, bible, now = 1_765_000_000_000) }
        rows += Row("Write the PERF-11 Bible data (one-off)", listOf(popMs), null,
            "${report.marks} marks, ${report.notes} notes, ${report.portions} portions")

        // A fresh connection, as the app's reader after a relaunch.
        val (reader, openMs) = time { Store(JdbcDb(path)) }
        val scrolls = BibleShelf.scrolls(reader, bible)
        rows += Row("Open the store and list scrolls", listOf(openMs + time { BibleShelf.scrolls(reader, bible) }.second), 500.0)
        val doc = Document(reader, SaveQueue(writer, Never), History(bible.id, 100))

        // The book with the most notes: the margin's worst case.
        val notesPer = scrolls.associateWith { reader.annotations(it.surface.id).size }
        val busiest = notesPer.maxBy { it.value }.key
        val layout = BibleShelf.layout(reader, busiest.surface)!!

        // Opening a book: its notes and their bounds (StudyScreen.refreshMargin's first half).
        rows += Row("Notes and note bounds of the busiest book", times(10) { doc.annotations(busiest.surface.id); doc.noteBounds(busiest.surface.id) }, 150.0,
            "${busiest.name}, ${notesPer[busiest]} notes")

        // The margin refresh as StudyScreen.refreshMargin does it: clippings planned, section ink
        // read (all of it on opening a book, then only changed sections), sections placed.
        val everywhere = MmRect(-1e6, -1e6, 1e6, 1e6)
        val cache = HashMap<Id, List<Document.Ink>>()
        fun refresh(changed: Id?) {
            val bounds = doc.noteBounds(busiest.surface.id)
            val inputs = doc.annotations(busiest.surface.id).map { n ->
                val boxes = bounds[n.id].orEmpty().map { Clipping.Box(it.minX, it.minY, it.maxX, it.maxY) }
                val f = Clipping.plan(layout, boxes)
                val ink = cache[n.id]?.takeIf { n.section != changed } ?: doc.inkIn(n.section, everywhere).also { cache[n.id] = it }
                MarginLayout.Input(n.id, NoteOrder.startKey(layout, boxes), n.createdAt, f.sumOf { it.height }, ink.maxOfOrNull { it.portion.bounds.maxY } ?: 0.0)
            }
            MarginLayout.place(inputs)
        }
        rows += Row("Margin refresh on opening the busiest book", times(5) { cache.clear(); refresh(null) }, 1_500.0, "reads every section's ink")
        val sections = reader.annotations(busiest.surface.id).map { it.section }
        rows += Row("Margin refresh after a stroke, busiest book", times(20) { i -> refresh(sections[i % sections.size]) }, 150.0, "re-reads only the changed section")

        // A screen of Bible text: what the tiles on screen ask for while scrolling.
        val rnd = Random(5)
        val screens = (0 until 300).map {
            val s = scrolls[rnd.nextInt(scrolls.size)]
            val h = BibleShelf.layout(reader, s.surface)!!.heightMm
            s.surface.id to (rnd.nextDouble() * (h - 120).coerceAtLeast(1.0))
        }
        var found = 0
        rows += Row("Ink on one screen of Bible (180 x 120 mm)", times(screens.size) { i ->
            val (sid, y) = screens[i]; found += doc.inkIn(sid, MmRect(0.0, y, 180.0, y + 120.0)).size
        }, 10.0, "${found / screens.size} portions a screen on average")
        rows += Row("Ink in one 64 mm tile", times(screens.size) { i ->
            val (sid, y) = screens[i]; doc.inkIn(sid, MmRect(32.0, y, 96.0, y + 64.0))
        }, 10.0)

        // A long (ten-screen) note section, one screen at a time.
        val longest = reader.annotations(busiest.surface.id).maxBy { n -> reader.inkIn(n.section, everywhere).size }
        rows += Row("One screen of the longest note section", times(100) { i ->
            val y = (i % 10) * 150.0; doc.inkIn(longest.section, MmRect(0.0, y, 80.0, y + 150.0))
        }, 10.0)

        // Book jump: the layout of the biggest book decoded from its frozen bytes.
        val biggest = scrolls.maxBy { BibleShelf.layout(reader, it.surface)!!.lines.size }
        rows += Row("Decode the biggest book's frozen layout", times(10) { BibleShelf.layout(reader, biggest.surface) }, 100.0, biggest.name)

        // Fifty Keepsakes, the largest with 2,000 uses (PERF-11): what opening a collection reads.
        val keepsakes = (0 until 50).map { Id.new() }
        val used = keepsakes.mapIndexed { i, k -> HeavyDataset.populateKeepsake(writer, bible.id, k, if (i == 0) 2_000 else 40) }
        var places = 0
        rows += Row("Read the biggest Keepsake's collection", times(10) { places = KeepsakeUses.results(reader, bible.bag, keepsakes[0]).size }, 1_500.0, "${used[0]} uses in $places places")
        rows += Row("Count what peeks out of 50 clipping pockets", times(5) { keepsakes.forEach { KeepsakeUses.count(reader, bible.bag, it, 3) } }, 1_500.0)

        writeReport(rows, report)
        val slow = rows.filter { !it.ok }
        assertTrue(slow.isEmpty(), "over budget: " + slow.joinToString { "${it.name} p95 ${"%.1f".format(it.p95)} ms > ${it.budgetMs} ms" })
    }

    private fun writeReport(rows: List<Row>, r: HeavyDataset.Report) {
        val out = File(System.getProperty("gumpaper.benchOut") ?: "build/bench").apply { mkdirs() }
        val md = buildString {
            appendLine("## Heavy dataset benchmark (JVM, PERF-11 Bible part)")
            appendLine()
            appendLine("Desktop timings, not tablet ones (PERF-02); budgets only catch large regressions.")
            appendLine("${r.verses} verse lines, ${r.marks} marked, ${r.notes} notes, ${r.sectionStrokes} section strokes, ${r.portions} portions.")
            appendLine()
            appendLine("| Path | Median ms | p95 ms | Budget (p95) | Notes |")
            appendLine("|---|---:|---:|---:|---|")
            for (row in rows) appendLine("| ${row.name} | ${"%.1f".format(row.median)} | ${"%.1f".format(row.p95)} | ${row.budgetMs?.let { "%.0f".format(it) + if (row.ok) "" else " **over**" } ?: "report only"} | ${row.note} |")
        }
        File(out, "heavy.md").writeText(md)
        println(md)
    }
}

/**
 * A Bible-shaped synthetic text: the real book and chapter counts, 10 to 40 verses a chapter
 * and verses of 8 to 40 made-up words, so lengths and layout match a real Bible without any
 * scripture in the repository (TEXT-01).
 */
object BibleShaped {
    private val books = """GEN 50 EXO 40 LEV 27 NUM 36 DEU 34 JOS 24 JDG 21 RUT 4 1SA 31 2SA 24 1KI 22 2KI 25 1CH 29 2CH 36
        EZR 10 NEH 13 EST 10 JOB 42 PSA 150 PRO 31 ECC 12 SNG 8 ISA 66 JER 52 LAM 5 EZK 48 DAN 12 HOS 14 JOL 3 AMO 9 OBA 1
        JON 4 MIC 7 NAM 3 HAB 3 ZEP 3 HAG 2 ZEC 14 MAL 4 MAT 28 MRK 16 LUK 24 JHN 21 ACT 28 ROM 16 1CO 16 2CO 13 GAL 6
        EPH 6 PHP 4 COL 4 1TH 5 2TH 3 1TI 6 2TI 4 TIT 3 PHM 1 HEB 13 JAS 5 1PE 5 2PE 3 1JN 5 2JN 1 3JN 1 JUD 1 REV 22"""
        .trim().split(Regex("\\s+")).chunked(2).map { it[0] to it[1].toInt() }

    private val words = "and the of to in that he shall for unto his they a is lord him not them with all was be which you said from were their my have by on people will land house when day before upon king out against god up hand son children".split(" ")

    var VERSES = 0; private set

    fun files(seed: Long = 3): Map<String, String> {
        val rnd = Random(seed)
        var verses = 0
        val out = HashMap<String, String>()
        for ((id, chapters) in books) {
            val chs = (1..chapters).joinToString(",") { c ->
                val n = 10 + rnd.nextInt(31)
                verses += n
                val items = (1..n).joinToString(",") { v ->
                    val t = (0 until 8 + rnd.nextInt(33)).joinToString(" ") { words[rnd.nextInt(words.size)] }
                    """{"k":"v","v":$v,"plain":"$t","runs":[{"t":"$t"}]}"""
                }
                """{"n":$c,"items":[$items]}"""
            }
            out["$id.json"] = """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$id","chapters":[$chs]}"""
        }
        out["manifest.json"] = """{"schema":"gumpaper-bible-manifest/1","id":"syn","name":"Synthetic","abbrev":"S","edition":"x","books":[${books.joinToString(",") { """{"id":"${it.first}","name":"${it.first}"}""" }}]}"""
        VERSES = verses
        return out
    }
}

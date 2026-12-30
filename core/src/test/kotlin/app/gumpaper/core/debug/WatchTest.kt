package app.gumpaper.core.debug

import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ENG-17: what debug mode notes, counts and writes. */
class WatchTest {
    @AfterTest fun off() { Watch.notes = null }

    @Test fun `off, nothing is kept and the work still gives its answer`() {
        assertEquals(7, Watch.time(What.DB_READ) { 7 })
        val n = Notes(8); Watch.notes = n
        assertEquals(8, Watch.time(What.DB_READ, 3, text = "SELECT 1") { 8 })
        runCatching { Watch.time(What.SAVE) { error("full") } }
        val got = ArrayList<String>(); n.take { got += "${it.what} ${it.a} ${it.text}" }
        assertEquals(listOf("DB_READ 3 SELECT 1", "SAVE 0 null"), got)
    }

    @Test fun `a full ring drops and counts, and never waits`() {
        val n = Notes(4)
        repeat(6) { n.add(What.MESH, it.toLong(), 1, 0, 0, null) }
        assertEquals(2, n.dropped)
        val got = ArrayList<Long>(); n.take { got += it.fromNs }
        assertEquals(listOf(0L, 1L, 2L, 3L), got)
        n.add(What.MESH, 9, 1, 0, 0, null); n.take { got += it.fromNs }
        assertEquals(9L, got.last())
    }

    @Test fun `many threads at once lose nothing and mix nothing up`() {
        val n = Notes(1 shl 10); val each = 50_000; val go = CountDownLatch(1); val seen = LongArray(4) { -1 }; var count = 0
        val writers = (0 until 4).map { t -> thread(name = "w$t") { go.await(); for (i in 0 until each) n.add(What.MESH, i.toLong(), i * 2L, t.toLong(), 0, null) } }
        go.countDown()
        fun take() = n.take { assertEquals("w${it.a}", it.thread); assertEquals(it.fromNs * 2, it.tookNs); val t = it.a.toInt(); assertTrue(it.fromNs > seen[t]); seen[t] = it.fromNs; count++ }
        while (writers.any { it.isAlive }) take()
        take()
        assertEquals(4L * each, count + n.dropped)
        assertTrue(count > 0)
    }

    @Test fun `the middle and the slowest are read to about a tenth`() {
        val t = Tally(); for (i in 1..1000) t.add(i / 10.0)
        assertEquals(1000, t.count); assertEquals(100.0, t.maxMs); assertEquals(50_050.0, t.totalMs, 0.01)
        assertEquals(50.0, t.within(0.5), 6.0); assertEquals(95.0, t.within(0.95), 10.0)
    }

    private fun note(what: What, ms: Double, thread: String = "main", text: String? = null, a: Long = 0) =
        Notes.Note().also { it.what = what; it.tookNs = (ms * 1e6).toLong(); it.thread = thread; it.text = text; it.a = a }

    @Test fun `the log says what was slow, what the owner did, the sums, and where the time went`() {
        val out = StringBuilder(); val book = LogBook(out) { "T" }
        book.note(note(What.DB_READ, 0.5)); book.note(note(What.DB_READ, 40.0, text = "SELECT *\n  FROM mark", a = 9)); book.note(note(What.DB_READ, 1.0, "gumpaper-tile"))
        book.note(note(What.TOUCH, 300.0, text = "pen", a = 12))
        book.frame(Frame(0, 10.0, 16.6, 0.0, 0.0, 0.0, 0.0, 5.0, 0.0, 0.0, 0.0, 0.0))
        book.frame(Frame(0, 90.0, 16.6, 1.0, 0.0, 0.0, 0.0, 80.0, 0.0, 0.0, 0.0, 0.0))
        fun at(vararg s: String) = s.map { StackTraceElement(it.substringBeforeLast('.'), it.substringAfterLast('.'), "F.kt", 5) }.toTypedArray()
        val look = at("android.graphics.Canvas.drawRect", "app.gumpaper.app.bible.StudyView.flagBox", "app.gumpaper.app.bible.StudyView.onDraw", "android.view.View.draw")
        book.stuck(Stuck(0, 60_000_000, listOf(look, look, at("java.lang.Object.wait"))))
        book.sums(0) { "all well" }; val before = out.length; book.sums(0) { "again" }
        assertEquals(before, out.length, "no sums when nothing happened")
        book.summary(0)
        val log = out.toString()
        assertTrue("SLOW      40.0 ms  database read, rows 9  SELECT * FROM mark" in log, log)
        assertEquals(1, Regex("T  SLOW").findAll(log.substringBefore("SUMMARY")).count())
        assertTrue("touch: pen, 300 ms, reports 12" in log, log)
        assertTrue("draw 80.0" in log); assertFalse("draw 5.0" in log)
        assertTrue("2 x Canvas.drawRect:5 < StudyView.flagBox:5 < StudyView.onDraw:5" in log, log)
        assertTrue("SUMS   all well" in log)
        assertTrue(Regex("frames +2 x .*late 1").containsMatchIn(log), log)
        assertTrue(Regex("database read \\[UI thread] +2 x").containsMatchIn(log), log)
        assertTrue(Regex(" 2  StudyView.flagBox").containsMatchIn(log.substringAfter("Where the UI thread was")), log)
    }

    @Test fun `a flood of slow ones is cut short, and the sums still have them all`() {
        val out = StringBuilder(); val book = LogBook(out) { "T" }
        repeat(1000) { book.note(note(What.DB_READ, 20.0)) }
        book.sums(0) { "" }
        val log = out.toString()
        assertTrue(log.lines().size < 200); assertTrue("850 more slow ones" in log, log); assertTrue(Regex("1000 x").containsMatchIn(log))
    }

    @Test fun `the pen's reports are written as they came`() {
        val n = Notes(8); Watch.notes = n
        PenTrace.note(PenTrace.Did.LANDS, 1234.56f, 0.25f, 0.5f, 90_000_123); PenTrace.note(PenTrace.Did.MOVES, -3f, 789.01f, 1f, 90_000_127)
        val out = StringBuilder(); val book = LogBook(out) { "T" }
        n.take(book::note)
        assertEquals("PEN 90000123 lands 1234.56 0.25 0.500\nPEN 90000127 moves -3.00 789.01 1.000\n", out.toString())
    }
}

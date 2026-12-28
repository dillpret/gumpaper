package app.gumpaper.store

// Spec: SAVE-01, SAVE-06, AC-21, TEXT-04, CREATE-05, BIBLE-09, BIBLE-10, SAFE-12, IMPORT-05

import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.Picture
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Everything that writes to the bag, stopped at each of its writes in turn: it is done whole or not at all, and doing it again works. */
class FailureTest {
    private val root = Files.createTempDirectory("gp-failure").toFile()
    @AfterTest fun end() { root.deleteRecursively() }

    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    /** A database that fails at its [failAt]-th write from now, and at every one after it, as a full disk does. */
    private class FullDb(private val db: Db) : Db by db {
        var failAt = Int.MAX_VALUE; var writes = 0
        override fun exec(sql: String, vararg args: Any?) {
            if (++writes >= failAt) throw IllegalStateException("database or disk is full (code 13 SQLITE_FULL)")
            db.exec(sql, *args)
        }
        // Interface delegation would send this past the counter.
        override fun snapshotTo(path: String) = exec("VACUUM INTO ?", path)
        fun fail(at: Int) { writes = 0; failAt = at }
    }

    private fun rows(s: Store): Map<String, List<String>> = s.db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") { it.string(0) }.associateWith { t ->
        val names = s.db.query("SELECT name FROM pragma_table_info('$t')") { "quote(\"${it.string(0)}\")" }
        s.db.query("SELECT ${names.joinToString()} FROM \"$t\"") { r -> names.indices.joinToString("|") { r.string(it) } }.sorted()
    }

    private fun pkg(): BiblePackage {
        fun book(id: String, name: String) = """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[{"n":1,"items":[{"k":"v","v":1,"plain":"a","runs":[{"t":"a"}]}]},{"n":2,"items":[{"k":"v","v":1,"plain":"b","runs":[{"t":"b"}]}]}]}"""
        val files = mapOf("manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"},{"id":"EXO","name":"Exodus"}]}""",
            "GEN.json" to book("GEN", "Genesis"), "EXO.json" to book("EXO", "Exodus"))
        return BiblePackage.read { files[it]?.toByteArray() }
    }

    private fun source(s: Store) = BibleImport.import(s, pkg(), Id.new(), 1)
    private fun bag(s: Store) = BibleShelf.firstBag(s, Id::new, 1).id
    private fun bible(s: Store) = BibleShelf.bind(s, bag(s), source(s), BibleBinding(), HalfEm, 2, Id::new)
    private fun notebook(s: Store) = NotebookShelf.newDraft(s, bag(s), NotebookBinding(), 3, Id::new).also { NotebookShelf.bind(s, it.id, 3, Id::new) }

    private var made = 0

    /**
     * Stops [act] at its first write, its second and so on, each time in a new bag that [before]
     * filled. After each stop the bag must be as it was; then [act] is done again, for [done] to check.
     */
    private fun <T> stoppedAnywhere(what: String, before: (Store) -> T, act: (Store, T) -> Unit, done: (Store, T) -> Unit) {
        var at = 1
        while (true) {
            val file = File(root, "${made++}.db")
            val full = FullDb(JdbcDb(file.path)); val s = Store(full)
            Schema.migrator.migrate(full) { error("new") }
            val given = before(s); val was = rows(s)
            full.fail(at)
            val stopped = try { act(s, given); false } catch (e: IllegalStateException) { assertTrue(SaveQueue.isDiskFull(e), "$e"); true }
            full.fail(Int.MAX_VALUE)
            if (stopped) {
                assertEquals(was, rows(s), "$what, stopped at write $at")
                act(s, given)
            }
            done(s, given)
            // Opened again, as after the app was ended there.
            s.db.close(); Store(JdbcDb(file.path)).let { again -> done(again, given); again.db.close() }
            if (!stopped) break
            at++
        }
        assertTrue(at > 1, "$what never wrote anything")
    }

    @Test fun aBibleTextComesInWholeOrNotAtAll() = stoppedAnywhere("importing", {}, { s, _ -> source(s) }) { s, _ ->
        val id = s.db.query("SELECT id FROM text_source") { Id.fromBytes(it.bytes(0)) }.single()
        assertEquals(listOf("GEN", "EXO"), BibleImport.books(s, id).map { it.first })
        assertEquals(listOf(1, 2), BibleImport.chapterNumbers(s, id, "EXO"))
    }

    /** With the default Bible and the first pens, as the workshop binds: a bound Bible can't be bound again to get them. */
    @Test fun aBibleIsBoundWholeOrNotAtAll() = stoppedAnywhere("binding a Bible",
        { s -> BibleShelf.newDraft(s, bag(s), source(s), BibleBinding(), 2, Id::new) },
        { s, d -> BibleShelf.bindDraft(s, d.id, HalfEm, 3, Id::new) { b -> BibleShelf.setDefaultBible(s, b.bag, b.id); StarterBag.seedIfEmpty(s, b.bag, Id::new, 3) } }) { s, d ->
        assertEquals(listOf(d.id), BibleShelf.bibles(s, d.bag).map { it.id }); assertTrue(BibleShelf.drafts(s, d.bag).isEmpty())
        assertEquals(2, BibleShelf.scrolls(s, d).size); assertTrue(s.stationery(d.bag).isNotEmpty())
    }

    @Test fun aNotebookIsMadeAndBoundWholeOrNotAtAll() {
        stoppedAnywhere("a new notebook", ::bag, { s, b -> NotebookShelf.newDraft(s, b, NotebookBinding(), 2, Id::new) }) { s, b -> assertEquals(1, NotebookShelf.drafts(s, b).size) }
        stoppedAnywhere("binding a notebook", { s -> NotebookShelf.newDraft(s, bag(s), NotebookBinding(), 2, Id::new) }, { s, d -> NotebookShelf.bind(s, d.id, 3, Id::new) }) { s, d ->
            assertEquals(1, NotebookShelf.notebooks(s, d.bag).size); assertEquals(1, s.surfaces(d.id).size)
        }
    }

    @Test fun booksGoToTheWastebasketAndComeBackWholeOrNotAtAll() {
        fun two(s: Store): Pair<Book, Book> { val a = bible(s); return a to bible(s) }
        stoppedAnywhere("deleting a Bible", ::two, { s, (a, b) -> BibleShelf.trash(s, a, b.id, 5) }) { s, (a, b) ->
            assertEquals(listOf(a.id), BibleShelf.trashed(s, a.bag).map { it.id }); assertEquals(b.id, BibleShelf.defaultBible(s, a.bag)!!.id)
        }
        stoppedAnywhere("putting a Bible back", { s -> two(s).also { (a, b) -> BibleShelf.trash(s, a, b.id, 5) } }, { s, (a, _) -> BibleShelf.restore(s, a.id) }) { s, (a, _) -> assertEquals(2, BibleShelf.bibles(s, a.bag).size) }
        stoppedAnywhere("throwing a Bible away", { s -> two(s).also { (a, b) -> BibleShelf.trash(s, a, b.id, 5) } },
            { s, (a, _) -> BibleShelf.dispose(s, BibleShelf.trashed(s, a.bag).single { it.id == a.id }) }) { s, (a, b) -> assertEquals(listOf(b.id), s.books(a.bag).map { it.id }) }
        stoppedAnywhere("throwing a notebook away", { s -> notebook(s).also { NotebookShelf.trash(s, it.id, 5) } },
            { s, n -> NotebookShelf.dispose(s, NotebookShelf.trashed(s, n.bag).single()) }) { s, n -> assertNull(s.books(n.bag).firstOrNull { it.id == n.id }) }
    }

    /** SQLite's own refusal, not a made-up one: work waits, a photo is refused, and all of it is saved once there is room. */
    @Test fun aReallyFullDiskLosesNothing() {
        val db = JdbcDb(File(root, "full.db").path); val s = Store(db); Schema.migrator.migrate(db) { error("new") }
        val b = bag(s)
        db.exec("CREATE TABLE filler(b BLOB)")
        db.exec("PRAGMA max_page_count = ${db.query("PRAGMA page_count") { it.long(0) }.single() + 20}")
        val e = assertFailsWith<Exception> { while (true) db.exec("INSERT INTO filler VALUES (zeroblob(3000))") }
        assertTrue(SaveQueue.isDiskFull(e) && SaveQueue.isStorageTrouble(e), "$e")

        val tasks = ArrayList<() -> Unit>(); val q = SaveQueue(s, { _, t -> tasks += t })
        val big = "x".repeat(20_000)
        repeat(5) { i -> q.submit(PendingWrite("words") { it.setMeta("words.$i", big) }) }
        q.submit(PendingWrite("a photo") { it.insertPicture(Picture(b, "a".repeat(64), "image/png", 1, 1, 1, 1)) })
        repeat(SaveQueue.PATIENCE * 3) { assertTrue(tasks.isNotEmpty(), "try $it: ${q.status}, ${q.unsaved} left"); tasks.removeAt(0)() }
        assertEquals(6, q.unsaved, "nothing is given up, however often it fails"); assertTrue(q.refuseImports); assertNull(s.meta("words.0"))
        assertFailsWith<Exception> { s.setMeta("at once", big) }.let { assertTrue(SaveQueue.isDiskFull(it), "$it") }

        db.exec("PRAGMA max_page_count = 1000000")
        tasks.removeAt(0)()
        assertEquals(SaveStatus.Saved, q.status); assertEquals(0, q.unsaved); assertEquals(big, s.meta("words.4")); assertEquals(1, s.pictures(b).size)
        assertEquals("ok", db.query("PRAGMA integrity_check") { it.string(0) }.single())
    }

    /** The files as they lie at the very moment the app is ended, halfway through saving. */
    @Test fun beingEndedInTheMiddleOfSavingLosesOnlyThatMoment() {
        val f = File(root, "live.db"); val db = JdbcDb(f.path); db.query("PRAGMA journal_mode = WAL") { it.string(0) }
        Schema.migrator.migrate(db) { error("new") }
        val s = Store(db); val b = bag(s); val copy = File(root, "ended.db")
        val q = SaveQueue(s, { _, _ -> })
        repeat(50) { i -> q.submit(PendingWrite("before") { it.setMeta("before.$i", "$i") }) }; q.flush()
        repeat(50) { i -> q.submit(PendingWrite("during") { st ->
            st.setMeta("during.$i", "y".repeat(5_000))
            if (i == 30) for (end in listOf("", "-wal")) File(f.path + end).copyTo(File(copy.path + end))
        }) }
        q.flush(); assertEquals(SaveStatus.Saved, q.status)
        val after = Store(JdbcDb(copy.path))
        assertEquals("ok", after.db.query("PRAGMA integrity_check") { it.string(0) }.single())
        assertEquals("49", after.meta("before.49")); assertEquals(b, after.bags().single().id)
        assertTrue((0 until 50).all { after.meta("during.$it") == null }, "half a batch was kept"); assertNotNull(s.meta("during.49"))
        after.db.close(); db.close()
    }
}

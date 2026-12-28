package app.gumpaper.app

// Spec: SAVE-01, SAVE-05, SAVE-06, AC-21, CREATE-05, IMPORT-01, IMPORT-05, EXPORT-01, PERF-13, BACKUP-05, NAV-02, TEXT-06

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.data.AndroidDb
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.export.Sheet
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.app.pictures.PictureStore
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.SaveStatus
import app.gumpaper.store.Schema
import app.gumpaper.store.Settings
import app.gumpaper.store.StarterBag
import app.gumpaper.store.Store
import app.gumpaper.store.backup.Problem
import app.gumpaper.text.layout.NotebookBinding
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the running app does when something under it fails: it says so, keeps what it has, and goes on. */
@RunWith(AndroidJUnit4::class)
class FailureScreenTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val tablet = inst.targetContext.applicationContext
    private val graph by lazy { AppGraph.get(tablet) }
    private val dir = File(tablet.cacheDir, "failures").apply { deleteRecursively(); mkdirs() }
    private val made = ArrayList<Id>()

    @After fun end() {
        room()
        graph.onSaveThread { s ->
            graph.saves.flush()
            s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'")
            made.forEach(s::disposeBook)
        }
        dir.deleteRecursively()
    }

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 40_000
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; inst.waitForIdleSync(); Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun words(v: View?): List<String> = when {
        v == null || v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
        else -> emptyList()
    }

    /**
     * From now on every change to the bag is refused as on a full tablet, until [room]. (A disk that
     * is really full still lets some small changes through, which these tests could not count on.)
     */
    private fun full() = graph.onSaveThread { s ->
        graph.saves.flush()
        for (t in s.db.query("SELECT name FROM main.sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite%' AND name NOT LIKE 'android%'") { it.string(0) })
            for (what in CHANGES) s.db.exec("CREATE TEMP TRIGGER \"full_${t}_$what\" BEFORE $what ON main.\"$t\" BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END")
    }
    // In a transaction: a temporary trigger is seen only by the connection that has it, the one that writes.
    private fun room() = graph.onSaveThread { s -> s.db.transaction {
        s.db.query("SELECT name FROM temp.sqlite_master WHERE type = 'trigger'") { it.string(0) }.forEach { s.db.exec("DROP TRIGGER temp.\"$it\"") }
    } }

    private fun bible(): Book = BibleSetup.firstBible(graph) ?: graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }

    private fun notebook(): Book = bible().bag.let { bag ->
        graph.onSaveThread { st -> NotebookShelf.newDraft(st, bag, NotebookBinding(), System.currentTimeMillis(), Id::new).also { NotebookShelf.bind(st, it.id, System.currentTimeMillis(), Id::new); made += it.id } }
    }

    private fun inStudy(f: (ActivityScenario<MainActivity>) -> Unit) {
        bible()
        ActivityScenario.launch(MainActivity::class.java).use { s -> waitFor("the study screen") { on(s) { it.study != null } }; f(s) }
    }

    private fun inNotebook(book: Book = notebook(), f: (ActivityScenario<MainActivity>, NotebookMode) -> Unit) = inStudy { s ->
        on(s) { it.study!!.openNotebook(book) }
        settled(s); f(s, on(s) { it.study!!.notebook!! })
    }

    private fun settled(s: ActivityScenario<MainActivity>) = waitFor("the page") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }

    /** A stroke at height [at] of the screen; without [lift] the pen is still down. */
    private fun pen(s: ActivityScenario<MainActivity>, at: Float, lift: Boolean = true) = on(s) { a ->
        val v = a.study!!.ipv; val t0 = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        for (i in 0..if (lift) 21 else 20) {
            val c = MotionEvent.PointerCoords().apply { x = v.width * (0.4f + minOf(i, 20) * 0.01f); y = v.height * at; pressure = 0.6f; size = 0.01f }
            val e = MotionEvent.obtain(t0, t0 + i * 6L, when (i) { 0 -> MotionEvent.ACTION_DOWN; 21 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            v.dispatchTouchEvent(e); e.recycle()
        }
    }

    private fun marks(book: Book) = graph.onSaveThread { s -> graph.saves.flush(); s.surfaces(book.id).sumOf { p -> s.db.query(INK_ON, p.id.toBytes()) { it.long(0) }.single() } }

    /** Draws everything on the screen anew: what can't be drawn ends the test here, or the app in its next frame. */
    private fun drawn(s: ActivityScenario<MainActivity>) {
        fun again(v: View) { v.invalidate(); if (v is ViewGroup) for (i in 0 until v.childCount) again(v.getChildAt(i)) }
        on(s) { a ->
            again(a.study!!)
            // Where the app keeps pictures on the graphics chip, only the real frame can show them.
            try { a.study!!.draw(android.graphics.Canvas(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888))) }
            catch (e: IllegalArgumentException) { if ("hardware bitmaps" !in e.message.orEmpty()) throw e }
        }
        inst.waitForIdleSync(); Thread.sleep(200)
    }

    private fun samplePackage(f: File) = ZipOutputStream(f.outputStream()).use { z -> SamplePackage.files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }

    private fun picture(argb: Int): Bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) }

    // ---- A full tablet ----

    /** Android's own SQLite, really full: its answer is understood, though by then it has already dropped the transaction. */
    @Test fun aFullDatabaseIsKnownForWhatItIsAndLosesNothing() {
        AndroidDb(File(dir, "full.db")).use { db ->
            Schema.migrator.migrate(db) { error("new") }
            val s = Store(db); var later: (() -> Unit)? = null
            db.exec("CREATE TABLE filler(b BLOB)")
            // In a transaction, as the limit holds only for the connection it is set on: the one that writes.
            fun limit(pages: Long) = db.transaction { db.query("PRAGMA max_page_count = $pages") { it.long(0) }.single() }
            limit(db.transaction { db.query("PRAGMA page_count") { it.long(0) }.single() } + 20)
            val e = runCatching { repeat(1_000) { db.transaction { db.exec("INSERT INTO filler VALUES (zeroblob(3000))") } } }.exceptionOrNull()!!
            assertTrue("$e", e is SQLiteFullException && SaveQueue.isDiskFull(e))
            val q = SaveQueue(s, { _, t -> later = t })
            repeat(5) { i -> q.submit(PendingWrite("words") { it.setMeta("words.$i", "x".repeat(20_000)) }) }
            repeat(SaveQueue.PATIENCE * 3) { later!!() }
            assertEquals("given up: ${q.status}", 5, q.unsaved); assertTrue("${q.status}", q.refuseImports)
            limit(1_000_000)
            later!!(); assertEquals(SaveStatus.Saved, q.status); assertEquals(20_000, s.meta("words.4")!!.length)
        }
    }

    @Test fun writingGoesOnAndIsSavedOnceThereIsRoom() {
        val book = notebook()
        inNotebook(book) { s, _ ->
            full()
            pen(s, 0.4f); pen(s, 0.5f)
            waitFor("the notice") { on(s) { words(it.saveWarning) }.any { "Storage is full" in it } }
            on(s) { it.study!!.undo() }; pen(s, 0.6f)
            assertEquals(0L, marks(book)); assertTrue(graph.saves.unsaved > 0)
            room()
            waitFor("all of it saved") { graph.saves.status == SaveStatus.Saved && marks(book) == 2L }
            waitFor("no notice") { on(s) { words(it.saveWarning) }.isEmpty() }
        }
    }

    /** Every button that saves at once: it is not done, it is said, and it works later. */
    @Test fun buttonsSayWhyAndChangeNothing() {
        val first = bible(); val second = graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }.also { made += it.id }
        val book = notebook(); val away = notebook()
        val unused = graph.pictures.keepBitmap(first.bag, picture(Color.BLUE), 1)
        graph.onSaveThread { NotebookShelf.trash(it, away.id, 5); it.insertPicture(unused) }
        fun state() = graph.reader.books(first.bag).map { listOf(it.id, it.trashedAt, graph.reader.binding(it.id)) } to BibleShelf.defaultBible(graph.reader, first.bag)?.id
        inStudy { s ->
            on(s) { it.study!!.bag.openWorkshop() }
            full(); val was = state()
            fun refused(what: String, act: (StudyScreen) -> Unit) {
                on(s) { it.saveWarning.say(""); act(it.study!!) }
                waitFor("$what is refused in words") { on(s) { words(it.saveWarning) }.any { "Storage is full" in it } }
                assertEquals(what, was, state())
            }
            val other = if (graph.reader.bags().isNotEmpty() && BibleShelf.defaultBible(graph.reader, first.bag)!!.id == first.id) second else first
            refused("another default Bible") { it.desk.setDefault(other.id) }
            refused("a cover's colour") { it.desk.restyleCover(first.id, Color.RED, null) }
            refused("a notebook's colour") { it.desk.restyleNotebookCover(book.id, Color.RED) }
            refused("deleting a Bible") { d -> d.desk.trash(if (d.bible.id == second.id) first else second, null) }
            refused("deleting a notebook") { it.desk.trashNotebook(book) }
            refused("putting a notebook back") { it.desk.restore(away.id) }
            refused("throwing a notebook away") { d -> d.desk.dispose(graph.reader.books(first.bag).single { it.id == away.id }) }
            refused("freeing pictures") { assertNull(it.pictures.bagStorage.free()) }
            assertTrue("the file is still there", graph.pictures.file(first.bag, unused.hash).exists())
            refused("a new notebook") { (it.context as MainActivity).run { showNotebookBinding(first); assertNull(notebookBinding) } }
            refused("a new Bible") { it.onNewBible?.invoke() }
            assertNotNull(on(s) { it.study }); assertNull(on(s) { it.binding })
            room()
            on(s) { it.study!!.desk.trashNotebook(book) }
            waitFor("it works again") { graph.reader.books(first.bag).single { it.id == book.id }.trashedAt != null }
        }
        graph.onSaveThread { s -> s.setMeta(Settings.LAST_BIBLE, first.id.toString()); BibleShelf.setDefaultBible(s, first.bag, first.id) }
    }

    @Test fun aNotebookThatCannotBeBoundKeepsItsChoices() = inStudy { s ->
        on(s) { it.showNotebookBinding(it.study!!.bible) }
        full()
        on(s) { it.notebookBinding!!.change { b -> b.copy(ruling = "grid") }; it.notebookBinding!!.bind() }
        waitFor("the refusal") { on(s) { words(it.saveWarning) }.any { "Storage is full" in it } }
        assertNotNull("still in the workshop", on(s) { it.notebookBinding })
        room()
        on(s) { it.notebookBinding!!.bind() }
        waitFor("the notebook") { on(s) { it.study?.notebook != null } }
        val book = on(s) { it.study!!.notebook!!.book }.also { made += it.id }
        assertEquals("grid", NotebookShelf.binding(graph.reader, book.id)!!.ruling)
    }

    /** The first pens and the default Bible are bound with it: trying again must not find it half bound. */
    @Test fun aBibleThatCannotBeBoundIsBoundLater() = inStudy { s ->
        val was = on(s) { it.study!!.bible }
        on(s) { it.study!!.onNewBible!!() }
        val workshop = on(s) { it.binding!! }
        full()
        on(s) { workshop.change { b -> b.copy(coverArgb = Color.RED) }; workshop.bind() }
        waitFor("the refusal") { on(s) { workshop.problem } != null }
        assertTrue(workshop.problem!!, "Storage is full" in workshop.problem!!)
        assertEquals("still in the workshop", workshop, on(s) { it.binding })
        room()
        on(s) { workshop.bind() }
        waitFor("the new Bible") { on(s) { a -> a.study?.let { it.bible.id != was.id } == true } }
        val new = on(s) { it.study!!.bible }.also { made += it.id }
        assertEquals(Color.RED, BibleShelf.binding(graph.reader, new.id)!!.coverArgb)
        graph.onSaveThread { it.setMeta(Settings.LAST_BIBLE, was.id.toString()) }
    }

    /** A new tool, and a new look for it, can be made and written with; both are saved with the writing. */
    @Test fun aToolMadeOnAFullTabletIsKept() = inStudy { s ->
        full()
        val before = graph.onSaveThread { it.db.query("SELECT COUNT(*) FROM brush_style") { r -> r.long(0) }.single() }
        val (id, look) = on(s) { a ->
            val w = a.study!!.bag.openWorkshop(); val tools = a.study!!.table.bagTools
            val id = w.makeTool(ToolType.PEN)!!
            val pen = graph.reader.style(tools.contents.item(id)!!.stationery.style!!)!!
            repeat(2) { tools.setStyle(id, pen.copy(argb = 0xFF123456.toInt(), sizeMm = 0.77f)) }
            id to tools.contents.item(id)!!.stationery.style!!
        }
        assertEquals("it can be drawn with", 0.77f, graph.reader.style(look)!!.sizeMm)
        assertEquals(before, graph.onSaveThread { it.db.query("SELECT COUNT(*) FROM brush_style") { r -> r.long(0) }.single() })
        room()
        waitFor("all of it saved") { graph.saves.status == SaveStatus.Saved }
        assertEquals(look, graph.onSaveThread { st -> st.stationery(bible().bag).single { it.id == id }.style })
        assertEquals("only one new look", before + 1, graph.onSaveThread { it.db.query("SELECT COUNT(*) FROM brush_style") { r -> r.long(0) }.single() })
        on(s) { it.study!!.table.bagTools.run { trash(id); dispose(id) } }
    }

    @Test fun gumPaperOpensOnAFullTablet() {
        val bag = bible().bag; graph.onSaveThread { StarterBag.seedIfEmpty(it, bag, Id::new, 1) }; full()
        inStudy { s -> waitFor("the bag") { on(s) { it.study!!.table.bagTools.contents.items.isNotEmpty() } } }
    }

    @Test fun whatStopsItOpeningIsSaid() = inStudy { s ->
        on(s) { it.showNotOpening(SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")) }
        assertTrue(on(s) { words(it.window.decorView) }.let { MainActivity.FULL in it && "Try again" in it })
        on(s) { it.showNotOpening(IllegalStateException("anything else")) }
        assertTrue(MainActivity.NOT_OPEN in on(s) { words(it.window.decorView) })
    }

    @Test fun aBibleTextFileOnAFullTabletIsRefusedForTheRightReason() = inStudy { s ->
        val zip = File(dir, "text.zip").also(::samplePackage)
        full()
        on(s) { it.importBible(Uri.fromFile(zip)) }
        waitFor("why") { on(s) { it.setupNotice?.text?.toString().orEmpty() }.startsWith("Storage is full") }
        // Half of the file, and none of it.
        room()
        zip.writeBytes(zip.readBytes().let { it.copyOf(it.size / 2) })
        on(s) { it.importBible(Uri.fromFile(zip)) }
        waitFor("another reason") { on(s) { it.setupNotice?.text?.toString().orEmpty() }.let { it.isNotEmpty() && "Storage" !in it && "Reading" !in it } }
        zip.delete(); on(s) { it.importBible(Uri.fromFile(zip)) }
        waitFor("a file that is gone") { "could not be read" in on(s) { it.setupNotice?.text?.toString().orEmpty() } }
    }

    // ---- Exports ----

    /** Android's PDF and picture writers keep quiet about a full disk; half a file must not be shared as if it were whole. */
    @Test fun halfAnExportIsNeverShared() {
        class Full(val after: Int) : OutputStream() {
            var n = 0
            override fun write(b: Int) { if (++n > after) throw IOException("write failed: ENOSPC (No space left on device)") }
            override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > after) throw IOException("write failed: ENOSPC (No space left on device)") }
        }
        val bmp = picture(Color.RED)
        for (after in listOf(0, 50)) {
            val e = runCatching { Exporter.whole(Full(after)) { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }.exceptionOrNull()
            assertTrue("$e", e != null && SaveQueue.isDiskFull(e))
        }
        val whole = ByteArrayOutputStream(); Exporter.whole(whole) { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }; assertTrue(whole.size() > 100)

        val good = Sheet(50.0, 50.0, "page 1") { c, _, _ -> c.drawColor(Color.WHITE) }; val bad = Sheet(50.0, 50.0, "page 2") { _, _, _ -> error("cannot be drawn") }
        for (f in ExportPlan.Format.entries) {
            val was = Exporter.dir(tablet).list()!!.toSet()
            val e = runCatching { Exporter.write(tablet, graph.meshes, listOf(good, bad), f, listOf("broken"), "all pages") }.exceptionOrNull()
            assertEquals("cannot be drawn", e?.message); assertEquals("$f", was, Exporter.dir(tablet).list()!!.toSet())
        }
    }

    // ---- Pictures ----

    @Test fun aPictureFileThatIsDamagedOrGoneLeavesAGapNotACrash() {
        val bag = bible().bag
        for ((what, spoil) in listOf<Pair<String, (File) -> Unit>>("gone" to { it.delete() }, "empty" to { it.writeBytes(ByteArray(0)) },
            "half of it" to { f -> f.writeBytes(f.readBytes().let { it.copyOf(it.size / 2) }) }, "something else" to { it.writeText("a shopping list") })) {
            val p = graph.pictures.keepBitmap(bag, picture(0xFF000000.toInt() or what.hashCode()), 1)
            graph.onSaveThread { it.insertPicture(p) }
            spoil(graph.pictures.file(bag, p.hash))
            inNotebook { s, n ->
                on(s) { a -> a.study!!.pictures.run { holdNew(SurfaceKind.PHOTO, ObjectLook(picture = p.hash), MmSize(60.0, 40.0)); assertTrue(what, placeNew()) } }
                settled(s)
                graph.pictures.copy(bag, p.hash, 1); graph.pictures.part(bag, p.hash, android.graphics.Rect(0, 0, 100, 100)); graph.pictures.outline(bag, p.hash)
                drawn(s)
                for (f in ExportPlan.Format.entries) assertTrue(what, Exporter.write(tablet, graph.meshes, NotebookSheets.pages(n, 1..1), f, listOf("damaged"), "page 1").single().length() > 100)
                pen(s, 0.7f); waitFor("writing goes on") { on(s) { n.history.canUndo } }
            }
        }
    }

    @Test fun whatIsNoPictureIsRefusedAndNothingIsKept() {
        val bag = bible().bag; val shelf = graph.pictures.file(bag, "x").parentFile!!.apply { mkdirs() }; val was = shelf.list()!!.toSet()
        for (b in listOf(ByteArray(0), "a shopping list".toByteArray(), ByteArray(5_000) { (it * 7).toByte() }, byteArrayOf(-1, -40, -1, -32, 0, 16)))
            assertTrue("${b.size} bytes", runCatching { graph.pictures.import(bag, b, 1) }.exceptionOrNull() is PictureStore.ImportFailed)
        assertTrue(runCatching { graph.pictures.import(bag, Uri.fromFile(File(dir, "gone.png")), 1) }.exceptionOrNull() is PictureStore.ImportFailed)
        assertTrue(runCatching { graph.pictures.import(bag, Uri.parse("content://nobody.at.all/1"), 1) }.exceptionOrNull() is PictureStore.ImportFailed)
        assertEquals(was, shelf.list()!!.toSet())
    }

    // ---- Memory ----

    @Test fun memoryIsGivenBackAndThePageIsDrawnAgain() = inNotebook { s, _ ->
        pen(s, 0.4f); settled(s)
        assertTrue(graph.budget.usedBytes > 0)
        @Suppress("DEPRECATION")
        on(s) { (tablet as Application).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE); assertEquals(0L, graph.budget.usedBytes); assertEquals(0L, graph.standIns.usedBytes) }
        waitFor("the page again") { on(s) { a -> a.study!!.notebook!!.view.invalidate(); graph.budget.usedBytes > 0 && a.study!!.notebook!!.view.tiles.busy == 0 } }
        pen(s, 0.5f); waitFor("writing goes on") { graph.saves.status == SaveStatus.Saved }
    }

    // ---- Ended in the middle ----

    /** The files as they lie with the pen still down, opened as after the app was ended. */
    @Test fun beingEndedInTheMiddleOfAStrokeKeepsEveryOtherOne() {
        val book = notebook()
        inNotebook(book) { s, _ ->
            pen(s, 0.4f); pen(s, 0.5f)
            waitFor("both saved") { graph.saves.status == SaveStatus.Saved && marks(book) == 2L }
            pen(s, 0.6f, lift = false)
            for (end in listOf("", "-wal")) graph.dbFile.resolveSibling(graph.dbFile.name + end).takeIf { it.exists() }?.copyTo(File(dir, "ended.db$end"))
            AndroidDb(File(dir, "ended.db")).use { db ->
                assertEquals("ok", db.query("PRAGMA integrity_check") { it.string(0) }.single())
                val st = Store(db); assertEquals(2L, st.surfaces(book.id).sumOf { p -> db.query(INK_ON, p.id.toBytes()) { it.long(0) }.single() })
            }
        }
        // The screen went away with the pen down. Opened again, the finished strokes are there and more can be written.
        val then = marks(book); assertTrue("$then", then in 2L..3L)
        inNotebook(book) { s, _ -> pen(s, 0.7f); waitFor("the next stroke") { marks(book) == then + 1 } }
    }

    /** Android makes the screen anew, for example for dark mode, while a Bible is brought in or bound. */
    @Test fun aScreenMadeAnewDuringLongWorkLosesNoneOfIt() = inStudy { s ->
        val was = on(s) { it.study!!.bible }; val known = graph.reader.books(was.bag).map { it.id }.toSet()
        val zip = File(dir, "text.zip").also(::samplePackage)
        fun again(work: (MainActivity) -> Unit) {
            val old = on(s) { a -> work(a); a.recreate(); a }
            waitFor("the new screen") { on(s) { it !== old && it.study != null } }
        }
        fun new() = graph.reader.books(was.bag).filter { it.id !in known }
        again { it.importBible(Uri.fromFile(zip)) }
        waitFor("the Bible text") { new().isNotEmpty() }
        val draft = new().single().also { made += it.id }
        graph.onSaveThread { it.disposeBook(draft.id) }
        on(s) { it.study!!.onNewBible!!() }
        again { it.binding!!.bind() }
        waitFor("the bound Bible") { BibleShelf.bibles(graph.reader, was.bag).any { it.id !in known } }
        made += new().map { it.id }
        assertNull(on(s) { words(it.saveWarning).firstOrNull() })
        graph.onSaveThread { it.setMeta(Settings.LAST_BIBLE, was.id.toString()) }
    }

    /** The new screen reads what is saved, so what the old one had only just done must be saved by then. */
    @Test fun aScreenMadeAnewShowsWhatWasJustDone() = inStudy { s ->
        for (closed in listOf(false, true)) {
            val old = on(s) { a ->
                graph.saveHandler.post { CountDownLatch(1).await(1, TimeUnit.SECONDS) } // a slow disk
                a.study!!.marginPanel.setSplit(0.4, collapsed = closed); a.recreate(); a
            }
            waitFor("the new screen") { on(s) { it !== old && it.study != null } }
            assertEquals(closed, on(s) { it.study!!.marginPanel.collapsed })
        }
    }

    /** Remembered places, sizes and choices that make no sense are no reason not to open. */
    @Test fun nonsenseInTheSettingsDoesNotStopIt() {
        val book = notebook(); inNotebook(book) { s, _ -> on(s) { it.study!!.remember() } }
        val keys = "key LIKE 'study.%' AND key NOT LIKE 'study.notebook.%' OR key LIKE 'notebook.place.%' OR key LIKE 'bag.open%' OR key LIKE 'paste.%'"
        val was = graph.onSaveThread { s -> graph.saves.flush(); s.db.query("SELECT key, value FROM meta WHERE $keys") { it.string(0) to it.string(1) } }
        assertTrue(was.size > 2)
        try {
            for (odd in listOf("", "x", "NaN,NaN,NaN,NaN", ",,,;;;", "-1e308,1e308,1e38,-1e308", "GEN", "GEN,NaN,NaN,NaN", "GEN,1e308,1e38,1e308", "Infinity,Infinity,Infinity,Infinity")) {
                graph.onSaveThread { it.db.exec("UPDATE meta SET value = ? WHERE $keys", odd) }
                try { inNotebook(book) { s, _ -> on(s) { it.study!!.closeNotebook() }; drawn(s) } }
                catch (e: Throwable) { throw AssertionError("with \"$odd\"", e) }
            }
        } finally { graph.onSaveThread { s -> graph.saves.flush(); was.forEach { (k, v) -> s.setMeta(k, v) } } }
    }

    // ---- The backup's place ----

    @Test fun aBackupPlaceThatIsNotAllowedAnyMoreIsSaid() {
        bible(); val b = graph.backups; val prefs = tablet.getSharedPreferences("backup", Context.MODE_PRIVATE)
        val nowhere = Uri.parse("content://nobody.at.all/document/1")
        fun rest() = waitFor("the backup thread") { b.doing == app.gumpaper.app.backup.Backups.Doing.NOTHING }
        try {
            assertFalse("Android does not let it be kept", b.keepDaily(nowhere)); assertEquals(Problem.GONE, b.problem); assertNull(b.daily)
            // It was allowed once, and is not any more.
            prefs.edit().putString("file", "$nowhere").putString("name", "a file").commit()
            assertTrue(b.backUpDaily(byHand = true)); rest()
            assertEquals(Problem.GONE, b.problem); assertTrue(b.needsOwner); assertNull(b.lastGood)
            assertTrue(b.save(nowhere)); rest(); assertNull(b.lastGood)
            var said: Problem? = null
            assertTrue(b.read(nowhere) { m, p -> assertNull(m); said = p }); rest(); inst.waitForIdleSync()
            waitFor("what is wrong") { said == Problem.PLACE }
        } finally { b.endDaily(); prefs.edit().clear().commit() }
    }

    private companion object { 
        val CHANGES = listOf("INSERT", "UPDATE", "DELETE")
        const val INK_ON = "SELECT COUNT(*) FROM ink_portion WHERE surface_seq = (SELECT seq FROM surface WHERE id = ?)"
    }
}

package app.gumpaper.app

// Spec: TAG-07, TAG-17, AC-54

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Store
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A Keepsake's clippings show the title or the lines of handwriting it stands for, not only itself (WU-41, TAG-17). */
@RunWith(AndroidJUnit4::class)
class KeepsakeWritingTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(30) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(600)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** Puts ink and things straight on saved pages. */
    private class Desk(val st: Store, val book: Id, val pen: Id) {
        fun surface(kind: SurfaceKind, on: Id, w: Double, h: Double) = Surface(Id.new(), book, kind, parent = on, orderKey = "", size = MmSize(w, h), createdAt = 5, modifiedAt = 5)

        /** A stroke through [pts] on [on]: where it lies. */
        fun ink(on: Id, pts: List<FloatArray>, style: Id = pen, keepsake: Id? = null): MmRect {
            val x = pts.minOf { it[0] }; val y = pts.minOf { it[1] }
            val m = Mark(Id.new(), Id.new(), style, keepsake = keepsake); st.insertMark(m)
            val box = MmRect(x.toDouble(), y.toDouble(), pts.maxOf { it[0] }.toDouble(), pts.maxOf { it[1] }.toDouble())
            val data = StrokePoints(FloatArray(pts.size) { pts[it][0] - x }, FloatArray(pts.size) { pts[it][1] - y }, null, null)
            st.insertPortion(InkPortion(Id.new(), m.id, on, MmPoint(box.minX, box.minY), box, StrokeCodec.encode(data)))
            return box
        }
        fun write(on: Id, text: String, x: Double, y: Double, size: Float = 2.4f): MmRect =
            Handwriting.strokes(text, x.toFloat(), y.toFloat(), size).map { ink(on, it) }.reduce(MmRect::union)
        fun sticker(on: Id, look: ObjectLook, x: Double, y: Double, keepsake: Id, w: Double = 14.0, h: Double = 14.0) =
            st.insertObject(PlacedObject(surface(SurfaceKind.STICKER, on, w, h), look, x, y, keepsake = keepsake))
    }

    @Test fun aClippingShowsWhatWasTagged() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val bible = BibleSetup.firstBible(graph)!!; val now = System.currentTimeMillis()
        val book = graph.onSaveThread { st -> NotebookShelf.newDraft(st, bible.bag, NotebookBinding(), now, Id::new).also { NotebookShelf.bind(st, it.id, now, Id::new) } }
        val made = ArrayList<Id>()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
                fun keep(t: ToolType) = on(s) { a -> a.study!!.bag.openWorkshop().let { w ->
                    val first = w.workshop.contents.items.first { it.stationery.tool == t && it.stationery.keepsake == null && (graph.reader.look(it.stationery.style!!) as? Sheet)?.size.let { z -> z == null || z.width in z.height * 0.9..z.height * 1.1 } }
                    w.makeKeepsake(w.workshop.duplicate(first.stationery.id)!!)!!.also { made += it; a.study!!.bag.closeWorkshop() } to first.stationery.style!! } }
                val (sticker, look) = keep(ToolType.STICKER); val (pen, penStyle) = keep(ToolType.PEN)
                val picture = (graph.reader.look(look) as Sheet).look
                lateinit var title: MmRect; lateinit var two: MmRect; lateinit var third: MmRect; lateinit var onScrap: MmRect
                graph.onSaveThread { st ->
                    graph.saves.flush()
                    val page = st.surfaces(book.id).first { it.kind == SurfaceKind.PAGE }.id
                    Desk(st, book.id, penStyle).run {
                        val h = Heading(surface(SurfaceKind.HEADING, page, 118.0, 14.0), 1, 14.0, 14.0); st.insertHeading(h)
                        title = write(h.id, "He makes me lie down", 4.0, 11.0, 4.6f).offset(14.0, 14.0)
                        sticker(page, picture, 122.0, 18.0, sticker)
                        write(page, "in green pastures", 40.0, 72.0)
                        two = write(page, "he leads me beside", 40.0, 92.0).union(write(page, "still waters", 40.0, 101.0))
                        sticker(page, picture, 22.0, 88.0, sticker)
                        write(page, "he restores my soul", 40.0, 110.0)
                        // Lower down a line underlined by the Keepsake pen, and a sticky note with one of its own.
                        third = write(page, "even in the valley i have no fear at all", 16.0, 150.0)
                        write(page, "for you are with me", 16.0, 160.0)
                        ink(page, (0..20).map { floatArrayOf(66f + it, 151.6f) }, penStyle, pen)
                        val scrap = PlacedObject(surface(SurfaceKind.STICKY_NOTE, page, 62.0, 30.0), ObjectLook(), 70.0, 176.0); st.insertObject(scrap)
                        onScrap = write(scrap.id, "your rod and your staff", 5.0, 12.0, 2f).offset(70.0, 176.0)
                        ink(scrap.id, (0..10).map { floatArrayOf(6f + it, 13.4f) }, penStyle, pen)
                    }
                }
                fun shown(k: Id, name: String): List<MmRect> {
                    on(s) { a -> a.study!!.collections.openCollection(k) }
                    waitFor("the clippings") { on(s) { it.study!!.collections.collection!!.let { c -> c.loaded && c.grid.results.isNotEmpty() && c.grid.settled } } }
                    shot(name)
                    return on(s) { a -> a.study!!.collections.collection!!.grid.let { g -> g.results.map { g.shownOf(it) } }.also { a.study!!.collections.closeCollection() } }
                }
                fun whole(what: String, picture: MmRect, words: MmRect) = assertTrue("$what: $words in $picture", picture.union(words) == picture)
                shown(sticker, "120-keepsake-lines").let { assertEquals(2, it.size); whole("the title", it[0], title); whole("both lines", it[1], two) }
                shown(pen, "121-keepsake-underline").let { l -> assertEquals(1, l.size); whole("the third line", l[0], third); whole("the note", l[0], onScrap) }
                on(s) { a -> a.study!!.bag.openWorkshop().workshop.let { w -> made.forEach { w.trashContainer(it) } }; a.study!!.bag.closeWorkshop() }
            }
        } finally {
            graph.onSaveThread { st -> graph.saves.flush(); st.setMeta("study.notebook.${bible.id}", ""); st.disposeBook(book.id) }
        }
    }
}

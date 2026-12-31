package app.gumpaper.app

// Spec: IMPORT-01, IMPORT-02, IMPORT-03, OBJECT-05, OBJECT-09, OBJECT-16, SAFE-08, SAFE-16, SAFE-18, AC-43, AC-44, NAV-11, OBJECT-06, OBJECT-22, SCRAP-01, SCRAP-02, TOOL-02, BAG-16

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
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
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.Inside
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.PictureSizes
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Photos in a notebook end to end (WU-26): brought in from a file, held over the page and moved,
 * pinched and twisted before it is laid down, lifted again by a hold, written on, taken off and
 * undone, and drawn with every shape, edge and frame.
 */
@RunWith(AndroidJUnit4::class)
class PhotoTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        return r!!
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private var t0 = 0L
    private fun ev(action: Int, x: Float, y: Float, t: Long, stylus: Boolean = false): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f }
        return MotionEvent.obtain(t0, t, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    /** A finger pressed at ([x], [y]), held [holdMs], moved by ([dx], [dy]) in steps, then lifted. */
    private fun press(s: ActivityScenario<MainActivity>, x: Float, y: Float, holdMs: Long, dx: Float = 0f, dy: Float = 0f) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0)) }
        Thread.sleep(holdMs)
        if (dx != 0f || dy != 0f) for (i in 1..12) {
            on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, x + dx * i / 12, y + dy * i / 12, SystemClock.uptimeMillis())) }
            Thread.sleep(16)
        }
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x + dx, y + dy, SystemClock.uptimeMillis())) }
    }

    private fun stroke(s: ActivityScenario<MainActivity>, pts: List<FloatArray>) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a ->
            val v = a.study!!.ipv
            pts.forEachIndexed { i, p ->
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                v.dispatchTouchEvent(ev(action, p[0], p[1], t0 + i * 8L, stylus = true))
            }
        }
    }

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null) return null
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }

    /** Two fingers down around ([x], [y]), spread by [spread] and turned by [turnDeg], then lifted. */
    private fun pinch(s: ActivityScenario<MainActivity>, x: Float, y: Float, spread: Float, turnDeg: Float) {
        val t = SystemClock.uptimeMillis()
        val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(action: Int, k: Float, n: Int = 2) {
            val a = Math.toRadians((turnDeg * k).toDouble()); val r = 90f * (1f + (spread - 1f) * k)
            val co = Array(2) { i -> val d = if (i == 0) -r else r
                MotionEvent.PointerCoords().apply { this.x = x + d * Math.cos(a).toFloat(); this.y = y + d * Math.sin(a).toFloat(); pressure = 0.5f; size = 0.01f } }
            on(s) { m -> m.study!!.ipv.dispatchTouchEvent(MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, n, props.copyOf(n), co.copyOf(n), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)) }
            Thread.sleep(16)
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 0f, 1); send(MotionEvent.ACTION_POINTER_DOWN or second, 0f)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, i / 12f)
        send(MotionEvent.ACTION_POINTER_UP or second, 1f); send(MotionEvent.ACTION_UP, 1f, 1)
    }

    private fun clickDesc(s: ActivityScenario<MainActivity>, root: (MainActivity) -> View?, desc: String) = on(s) { a ->
        val v = find(root(a)) { (it.contentDescription ?: (it as? TextView)?.text)?.toString() == desc } ?: throw AssertionError("no '$desc'")
        v.performClick()
    }

    /** A made-up landscape: sky, sun, two hills and a path. Nothing in it is a real photo. */
    private fun landscape(w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.7f, 0xFF7FB4DA.toInt(), 0xFFF7D9B0.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
        p.color = 0xFFFFF1C4.toInt(); c.drawCircle(w * 0.7f, h * 0.32f, h * 0.09f, p)
        p.color = 0xFF6E8F7B.toInt(); c.drawOval(-w * 0.3f, h * 0.48f, w * 0.75f, h * 1.6f, p)
        p.color = 0xFF3F6650.toInt(); c.drawOval(w * 0.25f, h * 0.6f, w * 1.4f, h * 1.8f, p)
        p.color = 0xFFD8C49A.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.03f
        c.drawArc(w * 0.2f, h * 0.62f, w * 0.7f, h * 1.3f, 200f, 90f, false, p)
        // Grass and leaves: fine detail like a real photo's, so file sizes mean something.
        val rnd = Random(4); p.strokeWidth = h * 0.0015f
        repeat(9000) {
            val x = rnd.nextFloat() * w; val y = h * (0.62f + rnd.nextFloat() * 0.38f)
            p.color = Color.rgb(50 + rnd.nextInt(70), 90 + rnd.nextInt(80), 60 + rnd.nextInt(60)); c.drawLine(x, y, x + h * 0.006f * (rnd.nextFloat() - 0.5f), y - h * 0.018f, p)
        }
        return b
    }

    @Test fun bringInHoldPlaceMoveWriteAndTakeOff() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bible = BibleSetup.firstBible(graph)!!
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        // Larger than the stored maximum, so bringing it in scales it down (IMPORT-02).
        val file = File(inst.targetContext.cacheDir, "landscape-test.jpg")
        landscape(4800, 3200).let { b -> FileOutputStream(file).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }; b.recycle() }
        // A leaf cut out of nothing: its see-through parts must stay see-through.
        val leaf = File(inst.targetContext.cacheDir, "leaf-test.png")
        Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888).let { b ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB5562E.toInt() }
            Canvas(b).drawOval(100f, 60f, 500f, 840f, p); FileOutputStream(leaf).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle()
        }
        val notPicture = File(inst.targetContext.cacheDir, "not-a-picture.png").apply { writeText("hello") }

        // Tidied up even when a step fails, or the tests after this one open in its notebook.
        try {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            fun pending(): PlacedObject? { var o: PlacedObject? = null; s.onActivity { a -> o = a.study!!.notebook!!.view.pending }; return o }
            fun objects(): List<PlacedObject> = on(s) { a -> a.study!!.notebook!!.view.lying.values.flatten().filterIsInstance<PlacedObject>() }
            fun screen(o: PlacedObject): FloatArray = on(s) { a -> val v = a.study!!.notebook!!.view; val c = o.centre
                val (x, y) = v.pageScreen(v.indexOf(o.parent), c.x, c.y); floatArrayOf(x, y) }
            fun settled() = waitFor("page drawn") { on(s) { a -> a.study!!.notebook!!.view.tiles.busy == 0 } }

            // IMPORT-01: something that is no picture says so, and lays nothing down.
            on(s) { a -> a.study!!.pictures.takePicture(Uri.fromFile(notPicture)) }
            waitFor("told it is no picture") { on(s) { a -> a.study!!.pictures.placeBarText?.contains("could not be read") == true } }
            on(s) { a -> a.study!!.back() }
            assertTrue("the card is gone", on(s) { a -> a.study!!.pictures.placeBarText == null })

            // NAV-11: Back puts away what is being placed; nothing is created.
            on(s) { a -> a.study!!.pictures.takePicture(Uri.fromFile(file)) }
            waitFor("photo held") { pending() != null }
            on(s) { a -> a.study!!.back() }
            assertTrue(pending() == null && on(s) { a -> a.study!!.notebook != null } && objects().isEmpty())

            // OBJECT-09: held over the page, it moves, pinches and twists before it is laid down.
            on(s) { a -> a.study!!.pictures.takePicture(Uri.fromFile(file)) }
            waitFor("photo held again") { pending() != null }
            shot("60-photo-held")
            val h0 = pending()!!; val p0 = screen(h0)
            press(s, p0[0], p0[1], 30, dx = 40f, dy = -90f)
            assertTrue("dragged with no long press", pending()!!.centre.y < h0.centre.y - 3)
            val p1 = screen(pending()!!)
            pinch(s, p1[0], p1[1], spread = 1.3f, turnDeg = 12f)
            val held = pending()!!
            assertEquals("pinched", h0.scale * 1.3f, held.scale, 0.12f)
            assertEquals("twisted", 12f, held.rotDeg, 2.5f)
            shot("61-photo-turned")

            clickDesc(s, { it.study }, "Place it")
            waitFor("photo laid") { objects().size == 1 && pending() == null }
            settled(); shot("62-photo-laid")
            val laid = objects().single()
            assertEquals("no jump when laid", held.centre.x, laid.centre.x, 0.01)
            assertEquals(held.rotDeg, laid.rotDeg, 0.01f)
            // IMPORT-02, IMPORT-03: stored once, under the maximum, though it was brought in twice.
            waitFor("saved") { graph.reader.objectById(laid.id) != null }
            val pic = graph.reader.picture(bible.bag, laid.look.picture!!)!!
            assertTrue("scaled down", pic.widthPx.toLong() * pic.heightPx <= PictureSizes.MAX_PIXELS)
            assertEquals("stored once", 1, File(inst.targetContext.filesDir, "pictures/${bible.bag}").list()!!.count { !it.endsWith(".tmp") && it == laid.look.picture })

            // The page shows it: a pixel in the middle of the sky is sky, not paper.
            fun pixel(x: Float, y: Float): Int { val b = inst.uiAutomation.takeScreenshot(); val c = b.getPixel(x.toInt(), y.toInt()); b.recycle(); return c }
            val c0 = screen(laid)
            val seen = pixel(c0[0], c0[1])
            assertTrue("photo pixels at its middle, was ${Integer.toHexString(seen)}", Color.red(seen) < 235 || Color.blue(seen) < 200)

            // OBJECT-05: the pen writes on it, and the ink belongs to it.
            stroke(s, (0..30).map { i -> floatArrayOf(c0[0] - 120f + i * 8f, c0[1] + 12f * kotlin.math.sin(i / 3f)) })
            fun ink() = on(s) { a -> a.study!!.notebook!!.doc.inkIn(laid.id, MmRect(-1e5, -1e5, 1e5, 1e5)).size }
            waitFor("ink on the photo") { ink() > 0 }
            settled(); shot("63-photo-written")

            // Held, it lifts with its ink; dropped, it lies where it was let go.
            press(s, c0[0], c0[1], 750, dx = -60f, dy = 160f)
            waitFor("moved") { objects().single().centre.y > laid.centre.y + 5 }
            settled(); shot("64-photo-moved")

            // UX-15, SAFE-08: held and let go, its menu opens; taking it off is only an undo away.
            val c1 = screen(objects().single())
            press(s, c1[0], c1[1], 750)
            waitFor("photo menu") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            shot("65-photo-menu")
            clickDesc(s, { it.study!!.things.clipMenuView }, "Take it off")
            waitFor("taken off") { objects().isEmpty() }
            on(s) { a -> a.study!!.undo() }
            waitFor("back again") { objects().size == 1 }
            assertTrue("with its ink", ink() > 0)

            // SAFE-08, SAFE-16: taken off, it also waits in the wastebasket as it looked, and goes back to its place with its ink.
            fun putBack(where: String, name: String): View {
                val w = on(s) { a -> a.study!!.bag.openWorkshop().openWastebasket() }
                assertEquals(listOf("Photo $where"), on(s) { _ -> w.things.filter { it.id == laid.id }.map { "${it.title} ${it.where}" } })
                waitFor("its picture") { on(s) { _ -> w.settled } }
                shot(name)
                return on(s) { _ -> find(find(w) { (it as? TextView)?.text?.toString() == "Photo $where" }!!.parent as View) { (it as? TextView)?.text?.toString() == "Put back" }!! }
            }
            val before = objects().single()
            fun takeOff() = on(s) { a -> a.study!!.notebook!!.doc.perform(Edit(Id.new(), book.id, listOf(Op.SetObject(before, before.copy(trashedAt = System.currentTimeMillis()))))) }
            takeOff()
            putBack("from page 1 of a notebook", "65e-photo-in-wastebasket").let { b -> on(s) { _ -> assertTrue(b.isEnabled); b.performClick() } }
            on(s) { a -> a.study!!.bag.closeWorkshop() }
            assertEquals("where it lay", before.centre, objects().single().centre)
            assertTrue("with its ink", ink() > 0)
            // With its page gone there is no place to go back to: greyed out until the page is back.
            takeOff()
            on(s) { a -> a.study!!.notebook!!.let { n -> NotebookShelf.delete(n.doc, book.id, n.stored, before.parent) } }
            putBack("from a deleted notebook page", "65f-photo-without-a-page").let { b -> on(s) { _ -> assertTrue("greyed out", !b.isEnabled) } }
            on(s) { a -> a.study!!.bag.closeWorkshop(); a.study!!.undo(); a.study!!.undo() }
            waitFor("page and photo back") { objects().singleOrNull()?.parent == before.parent }
            assertTrue("with its ink", ink() > 0)

            // SAFE-18, AC-44: the page deleted with the photo on it waits whole, and goes back with everything.
            on(s) { a -> a.study!!.notebook!!.let { n -> NotebookShelf.delete(n.doc, book.id, n.stored, before.parent) } }
            waitFor("page gone") { objects().isEmpty() }
            val w = on(s) { a -> a.study!!.bag.openWorkshop().openWastebasket() }
            assertEquals(listOf("Page 1 of a notebook"), on(s) { _ -> w.things.filter { it.at > 0 && it.id == before.parent }.map { "${it.title} ${it.where}" } })
            assertTrue("the photo goes with it", on(s) { _ -> w.things.none { it.id == laid.id } })
            waitFor("its picture") { on(s) { _ -> w.settled } }
            shot("65g-page-in-wastebasket")
            on(s) { a -> a.study!!.desk.putBack(w.things.first { it.id == before.parent }); a.study!!.bag.closeWorkshop() }
            waitFor("page back with the photo") { objects().singleOrNull()?.parent == before.parent }
            assertTrue("with its ink", ink() > 0)

            // OBJECT-19, OBJECT-20: a frame and a crop from the menu's card, one undo step for all of it.
            val c2 = screen(objects().single())
            press(s, c2[0], c2[1], 750)
            waitFor("menu again") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            clickDesc(s, { it.study!!.things.clipMenuView }, "Shape and frame")
            waitFor("shape and frame card") { on(s) { a -> a.study!!.things.lookCard != null } }
            clickDesc(s, { it.study!!.things.lookCard }, "Polaroid")
            shot("65b-photo-shape-card")
            // OBJECT-18, OBJECT-31: the notebook edge and crinkled paper are choices on the card like any other.
            val asItWas = on(s) { a -> a.study!!.things.lookCard!!.look }
            clickDesc(s, { it.study!!.things.lookCard }, "Notebook"); clickDesc(s, { it.study!!.things.lookCard }, "Crinkled")
            on(s) { a -> a.study!!.things.lookCard!!.look.let { assertEquals(CutEdge.NOTEBOOK, it.edge); assertTrue(it.crinkled) } }
            shot("65b2-photo-notebook-crinkled")
            on(s) { a -> a.study!!.things.lookCard!!.change { asItWas } }
            clickDesc(s, { it.study!!.things.lookCard }, "Crop")
            on(s) { a -> a.study!!.things.lookCard!!.change { it.copy(crop = MmRect(10.0, 5.0, 80.0, 60.0)) } }
            shot("65c-photo-crop")
            assertEquals("nothing changes on the page yet", null, objects().single().look.crop)
            clickDesc(s, { it.study!!.things.lookCard }, "Done")
            waitFor("framed") { objects().single().look.let { it.frame == FrameStyle.POLAROID && it.crop != null } }
            assertTrue("its ink stays", ink() > 0)
            settled(); shot("65d-photo-polaroid")
            on(s) { a -> a.study!!.undo() }
            waitFor("one undo takes both off") { objects().single().look.let { it.frame == FrameStyle.NONE && it.crop == null } }

            // OBJECT-16 to OBJECT-20: shapes, edges and frames on the page, and a cut-out picture.
            on(s) { a -> a.study!!.pictures.takePicture(Uri.fromFile(leaf)) }
            waitFor("leaf held") { pending() != null }
            clickDesc(s, { it.study }, "Place it")
            waitFor("leaf laid") { objects().size == 2 }
            on(s) { a ->
                val n = a.study!!.notebook!!; val now = System.currentTimeMillis()
                val first = objects0(n).first { it.id == laid.id }; val cut = objects0(n).first { it.id != laid.id }
                val ops = ArrayList<Op>()
                ops += Op.SetObject(cut, cut.placedAt(xMm = 104.0, yMm = 120.0, rotDeg = 0f, scale = 0.6f) as PlacedObject)
                ops += Op.SetObject(first, first.copy(trashedAt = now))
                val looks = listOf(
                    Triple(CutShape.RECT, CutEdge.TORN, FrameStyle.NONE), Triple(CutShape.OVAL, CutEdge.SCALLOPED, FrameStyle.NONE),
                    Triple(CutShape.RECT, CutEdge.STRAIGHT, FrameStyle.POLAROID), Triple(CutShape.ROUNDED, CutEdge.STRAIGHT, FrameStyle.MAT),
                    Triple(CutShape.RECT, CutEdge.DECKLED, FrameStyle.PRINT), Triple(CutShape.RECT, CutEdge.PINKED, FrameStyle.NONE),
                )
                looks.forEachIndexed { i, (shape, edge, frame) ->
                    val o = laid.withSurface(laid.surface.copy(id = Id.new(now + i), orderKey = Placed.stackKeyOf(now + i))).placedAt(rotDeg = 0f, scale = 0.42f) as PlacedObject
                    val l = o.looking(o.look.copy(shape = shape, edge = edge, frame = frame, frameMm = if (frame == FrameStyle.NONE) 0.0 else 4.0))
                    ops += Op.AddObject(l.placedAt(xMm = 12.0 + (i % 2) * 58, yMm = 14.0 + (i / 2) * 42) as PlacedObject)
                }
                n.doc.perform(Edit(Id.new(now), book.id, ops))
            }
            waitFor("all laid") { objects().size == 7 }
            settled(); shot("66-photo-looks")

            // EXPORT-03, WU-26 6: the PDF shows them as the page does, and the small one is much smaller.
            val quality = ExportPlan.Quality.entries
            val pdfs = on(s) { a -> NotebookSheets.pages(a.study!!.notebook!!, 1..1) }.let { sheets ->
                val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots")
                quality.map { q ->
                    val pdf = Exporter.write(inst.targetContext, graph.meshes, sheets, ExportPlan.Format.PDF, listOf("photos", q.name), "page 1", quality = q, photos = 7).single()
                    val r = ExportChecks.comparePdf(pdf, sheets, graph.meshes, dir, "67-photos-${q.name.lowercase()}")
                    assertTrue("the ${q.name} PDF looks like the page: ${r.meanDiff}", r.meanDiff.single() < 8.0)
                    pdf
                }
            }
            assertTrue("sharing is smaller: ${pdfs.map { it.length() }}", pdfs[quality.indexOf(ExportPlan.Quality.SHARE)].length() * 2 < pdfs[0].length())
            on(s) { a -> a.study!!.sharing.openNotebookExport() }
            shot("68-share-card-photos")
            on(s) { a -> assertNotNull(find(a.study!!) { (it as? TextView)?.text?.toString() == "For sending" && it.isShown }); a.study!!.sharing.closeExport() }

            waitFor("looks saved") { graph.reader.objectsInBook(book.id).count { it.trashedAt == null } == 7 }
        }
        } finally {
        Thread.sleep(1800)
        graph.onSaveThread { s ->
            graph.saves.flush()
            s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%'")
            s.setMeta("study.notebook.${bible.id}", "")
            s.disposeBook(book.id)
        }
        listOf(file, leaf, notPicture).forEach { it.delete() }
        assertNotNull(BibleSetup.firstBible(graph))
        }
    }

    /** A stylus line across [v] through [pts], in its own pixels. */
    private fun drawOn(s: ActivityScenario<MainActivity>, v: (MainActivity) -> View, pts: List<FloatArray>) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> val view = v(a)
            pts.forEachIndexed { i, p -> view.dispatchTouchEvent(ev(when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, p[0], p[1], t0 + i * 8L, stylus = true)) } }
    }

    @Test fun notesPapersAndStickersFromTheBag() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bible = BibleSetup.firstBible(graph)!!
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        val made = ArrayList<Id>()
        // Tidied up even when a step fails, or the tests after this one open in its notebook.
        try {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            fun objects(): List<PlacedObject> = on(s) { a -> objects0(a.study!!.notebook!!) }
            fun held(): PlacedObject? { var o: PlacedObject? = null; s.onActivity { a -> o = a.study!!.notebook!!.view.pending }; return o }
            fun screen(o: PlacedObject): FloatArray = on(s) { a -> val v = a.study!!.notebook!!.view; val (x, y) = v.pageScreen(v.indexOf(o.parent), o.centre.x, o.centre.y); floatArrayOf(x, y) }
            fun settled() = waitFor("page drawn") { on(s) { a -> a.study!!.notebook!!.view.tiles.busy == 0 } }
            fun take(id: Id) = on(s) { a -> a.study!!.let { it.hand.pickFromBag(it.bag.workshopContents().item(id)!!) } }
            fun first(tool: ToolType) = on(s) { a -> a.study!!.bag.workshopContents().items.first { it.stationery.tool == tool && it.stationery.trashedAt == null }.stationery.id }

            // A sticky note off the pad: held, laid, and written on at once with the pen in hand.
            take(first(ToolType.STICKY_NOTE))
            waitFor("note held") { held() != null }
            shot("70-note-held")
            clickDesc(s, { it.study }, "Place it")
            waitFor("note laid") { objects().size == 1 }
            val note = objects().single()
            assertEquals(SurfaceKind.STICKY_NOTE, note.surface.kind); assertEquals(76.0, note.surface.size!!.width, 0.01)
            settled()
            val c = screen(note)
            stroke(s, (0..40).map { i -> floatArrayOf(c[0] - 160f + i * 8f, c[1] + 18f * kotlin.math.sin(i / 3f)) })
            waitFor("ink on the note") { on(s) { a -> a.study!!.notebook!!.doc.inkIn(note.id, MmRect(-1e5, -1e5, 1e5, 1e5)).size } > 0 }
            settled(); shot("71-note-written")

            // The bench for a paper pad (TOOL-02): vellum, torn, and its piece on the scratch sheet.
            on(s) { a -> a.study!!.bag.openWorkshop().let { w -> w.showDivider(w.workshop.contents.liveDividers.first { it.icon == "tape" }.id) } }
            Thread.sleep(500); shot("72-workshop-paper")
            on(s) { a -> a.study!!.bag.workshop!!.openMakeCard() }
            shot("73-make-new")
            clickDesc(s, { it.study!!.bag.workshop }, "New paper pad")
            waitFor("pad bench") { on(s) { a -> a.study!!.bag.workshop!!.padBench != null } }
            made += on(s) { a -> a.study!!.bag.workshopContents().items.filter { it.stationery.tool == ToolType.SCRAP }.maxBy { it.stationery.createdAt }.stationery.id }
            clickDesc(s, { it.study!!.bag.workshop!!.padBench }, "Vellum")
            assertEquals(Material.VELLUM, on(s) { a -> a.study!!.bag.workshop!!.padBench!!.made.look.material })
            shot("74-paper-bench")
            on(s) { a -> a.study!!.bag.workshop!!.padBench!!.let { b -> b.commit(b.made.copy(look = b.made.look.copy(edge = CutEdge.TORN, seeThrough = 0.85f), size = MmSize(80.0, 50.0))) } }
            clickDesc(s, { it.study!!.bag.workshop!!.padBench }, "Undo")
            assertEquals("one undo takes the last change back", CutEdge.STRAIGHT, on(s) { a -> a.study!!.bag.workshop!!.padBench!!.made.look.edge })
            clickDesc(s, { it.study!!.bag.workshop!!.padBench }, "Paper"); clickDesc(s, { it.study!!.bag.workshop!!.padBench }, "Notebook"); clickDesc(s, { it.study!!.bag.workshop!!.padBench }, "Crinkled")
            on(s) { a -> a.study!!.bag.workshop!!.padBench!!.made.look.let { assertEquals(CutEdge.NOTEBOOK, it.edge); assertTrue(it.crinkled) } }
            on(s) { a -> a.study!!.bag.workshop!!.padBench!!.let { b -> b.scrollControls(0.7f) } }
            shot("75-paper-bench-more")
            on(s) { a -> a.study!!.bag.workshop!!.closeBench() }

            // A sticker drawn with the bag's own pens, cut out round the drawing. The ring's inside is filled like its border.
            on(s) { a -> a.study!!.bag.workshop!!.drawSticker() }
            Thread.sleep(400)
            val board = { a: MainActivity -> a.study!!.bag.workshop!!.stickerDesk!!.board }
            fun onCard(pts: List<Pair<Double, Double>>) = drawOn(s, board, on(s) { a -> pts.map { (x, y) -> board(a).onScreen(x, y).let { floatArrayOf(it.first, it.second) } } })
            onCard((0..60).map { i -> val t = i / 60.0 * 2 * Math.PI; 30 + 20 * Math.cos(t) to 30 + 14 * Math.sin(t) })
            onCard((0..20).map { i -> 24.0 + i * 0.6 to 33 + 3 * Math.sin(i / 20.0 * Math.PI) })
            shot("76-sticker-desk")
            clickDesc(s, { it.study!!.bag.workshop!!.stickerDesk }, "Make the sticker")
            waitFor("sticker made") { on(s) { a -> a.study!!.bag.workshop!!.padBench != null } }
            shot("77-sticker-bench")
            val drawn = on(s) { a -> a.study!!.bag.workshopContents().items.filter { it.stationery.tool == ToolType.STICKER }.maxBy { it.stationery.createdAt } }
            made += drawn.stationery.id
            assertNotNull("it went into the sticker book", drawn.place.container)
            val sheet = on(s) { a -> a.study!!.bag.workshop!!.padBench!!.made }
            assertEquals("one piece, with paper behind it", 1, sheet.look.cut!!.rings.size)
            assertTrue("cut round the drawing", sheet.look.shape == CutShape.FREE && sheet.look.picture != null && sheet.look.borderMm > 0 && sheet.look.inside == Inside.BORDER)
            on(s) { a -> a.study!!.bag.workshop!!.closeBench() }
            Thread.sleep(600); shot("78-sticker-book")
            on(s) { a -> a.study!!.bag.backToBag() }
            Thread.sleep(400); shot("79-bag-paper")

            // Vellum over the note and its ink: both show through, softened (OBJECT-22).
            take(made[0]); waitFor("vellum held") { held()?.surface?.kind == SurfaceKind.SCRAP }
            clickDesc(s, { it.study }, "Place it"); waitFor("vellum laid") { objects().size == 2 }
            take(drawn.stationery.id); waitFor("sticker held") { held()?.surface?.kind == SurfaceKind.STICKER }
            val p = screen(held()!!); press(s, p[0], p[1], 30, dx = 260f, dy = 120f)
            clickDesc(s, { it.study }, "Place it"); waitFor("sticker laid") { objects().size == 3 }
            settled(); shot("80-paper-on-paper")

            // Something still in the hand is laid down when another thing is picked up, never lost (OBJECT-16).
            take(first(ToolType.STICKY_NOTE)); waitFor("another note held") { held()?.surface?.kind == SurfaceKind.STICKY_NOTE }
            take(first(ToolType.TAPE)); waitFor("the held note is laid") { held() == null && objects().size == 4 }
            take(first(ToolType.STICKY_NOTE)); waitFor("a third note held") { held() != null }
            take(first(ToolType.LETTERING)); waitFor("it is laid too") { held() == null && objects().size == 5 }
            on(s) { a -> a.study!!.undo(); a.study!!.undo() }; waitFor("each is one undo") { objects().size == 3 }
            waitFor("saved") { graph.reader.objectsInBook(book.id).size == 3 }
        }
        } finally {
        Thread.sleep(1800)
        inst.runOnMainSync { graph.workshop(bible.bag).let { w -> made.forEach { w.trash(it); w.dispose(it) } } }
        graph.onSaveThread { s ->
            graph.saves.flush()
            s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%'")
            s.setMeta("study.notebook.${bible.id}", "")
            s.disposeBook(book.id)
        }
        }
    }

    /** The same on the Bible: a photo on the page, a sticky note brought over into a note's margin (WU-26). */
    @Test fun onTheBibleAndInItsMargin() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val file = File(inst.targetContext.cacheDir, "landscape-bible-test.jpg")
        landscape(1800, 1200).let { b -> FileOutputStream(file).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }; b.recycle() }
        // Tidied up even when a step fails, or the tests after this one open in its notebook.
        try {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            val study = on(s) { a -> a.study!! }
            val page = study.page; val margin = study.margin
            on(s) { _ -> study.jumpTo(0, 1); study.hand.selectPen(); study.marginPanel.open() }
            waitFor("page drawn") { on(s) { _ -> page.tiles.busy == 0 && page.pxPerMm > 0f } }
            var steps = 0
            fun held(): PlacedObject? { var o: PlacedObject? = null; s.onActivity { _ -> o = page.layer.pending ?: margin.layer.pending }; return o }
            fun lying(): List<PlacedObject> = on(s) { _ -> (page.layer.lying.values + margin.layer.lying.values).flatten().filterIsInstance<PlacedObject>() }
            fun onPage(o: PlacedObject): FloatArray = on(s) { _ -> floatArrayOf(page.left + ((o.centre.x - page.ox) * page.pxPerMm).toFloat(), page.top + ((o.centre.y - page.oy) * page.pxPerMm).toFloat()) }
            fun settled() { waitFor("drawn") { on(s) { _ -> page.tiles.busy == 0 } }; Thread.sleep(300) }
            val before = lying().size

            // A photo: held over the page, pinched while still in the hand, laid down.
            on(s) { _ -> study.pictures.takePicture(Uri.fromFile(file)) }
            waitFor("photo held") { held() != null }
            val h = held()!!; val hp = onPage(h)
            shot("81-bible-photo-held")
            pinch(s, hp[0], hp[1], 0.8f, 6f)
            assertTrue("pinched while held", held()!!.scale < h.scale * 0.95f)
            clickDesc(s, { it.study }, "Place it"); steps++
            waitFor("photo on the page") { lying().size == before + 1 }
            val photo = lying().maxBy { it.surface.createdAt }
            assertEquals(on(s) { _ -> page.surface }, photo.parent)
            settled(); shot("82-bible-photo")

            // Held and dragged; its menu; and written on, the ink its own.
            val p0 = onPage(photo)
            press(s, p0[0], p0[1], 750, dy = 150f); steps++
            waitFor("moved") { lying().single { it.id == photo.id }.yMm > photo.yMm + 3 }
            val p1 = onPage(lying().single { it.id == photo.id })
            press(s, p1[0], p1[1], 750)
            waitFor("menu") { on(s) { _ -> study.things.clipMenuView != null } }
            shot("83-bible-photo-menu")
            on(s) { _ -> assertNotNull(find(study.things.clipMenuView) { it.contentDescription?.toString() == "Shape and frame" }) }
            press(s, page.left + 30f, page.height - 60f, 50) // a tap elsewhere closes it
            Thread.sleep(400)
            stroke(s, (0..30).map { i -> floatArrayOf(p1[0] - 90f + i * 6f, p1[1] + 14f * kotlin.math.sin(i / 3f)) }); steps++
            waitFor("ink on the photo") { on(s) { _ -> study.doc.inkIn(photo.id, MmRect(-1e5, -1e5, 1e5, 1e5)).isNotEmpty() } }
            settled(); shot("84-bible-photo-written")

            // The tweezers: the pen moves it at once, its corner handle turns and sizes it, and no ink is left (OBJECT-06).
            val inkBefore = on(s) { _ -> study.doc.inkIn(photo.id, MmRect(-1e5, -1e5, 1e5, 1e5)).size }
            on(s) { _ -> study.hand.pickFromBag(study.bag.workshopContents().items.first { it.stationery.tool == ToolType.TWEEZERS && it.stationery.trashedAt == null }) }
            val a0 = lying().single { it.id == photo.id }; val q0 = onPage(a0)
            stroke(s, (0..20).map { i -> floatArrayOf(q0[0], q0[1] - i * 6f) }); steps++
            waitFor("moved by the tweezers") { lying().single { it.id == photo.id }.yMm < a0.yMm - 3 }
            val a1 = lying().single { it.id == photo.id }
            fun handle(): FloatArray = on(s) { _ -> val t = ClipGestures.turnOn(page.layer.item(photo.id)!!, page.pxPerMm / page.resources.displayMetrics.density); floatArrayOf(page.left + ((t.x - page.ox) * page.pxPerMm).toFloat(), page.top + ((t.y - page.oy) * page.pxPerMm).toFloat()) }
            shot("84a-tweezers")
            val t0 = handle()
            stroke(s, (0..20).map { i -> floatArrayOf(t0[0] - i * 2f, t0[1] + i * 5f) }); steps++
            waitFor("turned by its handle") { lying().single { it.id == photo.id }.rotDeg > a1.rotDeg + 5 }
            assertEquals("no ink", inkBefore, on(s) { _ -> study.doc.inkIn(photo.id, MmRect(-1e5, -1e5, 1e5, 1e5)).size })
            shot("84b-tweezers-turned")
            assertEquals(BackPriority.Action.RESTORE_DRAWING_TOOL, on(s) { _ -> study.back() })
            on(s) { _ -> assertTrue(study.hand.tweezers == null) }

            // A note for the margin. A sticky note starts in it, goes over to the Bible and back by a tap, still in the hand, and is laid.
            on(s) { _ -> study.notes.newNotePressed() }
            val y = page.height * 0.3f
            stroke(s, (0..30).map { i -> floatArrayOf(page.left + page.width * 0.4f + i * 5f, y) }); steps++
            waitFor("a section") { on(s) { _ -> margin.sections.any { it.note.id == study.notes.focused } } }
            Thread.sleep(900)
            on(s) { _ -> study.hand.pickFromBag(study.bag.workshopContents().items.first { it.stationery.tool == ToolType.STICKY_NOTE && it.stationery.trashedAt == null }) }
            waitFor("note held") { held() != null }
            on(s) { _ -> assertNotNull("it starts in the note in hand", margin.layer.pending) }
            press(s, page.left + page.width * 0.5f, page.height * 0.55f, 50)
            waitFor("over on the Bible") { on(s) { _ -> page.layer.pending != null && margin.layer.pending == null } }
            shot("85-note-over-bible")
            val spot = on(s) { _ -> val sec = margin.sections.first { it.note.id == study.notes.focused }; floatArrayOf(margin.left + margin.width * 0.5f, margin.top + margin.screenY(sec.originY + 4.0)) }
            press(s, spot[0], spot[1], 50)
            waitFor("over in the margin") { on(s) { _ -> margin.layer.pending != null && page.layer.pending == null } }
            shot("86-note-over-margin")
            clickDesc(s, { it.study }, "Place it"); steps++
            waitFor("in the section") { on(s) { _ -> margin.layer.lying.values.flatten().size == 1 } }
            val note = on(s) { _ -> margin.layer.lying.values.flatten().single() }
            waitFor("the section makes room") { on(s) { _ -> margin.sections.single { it.note.section == note.parent }.let { it.placed.bottom - it.originY } >= note.corners.maxOf { it.y } } }
            settled()
            val c = on(s) { _ -> val sec = margin.sectionOf(note)!!; floatArrayOf(margin.left + margin.screenX(sec.originX + note.centre.x), margin.top + margin.screenY(sec.originY + note.centre.y)) }
            stroke(s, (0..30).map { i -> floatArrayOf(c[0] - 60f + i * 4f, c[1] + 10f * kotlin.math.sin(i / 3f)) }); steps++
            waitFor("ink on the note") { on(s) { _ -> study.doc.inkIn(note.id, MmRect(-1e5, -1e5, 1e5, 1e5)).isNotEmpty() } }
            settled(); shot("87-margin-note-written")
            waitFor("saved") { graph.reader.objectById(note.id) != null }

            // Everything comes off again, one step at a time.
            repeat(steps) { on(s) { _ -> study.undo() }; Thread.sleep(200) }
            waitFor("all undone") { lying().size == before }
        }
        } finally {
        Thread.sleep(1500)
        graph.onSaveThread { s -> graph.saves.flush(); s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.split.%'") }
        }
    }

    private fun objects0(n: NotebookMode) = n.view.lying.values.flatten().filterIsInstance<PlacedObject>()
}

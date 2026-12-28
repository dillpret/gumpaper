package app.gumpaper.app

// Spec: EXPORT-01, EXPORT-02, ENG-15

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.core.Id
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sharing notebook pages as PDF and PNG (WU-30): the share card, the files it writes and their
 * names, and that each PDF page matches the page drawn by the screen's page-drawing code.
 */
@RunWith(AndroidJUnit4::class)
class ExportTest {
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

    private val shots get() = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        FileOutputStream(File(shots, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun stylus(s: ActivityScenario<MainActivity>, pts: List<FloatArray>) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, i: Int): MotionEvent {
            val c = MotionEvent.PointerCoords().apply { x = pts[i][0]; y = pts[i][1]; pressure = 0.6f; size = 0.01f }
            return MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        }
        on(s) { a ->
            val v = a.study!!.ipv
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 0))
            for (i in 1 until pts.size - 1) v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, i))
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, pts.size - 1))
        }
    }

    private fun wave(s: ActivityScenario<MainActivity>, fy: Float, fx: Float = 0.35f): List<FloatArray> = on(s) { a ->
        val w = a.window.decorView.width.toFloat(); val h = a.window.decorView.height.toFloat()
        (0..40).map { i -> floatArrayOf(w * (fx + i * 0.0075f), h * fy + 18f * sin(i / 3f)) }
    }

    private fun notebook(graph: AppGraph, bag: Id, b: NotebookBinding): Book = graph.onSaveThread { store ->
        val d = NotebookShelf.newDraft(store, bag, b, System.currentTimeMillis(), Id::new)
        NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new)
        d
    }

    @Test fun shareNotebookPagesAsPdfAndPng() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            val bible = on(s) { it.study!!.bible }
            val book = notebook(graph, bible.bag, NotebookBinding(ruling = "lines"))
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            // Pen, then a highlighter over it (tints go under, ADR 0017), on two pages.
            stylus(s, wave(s, 0.4f))
            on(s) { a -> a.study!!.hand.selectInk(2) }
            stylus(s, wave(s, 0.42f, 0.3f))
            on(s) { a -> a.study!!.hand.selectPen() }
            on(s) { a -> a.study!!.notebook!!.view.showPage(1, animate = false) }
            Thread.sleep(300)
            stylus(s, wave(s, 0.5f))
            waitFor("two pages stored") { on(s) { a -> a.study!!.notebook!!.stored.size == 2 } }
            val mode = on(s) { a -> a.study!!.notebook!! }

            // The share card from the page overview.
            on(s) { a -> a.study!!.notebookOver.openPages() }
            Thread.sleep(500)
            on(s) { a -> a.study!!.sharing.openNotebookExport(0) }
            assertTrue(on(s) { a -> a.study!!.notebookOver.pages == null && a.study!!.sharing.exportCard != null })
            shot("40-share-card")
            on(s) { a -> a.study!!.sharing.exportCard!!.choose(1, 2, ExportPlan.Format.PDF) }
            shot("40b-share-card-all-pages")
            var written: List<File>? = null
            on(s) { a -> a.study!!.sharing.exportCard!!.onWritten = { written = it }; a.study!!.sharing.exportCard!!.go() }
            waitFor("pdf written", 60_000) { written != null }
            val pdf = written!!.single()
            assertTrue(pdf.name, Regex("gumpaper-notebook-all-pages-\\d{4}-\\d{2}-\\d{2}-\\d{4}\\.pdf").matches(pdf.name))
            assertTrue(on(s) { a -> a.study!!.sharing.exportCard == null })
            // Each page matches the page as drawn for the screen (acceptance 2).
            val sheets = NotebookSheets.pages(mode, 1..2)
            val r = ExportChecks.comparePdf(pdf, sheets, graph.meshes, File(shots, "export"), "notebook")
            assertEquals(2, r.pages)
            for (i in 0 until 2) {
                assertTrue("page ${i + 1} has ink", r.darkPng[i] > 50)
                assertTrue("page ${i + 1} ink is in the PDF: ${r.darkPdf[i]} vs ${r.darkPng[i]}", r.darkPdf[i] > r.darkPng[i] / 2)
                assertTrue("page ${i + 1} differs by ${r.meanDiff[i]}", r.meanDiff[i] < 8.0)
            }
            // The PDF page is the page's size in points.
            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { pr ->
                pr.openPage(0).use { p -> assertEquals(Math.ceil(148.0 * ExportPlan.PT_PER_MM).toInt(), p.width) }
            }

            // PNG: one picture per page, named by page.
            val pngs = Exporter.write(inst.targetContext, graph.meshes, sheets, ExportPlan.Format.PNG, listOf("notebook"), "all pages")
            assertEquals(2, pngs.size)
            assertTrue(pngs[1].name, pngs[1].name.startsWith("gumpaper-notebook-page-2-") && pngs[1].name.endsWith(".png"))
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(pngs[0].path, opts)
            assertEquals(Math.ceil(148.0 * ExportPlan.PX_PER_MM).toInt(), opts.outWidth)

            // The share sheet gets readable content addresses.
            val intent = Exporter.shareIntent(inst.targetContext, pngs, ExportPlan.Format.PNG)
            @Suppress("DEPRECATION") val send = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
            val uri = Exporter.uri(inst.targetContext, pngs[0])
            inst.targetContext.contentResolver.openInputStream(uri)!!.use { assertTrue(it.readBytes().size.toLong() == pngs[0].length()) }

            // A continuous canvas shares its written area.
            val canvas = notebook(graph, bible.bag, NotebookBinding(paged = false, widthMm = null, heightMm = null, ruling = "grid"))
            on(s) { a -> a.study!!.openNotebook(canvas) }
            waitFor("canvas tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            stylus(s, wave(s, 0.5f))
            waitFor("canvas stroke") { on(s) { a -> a.study!!.notebook!!.history.canUndo } }
            Thread.sleep(400)
            val canvasSheets = NotebookSheets.canvas(on(s) { a -> a.study!!.notebook!! })
            assertEquals(1, canvasSheets.size)
            assertTrue("canvas sheet hugs the writing", canvasSheets[0].widthMm < 200.0 && canvasSheets[0].heightMm < 80.0)
            val cpdf = Exporter.write(inst.targetContext, graph.meshes, canvasSheets, ExportPlan.Format.PDF, listOf("notebook"), "canvas").single()
            val cr = ExportChecks.comparePdf(cpdf, canvasSheets, graph.meshes, File(shots, "export"), "canvas")
            assertTrue(cr.darkPdf[0] > 20 && cr.meanDiff[0] < 8.0)
            on(s) { a -> a.study!!.closeNotebook() }
        }
        graph.onSaveThread { s ->
            s.setMeta("study.notebook.${BibleSetup.firstBible(graph)!!.id}", "")
            s.books(BibleSetup.firstBible(graph)!!.bag).filter { it.kind == BookKind.NOTEBOOK }.forEach { s.disposeBook(it.id) }
        }
    }
}

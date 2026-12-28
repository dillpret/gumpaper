package app.gumpaper.app

// Takes the help guide's pictures (SCOPE-12, WU-34); not a check, so it runs only when asked.

import android.R
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.guide.GuidePages
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.StarterBag
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Walks through the app and takes every picture [GuidePages] asks for, writing down where in each
 * the named things are. `./gradlew :app:refreshGuidePictures` runs it on an emulator, once light
 * and once dark, from a fresh app each time, and copies what it made into the app's assets. When a
 * screen changes there is nothing to edit here unless a control has a new name or a flow has new steps.
 */
@RunWith(AndroidJUnit4::class)
class GuidePicturesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val look: String? = InstrumentationRegistry.getArguments().getString("guideLook")
    private val index = JSONObject()
    private lateinit var s: ActivityScenario<MainActivity>

    private fun <T> on(f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    // ---- Finding things ----

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null || root.visibility != View.VISIBLE) return null
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }

    private fun named(root: View?, name: String): View =
        find(root) { it.contentDescription?.toString() == name } ?: find(root) { it is TextView && it.text.toString() == name } ?: throw AssertionError("nothing here is called '$name'")

    private fun rect(v: View): RectF { val at = IntArray(2).also(v::getLocationOnScreen); return RectF(at[0].toFloat(), at[1].toFloat(), at[0] + v.width.toFloat(), at[1] + v.height.toFloat()) }
    private fun rect(host: View, r: RectF): RectF = rect(host).let { RectF(r.left + it.left, r.top + it.top, r.right + it.left, r.bottom + it.top) }
    private fun around(vararg r: RectF) = RectF(r[0]).apply { r.forEach { union(it) } }

    // ---- Hands ----

    private var t0 = 0L
    private fun ev(action: Int, x: Float, y: Float, t: Long, stylus: Boolean): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
        val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.55f; size = 0.01f; touchMajor = 12f; touchMinor = 12f })
        return MotionEvent.obtain(t0, t, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    /** One pen stroke in screen pixels on [target]; [lift] false leaves the pen down. */
    private fun stroke(pts: List<FloatArray>, lift: Boolean = true, target: (MainActivity) -> View = { it.study!!.ipv }) {
        on { a ->
            t0 = SystemClock.uptimeMillis()
            val v = target(a); val o = rect(v)
            pts.forEachIndexed { i, p -> v.dispatchTouchEvent(ev(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, p[0] - o.left, p[1] - o.top, t0 + i * 8L, true)) }
            if (lift) v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, pts.last()[0] - o.left, pts.last()[1] - o.top, t0 + pts.size * 8L, true))
        }
        Thread.sleep(30)
    }

    private fun write(text: String, x: Float, y: Float, xHeight: Float, target: (MainActivity) -> View = { it.study!!.ipv }) =
        Handwriting.strokes(text, x, y, xHeight).forEach { stroke(it, target = target) }

    private fun hold(x: Float, y: Float, ms: Long) {
        on { a -> t0 = SystemClock.uptimeMillis(); a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, false)) }
        Thread.sleep(ms)
        on { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis(), false)) }
    }

    // ---- Taking pictures ----

    private val dp by lazy { inst.targetContext.resources.displayMetrics.density }

    private fun screen(over: View?): Bitmap {
        inst.waitForIdleSync(); Thread.sleep(900)
        inst.uiAutomation?.takeScreenshot()?.let { return it }
        // No device to ask (the checks that run without an emulator): draw the window, then any card over it.
        return on { a ->
            val v = a.window.decorView
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { b ->
                val c = Canvas(b); v.draw(c)
                over?.rootView?.takeIf { it !== v }?.let { o -> val r = rect(o); c.translate(r.left, r.top); o.draw(c) }
            }
        }
    }

    /** Keeps the part [crop] of the screen as picture [name], with the places of the things in it. */
    private fun take(name: String, crop: RectF, marks: Map<String, RectF>, over: View? = null) {
        val full = screen(over)
        val c = Rect(crop.left.toInt().coerceAtLeast(0), crop.top.toInt().coerceAtLeast(0), crop.right.toInt().coerceAtMost(full.width), crop.bottom.toInt().coerceAtMost(full.height))
        val k = minOf(2f / dp, MAX_WIDTH / c.width())
        val soft = full.copy(Bitmap.Config.ARGB_8888, false)
        val b = Bitmap.createScaledBitmap(Bitmap.createBitmap(soft, c.left, c.top, c.width(), c.height()), (c.width() * k).toInt(), (c.height() * k).toInt(), true)
        val wanted = GuidePages.pictures.getValue(name)
        assertEquals("the marks of $name", wanted, marks.keys)
        index.put(name, JSONObject().put("width", b.width).put("height", b.height).put("marks", JSONObject().also { o ->
            for ((m, r) in marks.toSortedMap()) {
                assertEquals("$m is in the picture $name: $r in $c", true, r.centerX() >= c.left && r.centerX() <= c.right && r.centerY() >= c.top && r.centerY() <= c.bottom)
                fun share(v: Float, from: Int, size: Int) = (((v - from) / size).coerceIn(0f, 1f) * 10_000).toInt() / 10_000.0
                o.put(m, JSONArray(listOf(share(r.left, c.left, c.width()), share(r.top, c.top, c.height()), share(r.right, c.left, c.width()), share(r.bottom, c.top, c.height()))))
            }
        }))
        val dir = File(inst.targetContext.getExternalFilesDir(null), "guide/$look").apply { mkdirs() }
        @Suppress("DEPRECATION")
        val webp = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        FileOutputStream(File(dir, "$name.webp")).use { b.compress(webp, 84, it) }
    }

    /** An upright piece of the screen [wide] dp across with [at] at ([fx], [fy]) of it, kept on the screen: the shape of every step. */
    private fun step(at: RectF, wide: Float = 380f, fx: Float = 0.5f, fy: Float = 0.45f, aspect: Float = STEP_ASPECT): RectF = on { a ->
        val w = wide * dp; val all = rect(a.window.decorView)
        val top = rect(a.study ?: a.window.decorView.findViewById(R.id.content)).top + insetTop(a)
        val h = minOf(w * aspect, all.height() - insetBottom(a) - top)
        val l = (at.centerX() - w * fx).coerceIn(0f, maxOf(0f, all.width() - w)); val t = (at.centerY() - h * fy).coerceIn(top, maxOf(top, all.height() - insetBottom(a) - h))
        RectF(l, t, l + w, t + h)
    }

    @Suppress("DEPRECATION") private fun insetTop(a: MainActivity) = (a.window.decorView.rootWindowInsets?.systemWindowInsetTop ?: 0).toFloat()
    @Suppress("DEPRECATION") private fun insetBottom(a: MainActivity) = (a.window.decorView.rootWindowInsets?.systemWindowInsetBottom ?: 0).toFloat()

    /** The whole screen between Android's own bars. */
    private fun whole(): RectF = on { a -> rect(a.window.decorView).apply { top += insetTop(a); bottom -= insetBottom(a) } }

    private fun settle() { waitFor("the page drawn") { on { a -> a.study!!.let { st -> (st.notebook?.view?.tiles ?: st.page.tiles).busy == 0 } } }; Thread.sleep(400) }

    // ---- The pictures ----

    @Test fun takeThem() {
        assumeTrue("only for ./gradlew :app:refreshGuidePictures", look == "light" || look == "dark")
        val dark = look == "dark"
        val graph = AppGraph.get(inst.targetContext)
        Ui.setThemeChoice(inst.targetContext, if (dark) Ui.ThemeChoice.DARK else Ui.ThemeChoice.LIGHT)
        Ui.setLeftHanded(inst.targetContext, false)
        val files = inst.context.assets.let { am -> am.list("guide-bible")!!.filter { it.endsWith(".json") }.associateWith { n -> am.open("guide-bible/$n").use { it.readBytes() } } }
        val notebook = graph.onSaveThread { store ->
            val now = System.currentTimeMillis()
            val source = BibleImport.import(store, BiblePackage.read { files[it] }, Id.new(), now)
            val bag = BibleShelf.firstBag(store, Id::new, now)
            StarterBag.seedIfEmpty(store, bag.id, Id::new, now, night = dark)
            BibleShelf.bind(store, bag.id, source, BibleBinding().withLook(dark), PaintMeasurer(graph.fonts), now, Id::new) { _, _ -> }
            val paper = if (dark) NotebookBinding().copy(paperArgb = BibleBinding().withLook(true).paperArgb) else NotebookBinding()
            NotebookShelf.newDraft(store, bag.id, paper, now, Id::new).also { NotebookShelf.bind(store, it.id, now, Id::new) }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            s = it
            waitFor("the study screen") { on { a -> a.study != null && a.study!!.width > 0 && a.study!!.page.pxPerMm > 0f } }
            // Android's own row of buttons and apps along the bottom is not part of GumPaper.
            if (Build.VERSION.SDK_INT >= 30) {
                on { a -> a.window.insetsController?.hide(WindowInsets.Type.navigationBars()) }
                val end = SystemClock.uptimeMillis() + 5_000
                while (SystemClock.uptimeMillis() < end && on { a -> insetBottom(a) } > 0f) Thread.sleep(50)
                Thread.sleep(700)
            }
            on { a -> a.study!!.marginPanel.setSplit(0.6, collapsed = true); a.study!!.jumpTo(a.study!!.reading.scrollIndex("PSA"), 23) }
            settle()
            along()
            note()
            references()
            clippings(notebook)
            bag()
            workshop()
            books()
        }
        assertEquals("every picture the guide shows", GuidePages.pictures.keys, index.keys().asSequence().toSet())
        File(inst.targetContext.getExternalFilesDir(null), "guide/$look.json").writeText(index.toString(1) + "\n")
    }

    private fun tool(type: ToolType, which: Int = 0) { on { a -> a.study!!.run { hand.pickFromBag(bag.workshopContents().items.filter { it.stationery.tool == type }[which]) } }; Thread.sleep(300) }
    private fun quickPen() { on { a -> a.study!!.run { hand.pickFromBag(bag.workshopContents().quickSlots.first { it.stationery.tool == ToolType.PEN }) } }; Thread.sleep(300) }

    /** Along the top of the Bible. */
    private fun along() {
        on { a -> a.study!!.run { val c = bag.workshopContents(); hand.pickFromBag(c.items.first { i -> i.stationery.tool == ToolType.PEN && c.quickSlots.none { it.stationery.id == i.stationery.id } }) } }
        val (bag, marks) = on { a ->
            val v = a.study!!.satchel; val parts = v.spoken.list(); fun at(p: SpokenParts.Part) = rect(v, p.bounds)
            val eraser = parts.first { "raser" in it.label }; val hand = parts.first { it.selected }
            val slots = parts.filter { it.pressLabel == "Pick up" && it !== eraser }
            rect(v) to mapOf("buckle" to at(parts.first { it.key == "bag" }), "loops" to slots.map(::at).reduce { x, y -> around(x, y) }, "eraser" to at(eraser), "hand" to at(hand))
        }
        take("top-bag", RectF(0f, bag.top, bag.right + 28 * dp, bag.bottom + 34 * dp), marks)
        val page = on { a -> a.study!!.let { st ->
            val h = rect(st.marginPanel.divider)
            mapOf("reference" to rect(st.topRow.nav), "new-note" to rect(named(st, "New note")), "passage" to rect(named(st, "Place a passage")), "picture" to rect(named(st, "Add a picture")), "undo" to around(rect(named(st, "Undo")), rect(named(st, "Redo"))), "help" to rect(named(st, "Help guide")),
                "margin" to RectF(h.left, h.top + h.height() * 0.45f, h.right, h.top + h.height() * 0.55f))
        } }
        take("top-page", RectF(page.getValue("reference").left - 40 * dp, bag.top, on { a -> rect(a.study!!).right }, page.getValue("margin").bottom + 50 * dp), page)
    }

    /** The lines of [verse] on screen. */
    private fun verse(verse: Int, chapter: Int = 23): RectF = on { a ->
        val p = a.study!!.page; val l = p.layout!!
        val runs = l.runs.indices.map { l.runs[it] }.filter { it.chapter == chapter && it.verse == verse && it.charLength > 0 }
        val first = l.lines.first { ln -> runs.any { ln.top <= it.baseline && ln.bottom >= it.baseline } }
        val on = runs.filter { first.top <= it.baseline && first.bottom >= it.baseline }
        rect(p, RectF(((on.minOf { it.x } - p.ox) * p.pxPerMm).toFloat(), ((first.top - p.oy) * p.pxPerMm).toFloat(), ((on.maxOf { it.x + it.width } - p.ox) * p.pxPerMm).toFloat(), ((first.bottom - p.oy) * p.pxPerMm).toFloat()))
    }

    private fun underline(r: RectF, lift: Boolean = true) =
        stroke((0..40).map { i -> floatArrayOf(r.left + 6 * dp + (r.width() - 12 * dp) * i / 40, r.bottom - 3 * dp + 1.5f * dp * sin(i / 6f)) }, lift)

    private fun note() {
        quickPen()
        on { a -> named(a.study, "New note").performClick() }
        val button = on { a -> rect(named(a.study, "New note")) }
        take("note-1", step(button, fx = 0.8f), mapOf("new-note" to button))
        val words = verse(1)
        underline(words, lift = false)
        take("note-2", step(RectF(words.right, words.top, words.right, words.bottom), fx = 0.85f), mapOf("words" to RectF(words.right - 30 * dp, words.bottom - 8 * dp, words.right, words.bottom)))
        on { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, words.right - 6 * dp, words.bottom - 3 * dp, SystemClock.uptimeMillis(), true)) }
        waitFor("the margin") { on { a -> !a.study!!.marginPanel.collapsed && a.study!!.margin.sections.isNotEmpty() } }
        Thread.sleep(1200)
        val at = on { a -> a.study!!.margin.let { m -> val sec = m.sections.first(); rect(m).let { o -> floatArrayOf(o.left, o.top + m.screenY(sec.originY), o.top + m.screenY(sec.placed.top)) } } }
        val x = at[0] + 26 * dp; val pitch = 34 * dp
        write("He cares for me,", x, at[1] + pitch, 11 * dp)
        write("today as well", x, at[1] + 2 * pitch, 11 * dp)
        Thread.sleep(600)
        take("note-3", step(RectF(at[0], at[2], at[0], at[2]), fx = 0.12f, fy = 0.3f), emptyMap())
        val flag = on { a -> a.study!!.page.let { p -> rect(p, p.labelBoxes().first().second) } }
        take("note-4", step(flag, fx = 0.6f, fy = 0.2f), mapOf("flag" to flag))
        on { a -> a.study!!.marginPanel.close(); a.study!!.notes.clear(NoteFocus.Reason.BACK) }
        settle()
    }

    private fun references() {
        val v = verse(1)
        val spot = RectF(v.left + v.width() * 0.55f, v.top, v.left + v.width() * 0.55f + 1, v.bottom)
        take("reference-1", step(spot), mapOf("verse" to spot))
        hold(spot.centerX(), spot.centerY(), 800)
        waitFor("the slip") { on { a -> a.study!!.xrefs.slip?.shownRows?.isNotEmpty() == true } }
        Thread.sleep(600)
        val (row, clip) = on { a -> a.study!!.xrefs.slip!!.let { sl -> val i = sl.shownRows.indexOfFirst { !it.omitted }; rect(sl, sl.rowBounds(i)) to rect(sl, sl.clipBounds(i)) } }
        take("reference-2", step(RectF(row.left, row.top, row.left, row.bottom), wide = 430f, fx = 0.03f), mapOf("row" to RectF(row.left + 60 * dp, row.top, row.left + 160 * dp, row.bottom)))
        take("reference-3", step(clip, wide = 430f, fx = 0.88f), mapOf("clip" to clip))
        on { a -> a.study!!.back() }
        waitFor("the slip gone") { on { a -> a.study!!.xrefs.slip == null } }
    }

    private fun clippings(book: Book) {
        on { a -> a.study!!.openNotebook(book) }
        waitFor("the notebook") { on { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
        val buttons = on { a -> mapOf("paste" to "Paste", "passage" to "Place a passage", "picture" to "Add a picture").mapValues { rect(named(a.study, it.value)) } }
        val all = buttons.values.reduce { x, y -> around(x, y) }
        val right = on { a -> rect(a.study!!).right }
        take("top-notebook", RectF(all.left - 90 * dp, all.top - 14 * dp, right, all.bottom + 34 * dp), mapOf("paste" to buttons.getValue("paste")))
        quickPen()
        fun page(x: Double, y: Double) = on { a -> a.study!!.notebook!!.view.let { v -> v.pageScreen(0, x, y).let { (px, py) -> floatArrayOf(px, py) } } }
        val k = on { a -> a.study!!.notebook!!.view.pxPerMm }
        page(16.0, 22.0).let { write("Sunday", maxOf(it[0], on { a -> rect(a.study!!.satchel).right } + 14 * dp), it[1], 3.2f * k) } // clear of the bag
        settle()
        take("clipping-1", step(buttons.getValue("passage"), fx = 0.75f, aspect = SHORT), mapOf("passage" to buttons.getValue("passage")))
        on { a -> a.study!!.inHand.openClipPicker() }
        fun click(text: String) { on { a -> find(a.study!!.picker.view) { it is TextView && it.text.toString() == text && it.hasOnClickListeners() }!!.performClick() }; inst.waitForIdleSync(); Thread.sleep(200) }
        click("Psalms"); click("23")
        val (from, to) = on { a -> listOf("1", "4").map { n -> rect(find(a.study!!.picker.view) { it is TextView && it.text.toString() == n && it.contentDescription?.startsWith("Verse") == true }!!) } }
        fun sweep(action: Int, share: Float) = on { a -> a.study!!.picker.view!!.let { c -> val o = rect(c); c.dispatchTouchEvent(ev(action, from.centerX() + (to.centerX() - from.centerX()) * share - o.left, from.centerY() + (to.centerY() - from.centerY()) * share - o.top, SystemClock.uptimeMillis(), false)) } }
        t0 = SystemClock.uptimeMillis(); sweep(MotionEvent.ACTION_DOWN, 0f); for (i in 1..10) sweep(MotionEvent.ACTION_MOVE, i / 10f)
        take("clipping-2", step(RectF(from.left, from.top, from.left, to.bottom), wide = 720f, fx = 0.04f, aspect = SHORT), mapOf("verses" to around(from, to)))
        sweep(MotionEvent.ACTION_UP, 1f)
        waitFor("the clipping") { on { a -> a.study!!.picker.view == null && a.study!!.notebook!!.view.clips.values.flatten().size == 1 } }
        waitFor("it drawn") { on { a -> !a.study!!.notebook!!.view.clipPainter!!.behind } }
        waitFor("Done beside it") { on { a -> a.study!!.things.looseBar.visibility == View.VISIBLE } }
        Thread.sleep(800)
        fun clip() = on { a -> val n = a.study!!.notebook!!.view; val c = n.clips.values.flatten().single(); val pts = c.corners.map { q -> n.pageScreen(n.indexOf(c.parent), q.x, q.y) }; RectF(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second }) }
        val done = on { a -> rect(a.study!!.things.looseBar.done) }
        val r = clip()
        val wide = (r.width() / dp + 40f).coerceIn(380f, 720f)
        take("clipping-3", step(r, wide = wide, fy = 0.52f, aspect = SHORT), mapOf("done" to done))
        on { a -> a.study!!.things.finishLoose() }
        waitFor("finished") { on { a -> !a.study!!.notebook!!.view.clips.values.flatten().single().unfinished } }
        tool(ToolType.HIGHLIGHTER)
        val y = r.top + r.height() * 0.297f
        stroke((0..30).map { i -> floatArrayOf(r.left + r.width() * (0.12f + 0.42f * i / 30), y) })
        quickPen()
        write("rest", r.right - 26 * k, r.top + r.height() * 0.15f, 3.2f * k)
        settle()
        take("clipping-4", step(r, wide = wide, fy = 0.52f, aspect = SHORT), emptyMap())
        on { a -> a.study!!.closeNotebook() }
        settle()
    }

    private fun bag() {
        on { a -> a.study!!.bag.openBag(animate = false) }
        waitFor("the bag") { on { a -> a.study!!.bag.openBagView!!.spoken.list().any { it.label == "Pens divider" } } }
        on { a -> a.study!!.bag.openBagView!!.spoken.run { press(list().first { it.label == "Pens divider" }) } }
        Thread.sleep(900)
        val marks = on { a ->
            val v = a.study!!.bag.openBagView!!; val parts = v.spoken.list(); val c = a.study!!.bag.workshopContents()
            fun at(p: SpokenParts.Part) = rect(v, p.bounds)
            val roll = c.containers.first { it.container.kind == ContainerKind.PEN_ROLL }.container.id
            mapOf("tabs" to at(parts.last { it.label.endsWith(" divider") }),
                "tool" to at(parts.first { p -> p.key is Id && c.item(p.key as Id) != null && c.item(p.key as Id)!!.place.container == null }), "roll" to at(parts.first { it.key == roll }),
                "loops" to parts.filter { (it.key as? Pair<*, *>)?.first == "slot" }.map(::at).reduce { x, y -> around(x, y) },
                "edit" to rect(named(a.study, "Edit bag")), "settings" to rect(named(a.study, "Settings")))
        }
        take("bag", whole(), marks)
        on { a -> a.study!!.bag.closeBag() }
    }

    private fun workshop() {
        on { a -> a.study!!.bag.openWorkshop() }
        Thread.sleep(900)
        val marks = on { a ->
            val w = a.study!!.bag.workshop!!; val parts = w.spoken.list()
            mapOf("make" to rect(named(w, "Make new")), "decorate" to rect(named(w, "Decorate")), "done" to rect(named(w, "Done")),
                "buckle" to rect(w.tableView, parts.first { it.key == "buckle" }.bounds), "add-tab" to rect(w.tableView, parts.first { it.key == "tab+" }.bounds), "basket" to rect(w.tableView, parts.first { it.key == "bin" }.bounds))
        }
        take("workshop", whole(), marks)
    }

    private fun books() {
        on { a -> a.study!!.bag.workshop!!.openMakeCard() }
        Thread.sleep(600)
        val (cell, card) = on { a -> a.study!!.bag.workshop!!.makeCard!!.view.let { c -> rect(named(c, "New notebook")) to c } }
        take("book-1", step(cell, wide = 460f, fx = 0.45f, fy = 0.75f), mapOf("notebook" to cell), over = card)
        on { a -> a.study!!.bag.workshop!!.makeCard?.dismiss(); a.study!!.bag.closeWorkshop(); a.showNotebookBinding(a.study!!.bible) }
        waitFor("the book workshop") { on { a -> a.notebookBinding != null } }
        Thread.sleep(600)
        val bind = on { a -> rect(named(a.notebookBinding, "Bind notebook")) }
        take("book-2", step(bind, wide = 500f, fx = 0.74f, fy = 0.95f), mapOf("bind" to bind))
        on { a -> a.notebookBinding!!.bind() }
        waitFor("its cover") { on { a -> a.study?.bag?.workshop?.decorBoard?.let { it.width > 0 } == true } }
        Thread.sleep(900)
        fun cover(x: Double, y: Double) = on { a -> a.study!!.bag.workshop!!.decorBoard!!.let { b -> val (px, py) = b.onScreen(x, y); val o = rect(b); floatArrayOf(px + o.left, py + o.top) } }
        val start = cover(9.0, 34.0); val k = (cover(19.0, 34.0)[0] - start[0]) / 10f
        write("Sunday", start[0], start[1], 3.4f * k) { a -> a.study!!.bag.workshop!!.decorBoard!! }
        write("notes", start[0] + 2 * k, start[1] + 9 * k, 3.4f * k) { a -> a.study!!.bag.workshop!!.decorBoard!! }
        // The whole cover, side to side, with the name on it.
        val middle = cover(BookArt.W / 2.0, BookArt.H / 2.0)
        take("book-3", step(RectF(middle[0], middle[1], middle[0], middle[1]), wide = 480f, fy = 0.5f), emptyMap())
    }

    private companion object {
        const val STEP_ASPECT = 1.5f
        /** For steps that show a whole clipping, which is wide: all the pictures on a page are the same shape. */
        const val SHORT = 1.05f
        const val MAX_WIDTH = 1400f
    }
}

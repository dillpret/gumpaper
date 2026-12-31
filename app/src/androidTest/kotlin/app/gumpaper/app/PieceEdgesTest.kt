package app.gumpaper.app

// Spec: OBJECT-28, OBJECT-32, TOOL-14, TOOL-15, AC-52, AC-62

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.ScratchSheet
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.pictures.StartingLooks
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.EdgeSides
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.Inside
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Side
import app.gumpaper.core.model.StickerStart
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.TapeShape
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** An edge for each side of a piece, torn ends of tape, what fills a sticker, what new pieces start with, and turning the sample on a bench. */
@RunWith(AndroidJUnit4::class)
class PieceEdgesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph = AppGraph.get(inst.targetContext)
    private val k = 12.0
    private val pages = listOf("light" to 0xFFFBF7EC.toInt(), "dark" to 0xFF1F2A3A.toInt())

    private fun piece(kind: SurfaceKind, look: ObjectLook, size: MmSize = MmSize(44.0, 30.0)) =
        PlacedObject(Surface(Id.new(), Id.new(), kind, parent = Id.new(), orderKey = "a", size = size, outline = if (kind == SurfaceKind.TAPE) TapeShape.outline(size, look.tapeEnd!!, look.seed) else ObjectShape.outline(size, look), createdAt = 0, modifiedAt = 0), look, 0.0, 0.0)

    private fun drawn(o: PlacedObject, bag: Id, page: Int, renderer: TileRenderer, name: String): Bitmap {
        val b = Bitmap.createBitmap((50 * k).toInt(), (36 * k).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(page); c.scale(k.toFloat(), k.toFloat()); c.translate(3f, 3f)
        graph.objectArt.draw(c, o, bag, k, MmRect(-3.0, -3.0, 47.0, 33.0), emptyList(), renderer, darkBehind = Color.luminance(page) < 0.2f, shadow = false)
        File(inst.targetContext.getExternalFilesDir(null), "screenshots").let { d -> d.mkdirs(); FileOutputStream(File(d, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        return b
    }
    private fun Bitmap.at(xMm: Double, yMm: Double) = getPixel(((3 + xMm) * k).toInt(), ((3 + yMm) * k).toInt())
    private fun renderers() = listOf("screen" to TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20))), "pdf" to TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20)), vectorInk = true))

    /** AC-62: only the chosen side is torn or punched, the others run straight to clean corners, on screen and in a PDF. */
    @Test fun eachSideHasItsOwnEdge() {
        val bag = Id.new(); val paper = 0xFFC98F92.toInt()
        val torn = ObjectLook(paperArgb = paper, seed = 5).edged(Side.BOTTOM, CutEdge.TORN)
        val both = ObjectLook(paperArgb = paper, seed = 5, sides = EdgeSides(CutEdge.NOTEBOOK, CutEdge.TORN, CutEdge.STRAIGHT, CutEdge.STRAIGHT))
        for ((light, page) in pages) for ((how, r) in renderers()) {
            val b = drawn(piece(SurfaceKind.SCRAP, torn), bag, page, r, "190-torn-foot-$light-$how"); val at = "$light, $how"
            assertTrue("$at: the top is straight and whole", (2..437).all { b.at(it / 10.0, 0.15) == paper })
            assertTrue("$at: so are the sides", (2..270).all { b.at(0.15, it / 10.0) == paper && b.at(43.85, it / 10.0) == paper })
            assertTrue("$at: the foot is not", (2..437).count { b.at(it / 10.0, 29.85) != paper } > 200)
            val h = drawn(piece(SurfaceKind.SCRAP, both), bag, page, r, "191-holes-on-top-$light-$how")
            assertEquals("$at: holes along the top", 7, (0..415).map { h.at(it / 10.0, 3.0) == page }.zipWithNext().count { (x, y) -> y && !x })
            assertTrue("$at: none down the left", (70..298).all { h.at(0.15, it / 10.0) == paper })
        }
    }

    /** AC-52: a red ring with its inside see-through, filled like its border, and yellow, on light and dark paper. */
    @Test fun aStickersInsideIsClearOrFilled() {
        val bag = Id.new(); val red = 0xFFC0392B.toInt(); val yellow = 0xFFF2D04A.toInt(); val teal = 0xFF2F6F73.toInt()
        val ring = Bitmap.createBitmap(880, 600, Bitmap.Config.ARGB_8888).also { b -> Canvas(b).drawOval(100f, 60f, 780f, 540f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red; style = Paint.Style.STROKE; strokeWidth = 40f }) }
        val hash = graph.pictures.keepBitmap(bag, ring, System.currentTimeMillis()).hash
        val edge = Outline(listOf(DoubleArray(144) { i -> val a = Math.PI * 2 * (i / 2) / 72; if (i % 2 == 0) 22 + 18 * Math.cos(a) else 15 + 13 * Math.sin(a) }))
        val look = ObjectLook(picture = hash, shape = CutShape.FREE, cut = edge, borderMm = 1.5, borderArgb = teal, insideArgb = yellow)
        for ((light, page) in pages) for ((how, r) in renderers()) for ((inside, seen) in listOf(Inside.CLEAR to page, Inside.BORDER to teal, Inside.COLOUR to yellow, null to teal)) {
            val b = drawn(piece(SurfaceKind.STICKER, look.copy(inside = inside)), bag, page, r, "192-inside-${inside?.code ?: "before"}-$light-$how"); val at = "$inside, $light, $how"
            assertEquals("$at: inside the ring", seen, b.at(22.0, 15.0)); assertEquals("$at: the ring", red, b.at(5.0, 15.0)); assertEquals("$at: its border", teal, b.at(3.2, 15.0))
        }
    }

    /** AC-52: no two torn ends are alike, and a strip looks the same each time it is drawn. */
    @Test fun noTwoTornEndsAreAlike() {
        val bag = Id.new(); val size = MmSize(44.0, 15.0); val (_, page) = pages[1]
        for ((how, r) in renderers()) {
            fun strip(seed: Int) = drawn(piece(SurfaceKind.TAPE, ObjectLook(paperArgb = 0xFFE8D9A8.toInt(), tapeEnd = TapeEnd.TORN, seed = seed), size), bag, page, r, "193-torn-tape-$seed-$how")
            val strips = (1..3).map { strip(it) }
            assertTrue("$how: the same each time", strip(2).sameAs(strips[1]))
            // How far in the tape begins at each tenth of its width, from both ends.
            val ends = strips.flatMap { b -> listOf(false, true).map { right -> (5..145 step 5).map { y -> (0..100).first { x -> b.at(if (right) 43.9 - x / 10.0 else x / 10.0, y / 10.0) != page } } } }
            for (i in ends.indices) for (j in 0 until i) assertNotEquals("$how: ends $i and $j", ends[i], ends[j])
            assertTrue("$how: uneven", ends.all { it.max() - it.min() >= 3 })
        }
    }

    /** OBJECT-28: photos and clippings start apart, a piece with an edge of its own keeps it, and the choice is there after a restart. */
    @Test fun newPiecesStartAsChosen() {
        val bag = Id.new(); val kept = HashMap<String, String>()
        val looks = StartingLooks(graph.reader) { a, b -> kept[a] = b }
        assertEquals("plain until chosen", ObjectLook(picture = "x"), looks.photo(bag, ObjectLook(picture = "x")))
        looks.usePhoto(bag, ObjectLook(picture = "other", seed = 4, frame = FrameStyle.PRINT, frameMm = 4.0).edged(Side.BOTTOM, CutEdge.TORN), 0.5f)
        val p = looks.photo(bag, ObjectLook(picture = "x"))
        assertEquals("x", p.picture); assertEquals(CutEdge.TORN, p.sides!!.bottom); assertEquals(CutEdge.STRAIGHT, p.sides!!.top); assertEquals(FrameStyle.PRINT, p.frame); assertEquals("as wide as it was on the page", 2.0, p.frameMm, 1e-6)
        assertNotEquals("each with a tear of its own", p.seed, looks.photo(bag, ObjectLook(picture = "y")).seed)
        assertEquals("clippings are not touched", ObjectLook(), looks.clipping(bag, ObjectLook())); assertEquals("nor another bag", ObjectLook(), looks.photo(Id.new(), ObjectLook()))
        assertEquals(CutEdge.PINKED, looks.photo(bag, ObjectLook(edge = CutEdge.PINKED)).edge)
        val real = StartingLooks(graph.reader, graph::saveMeta)
        try {
            real.useClipping(bag, ObjectLook(edge = CutEdge.DECKLED), 1f); graph.onSaveThread { graph.saves.flush() }
            assertEquals(CutEdge.DECKLED, StartingLooks(graph.reader, graph::saveMeta).clipping(bag, ObjectLook()).edge)
        } finally { graph.onSaveThread { s -> graph.saves.flush(); s.db.exec("DELETE FROM meta WHERE key LIKE '%$bag%'") } }
    }

    @Test fun everyStartingShapeFitsItsCard() {
        for (s in StickerStart.entries) s.outline(60.0).let { o ->
            assertTrue("$s", o.contains(30.0, 30.0)); val b = o.bounds
            assertTrue("$s: $b", b.minX > 2 && b.minY > 2 && b.maxX < 58 && b.maxY < 58); assertEquals("$s in the middle", 30.0, (b.minX + b.maxX) / 2, 0.6)
        }
    }

    /** TOOL-14: two fingers on the sample turn it, with a soft catch at a quarter turn; beside it they zoom the sheet. */
    @Test fun twoFingersTurnTheSample() = inst.runOnMainSync {
        val c = inst.targetContext
        val v = ScratchSheet(c, graph.meshes) { BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f) }.apply { piece = ScratchSheet.Piece(graph.objectArt, Id.new(), SurfaceKind.SCRAP) { Sheet(ObjectLook(paperArgb = 0xFFC98F92.toInt()), MmSize(40.0, 24.0)) } }
        v.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1200, 1600)
        v.draw(Canvas(Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)))
        val (x, y) = v.pieceMiddle!!
        fingers(v, x, y, 40f); assertEquals(40f, v.pieceTurn, 1f)
        fingers(v, x, y, 49f); assertEquals("caught at a quarter turn", 90f, v.pieceTurn, 0.01f)
        assertEquals("turned where it lies", x, v.pieceMiddle!!.first, 2f)
    }

    /** Two fingers either side of ([x], [y]) on [v], turned by [deg]. */
    private fun fingers(v: View, x: Float, y: Float, deg: Float) {
        val t = SystemClock.uptimeMillis(); val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(action: Int, at: Float, n: Int = 2) {
            val a = Math.toRadians((deg * at).toDouble())
            val co = Array(2) { i -> val d = if (i == 0) -40 else 40; MotionEvent.PointerCoords().apply { this.x = x + d * Math.cos(a).toFloat(); this.y = y + d * Math.sin(a).toFloat(); pressure = 0.5f; size = 0.01f } }
            MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, n, props.copyOf(n), co.copyOf(n), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f, 1); send(MotionEvent.ACTION_POINTER_DOWN or second, 0f)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, i / 12f)
        send(MotionEvent.ACTION_POINTER_UP or second, 1f); send(MotionEvent.ACTION_UP, 1f, 1)
    }
}

package app.gumpaper.app

// Spec: OBJECT-18

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A torn edge is thinner paper and never a colour of its own (owner, 2026-12-27: it looked like a white border). */
@RunWith(AndroidJUnit4::class)
class TornEdgeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph = AppGraph.get(inst.targetContext)
    private val k = 12.0
    private val size = MmSize(44.0, 30.0)
    private val photo = 0xFF35506B.toInt()

    private fun piece(kind: SurfaceKind, look: ObjectLook): PlacedObject {
        val s = Surface(Id.new(), Id.new(), kind, parent = Id.new(), orderKey = "a", size = size, outline = ObjectShape.outline(size, look), createdAt = 0, modifiedAt = 0)
        return PlacedObject(s, look, 0.0, 0.0)
    }

    private fun picture(bag: Id): String {
        val b = Bitmap.createBitmap(440, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(photo) }
        return graph.pictures.keepBitmap(bag, b, System.currentTimeMillis()).hash
    }

    private fun drawn(o: PlacedObject, bag: Id, page: Int, renderer: TileRenderer, name: String, shadow: Boolean = true): Bitmap {
        val b = Bitmap.createBitmap((50 * k).toInt(), (36 * k).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(page); c.scale(k.toFloat(), k.toFloat()); c.translate(3f, 3f)
        graph.objectArt.draw(c, o, bag, k, MmRect(-3.0, -3.0, 47.0, 33.0), emptyList(), renderer, darkBehind = Color.luminance(page) < 0.2f, shadow = shadow)
        File(inst.targetContext.getExternalFilesDir(null), "screenshots").let { d -> d.mkdirs(); FileOutputStream(File(d, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        return b
    }

    private fun parts(argb: Int) = listOf(Color.red(argb), Color.green(argb), Color.blue(argb))

    @Test fun aTornPhotoFadesIntoWhatIsBeneathIt() {
        val bag = Id.new(); val hash = picture(bag)
        val screen = TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20))); val pdf = TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20)), vectorInk = true)
        val straight = piece(SurfaceKind.PHOTO, ObjectLook(picture = hash))
        val torn = piece(SurfaceKind.PHOTO, ObjectLook(picture = hash, edge = CutEdge.TORN, seed = 5))
        for ((name, page) in listOf("dark" to 0xFF1F2A3A.toInt(), "coloured" to 0xFF6B8F71.toInt())) for ((how, r) in listOf("screen" to screen, "pdf" to pdf)) {
            val ink = drawn(straight, bag, page, r, "72-straight-$name-$how", shadow = false).getPixel((25 * k).toInt(), (18 * k).toInt())
            val b = drawn(torn, bag, page, r, "72-torn-$name-$how", shadow = false)
            assertEquals("the middle is as it was", ink, b.getPixel((25 * k).toInt(), (18 * k).toInt()))
            // Every pixel is a mix of the photo and the page: nothing lighter than both, nor darker.
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val ends = parts(ink).zip(parts(page)).map { (x, y) -> minOf(x, y) - 3..maxOf(x, y) + 3 }
            val stray = px.count { p -> parts(p).zip(ends).any { (v, range) -> v !in range } }
            assertEquals("$name page, $how: pixels of another colour", 0, stray)
            val mixed = px.count { p -> kotlin.math.abs(Color.green(p) - Color.green(ink)) > 6 && kotlin.math.abs(Color.green(p) - Color.green(page)) > 6 }
            assertTrue("$name page, $how: it fades, $mixed pixels", mixed > 4_000)
        }
    }

    /** The same for paper, and pictures of all of them for a person to look at. */
    @Test fun everyTornThingLooksTorn() {
        val bag = Id.new(); val hash = picture(bag)
        val r = TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20)))
        val paper = ObjectLook(paperArgb = 0xFFD9A441.toInt(), edge = CutEdge.TORN, seed = 3)
        val page = 0xFF6B8F71.toInt()
        val b = drawn(piece(SurfaceKind.SCRAP, paper), bag, page, r, "73-torn-paper", shadow = false)
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        assertTrue("no white in coloured paper", px.none { Color.blue(it) > 0x71 + 6 })
        for ((name, sheet) in listOf("cream" to 0xFFFBF7EC.toInt(), "night" to 0xFF1F2A3A.toInt())) {
            drawn(piece(SurfaceKind.PHOTO, ObjectLook(picture = hash, edge = CutEdge.TORN, seed = 5)), bag, sheet, r, "73-torn-photo-$name")
            drawn(piece(SurfaceKind.SCRAP, paper), bag, sheet, r, "73-torn-paper-$name")
            // A frame someone chose is theirs, and it tears like anything else.
            drawn(piece(SurfaceKind.PHOTO, ObjectLook(picture = hash, edge = CutEdge.TORN, seed = 5, frame = FrameStyle.PRINT, frameMm = 4.0)), bag, sheet, r, "73-torn-print-$name")
        }
    }
}

package app.gumpaper.app

// Spec: OBJECT-18, OBJECT-31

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

/** A torn edge shows its own paper's core, in a thin uneven strip that never reads as a border, and crinkled paper stays readable (owner, 2026-12-30). */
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

    private fun Bitmap.at(xMm: Double, yMm: Double) = getPixel(((3 + xMm) * k).toInt(), ((3 + yMm) * k).toInt())
    private fun bright(argb: Int) = parts(argb).sum()

    /** The paler core shows along a tear, unevenly, and the rest of the piece is as it was; the same in a PDF. */
    @Test fun aTornPieceShowsItsPapersCore() {
        val bag = Id.new(); val hash = picture(bag)
        val paper = 0xFFC39A68.toInt(); val page = 0xFF1F2A3A.toInt()
        for ((name, kind, look) in listOf(Triple("photo", SurfaceKind.PHOTO, ObjectLook(picture = hash)), Triple("paper", SurfaceKind.SCRAP, ObjectLook(paperArgb = paper)))) for ((how, r) in renderers()) {
            val straight = drawn(piece(kind, look), bag, page, r, "72-straight-$name-$how", shadow = false)
            val face = straight.at(22.0, 15.0)
            val b = drawn(piece(kind, look.copy(edge = CutEdge.TORN, seed = 5)), bag, page, r, "72-torn-$name-$how", shadow = false)
            for (x in 5..39) for (y in 5..25) assertEquals("$name, $how: the middle is as it was", face, b.at(x.toDouble(), y.toDouble()))
            // How much core stands above each half millimetre of the top edge.
            val wide = (8..80).map { i -> (0 until (4 * k).toInt()).count { y -> bright(b.at(i / 2.0, y / k)) > bright(face) + 40 } / k }
            assertTrue("$name, $how: a core to see, at most ${wide.max()} mm", wide.max() > 0.5)
            assertTrue("$name, $how: a thin uneven strip and no border, ${wide.average()} mm", wide.average() < 1.2 && wide.min() < wide.max() * 0.5)
        }
    }

    /** OBJECT-31: creases are light and shade only, faint enough to read by, and never leave the piece. */
    @Test fun crinkledPaperKeepsItsColourAndItsWords() {
        val bag = Id.new()
        for (paper in listOf(0xFFFDFCF8.toInt(), 0xFFC98F92.toInt(), 0xFF2B3445.toInt())) for ((how, r) in renderers()) {
            val b = drawn(piece(SurfaceKind.SCRAP, ObjectLook(paperArgb = paper, crinkled = true, seed = 4)), bag, 0xFF6B8F71.toInt(), r, "74-crinkled-${Integer.toHexString(paper)}-$how", shadow = false)
            val shades = (2..86).flatMap { x -> (2..58).map { y -> bright(b.at(x / 2.0, y / 2.0)) - bright(paper) } }
            assertTrue("$how: creases to see, ${shades.min()} to ${shades.max()}", shades.max() - shades.min() > 24)
            assertTrue("$how: faint, ${shades.min()} to ${shades.max()}", shades.min() > -150 && shades.max() < 150)
            assertEquals("the page beside it", 0xFF6B8F71.toInt(), b.at(-2.0, 15.0))
        }
    }

    @Test fun thePageShowsThroughPunchedHoles() {
        val bag = Id.new(); val page = 0xFF1F2A3A.toInt()
        for ((how, r) in renderers()) {
            val b = drawn(piece(SurfaceKind.SCRAP, ObjectLook(edge = CutEdge.NOTEBOOK, seed = 3)), bag, page, r, "75-holes-$how", shadow = false)
            val seen = (0..299).map { b.at(3.0, it / 10.0) == page }
            assertEquals("$how: holes down the side", 5, seen.zipWithNext().count { (x, y) -> y && !x })
        }
    }

    private fun renderers() = listOf("screen" to TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20))), "pdf" to TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20)), vectorInk = true))

    /** Pictures of all of them for a person to look at. */
    @Test fun everyTornThingLooksTorn() {
        val bag = Id.new(); val hash = picture(bag); val r = renderers()[0].second
        for ((name, sheet) in listOf("cream" to 0xFFFBF7EC.toInt(), "night" to 0xFF1F2A3A.toInt())) for (edge in listOf(CutEdge.TORN, CutEdge.NOTEBOOK)) {
            val photo = ObjectLook(picture = hash, edge = edge, seed = 5)
            drawn(piece(SurfaceKind.PHOTO, photo), bag, sheet, r, "73-${edge.code}-photo-$name")
            drawn(piece(SurfaceKind.SCRAP, ObjectLook(paperArgb = 0xFFD9A441.toInt(), edge = edge, seed = 3, crinkled = true)), bag, sheet, r, "73-${edge.code}-paper-$name")
            // A frame someone chose is theirs, and it tears like anything else.
            drawn(piece(SurfaceKind.PHOTO, photo.copy(frame = FrameStyle.PRINT, frameMm = 4.0)), bag, sheet, r, "73-${edge.code}-print-$name")
        }
    }
}

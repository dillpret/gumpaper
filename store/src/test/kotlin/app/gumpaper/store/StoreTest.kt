package app.gumpaper.store

// Spec: ENG-04, ENG-13, ENG-01

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreTest {
    private val dir: File = Files.createTempDirectory("gp-store").toFile()

    private fun open(): Store {
        val db = JdbcDb(File(dir, "g.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        return Store(db)
    }

    private val t = 1_765_000_000_000L

    private fun bibleWithScroll(s: Store): Pair<Book, Surface> {
        val bag = Bag(Id.new(), t).also(s::insertBag)
        val book = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(s::insertBook)
        val scroll = Surface(Id.new(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "b", size = MmSize(150.0, 25_000.0), createdAt = t, modifiedAt = t)
        s.insertSurface(scroll)
        return book to scroll
    }

    private fun portion(s: Store, surface: Id, x: Double, y: Double): InkPortion {
        val style = s.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        val mark = Mark(Id.new(), Id.new(), style).also(s::insertMark)
        val pts = StrokePoints(floatArrayOf(0f, 3f, 6f), floatArrayOf(0f, 1f, 0f), null, null)
        val p = InkPortion(Id.new(), mark.id, surface, MmPoint(x, y), pts.bounds().offset(x, y).outset(0.5), StrokeCodec.encode(pts))
        s.insertPortion(p)
        return p
    }

    @Test fun freshSchemaIsLatest() {
        open().db.use { assertEquals(Schema.migrator.latest, it.userVersion) }
    }

    @Test fun booksAndSurfacesRoundTrip() {
        val s = open()
        val (book, scroll) = bibleWithScroll(s)
        assertEquals(listOf(book), s.books(book.bag))
        assertEquals(listOf(scroll), s.surfaces(book.id))
        val section = Surface(Id.new(), book.id, SurfaceKind.MARGIN_SECTION, parent = scroll.id, orderKey = "m", size = null, createdAt = t, modifiedAt = t)
        s.insertSurface(section)
        assertEquals(listOf(scroll, section), s.surfaces(book.id))
    }

    @Test fun equalStylesAreStoredOnce() {
        val s = open()
        val a = BrushStyle(ToolType.HIGHLIGHTER, 0x80FFE000.toInt(), 5f, nib = Nib.RECTANGLE)
        val first = s.internStyle(a, Id.new())
        assertEquals(first, s.internStyle(a.copy(), Id.new()))
        val other = s.internStyle(a.copy(sizeMm = 6f), Id.new())
        assertTrue(other != first)
        assertEquals(a, s.style(first))
    }

    @Test fun visibleRegionFindsOnlyThatSurfacesInk() {
        val s = open()
        val (book, scroll) = bibleWithScroll(s)
        val page2 = Surface(Id.new(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "c", size = MmSize(150.0, 9_000.0), createdAt = t, modifiedAt = t)
        s.insertSurface(page2)
        val near = portion(s, scroll.id, 20.0, 24_000.0) // far down a long scroll
        portion(s, scroll.id, 20.0, 100.0)
        portion(s, page2.id, 20.0, 24_000.0) // same place, other surface
        val found = s.portionsIn(scroll.id, MmRect(0.0, 23_900.0, 150.0, 24_100.0))
        assertEquals(listOf(near.id), found.map { it.id })
        assertEquals(MmPoint(20.0, 24_000.0), found.single().origin)
        assertTrue(near.points.contentEquals(found.single().points))
    }

    @Test fun deletingAMarkRemovesItsInkFromTheIndex() {
        val s = open()
        val (_, scroll) = bibleWithScroll(s)
        val p = portion(s, scroll.id, 10.0, 10.0)
        s.deleteMark(p.mark)
        assertNull(s.mark(p.mark))
        assertTrue(s.portionsIn(scroll.id, MmRect(0.0, 0.0, 100.0, 100.0)).isEmpty())
        assertEquals(0L, s.db.queryOne("SELECT COUNT(*) FROM ink_portion_box") { it.long(0) })
        assertEquals(0L, s.db.queryOne("SELECT COUNT(*) FROM ink_portion_band") { it.long(0) })
    }

    @Test fun bindingAndFrozenLayoutPersist() {
        val s = open()
        val (book, scroll) = bibleWithScroll(s)
        val options = app.gumpaper.text.layout.BibleBinding(redLetters = true, bodyFamily = "literata")
        s.putBinding(book.id, app.gumpaper.text.layout.BibleBindingJson.encode(options), t)
        val (json, boundAt) = s.binding(book.id)!!
        assertEquals(options, app.gumpaper.text.layout.BibleBindingJson.decode(json))
        assertEquals(t, boundAt)
        val layout = app.gumpaper.text.layout.FrozenLayout(
            150.0, 300.0, mapOf("eb-garamond" to "x,y"),
            listOf(app.gumpaper.text.layout.TextStyle(app.gumpaper.text.layout.FontRef("eb-garamond"), 3.5f, app.gumpaper.text.layout.ColorRole.BODY)),
            listOf(app.gumpaper.text.layout.FrozenLayout.PlacedRun(22.0, 30.0, 10.0, 0, "Word", 1, 1, 0, 4)),
            listOf(app.gumpaper.text.layout.FrozenLayout.PlacedLine(27.0, 30.0, 32.0, 0, 1)),
            listOf(app.gumpaper.text.layout.FrozenLayout.VerseAnchor(1, 1, 0, 27.0)),
            listOf(app.gumpaper.text.layout.FrozenLayout.ChapterAnchor(1, 18.0, 0)),
        )
        s.putLayout(scroll.id, layout)
        assertTrue(layout.encode().contentEquals(s.layout(scroll.id)!!.encode()))
        // A book bound before format 2 still opens, and one from a newer app is refused.
        s.db.exec("UPDATE layout SET format = 1 WHERE surface_id = ?", scroll.id.toBytes())
        assertTrue(layout.encode().contentEquals(s.layout(scroll.id)!!.encode()))
        s.db.exec("UPDATE layout SET format = ? WHERE surface_id = ?", app.gumpaper.text.layout.FrozenLayout.FORMAT + 1L, scroll.id.toBytes())
        assertTrue(runCatching { s.layout(scroll.id) }.isFailure)
    }

    @Test fun tallPortionIsFoundFromAnyBandItCrosses() {
        val s = open()
        val (_, scroll) = bibleWithScroll(s)
        val style = s.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        val mark = Mark(Id.new(), Id.new(), style).also(s::insertMark)
        val pts = StrokePoints(floatArrayOf(0f, 0f), floatArrayOf(0f, 200f), null, null)
        val p = InkPortion(Id.new(), mark.id, scroll.id, MmPoint(10.0, 5.0), pts.bounds().offset(10.0, 5.0).outset(0.5), StrokeCodec.encode(pts))
        s.insertPortion(p)
        assertEquals(listOf(p.id), s.portionsIn(scroll.id, MmRect(0.0, 100.0, 50.0, 101.0)).map { it.id })
        assertEquals(emptyList(), s.portionsIn(scroll.id, MmRect(0.0, 300.0, 50.0, 400.0)).map { it.id })
        assertEquals(emptyList(), s.portionsIn(scroll.id, MmRect(30.0, 100.0, 50.0, 101.0)).map { it.id })
    }
}

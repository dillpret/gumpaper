package app.gumpaper.store

// Spec: ENG-14, ENG-15

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.PictureUse
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PictureAndOutlineTest {
    private fun store(): Store {
        val db = JdbcDb(File(Files.createTempDirectory("gp-pic").toFile(), "p.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        return Store(db)
    }

    @Test fun changingAnOutlineNeverTouchesInk() {
        val s = store()
        val bag = BibleShelf.firstBag(s, Id::new, 1).id
        val book = Book(Id.new(), bag, BookKind.NOTEBOOK, null, 1).also(s::insertBook)
        val photo = Surface(Id.new(), book.id, SurfaceKind.PHOTO, orderKey = "a", size = MmSize(120.0, 90.0), createdAt = 1, modifiedAt = 1)
        s.insertSurface(photo)
        assertEquals(null, s.surfaces(book.id).single().outline)
        val style = s.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        val mark = Mark(Id.new(), Id.new(), style).also(s::insertMark)
        // Ink near the picture's corner, in whole-picture coordinates.
        val p = InkPortion(Id.new(), mark.id, photo.id, MmPoint(100.0, 80.0), MmRect(100.0, 79.0, 110.0, 81.0), byteArrayOf(1, 0, 0))
        s.insertPortion(p)
        val crop = Outline.rect(MmRect(10.0, 10.0, 60.0, 60.0))
        s.setOutline(photo.id, crop)
        assertEquals(crop, s.surfaces(book.id).single().outline)
        val all = MmRect(-1e4, -1e4, 1e4, 1e4)
        assertEquals(listOf(p.origin), s.portionsIn(photo.id, all).map { it.origin }, "cropped-away ink is kept, only hidden")
        s.setOutline(photo.id, null)
        assertEquals(listOf(p.id), s.portionsIn(photo.id, all).map { it.id })
    }

    @Test fun aBagsShareOfTheDatabaseFollowsItsBooks() {
        val s = store()
        val one = BibleShelf.firstBag(s, Id::new, 1).id
        val whole = s.writingBytes(one)
        assertTrue(whole > 0, "IMPORT-04: with one bag the whole file is its own")
        val other = Bag(Id.new(), 2).also(s::insertBag).id
        for ((bag, n) in listOf(one to 3, other to 1)) {
            val book = Book(Id.new(), bag, BookKind.NOTEBOOK, null, 1).also(s::insertBook)
            repeat(n) { s.insertSurface(Surface(Id.new(), book.id, SurfaceKind.PAGE, orderKey = "$it", size = MmSize(100.0, 100.0), createdAt = 1, modifiedAt = 1)) }
        }
        assertTrue(s.writingBytes(one) > 2 * s.writingBytes(other))
    }

    @Test fun picturesAreFreedOnlyWhenNothingUsesThem() {
        val s = store()
        val bag = BibleShelf.firstBag(s, Id::new, 1).id
        val pic = Picture(bag, "ab".repeat(32), "image/jpeg", 4000, 3000, 2_500_000, 5)
        s.insertPicture(pic); s.insertPicture(pic)
        assertEquals(listOf(pic), s.pictures(bag), "stored once")
        assertEquals("pictures/$bag/${pic.hash}", pic.relativePath)
        val placed = Id.new(); val undo = Id.new()
        s.addPictureUse(bag, pic.hash, PictureUse.PLACED, placed)
        s.addPictureUse(bag, pic.hash, PictureUse.HISTORY, undo)
        assertEquals(2, s.pictureUses(bag, pic.hash))
        assertTrue(s.unusedPictures(bag).isEmpty())
        assertTrue(runCatching { s.deletePicture(bag, pic.hash) }.isFailure)
        s.removePictureUse(bag, pic.hash, PictureUse.PLACED, placed)
        assertTrue(s.unusedPictures(bag).isEmpty(), "the undo history still holds it")
        s.removePictureUse(bag, pic.hash, PictureUse.HISTORY, undo)
        assertEquals(listOf(pic), s.unusedPictures(bag))
        s.deletePicture(bag, pic.hash)
        assertTrue(s.pictures(bag).isEmpty())
    }
}

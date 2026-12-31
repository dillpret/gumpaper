package app.gumpaper.store

// Spec: SCOPE-14, ENG-05

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Coded
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.EraserKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorBin
import kotlin.enums.EnumEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The full bag that backups, restores and updates are tried on really has every kind of thing in it (WU-35). */
class SampleDataTest {
    private val store = Store(JdbcDb(":memory:")).also { SampleData.fill(it.db) }
    private val bag = store.bags().single().id

    private fun <E> has(all: EnumEntries<E>, found: Iterable<E>, except: Set<E> = emptySet()) where E : Enum<E>, E : Coded =
        assertEquals(emptySet(), all.toSet() - except - found.toSet(), "SampleData has none of these")

    private val placed = store.books(bag).flatMap { store.objectsInBook(it.id) }
    private val tools = store.stationery(bag)
    private val looks = tools.mapNotNull { it.style?.let(store::look) }
    private val inks = store.db.query("SELECT DISTINCT style_id FROM mark") { app.gumpaper.core.Id.fromBytes(it.bytes(0)) }.map { store.look(it) as BrushStyle }

    @Test fun everyKindOfBookAndThing() {
        // Later kinds of book and page have codes, but nothing makes them yet (SCOPE-13).
        has(BookKind.entries, store.books(bag).map { it.kind }, except = setOf(BookKind.REFLOWABLE, BookKind.PDF, BookKind.POSTER, BookKind.CARD_DECK))
        val surfaces = store.books(bag).flatMap { store.surfaces(it.id) }
        has(SurfaceKind.entries, surfaces.map { it.kind }, except = setOf(SurfaceKind.CARD))
        assertTrue(surfaces.any { it.kind == SurfaceKind.PAGE && it.size == null }, "an endless canvas")
        assertEquals(setOf(BookKind.BIBLE, BookKind.NOTEBOOK), store.books(bag).filter { b -> Edits.loadHistory(store, b.id, 500).undo()?.first?.rebinds == true }.map { it.kind }.toSet(), "books changed after they were bound")
        assertTrue(store.books(bag).any { it.kind == BookKind.BIBLE && it.trashedAt != null } && store.trashedPages(bag).isNotEmpty() && BibleShelf.trashedNotes(store, bag).isNotEmpty() && store.trashedThings(bag).isNotEmpty())
        // Something of each kind takes ink where it can.
        for (k in SurfaceKind.entries - SurfaceKind.CARD - SurfaceKind.LETTERING) assertTrue(surfaces.any { it.kind == k && store.inkIn(it.id, NotebookShelf.EVERYWHERE).isNotEmpty() }, "no ink on any $k")
    }

    @Test fun everyLookOfAThing() {
        val l: List<ObjectLook> = placed.map { it.look }
        has(CutShape.entries, l.map { it.shape }); has(CutEdge.entries, l.map { it.edge }); has(FrameStyle.entries, l.map { it.frame })
        has(SheetRuling.entries, l.map { it.ruling }); has(SheetPattern.entries, l.map { it.pattern }); has(Material.entries, l.map { it.material })
        has(TapeEnd.entries, l.mapNotNull { it.tapeEnd }); has(Finish.entries, l.map { it.finish }); assertTrue(l.any { it.crinkled })
        val lettering = placed.mapNotNull(PlacedObject::look).mapNotNull { it.letters }.map { app.gumpaper.text.letter.LetterSetting.decode(store.pastedText(it)!!.look).style.treatment }
        has(LetterTreatment.entries, lettering)
    }

    @Test fun everyToolHolderAndInk() {
        has(ToolType.entries, tools.map { it.tool }); has(ContainerKind.entries, store.containers(bag).map { it.kind })
        has(Nib.entries, inks.map { it.nib }); has(InkTexture.entries, inks.map { it.texture }); has(Finish.entries, inks.map { it.finish })
        assertEquals(BrushStyle.INK_TOOLS, inks.map { it.tool }.toSet()); assertTrue(inks.any { it.smoothing != BrushStyle.LIGHT_SMOOTHING })
        val kept = store.db.query("SELECT id FROM brush_style") { app.gumpaper.core.Id.fromBytes(it.bytes(0)) }.map { store.look(it) }
        has(RulerMaterial.entries, kept.filterIsInstance<RulerStyle>().map { it.material }); has(Finish.entries, kept.filterIsInstance<RulerStyle>().map { it.finish })
        has(EraserKind.entries, kept.filterIsInstance<EraserStyle>().map { it.kind }); assertEquals(EraserStyle.PATTERNS.toSet(), kept.filterIsInstance<EraserStyle>().map { it.pattern }.toSet())
        assertEquals(listOf(1, 1), listOf(ToolType.RULER, ToolType.ERASER).map { t -> tools.count { it.tool == t } }, "one of each")
        assertTrue(looks.any { it is LetterStyle } && looks.any { it is Sheet && it.look.picture != null })
        assertEquals(listOf(false, true), tools.filter { it.keepsake != null }.map { k -> store.containers(bag).any { it.id == k.keepsake && it.trashedAt != null } }.sorted(), "one Keepsake in use and one thrown away")
    }

    /** Everything kept on the bag: writing, things laid on, things taken off, spines and places. */
    @Test fun everyPartOfTheBagIsDecorated() {
        val wear = store.wear(bag); fun of(on: Id, what: Kept) = wear.kept(on, what)
        val books = store.books(bag).map { it.id }; val faces = store.dividers(bag).map { BagInk.faceOf(it.id) }
        val on = (books + books.map(BagInk::spineOf) + faces + bag).associateWith { Decor.decode(wear.laid(it), it).pieces }
        for (part in listOf(books, books.map(BagInk::spineOf), faces)) assertTrue(part.any { on.getValue(it).isNotEmpty() } && part.any { wear.label(it).hasInk })
        val kinds = on.values.flatten().map { it.item.surface.kind }.toSet()
        assertEquals(setOf(SurfaceKind.PHOTO, SurfaceKind.STICKER, SurfaceKind.STICKY_NOTE, SurfaceKind.SCRAP, SurfaceKind.TAPE, SurfaceKind.LETTERING), kinds)
        assertTrue(books.any { DecorBin.decode(wear.takenOff(it), it).things.isNotEmpty() })
        assertTrue(books.any { of(it, Kept.SPINE_OUT) != null } && books.any { of(it, Kept.PLACE) != null })
        assertTrue(store.containers(bag).any { wear.label(it.id).hasInk }, "writing on a pocket")
    }

    @Test fun aThrownAwayBiblesVersesStillRead() {
        val ghosts = store.books(bag).flatMap { store.clipsInBook(it.id) }.filter { c -> c.pasted == null && store.books(bag).none { it.id == c.sourceBook } }
        assertNotNull(BibleShelf.ghost(store, ghosts.single().sourceBook))
    }
}

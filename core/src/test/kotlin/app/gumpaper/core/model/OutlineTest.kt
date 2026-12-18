package app.gumpaper.core.model

// Spec: ENG-15

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.Region
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OutlineTest {
    /** A 40 mm square frame with a 20 mm window cut out: a Polaroid-like shape with a hole. */
    private val frame = Outline(listOf(
        doubleArrayOf(0.0, 0.0, 40.0, 0.0, 40.0, 40.0, 0.0, 40.0),
        doubleArrayOf(10.0, 10.0, 30.0, 10.0, 30.0, 30.0, 10.0, 30.0),
    ))

    @Test fun shapesWithHolesTakeInkOnlyOnThePaper() {
        assertTrue(frame.contains(5.0, 5.0))
        assertFalse(frame.contains(20.0, 20.0), "the window is a hole")
        assertFalse(frame.contains(45.0, 5.0))
        assertEquals(MmRect(0.0, 0.0, 40.0, 40.0), frame.bounds)
        assertFalse(frame.isRectangle)
        assertTrue(Outline.rect(10.0, 20.0).isRectangle)
        // A triangle: half of its bounding box.
        val tri = Outline(listOf(doubleArrayOf(0.0, 0.0, 10.0, 0.0, 0.0, 10.0)))
        assertTrue(tri.contains(2.0, 2.0)); assertFalse(tri.contains(8.0, 8.0))
    }

    @Test fun regionsCombineSoTheSplitterAndEraserFollowTheOutline() {
        val r = Region.rect(MmRect(0.0, 0.0, 20.0, 40.0)) and Region.outline(frame)
        assertTrue(r.contains(5.0, 5.0))
        assertFalse(r.contains(25.0, 5.0), "outside the visible part")
        assertFalse(r.contains(15.0, 15.0), "inside the hole")
        assertTrue((Region.rect(MmRect(0.0, 0.0, 1.0, 1.0)) and null).contains(0.5, 0.5))
    }

    @Test fun outlinesRoundTripAndSurfacesDefaultToTheirSize() {
        assertEquals(frame, Outline.decode(frame.encode()))
        val s = Surface(Id.new(), Id.new(), SurfaceKind.SCRAP, orderKey = "", size = MmSize(30.0, 20.0), createdAt = 1, modifiedAt = 1)
        assertNull(s.outline)
        assertEquals(Outline.rect(30.0, 20.0), s.effectiveOutline)
        assertEquals("scrap", SurfaceKind.SCRAP.code)
    }

    @Test fun editsCarryOutlinesAndOldEditsStillDecode() {
        val book = Id.new(); val scroll = Id.new()
        val section = Surface(Id.new(), book, SurfaceKind.MARGIN_SECTION, parent = scroll, orderKey = "", size = null, createdAt = 1, modifiedAt = 2, outline = frame)
        val note = Annotation(Id.new(), book, scroll, section.id, null, 0xFFFFD000.toInt(), 3)
        val e = Edit(Id.new(), book, listOf(Op.AddAnnotation(note, section)))
        assertEquals(frame, (EditCodec.decode(EditCodec.encode(e)).ops[0] as Op.AddAnnotation).section.outline)

        // A format 1 edit, as saved before outlines existed: same bytes minus the outline flag.
        val v2 = EditCodec.encode(Edit(e.action, book, listOf(Op.AddAnnotation(note, section.copy(outline = null)))))
        val v1 = v2.copyOf(v2.size - 1).also { it[0] = 1 }
        val old = EditCodec.decode(v1).ops[0] as Op.AddAnnotation
        assertEquals(section.copy(outline = null), old.section)
        assertEquals(note, old.note)
    }
}

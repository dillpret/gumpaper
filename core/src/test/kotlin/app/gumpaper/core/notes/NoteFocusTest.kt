package app.gumpaper.core.notes

// Spec: ANNO-02, ANNO-05, ANNO-11, ANNO-13, ANNO-15, ANNO-16, AC-02

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import kotlin.test.Test
import kotlin.test.assertEquals

class NoteFocusTest {
    private fun noteEdit(): Pair<Edit, Annotation> {
        val section = Surface(Id.new(), Id.new(), SurfaceKind.MARGIN_SECTION, orderKey = "", size = null, createdAt = 0, modifiedAt = 0)
        val a = Annotation(Id.new(), section.book, Id.new(), section.id, null, 0xFFFFD000.toInt(), 0)
        return Edit(Id.new(), Id.new(), listOf(Op.AddAnnotation(a, section))) to a
    }

    @Test fun marksAreStandaloneUntilANoteIsArmedOrFocused() {
        // AC-02: an inactive note's section may be visible; a highlight stays standalone.
        assertEquals(NoteFocus.Target.Standalone, NoteFocus().targetForNewMark())
    }

    @Test fun armingCreatesAndFocusesTheNoteOnTheFirstMark() {
        val f = NoteFocus()
        f.newNotePressed()
        assertEquals(NoteFocus.Target.CreateNote, f.targetForNewMark())
        val (edit, a) = noteEdit()
        f.applied(edit)
        assertEquals(NoteFocus.Target.Join(a.id), f.targetForNewMark())
    }

    @Test fun pressingNewNoteAgainCancels() {
        val f = NoteFocus()
        f.newNotePressed(); f.newNotePressed()
        assertEquals(NoteFocus.State.Idle, f.state)
    }

    @Test fun newNoteWhileFocusedStartsAnotherNote() {
        // AC-04: a second note on the same line; the first can be resumed later.
        val f = NoteFocus()
        val first = Id.new()
        f.focus(first)
        f.newNotePressed()
        assertEquals(NoteFocus.Target.CreateNote, f.targetForNewMark())
        f.focus(first)
        assertEquals(NoteFocus.Target.Join(first), f.targetForNewMark())
    }

    @Test fun focusClearsOnlyOnItsEvents() {
        for (r in NoteFocus.Reason.entries) {
            val f = NoteFocus(); f.focus(Id.new())
            f.clear(r)
            assertEquals(NoteFocus.State.Idle, f.state, "$r clears focus")
        }
        val armed = NoteFocus(); armed.newNotePressed(); armed.clear(NoteFocus.Reason.BACKGROUND)
        assertEquals(NoteFocus.State.Idle, armed.state, "backgrounding clears an armed state too (ANNO-16)")
    }

    @Test fun undoingANoteUnfocusesIt() {
        val f = NoteFocus()
        f.newNotePressed()
        val (edit, _) = noteEdit()
        f.applied(edit)
        f.applied(edit.inverse())
        assertEquals(NoteFocus.State.Idle, f.state)
    }
}

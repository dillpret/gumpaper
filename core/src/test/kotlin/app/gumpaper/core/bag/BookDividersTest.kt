package app.gumpaper.core.bag

// Spec: BAG-18

import app.gumpaper.core.Id
import app.gumpaper.core.model.Divider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BookDividersTest {
    private val bag = Id.new()
    private fun divider(icon: String, order: String, gone: Boolean = false) = Divider(Id.new(), bag, order, 0, icon, 0f, 1L, trashedAt = if (gone) 2L else null)
    private fun contents(vararg d: Divider) = BagContents(bag, d.toList(), emptyList(), emptyList())

    @Test fun biblesAndNotebooksStandOnTheirOwnDividers() {
        val pens = divider("pen", "a"); val bibles = divider("book", "b"); val notebooks = divider("notebook", "c")
        val c = contents(pens, bibles, notebooks)
        assertEquals(bibles.id, c.bibleDivider); assertEquals(notebooks.id, c.notebookDivider)
    }

    @Test fun booksNeverLeaveTheBagWithTheirDivider() {
        val pens = divider("pen", "a"); val bibles = divider("book", "b")
        assertEquals(bibles.id, contents(pens, bibles, divider("notebook", "c", gone = true)).notebookDivider, "with the Bibles while there is no notebook divider")
        assertEquals(pens.id, contents(pens, divider("book", "b", gone = true)).bibleDivider)
        assertNull(contents().bibleDivider)
    }
}

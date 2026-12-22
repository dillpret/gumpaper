package app.gumpaper.core.input

// Spec: CTRL-05

import app.gumpaper.core.model.ToolType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StylusHintTest {
    private var saved: Pair<Boolean, Boolean>? = null
    private fun hint(used: Boolean = false, shown: Boolean = false) = StylusHint(used, shown) { u, s -> saved = u to s }

    @Test fun `CTRL-05 shows once after picking a pen and dragging a finger`() {
        val h = hint()
        assertFalse(h.fingerDragged(), "nothing was picked yet: a finger is just reading")
        h.picked(ToolType.PEN)
        assertTrue(h.fingerDragged())
        assertEquals(false to true, saved)
        assertFalse(h.fingerDragged())
        h.picked(ToolType.HIGHLIGHTER)
        assertFalse(h.fingerDragged())
        assertFalse(hint(shown = true).apply { picked(ToolType.PEN) }.fingerDragged(), "nor after a restart")
    }

    @Test fun `CTRL-05 never shows once a stylus has been used`() {
        val h = hint()
        h.picked(ToolType.PEN); h.usedStylus()
        assertEquals(true to false, saved)
        assertFalse(h.fingerDragged())
        assertFalse(hint(used = true).apply { picked(ToolType.PEN) }.fingerDragged())
    }

    @Test fun `CTRL-05 stays quiet for tools a finger can use`() {
        for (t in listOf(ToolType.TWEEZERS, ToolType.LETTERING, ToolType.STICKER)) {
            val h = hint(); h.picked(ToolType.PEN); h.picked(t)
            assertFalse(h.fingerDragged(), t.name)
        }
    }
}

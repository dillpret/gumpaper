package app.gumpaper.app.study

import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.insertPastedText
import app.gumpaper.text.letter.Lettering

/** The words of lettering that lies on paper, which are kept apart from the thing itself (ENG-16). */
internal object Lettered {
    /** [o] showing [l] instead: its words under a new id, since what is stored never changes (ENG-16). */
    fun set(graph: AppGraph, o: PlacedObject, l: Lettering): PlacedObject {
        val id = Id.new(); graph.letters.keep(id, l)
        return o.copy(surface = o.surface.copy(size = MmSize(l.widthMm, l.heightMm), outline = null), look = o.look.copy(letters = id))
    }

    /** Saves the words of [o] in book [workspace], before the edit that shows them (ENG-16, LETTER-07). */
    fun store(graph: AppGraph, workspace: Id, o: PlacedObject) {
        val id = o.letters ?: return; val l = graph.letters.of(id)?.lettering ?: return
        val row = PastedText(id, workspace, l.text.encode(), l.layout.encode(), l.setting.encode())
        graph.saves.submit(PendingWrite("lettering") { it.insertPastedText(row) })
    }
}

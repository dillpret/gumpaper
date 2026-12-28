package app.gumpaper.app.study

import app.gumpaper.core.Id
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.CrossReferences

/** What a new clipping will be: its kind of paper, and itself once it has a place. */
internal class Cut(val kind: SurfaceKind, val division: String?, val on: (Surface, Double, Double) -> ScriptureClip) {
    companion object {
        /** A passage of a Bible as a clipping. */
        fun passage(book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int) = Cut(SurfaceKind.SCRIPTURE_CLIPPING, "bible:$code") { s, x, y ->
            ScriptureClip(s, book, code, fc, fv, tc, tv, x, y)
        }
    }
}

/** A picked passage waiting to be laid down (XREF-05): verses [fc]:[fv] to [tc]:[tv] of [code] from Bible [book]. */
internal class HeldPassage(var book: Id, val code: String, var fc: Int, var fv: Int, var tc: Int, var tv: Int, val refs: CrossReferences?) {
    val cut get() = Cut.passage(book, code, fc, fv, tc, tv)

    companion object {
        /** The narrowest a clipping is ever set. */
        const val MIN_WIDTH_MM = 36.0
        /** CLIP-06: the practical maximum range of a clipping (layout stays well under a frame's budget). */
        const val MAX_VERSES = 60
    }
}

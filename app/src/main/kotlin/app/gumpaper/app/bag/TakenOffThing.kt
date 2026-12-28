package app.gumpaper.app.bag

import app.gumpaper.core.Id
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Workshop

/** One card in the wastebasket that shows what it holds as it looked, with its ink (SAFE-16, SAFE-18). */
sealed interface Kept {
    val id: Id
    val at: Long
    /** What it is and where it was, such as "Photo" and "from page 3 of a notebook". */
    val title: String
    val where: String
    /** What to call it in a sentence. */
    val name: String get() = title.replaceFirstChar { it.lowercase() }
    /** Why it can't be put back now, in a few words, or null when it can. */
    val stays: String? get() = null
}

/** Something taken off a page, a Bible, a note or part of the bag. */
class TakenOffThing(
    val thing: Placed, override val at: Long, override val title: String, override val where: String,
    /** The colour it lay on. */
    val paperArgb: Int,
    /** Set when it was taken off part of the bag. */
    val onBag: Workshop.TakenOff? = null,
    override val stays: String? = null,
) : Kept {
    override val id: Id get() = thing.id

    companion object {
        fun nameOf(kind: SurfaceKind) = when (kind) {
            SurfaceKind.PHOTO -> "Photo"; SurfaceKind.STICKER -> "Sticker"; SurfaceKind.STICKY_NOTE -> "Sticky note"; SurfaceKind.TAPE -> "Tape"
            SurfaceKind.LETTERING -> "Lettering"; SurfaceKind.TEXT_CLIPPING -> "Pasted text"; SurfaceKind.SCRIPTURE_CLIPPING -> "Clipping"; else -> "Paper scrap"
        }
    }
}

/** A deleted notebook page, whole (SAFE-18). */
class TakenOffPage(val binned: NotebookShelf.BinnedPage) : Kept {
    override val id: Id get() = binned.page.id
    override val at: Long get() = binned.at
    override val title: String get() = "Page ${binned.number}"
    override val where: String get() = if (binned.book.trashedAt == null) "of a notebook" else "of a deleted notebook"
    override val name: String get() = "page"
}

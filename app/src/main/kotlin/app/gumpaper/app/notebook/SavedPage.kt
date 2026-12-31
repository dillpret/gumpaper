package app.gumpaper.app.notebook

import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.LyingArtist
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.Surface
import app.gumpaper.ink.TileContent
import app.gumpaper.store.Store
import app.gumpaper.text.layout.NotebookBinding

/** A page of a notebook as it is saved, with everything on it, for a picture of it anywhere but in the open notebook. */
class SavedPage(db: Store, private val objects: ObjectArt, private val clips: ClipArt, private val bag: Id, private val page: Surface, private val ink: (Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>) {
    private val lies = (db.clipsOn(page.id) + db.objectsOn(page.id)).filter { it.trashedAt == null }.sortedWith(Placed.STACK)
    private val heads = db.headings(page.book).filter { it.page == page.id && it.trashedAt == null }

    /** What its writing and everything on it take up. */
    val written: MmRect get() = (ink(page.id, EVERYWHERE).map { it.first.bounds } + lies.map { it.area(1.0) } + heads.map { it.rect }).fold(MmRect.EMPTY) { all, r -> all.union(r) }

    /** What it shows in [area], bound as [b]. */
    fun content(b: NotebookBinding, area: MmRect): TileContent {
        val lying = LyingArtist(clips, objects, bag, b.paperArgb or 0xFF000000.toInt(), ink).art(lies, Fastening(lies), area)
        val on = b.ink
        return pageContent(page.id, NotebookArt(b), b, area, heads, lying, LyingArtist.reach(lies, area), page.outline) { id, r -> ink(id, r).map { (p, s) -> p to on.of(s) } }
    }

    private companion object { val EVERYWHERE = MmRect(-1e9, -1e9, 1e9, 1e9) }
}

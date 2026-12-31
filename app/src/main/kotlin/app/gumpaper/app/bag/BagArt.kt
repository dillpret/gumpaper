package app.gumpaper.app.bag

import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.core.Id
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolLook
import app.gumpaper.ink.Strokes

/**
 * What one bag's things are drawn with: its looks, its pictures and its lettering. Every bag has
 * its own (BOOKS-01, ENG-13), so whatever draws a tool, a holder or a cover is handed the one of
 * the bag it belongs to, and nothing of another bag can show through.
 */
class BagArt(val bag: Id, val letters: LetterArt, val objects: ObjectArt, val meshes: Strokes.MeshCache, budget: CacheBudget, val styleOf: (Id) -> ToolLook?) {
    /** Its tools. */
    val tools = ToolArt({ c, sheet, tool, k -> objects.drawPiece(c, sheet, ObjectArt.kindOf(tool), bag, k) }) { c, style, box, paper ->
        letters.drawSample(c, letters.sample(style, "Aa"), box.left, box.top, box.right, box.bottom, paper)
    }
    /** Which pair of pages each sticker book was last left at (BAG-16: leafed through). */
    internal val leafedTo = HashMap<Id, Int>()
    /** Its holders in the quick slots. */
    val holders by lazy { HolderOnFlap(this) }
    /** What is stuck on its covers, spines and dividers. */
    val decor = DecorArt(this, budget)

    /** The look [id] of something that writes. */
    fun brushOf(id: Id): BrushStyle? = styleOf(id) as? BrushStyle

    /** Draws ink written on it. Each view that shows a line while it is written has its own. */
    fun inkArt() = BagInkArt(meshes, ::brushOf)
}

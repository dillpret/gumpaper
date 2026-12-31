package app.gumpaper.core.edit

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagStroke
import app.gumpaper.core.bag.InkOn
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind

/**
 * The smallest durable changes. Every op knows its exact inverse, so undo never needs a
 * snapshot (ADR 0021). Ops carry full before-and-after values, never deltas against state
 * that might have changed.
 */
sealed interface Op {
    fun inverse(): Op

    /** A whole stroke appears: its mark and every portion (one per surface it crossed, ADR 0006). */
    class AddMark(val mark: Mark, val portions: List<InkPortion>) : Op {
        init { require(portions.isNotEmpty() && portions.all { it.mark == mark.id }) { "portions must belong to the mark" } }
        override fun inverse() = RemoveMark(mark, portions)
    }

    class RemoveMark(val mark: Mark, val portions: List<InkPortion>) : Op {
        override fun inverse() = AddMark(mark, portions)
    }

    /**
     * Partial erasing (OBJECT-07, OBJECT-08): [removed] portions are replaced by the [added]
     * pieces that survive. The marks themselves stay, so note membership and Keepsake category
     * are kept; a mark left with no portions is simply invisible until undone.
     */
    class ReplacePortions(val removed: List<InkPortion>, val added: List<InkPortion>) : Op {
        override fun inverse() = ReplacePortions(added, removed)
    }

    /** Links a mark to a note or unlinks it (ANNO-04, ANNO-10). */
    class SetMarkAnnotation(val mark: Id, val from: Id?, val to: Id?) : Op {
        override fun inverse() = SetMarkAnnotation(mark, to, from)
    }

    /**
     * A note appears with its margin section (ANNO-11): always in the same edit as its first
     * mark, so creating a note is one undo step and cancelling before a mark leaves nothing.
     */
    class AddAnnotation(val note: Annotation, val section: Surface) : Op {
        init { require(note.section == section.id && section.kind == SurfaceKind.MARGIN_SECTION) { "a note owns one margin section" } }
        override fun inverse() = RemoveAnnotation(note, section)
    }

    class RemoveAnnotation(val note: Annotation, val section: Surface) : Op {
        override fun inverse() = AddAnnotation(note, section)
    }

    /** Moves a note to the wastebasket ([to] set) or back ([to] null), with its section (MARGIN-14, SAFE-09). */
    class TrashAnnotation(val note: Id, val from: Long?, val to: Long?) : Op {
        override fun inverse() = TrashAnnotation(note, to, from)
    }

    /** A scripture clipping is placed (XREF-05, CLIP-01): one undo step, nothing else changes. */
    class AddClipping(val clip: ScriptureClip) : Op {
        override fun inverse() = RemoveClipping(clip)
    }

    class RemoveClipping(val clip: ScriptureClip) : Op {
        override fun inverse() = AddClipping(clip)
    }

    /**
     * A placed clipping changes as a whole (WU-23): moved, turned or scaled (OBJECT-09), resized
     * and so rewrapped (CLIP-04), given other words or verses, finished (CLIP-14, PASTE-03), taped
     * or untaped (CLIP-05), moved to another page (CLIP-10), or taken off to the wastebasket
     * ([ScriptureClip.trashedAt] set, its ink kept; SAFE-08). Same id, any field.
     */
    class SetClipping(val from: ScriptureClip, val to: ScriptureClip) : Op {
        init { require(from.id == to.id) { "SetClipping changes one clipping" } }
        override fun inverse() = SetClipping(to, from)
    }

    /** A photo, sticker, sticky note or paper scrap is placed (WU-26): one undo step. */
    class AddObject(val item: PlacedObject) : Op {
        override fun inverse() = RemoveObject(item)
    }

    class RemoveObject(val item: PlacedObject) : Op {
        override fun inverse() = AddObject(item)
    }

    /**
     * A placed object changes as a whole: moved, turned or scaled (OBJECT-09), given another
     * shape, edge, frame or crop (OBJECT-20), restacked, moved to another page, or taken off
     * ([PlacedObject.trashedAt] set: its ink is kept for undo and the wastebasket, SAFE-08). Same id, any field.
     */
    class SetObject(val from: PlacedObject, val to: PlacedObject) : Op {
        init { require(from.id == to.id) { "SetObject changes one object" } }
        override fun inverse() = SetObject(to, from)
    }

    // ---- The bag workshop (WU-11). Its history is the bag's own workspace. ----

    /** A tool is created or duplicated, at [place] (TOOL-01, BAG-15). */
    class AddStationery(val item: Stationery, val place: Place) : Op {
        override fun inverse() = RemoveStationery(item, place)
    }

    class RemoveStationery(val item: Stationery, val place: Place) : Op {
        override fun inverse() = AddStationery(item, place)
    }

    /** A tool's look for future ink changes; existing ink keeps its own snapshot (TOOL-03). */
    class SetStationeryStyle(val item: Id, val from: Id?, val to: Id?) : Op {
        override fun inverse() = SetStationeryStyle(item, to, from)
    }

    /**
     * A tool becomes the Keepsake [to] (TOOL-06): it locks and is its own category (TAG-01). It is
     * permanent, so it is never recorded in a history; the inverse exists only for completeness.
     */
    class SetKeepsake(val bag: Id, val item: Id, val from: Id?, val to: Id?) : Op {
        override fun inverse() = SetKeepsake(bag, item, to, from)
    }

    /** To the wastebasket ([to] set) or back (SAFE-09). */
    class TrashStationery(val item: Id, val from: Long?, val to: Long?) : Op {
        override fun inverse() = TrashStationery(item, to, from)
    }

    /** An item is moved, turned or put into or out of a container (BAG-03, BAG-16). */
    class MoveItem(val item: Id, val from: Place, val to: Place) : Op {
        override fun inverse() = MoveItem(item, to, from)
    }

    class AddDivider(val divider: Divider) : Op {
        override fun inverse() = RemoveDivider(divider)
    }

    class RemoveDivider(val divider: Divider) : Op {
        override fun inverse() = AddDivider(divider)
    }

    /** Restyling, reordering (order key), moving the tab or trashing a divider. */
    class SetDivider(val from: Divider, val to: Divider) : Op {
        init { require(from.id == to.id) { "same divider" } }
        override fun inverse() = SetDivider(to, from)
    }

    /** A colour joins the bag's swatch box (UX-14) at [index]. */
    class AddSwatch(val bag: Id, val index: Int, val argb: Int) : Op {
        override fun inverse() = RemoveSwatch(bag, index, argb)
    }

    class RemoveSwatch(val bag: Id, val index: Int, val argb: Int) : Op {
        override fun inverse() = AddSwatch(bag, index, argb)
    }

    /** A pouch or pen roll is placed (BAG-16). */
    class AddContainer(val container: Container, val place: Place) : Op {
        init { require(place.container == null) { "a container never holds another container" } }
        override fun inverse() = RemoveContainer(container, place)
    }

    class RemoveContainer(val container: Container, val place: Place) : Op {
        override fun inverse() = AddContainer(container, place)
    }

    /** Restyling or trashing a container (its contents go with it). */
    class SetContainer(val from: Container, val to: Container) : Op {
        init { require(from.id == to.id) { "same container" } }
        override fun inverse() = SetContainer(to, from)
    }

    /**
     * What is kept for a part of the bag changes ([Kept]): whether it has a label, what lies on it or was taken
     * off it, or how a book stands (TOOL-05, BAG-02, BAG-03, BAG-17). Null is nothing.
     */
    class SetKept(val bag: Id, val on: KeptOn, val from: ByteArray?, val to: ByteArray?) : Op {
        override fun inverse() = SetKept(bag, on, to, from)
    }

    /** Strokes on a part of the bag, or on a thing lying there, go and come (TOOL-05, BAG-17). */
    class SetInk(val bag: Id, val on: InkOn, val removed: List<BagStroke>, val added: List<BagStroke>) : Op {
        override fun inverse() = SetInk(bag, on, added, removed)
    }

    /** The bag's quick slots, in order, up to eight (BAG-06): references, never copies. */
    class SetQuickSlots(val bag: Id, val from: List<Id>, val to: List<Id>) : Op {
        init { require(to.size <= MAX_QUICK_SLOTS && to.distinct().size == to.size) { "up to eight distinct quick slots" } }
        override fun inverse() = SetQuickSlots(bag, to, from)
        companion object { const val MAX_QUICK_SLOTS = 8 }
    }

    // ---- Notebooks (WU-21). The notebook is its own workspace (SAFE-02). ----

    /**
     * A notebook page appears (NOTE-05): the next blank page once the last one is written on, or
     * a duplicate. Removing a page that holds ink goes with a [ReplacePortions] taking its ink
     * away first, in the same edit, so undo brings the page back before its ink.
     */
    class AddSurface(val surface: Surface) : Op {
        init { require(surface.kind == SurfaceKind.PAGE) { "only notebook pages are added on their own" } }
        override fun inverse() = RemoveSurface(surface)
    }

    class RemoveSurface(val surface: Surface) : Op {
        override fun inverse() = AddSurface(surface)
    }

    /**
     * A page with something on it goes to the wastebasket ([to] set) or comes back ([to] null)
     * whole (SAFE-18): its ink, headings and what lies on it stay on it, out of sight.
     */
    class TrashSurface(val surface: Surface, val from: Long?, val to: Long?) : Op {
        init { require(surface.kind == SurfaceKind.PAGE) { "only notebook pages go to the wastebasket on their own" } }
        override fun inverse() = TrashSurface(surface, to, from)
    }

    /** A heading area is drawn on a page with the heading tool (NOTE-07). */
    class AddHeading(val heading: Heading) : Op {
        override fun inverse() = RemoveHeading(heading)
    }

    /** A heading area goes; the same edit takes away its title ink first. */
    class RemoveHeading(val heading: Heading) : Op {
        override fun inverse() = AddHeading(heading)
    }

    /** A heading is moved, resized or given another level (NOTE-07); its ink moves with it. */
    class SetHeading(val from: Heading, val to: Heading) : Op {
        init { require(from.id == to.id && from.page == to.page) { "a heading stays on its page" } }
        override fun inverse() = SetHeading(to, from)
    }

    /** A page moves in its notebook (NOTE-05 reorder): only its order key changes. */
    class SetSurfaceOrder(val surface: Id, val from: String, val to: String) : Op {
        override fun inverse() = SetSurfaceOrder(surface, to, from)
    }

    /**
     * A bound book is made up otherwise (CREATE-12): only the choices that change, by name, each as
     * it is written among the book's options (JSON), or null where there was none. The pages of a
     * notebook take its size.
     */
    class SetBinding(val book: Id, val from: Map<String, String?>, val to: Map<String, String?>) : Op {
        override fun inverse() = SetBinding(book, to, from)
    }
}

/**
 * One undo step (SAFE-03): one stroke, one eraser pass, one object operation. [action] is the
 * id shared by everything the step wrote; [workspace] is the history it belongs to (a Bible with
 * its magic margin, or one notebook; SAFE-01, SAFE-02).
 */
class Edit(val action: Id, val workspace: Id, val ops: List<Op>) {
    init { require(ops.isNotEmpty()) { "an edit changes something" } }

    /** The edit that exactly reverses this one: inverse ops in reverse order. */
    fun inverse() = Edit(action, workspace, ops.asReversed().map { it.inverse() })

    /** Surfaces whose content this edit changes, for tile invalidation and the undo reveal (SAFE-07). */
    fun touchedSurfaces(): Set<Id> = buildSet {
        for (op in ops) when (op) {
            is Op.AddMark -> op.portions.forEach { add(it.surface) }
            is Op.RemoveMark -> op.portions.forEach { add(it.surface) }
            is Op.ReplacePortions -> { op.removed.forEach { add(it.surface) }; op.added.forEach { add(it.surface) } }
            is Op.AddClipping -> add(op.clip.parent)
            is Op.RemoveClipping -> add(op.clip.parent)
            is Op.SetClipping -> { add(op.from.parent); add(op.to.parent); add(op.to.id) }
            is Op.AddObject -> add(op.item.parent)
            is Op.RemoveObject -> add(op.item.parent)
            is Op.SetObject -> { add(op.from.parent); add(op.to.parent); add(op.to.id) }
            is Op.AddSurface -> add(op.surface.id)
            is Op.RemoveSurface -> add(op.surface.id)
            is Op.SetSurfaceOrder -> add(op.surface)
            is Op.TrashSurface -> add(op.surface.id)
            is Op.AddHeading -> { add(op.heading.id); add(op.heading.page) }
            is Op.RemoveHeading -> { add(op.heading.id); add(op.heading.page) }
            is Op.SetHeading -> { add(op.to.id); add(op.to.page) }
            else -> Unit
        }
    }

    /** Whether it changes how a book is made up, so that everything showing the book has to be made anew. */
    val rebinds: Boolean get() = ops.any { it is Op.SetBinding }

    /** Whether it places, changes or writes on any of [things]: with one of them gone for good it can't be undone or redone (SAFE-12). */
    fun touches(things: Set<Id>): Boolean = ops.any { op ->
        when (op) {
            is Op.AddClipping -> op.clip.id in things
            is Op.RemoveClipping -> op.clip.id in things
            is Op.SetClipping -> op.to.id in things
            is Op.AddObject -> op.item.id in things
            is Op.RemoveObject -> op.item.id in things
            is Op.SetObject -> op.to.id in things
            is Op.AddMark -> op.portions.any { it.surface in things }
            is Op.RemoveMark -> op.portions.any { it.surface in things }
            is Op.ReplacePortions -> op.removed.any { it.surface in things } || op.added.any { it.surface in things }
            is Op.AddSurface -> op.surface.id in things
            is Op.RemoveSurface -> op.surface.id in things
            is Op.TrashSurface -> op.surface.id in things
            is Op.SetSurfaceOrder -> op.surface in things
            is Op.AddHeading -> op.heading.id in things
            is Op.RemoveHeading -> op.heading.id in things
            is Op.SetHeading -> op.to.id in things
            else -> false
        }
    }

    /**
     * The pictures this edit places or takes away, by the book they lie in: while it is in the
     * undo history they must not be cleaned up, since undoing or redoing it can need them (IMPORT-04).
     */
    fun pictures(): Set<Pair<Id, String>> = buildSet {
        fun use(o: PlacedObject) { o.look.picture?.let { add(o.book to it) } }
        for (op in ops) when (op) {
            is Op.AddObject -> use(op.item)
            is Op.RemoveObject -> use(op.item)
            is Op.SetObject -> { use(op.from); use(op.to) }
            else -> Unit
        }
    }

    /** The looks of stationery this workshop edit can bring back, whose pictures must stay (IMPORT-04). */
    fun stationeryStyles(): Set<Id> = buildSet {
        for (op in ops) when (op) {
            is Op.AddStationery -> op.item.style?.let(::add)
            is Op.RemoveStationery -> op.item.style?.let(::add)
            is Op.SetStationeryStyle -> { op.from?.let(::add); op.to?.let(::add) }
            else -> Unit
        }
    }
}

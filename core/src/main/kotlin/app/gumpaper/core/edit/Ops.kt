package app.gumpaper.core.edit

import app.gumpaper.core.Id
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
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
            is Op.SetMarkAnnotation, is Op.AddAnnotation, is Op.RemoveAnnotation, is Op.TrashAnnotation -> Unit
        }
    }
}

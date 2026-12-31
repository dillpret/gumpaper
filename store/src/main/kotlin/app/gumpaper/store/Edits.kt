package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.text.decor.Decor

/** Applies edits to the store and mirrors history changes (ADR 0021). */
object Edits {
    /** How many steps back each book remembers. */
    const val STEPS_KEPT = 500

    fun apply(store: Store, edit: Edit) = apply(store, edit.ops)

    fun apply(store: Store, ops: List<Op>) {
        for (op in ops) when (op) {
            is Op.AddMark -> { store.insertMark(op.mark); op.portions.forEach(store::insertPortion) }
            is Op.RemoveMark -> store.deleteMark(op.mark.id)
            is Op.ReplacePortions -> { op.removed.forEach { store.deletePortion(it.id) }; op.added.forEach(store::insertPortion) }
            is Op.SetMarkAnnotation -> store.setMarkAnnotation(op.mark, op.to)
            is Op.AddAnnotation -> store.insertAnnotation(op.note, op.section)
            is Op.RemoveAnnotation -> store.deleteAnnotation(op.note)
            is Op.TrashAnnotation -> store.setAnnotationTrashed(op.note, op.to)
            is Op.AddStationery -> store.insertStationery(op.item, op.place)
            is Op.RemoveStationery -> store.deleteStationery(op.item.id)
            is Op.SetStationeryStyle -> store.setStationeryStyle(op.item, op.to)
            is Op.SetKeepsake -> store.setKeepsake(op.bag, op.item, op.to)
            is Op.TrashStationery -> store.setStationeryTrashed(op.item, op.to)
            is Op.MoveItem -> store.setPlace(op.item, op.to)
            is Op.AddDivider -> store.insertDivider(op.divider)
            is Op.RemoveDivider -> store.deleteDivider(op.divider.id)
            is Op.SetDivider -> store.updateDivider(op.to)
            is Op.AddSwatch -> store.insertSwatch(op.bag, op.index, op.argb)
            is Op.RemoveSwatch -> store.deleteSwatch(op.bag, op.index)
            is Op.SetQuickSlots -> store.setQuickSlots(op.bag, op.to)
            is Op.AddClipping -> store.insertClip(op.clip)
            is Op.RemoveClipping -> store.deleteClip(op.clip.id)
            is Op.SetClipping -> store.updateClip(op.to)
            is Op.AddObject -> store.insertObject(op.item)
            is Op.RemoveObject -> store.deleteObject(op.item.id)
            is Op.SetObject -> store.updateObject(op.to)
            is Op.AddContainer -> store.insertContainer(op.container, op.place)
            is Op.RemoveContainer -> store.deleteContainer(op.container.id)
            is Op.SetContainer -> store.updateContainer(op.to)
            is Op.SetInk -> store.setBagInk(op.bag, op.on, op.removed, op.added)
            is Op.SetKept -> store.setKept(op.bag, op.on, op.to)
            is Op.AddSurface -> store.insertSurface(op.surface)
            is Op.RemoveSurface -> store.deleteSurface(op.surface.id)
            is Op.SetSurfaceOrder -> store.setSurfaceOrder(op.surface, op.to)
            is Op.TrashSurface -> store.setSurfaceTrashed(op.surface.id, op.to)
            is Op.AddHeading -> store.insertHeading(op.heading)
            is Op.RemoveHeading -> store.deleteHeading(op.heading.id)
            is Op.SetHeading -> store.updateHeading(op.to)
            is Op.SetBinding -> Rebinding.apply(store, op)
        }
    }

    fun record(store: Store, change: History.Change, workspace: Id, now: Long) {
        val db = store.db
        val ws = workspace.toBytes()
        when (change) {
            is History.Change.Recorded -> {
                (change.droppedRedo + change.trimmed).forEach { store.forgetHistory(workspace, it) }
                db.exec(
                    "INSERT INTO history(workspace_id, seq, done, data, created_at) VALUES (?, ?, 1, ?, ?)",
                    ws, change.entry.seq, EditCodec.encode(change.entry.edit), now,
                )
                // IMPORT-04: a picture an undo or redo could bring back is never cleaned up.
                for ((book, hash) in change.entry.edit.pictures()) store.keepForHistory(workspace, change.entry.seq, book, hash)
                change.entry.edit.stationeryStyles().takeIf { it.isNotEmpty() }?.let { store.keepStylesForHistory(workspace, change.entry.seq, it) }
                for (op in change.entry.edit.ops) if (op is Op.SetKept) store.keepDecorForHistory(workspace, change.entry.seq, Decor.picturesIn(op.on.what, op.from) + Decor.picturesIn(op.on.what, op.to))
            }
            is History.Change.Flipped -> db.exec("UPDATE history SET done = ? WHERE workspace_id = ? AND seq = ?", change.done, ws, change.seq)
        }
    }

    /**
     * The undo history as it was left (SAFE-05). A step that can't be read must not keep the book
     * from opening. Steps only work in their order, so a done one that is unreadable ends undo
     * there, and an undone one ends redo there; the book itself loses nothing. [unreadable] hears
     * why, for the log.
     */
    fun loadHistory(store: Store, workspace: Id, maxDepth: Int, unreadable: (Throwable) -> Unit = {}): History {
        class Step(val seq: Long, val done: Boolean, val edit: Edit?)
        val steps = store.db.query("SELECT seq, done, data FROM history WHERE workspace_id = ? ORDER BY seq", workspace.toBytes()) {
            Step(it.long(0), it.long(1) != 0L, try { EditCodec.decode(it.bytes(2)) } catch (e: Exception) { unreadable(e); null })
        }
        val done = steps.filter { it.done }.takeLastWhile { it.edit != null }
        // An undone step older than a done one was given up when that was made: left here only when it could not be read.
        val undone = steps.takeLastWhile { !it.done }.takeWhile { it.edit != null }
        return History(workspace, maxDepth, (done + undone).map { History.Entry(it.seq, it.edit!!, it.done) }, lastSeq = steps.lastOrNull()?.seq ?: 0)
    }

    /** The write for a new user action: the edit itself plus its history entry, in one batch. */
    fun recordWrite(edit: Edit, change: History.Change, now: Long, committed: () -> Unit = {}) = PendingWrite("edit ${edit.action}", committed) { s ->
        apply(s, edit); record(s, change, edit.workspace, now)
    }

    /** Applies [ops] without recording them and drops [workspace]'s whole history (disposal, SAFE-12). */
    fun disposeWrite(workspace: Id, ops: List<Op>, now: Long) = PendingWrite("dispose") { s ->
        val e = Edit(Id.new(), workspace, ops)
        apply(s, e)
        s.forgetHistory(workspace)
    }

    /** The write for an undo or redo: the edit to apply plus the history flip. */
    fun stepWrite(applied: Edit, change: History.Change.Flipped, now: Long, committed: () -> Unit = {}) = PendingWrite("history ${change.seq}", committed) { s ->
        apply(s, applied); record(s, change, applied.workspace, now)
    }
}

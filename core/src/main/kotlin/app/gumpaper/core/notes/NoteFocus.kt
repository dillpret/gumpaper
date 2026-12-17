package app.gumpaper.core.notes

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op

/**
 * Which note new Bible marks join (Section 6). Exactly one of: nothing (marks are standalone,
 * ANNO-01), armed (the next mark creates a note, ANNO-11) or one focused note (ANNO-05, ANNO-06).
 * Touching or scrolling never changes it (ANNO-07); only the events below do.
 */
class NoteFocus {
    sealed interface State {
        data object Idle : State
        data object Armed : State
        data class Focused(val note: Id) : State
    }

    /** What a new Bible mark does. */
    sealed interface Target {
        data object Standalone : Target
        data object CreateNote : Target
        data class Join(val note: Id) : Target
    }

    /** Why focus clears (ANNO-13, ANNO-15, ANNO-16). In-app overlays never clear it. */
    enum class Reason { MARGIN_COLLAPSED, BACK, BOOK_CHANGED, BACKGROUND }

    var state: State = State.Idle
        private set(v) { if (field != v) { field = v; onChanged?.invoke(v) } }

    var onChanged: ((State) -> Unit)? = null

    val focused: Id? get() = (state as? State.Focused)?.note

    /** The New note button (ANNO-11): clears focus and arms; pressed again while armed, cancels. */
    fun newNotePressed() {
        state = if (state == State.Armed) State.Idle else State.Armed
    }

    /** Writing in a note's section, or tapping its clipping or label (ANNO-13). */
    fun focus(note: Id) { state = State.Focused(note) }

    fun clear(@Suppress("UNUSED_PARAMETER") reason: Reason) { state = State.Idle }

    fun targetForNewMark(): Target = when (val s = state) {
        State.Idle -> Target.Standalone
        State.Armed -> Target.CreateNote
        is State.Focused -> Target.Join(s.note)
    }

    /**
     * Follows every applied edit: a note created by the armed mark becomes focused so the user
     * can write straight away; a focused note that an undo removes is no longer focused.
     */
    fun applied(edit: Edit) {
        for (op in edit.ops) when (op) {
            is Op.AddAnnotation -> if (state == State.Armed) state = State.Focused(op.note.id)
            is Op.RemoveAnnotation -> if (focused == op.note.id) state = State.Idle
            is Op.TrashAnnotation -> if (op.to != null && focused == op.note) state = State.Idle
            else -> {}
        }
    }
}

package app.gumpaper.core.edit

import app.gumpaper.core.Id

/**
 * Linear undo and redo for one workspace (SAFE-01 to SAFE-05). Pure bookkeeping: callers apply
 * the returned edit to the document and persist the [Change] it reports in the same save batch,
 * so history on disk always matches the document on disk.
 *
 * Entries are numbered by a sequence that only grows. [maxDepth] bounds how many done steps are
 * kept (SAFE-05; the value comes from device testing, GATE-04). [lastSeq] is the highest number
 * used so far, where that is higher than any in [entries].
 */
class History(val workspace: Id, val maxDepth: Int, entries: List<Entry> = emptyList(), lastSeq: Long = 0) {

    class Entry(val seq: Long, val edit: Edit, val done: Boolean)

    /** What changed in the history, for the store to mirror. */
    sealed interface Change {
        /** Append [entry]; first drop every redo entry and the [trimmed] oldest done entries. */
        class Recorded(val entry: Entry, val droppedRedo: List<Long>, val trimmed: List<Long>) : Change
        class Flipped(val seq: Long, val done: Boolean) : Change
    }

    private val done = ArrayDeque<Entry>()
    private val undone = ArrayDeque<Entry>() // top of redo stack is last
    private var nextSeq = 1L

    init {
        require(maxDepth > 0)
        val sorted = entries.sortedBy { it.seq }
        // A valid stored history is all done entries, then all undone ones.
        val firstUndone = sorted.indexOfFirst { !it.done }
        require(firstUndone < 0 || sorted.drop(firstUndone).none { it.done }) { "history out of order" }
        sorted.filter { it.done }.forEach { done.addLast(it) }
        sorted.filter { !it.done }.asReversed().forEach { undone.addLast(it) }
        nextSeq = maxOf(sorted.lastOrNull()?.seq ?: 0L, lastSeq) + 1
    }

    /** Forgets every step, for after an irreversible disposal (SAFE-12): nothing can undo into it. */
    fun clear() { done.clear(); undone.clear() }

    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()
    val depth get() = done.size

    /** Records a new edit that has just been applied. Clears redo (SAFE-04). */
    fun record(edit: Edit): Change.Recorded {
        require(edit.workspace == workspace) { "edit belongs to another workspace" }
        val dropped = undone.map { it.seq }
        undone.clear()
        val entry = Entry(nextSeq++, edit, true)
        done.addLast(entry)
        val trimmed = ArrayList<Long>()
        while (done.size > maxDepth) trimmed += done.removeFirst().seq
        return Change.Recorded(entry, dropped, trimmed)
    }

    /** The edit to apply to undo the latest step, or null. */
    fun undo(): Pair<Edit, Change.Flipped>? {
        val e = done.removeLastOrNull() ?: return null
        undone.addLast(Entry(e.seq, e.edit, false))
        return e.edit.inverse() to Change.Flipped(e.seq, false)
    }

    /** The edit to apply to redo the latest undone step, or null. */
    fun redo(): Pair<Edit, Change.Flipped>? {
        val e = undone.removeLastOrNull() ?: return null
        done.addLast(Entry(e.seq, e.edit, true))
        return e.edit to Change.Flipped(e.seq, true)
    }
}

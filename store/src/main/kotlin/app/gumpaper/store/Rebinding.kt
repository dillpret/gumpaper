package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleBindingJson
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.NotebookBindingJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Changing a book that is bound (CREATE-12): whatever moves nothing that is printed, written or
 * placed. A change is one step of the book's own undo history, beside its writing, so that undoing
 * always goes back through the book as it really was.
 */
object Rebinding {
    /** Gives a bound Bible the choices of [to]; what would set its text anew or cut into its pages' writing is refused. False when nothing changes. */
    fun change(store: Store, book: Id, to: BibleBinding, now: Long): Boolean {
        val was = BibleBindingJson.decode(bound(store, book))
        require(was.layoutOnly() == to.layoutOnly()) { "the text of a bound Bible stays as it is" }
        val left = blankLeft(to); val right = blankRight(to); val least = Reach.margins(store, book, was)
        require((left >= least.left || left >= blankLeft(was)) && (right >= least.right || right >= blankRight(was))) { "something lies in that margin" }
        return record(store, book, BibleBindingJson.encode(was), BibleBindingJson.encode(to), now)
    }

    /** Gives a bound notebook the choices of [to]; pages too small for what is on them are refused. False when nothing changes. */
    fun change(store: Store, book: Id, to: NotebookBinding, now: Long): Boolean {
        val was = NotebookBindingJson.decode(bound(store, book))
        if (was.widthMm != to.widthMm || was.heightMm != to.heightMm) {
            val least = Reach.pages(store, book, was)
            require((to.widthMm ?: least.width) >= least.width && (to.heightMm ?: least.height) >= least.height) { "the pages are smaller than what is on them" }
        }
        return record(store, book, NotebookBindingJson.encode(was), NotebookBindingJson.encode(to), now)
    }

    /** Blank paper beside the text of a bound Bible, as it is now. */
    fun blankLeft(b: BibleBinding): Double = b.pageLeftMm ?: b.marginLeftMm
    fun blankRight(b: BibleBinding): Double = b.pageRightMm ?: b.marginRightMm

    private fun bound(store: Store, book: Id): String {
        val (options, at) = store.binding(book) ?: error("no such book")
        require(at != null) { "a draft is changed in its own workshop" }
        return options
    }

    private fun record(store: Store, book: Id, was: String, to: String, now: Long): Boolean {
        val stored = parse(bound(store, book)); val old = parse(was); val new = parse(to)
        val keys = (old.keys + new.keys).filter { old[it] != new[it] }
        if (keys.isEmpty()) return false
        val op = Op.SetBinding(book, keys.associateWith { stored[it]?.toString() }, keys.associateWith { new[it]?.toString() })
        val edit = Edit(Id.new(now), book, listOf(op))
        val change = Edits.loadHistory(store, book, Edits.STEPS_KEPT).record(edit)
        store.db.transaction { Edits.apply(store, edit); Edits.record(store, change, book, now) }
        return true
    }

    /** Puts the choices [op] leads to among the book's options; all others stay as they are now. */
    internal fun apply(store: Store, op: Op.SetBinding) {
        val (options, at) = store.binding(op.book) ?: return
        val all = LinkedHashMap<String, JsonElement>(parse(options))
        for ((k, v) in op.to) if (v == null) all.remove(k) else all[k] = Json.parseToJsonElement(v)
        store.putBinding(op.book, JsonObject(all).toString(), at)
        if ("widthMm" in op.to || "heightMm" in op.to) NotebookShelf.binding(store, op.book)?.let { b ->
            store.db.exec("UPDATE surface SET width_mm = ?, height_mm = ? WHERE book_id = ? AND kind = ?", b.surfaceSize?.width, b.surfaceSize?.height, op.book.toBytes(), SurfaceKind.PAGE.code)
        }
    }

    private fun parse(options: String) = Json.parseToJsonElement(options) as JsonObject

    /** The inks written with on a book's own paper: straight [on] surfaces of these kinds, not on what lies there. */
    fun inks(store: Store, book: Id, on: Set<SurfaceKind>): List<BrushStyle> = store.db.query(
        """SELECT DISTINCT m.style_id FROM surface s JOIN ink_portion p ON p.surface_seq = s.seq JOIN mark m ON m.id = p.mark_id
           WHERE s.book_id = ? AND s.kind IN (${on.joinToString(",") { "'${it.code}'" }})""", book.toBytes(),
    ) { Id.fromBytes(it.bytes(0)) }.mapNotNull { store.style(it) }
}

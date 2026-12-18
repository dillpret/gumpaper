package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book

/**
 * The Bibles of the open bag, as the bag views see them (BIBLE-08 to BIBLE-10). Study implements
 * it over the store; every call runs on the UI thread and returns once saved.
 */
interface BibleDesk {
    /** Bound Bibles in the bag, oldest first. */
    fun covers(): List<BookCover>
    fun defaultId(): Id?
    fun setDefault(book: Id)
    /** False for the last Bible in the bag (BIBLE-08). */
    fun canTrash(book: Book): Boolean
    /** Moves [book] to the wastebasket; [newDefault] takes over if it was the default. */
    fun trash(book: Book, newDefault: Id?)
    /** Bibles in the wastebasket, most recently deleted first. */
    fun trashed(): List<BookCover>
    fun restore(book: Id)
    fun dispose(book: Book)
    /** Notes deleted from the bag's Bibles, newest first (SAFE-09, MARGIN-14). */
    fun trashedNotes(): List<NoteEntry>
    /** Brings the note back with the links on its marks that still exist. */
    fun restoreNote(note: NoteEntry)
    fun disposeNote(note: NoteEntry)
    /** CREATE-07: a bound Bible's cover can still change colour and material. */
    fun restyleCover(book: Id, coverArgb: Int? = null, coverMaterial: String? = null) {}
    /** About how many bytes the bag's wastebasket holds (SAFE-10). */
    fun wastebasketBytes(): Long = 0
    /**
     * WU-20, PERF-11: binds a separate copy of [like] and fills it with the heavy test dataset
     * (years of marks and 3,000 notes) for the field trial; real Bibles are never touched.
     * Runs in the background and calls [done] on the main thread with the new Bible, or null.
     */
    fun makeTestBible(like: Book, done: (Book?) -> Unit) { done(null) }
}

/** A deleted note as the wastebasket shows it. */
class NoteEntry(val id: Id, val book: Id, val bookName: String, val argb: Int, val at: Long)

/** How bound Bibles look standing in the bag: cover, spine and page edges. */
object BookArt {
    const val W = 37f
    const val H = 110f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private val r = RectF()

    /** Draws [b] with its top-left corner at ([x], [y]) in face millimetres. */
    fun draw(canvas: Canvas, b: BookCover, x: Float, y: Float) {
        r.set(x + 1.2f, y + 1.6f, x + W + 2.2f, y + H + 1.6f); canvas.drawRoundRect(r, 2.5f, 2.5f, shadow)
        p.color = when (b.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> b.edgeArgb; else -> 0xFFEDE6D6.toInt() }
        r.set(x + 2f, y + 2f, x + W + 2.5f, y + H - 2f); canvas.drawRect(r, p)
        p.color = b.coverArgb
        r.set(x, y, x + W, y + H); canvas.drawRoundRect(r, 2.5f, 2.5f, p)
        p.color = ToolArt.mix(b.coverArgb, 0xFF000000.toInt(), 0.25f)
        r.set(x, y, x + 5f, y + H); canvas.drawRoundRect(r, 2.5f, 2.5f, p)
    }

    /** Where the [i]th Bible stands on the book divider, in face millimetres. */
    fun spot(i: Int, raised: Boolean): RectF {
        val x = 18f + i * 46f; val y = if (raised) 16f else 22f
        return RectF(x, y, x + W + 1f, y + H)
    }
}

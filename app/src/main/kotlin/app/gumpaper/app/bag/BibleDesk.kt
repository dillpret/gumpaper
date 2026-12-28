package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.app.ui.Shade
import app.gumpaper.core.Id
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.BookRow
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Place
import app.gumpaper.text.decor.Decor

/**
 * The Bibles of the open bag, as the bag views see them (BIBLE-08 to BIBLE-10). Study implements
 * it over the store; every call runs on the UI thread and returns once saved.
 */
interface BibleDesk {
    /** Bound Bibles in the bag, oldest first. */
    fun covers(): List<BookCover>
    fun defaultId(): Id?
    /** The papers of the bag's books, to try stationery on (TOOL-02): the open book's first. */
    fun papers(): List<TestPaper> = emptyList()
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

    // ---- Things taken off pages, notes, covers and dividers, and deleted pages (SAFE-08, SAFE-16, SAFE-18) ----

    /** The things that mean something or carry writing, and the pages that weren't blank, newest first. */
    fun takenOff(): List<Kept> = emptyList()
    /** Draws one for its card, on the wastebasket's worker. */
    fun drawTakenOff(t: Kept, w: Int, h: Int, lifePx: Float): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    /** Puts it back in its place, with its notebook first when that is deleted too; nothing when its page is gone ([Kept.stays]). */
    fun putBack(t: Kept) {}
    fun throwAway(things: List<Kept>) {}
    /** CREATE-07: a bound Bible's cover can still change colour and material. */
    fun restyleCover(book: Id, coverArgb: Int? = null, coverMaterial: String? = null) {}
    /** About how many bytes the bag's wastebasket holds (SAFE-10). */
    fun wastebasketBytes(): Long = 0
    /**
     * WU-20, PERF-11: binds a separate copy of [like] and fills it with the heavy test dataset
     * (years of marks and 3,000 notes) for checking speed on heavy data; real Bibles are never touched.
     * Runs in the background and calls [done] on the main thread with the new Bible, or null.
     */
    fun makeTestBible(like: Book, done: (Book?) -> Unit) { done(null) }

    // ---- Extra notebooks share the wastebasket (BAG-02, SAFE-09) ----

    /** Bound notebooks in the bag, oldest first. */
    fun notebooks(): List<BookCover> = emptyList()
    /** Moves a notebook to the wastebasket (its clippings' backlinks hide, CLIP-09). */
    fun trashNotebook(book: Book) {}
    /** CREATE-07: a notebook's cover stays decoratable. */
    fun restyleNotebookCover(book: Id, coverArgb: Int) {}
    /** Live clippings cut from Bible [book] that lie elsewhere (the delete warning says how many, CLIP-11). */
    fun clippingsFrom(book: Id): Int = 0
}

/** A deleted note as the wastebasket shows it. */
class NoteEntry(val id: Id, val book: Id, val bookName: String, val argb: Int, val at: Long)

/** How bound Bibles look standing in the bag: cover, spine and page edges. */
object BookArt {
    /** A cover is two by three, as most books are (owner, 2026-12-23: they were long and narrow). */
    const val W = 64f
    const val H = 96f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private val r = RectF()

    /** A book's thickness: what shows of it standing spine out (BAG-03). */
    const val SPINE_W = 15f

    fun width(b: BookCover) = if (b.spineOut) SPINE_W else W

    /**
     * Draws [b] as it stands, with its top-left corner at ([x], [y]) in face millimetres. On a
     * canvas turned [rotDeg] for it, its shadow still falls the way every other does, further off
     * while it is [lifted].
     */
    fun draw(canvas: Canvas, b: BookCover, x: Float, y: Float, art: DecorArt, face: BagFace? = null, rotDeg: Float = 0f, lifted: Boolean = false) {
        val lift = if (lifted) 2.5f else 0f
        val a = Math.toRadians(-rotDeg.toDouble()); val dx = 1.2f + lift * 0.4f; val dy = 1.6f + lift
        shadowX = (dx * Math.cos(a) - dy * Math.sin(a)).toFloat(); shadowY = (dx * Math.sin(a) + dy * Math.cos(a)).toFloat()
        if (b.spineOut) spine(canvas, b, x, y, art, face) else front(canvas, b, x, y, art, face)
        shadowX = 1.2f; shadowY = 1.6f
    }

    private var shadowX = 1.2f
    private var shadowY = 1.6f

    /** [b]'s spine: its cover's colour rounding away at both sides, with raised bands, its label, ink and whatever is laid on it ([things] while that is being changed). */
    fun spine(canvas: Canvas, b: BookCover, x: Float, y: Float, art: DecorArt, face: BagFace? = null, things: Decor? = null) {
        r.set(x, y, x + SPINE_W + 0.4f, y + H); r.offset(shadowX, shadowY); canvas.drawRoundRect(r, 2.5f, 2.5f, shadow)
        canvas.save(); canvas.translate(x, y); bareSpine(canvas, b)
        val owner = BagInk.spineOf(b.book.id); val ink = face?.shown(owner, b.spineLabel) ?: b.spineLabel
        // The name written for the cover goes on the spine too, until the spine has something of its own.
        if (!b.label.isEmpty && b.label.space == LabelInk.Space.STRIP && !ink.hasInk && b.spineDecor == null) {
            canvas.save(); canvas.translate(SPINE_W / 2, H / 2); canvas.rotate(90f)
            val half = 25f; val high = half * 2 * LabelInk.H / LabelInk.W / 2
            val hh = high.coerceAtMost(SPINE_W / 2 - 2f)
            p.color = PLATE; r.set(-half, -hh, half, hh); canvas.drawRoundRect(r, 1.2f, 1.2f, p)
            r.inset(1f, 0.6f); LabelArt.draw(canvas, b.label, RectF(r))
            canvas.restore()
        }
        r.set(0f, 0f, SPINE_W, H); canvas.clipRect(r)
        val on = DecorArt.Worn(owner, SPINE_W, H, 2.2f, b.coverArgb, DecorArt.stampOf(ink), shade = rounding(b.coverArgb)) { c -> bareSpine(c, b); drawBase(c, ink, face) }
        worn(canvas, on, ink, things ?: face?.shown(owner, b.spineDecor) ?: art.decor(owner, b.spineDecor), art, face)
        canvas.restore()
    }

    private fun bareSpine(canvas: Canvas, b: BookCover) {
        p.color = b.coverArgb; r.set(0f, 0f, SPINE_W, H); canvas.drawRoundRect(r, 2.2f, 2.2f, p)
        p.shader = rounding(b.coverArgb); canvas.drawRoundRect(r, 2.2f, 2.2f, p); p.shader = null
        for (at in BANDS) {
            p.color = 0x40000000; canvas.drawRect(0f, at + 0.7f, SPINE_W, at + 1.3f, p)
            p.color = 0x2EFFFFFF; canvas.drawRect(0f, at - 0.7f, SPINE_W, at - 0.1f, p)
        }
    }

    /** The shade of a spine rounding away at both sides. */
    private fun rounding(argb: Int): Shader {
        val dark = Shade.mix(argb, 0xFF000000.toInt(), 0.42f) and 0xFFFFFF; val light = 0xFFFFFF
        return LinearGradient(0f, 0f, SPINE_W, 0f, intArrayOf(dark or 0xB0000000.toInt(), dark or 0x20000000, light or 0x26000000, dark or 0x10000000, dark or 0xC0000000.toInt()),
            floatArrayOf(0f, 0.22f, 0.4f, 0.7f, 1f), Shader.TileMode.CLAMP)
    }

    private fun drawBase(canvas: Canvas, ink: LabelInk, face: BagFace?) = face?.drawBase(canvas, ink) ?: ink.strokes.forEach { LabelArt.stroke(canvas, it) }

    private fun worn(canvas: Canvas, on: DecorArt.Worn, ink: LabelInk, decor: Decor, art: DecorArt, face: BagFace?) {
        if (face != null) { face.drawWorn(canvas, on, ink, decor); return }
        drawBase(canvas, ink, null); art.draw(canvas, on, decor, 4f)
    }

    /** Where a spine's raised bands cross it, clear of the title between them. */
    private val BANDS = floatArrayOf(7f, 12f, H - 12f, H - 7f)

    /** [b] standing front out, with whatever is laid on it ([things] while that is being changed). */
    fun front(canvas: Canvas, b: BookCover, x: Float, y: Float, art: DecorArt, face: BagFace? = null, things: Decor? = null) {
        r.set(x, y, x + W + 1f, y + H); r.offset(shadowX, shadowY); canvas.drawRoundRect(r, 2.5f, 2.5f, shadow)
        p.color = when (b.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> b.edgeArgb; else -> 0xFFEDE6D6.toInt() }
        r.set(x + 2f, y + 2f, x + W + 2.5f, y + H - 2f); canvas.drawRect(r, p)
        // Ink written straight on the cover, in cover millimetres (owner, 2026-12-19).
        val label = face?.shown(b.book.id, b.label) ?: b.label
        val ink = if (label.space == LabelInk.Space.OBJECT) label else LabelInk.BLANK
        canvas.save(); canvas.translate(x, y); bareFront(canvas, b, label)
        r.set(0f, 0f, W, H); canvas.clipRect(r)
        val on = DecorArt.Worn(b.book.id, W, H, 2.5f, b.coverArgb, DecorArt.stampOf(label)) { c -> bareFront(c, b, label); drawBase(c, ink, face) }
        worn(canvas, on, ink, things ?: face?.shown(b.book.id, b.decor) ?: art.decor(b.book.id, b.decor), art, face)
        canvas.restore()
    }

    private fun bareFront(canvas: Canvas, b: BookCover, label: LabelInk) {
        p.color = b.coverArgb
        r.set(0f, 0f, W, H); canvas.drawRoundRect(r, 2.5f, 2.5f, p)
        p.color = Shade.mix(b.coverArgb, 0xFF000000.toInt(), 0.25f)
        r.set(0f, 0f, 5f, H); canvas.drawRoundRect(r, 2.5f, 2.5f, p)
        if (label.space == LabelInk.Space.STRIP && !label.isEmpty) bookplate(canvas, b, 0f, 0f)
    }

    /** Paper for the name plate on a cover: a cream label pasted on, so any ink reads on any cover. */
    const val PLATE = 0xFFF6EEDA.toInt()

    /**
     * The name written on the cover (BAG-17): a small paper plate pasted on the front, a third of
     * the way down, with the handwriting fitted into it, so two Bibles never look the same.
     */
    private fun bookplate(canvas: Canvas, b: BookCover, x: Float, y: Float) {
        val left = x + 8.5f; val right = x + W - 3.5f
        val h = (right - left) * LabelInk.H / LabelInk.W + 3f
        val top = y + 20f
        p.color = 0x33000000; r.set(left + 0.4f, top + 0.6f, right + 0.4f, top + h + 0.6f); canvas.drawRoundRect(r, 1.6f, 1.6f, p)
        p.color = PLATE; r.set(left, top, right, top + h); canvas.drawRoundRect(r, 1.6f, 1.6f, p)
        p.color = 0x22000000; p.style = Paint.Style.STROKE; p.strokeWidth = 0.25f
        r.inset(0.9f, 0.9f); canvas.drawRoundRect(r, 1f, 1f, p); p.style = Paint.Style.FILL
        r.inset(0.6f, 0.6f); LabelArt.draw(canvas, b.label, r)
    }

    /** The ink of a cover's [label] in the cover's own millimetres, where a name on the plate stands (BAG-17). */
    fun inkOn(label: LabelInk): LabelInk = label.toObject(10f, 21.5f, W - 5f, 21.5f + (W - 12f) * LabelInk.H / LabelInk.W)
}

/** A book lying in the open bag: [place] is the middle of its top edge on the divider, turned about that point like a tool. */
class BagBook(val cover: BookCover, val place: Place) {
    val id: Id get() = cover.book.id
    val wMm: Float get() = BookArt.width(cover)
    /** The upright outline of the book as it lies. */
    val box: RectF get() = Arrange.turnedBox(place.xMm, place.yMm, wMm.toDouble(), BookArt.H.toDouble(), place.rotDeg).let { RectF(it.minX.toFloat(), it.minY.toFloat(), it.maxX.toFloat(), it.maxY.toFloat()) }

    /** A face point in the cover's (or spine's) own millimetres, from its top-left corner. */
    fun local(mx: Float, my: Float): FloatArray {
        val (x, y) = Arrange.toLocal(place.xMm, place.yMm, place.rotDeg, mx.toDouble(), my.toDouble())
        return floatArrayOf(x.toFloat() + wMm / 2, y.toFloat())
    }

    fun contains(mx: Float, my: Float): Boolean = local(mx, my).let { it[0] in 0f..wMm + 1f && it[1] in 0f..BookArt.H }

    /** Draws it at [at], where it lies unless it is being carried. */
    fun draw(canvas: Canvas, face: BagFace, at: Place = place, lifted: Boolean = false) {
        canvas.save(); canvas.translate(at.xMm.toFloat(), at.yMm.toFloat() - if (lifted) 2.5f else 0f); canvas.rotate(at.rotDeg)
        BookArt.draw(canvas, cover, -wMm / 2, 0f, face.art.decor, face, at.rotDeg, lifted)
        canvas.restore()
    }

    companion object {
        /** How far the book open in study is raised. */
        private const val RAISE = 6.0

        fun standing(b: BookCover) = BookRow.Standing(b.book.id, b.book.kind == BookKind.NOTEBOOK, BookArt.width(b).toDouble(), b.spineOut)

        /** The books of [covers] on [divider], the topmost last (BAG-02, BAG-18); with [raise] the one open in study a little higher. */
        fun on(contents: BagContents, divider: Id?, covers: List<BookCover>, raise: Boolean = false): List<BagBook> {
            if (divider == null) return emptyList()
            val by = covers.associateBy { it.book.id }
            return BookRow.on(contents, divider, covers.map(::standing), BookArt.H.toDouble(), BagFace.FACE_W).map { (s, p) ->
                val b = by.getValue(s.book)
                BagBook(b, if (raise && b.open) p.copy(yMm = p.yMm - RAISE) else p)
            }
        }
    }
}

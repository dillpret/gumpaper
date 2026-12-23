package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Place
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Where a book lies in the bag once it has been moved or turned (BAG-02, BAG-03): its [place] is
 * the middle of its top edge, like a tool's, and a book with a higher [order] lies over the
 * others. Kept in the label table under [BagInk.placeOf] the book.
 */
data class BookPlace(val place: Place, val order: Int) {
    fun encode(): ByteArray = ByteBuffer.allocate(BYTES)
        .putLong(place.divider.hi).putLong(place.divider.lo).putDouble(place.xMm).putDouble(place.yMm).putFloat(place.rotDeg).putInt(order).array()

    companion object {
        private const val BYTES = 40
        fun decode(bytes: ByteArray?): BookPlace? {
            if (bytes == null || bytes.size != BYTES) return null
            val b = ByteBuffer.wrap(bytes)
            return BookPlace(Place(Id.of(b.long, b.long), b.double, b.double, b.float), b.int)
        }
    }
}

/** Lays out the books on a divider: moved ones where they were put, the rest in a row (BAG-04, BAG-18). */
object BookRow {
    /** A book standing in the bag, [wMm] wide as it stands now. */
    class Standing(val book: Id, val notebook: Boolean, val wMm: Double, val spineOut: Boolean)

    private const val LEFT = 18.0
    private const val TOP = 22.0
    private const val GAP = 9.0
    private const val SPINE_GAP = 2.0
    private const val EDGE = 6.0
    /** How far each book steps down over the last once the row is full. */
    private const val STEP = 9.0

    /** Which divider [b] is on: where it was put, or its own kind's while that is gone or it was never moved. */
    fun dividerOf(c: BagContents, b: Standing): Id? = put(c, b)?.place?.divider ?: if (b.notebook) c.notebookDivider else c.bibleDivider

    private fun put(c: BagContents, b: Standing): BookPlace? = c.bookPlace(b.book)?.takeIf { p -> c.divider(p.place.divider)?.let { it.trashedAt == null } == true }

    /** Those of [books] on [divider] and where, the topmost last; all [hMm] tall, on a face [faceW] wide. */
    fun on(c: BagContents, divider: Id, books: List<Standing>, hMm: Double, faceW: Double): List<Pair<Standing, Place>> {
        val here = books.filter { dividerOf(c, it) == divider }
        val (moved, row) = here.partition { put(c, it) != null }
        val placed = moved.map { it to put(c, it)!! }.sortedBy { it.second.order }
        val taken = placed.map { (b, p) -> Arrange.turnedBox(p.place.xMm, p.place.yMm, b.wMm, hMm, p.place.rotDeg) }.toMutableList()
        return stand(divider, row, taken, hMm, faceW) + placed.map { (b, p) -> b to p.place }
    }

    /** A clear place in the row on [divider] for [book], beside those of [others] that are there. */
    fun freeOn(c: BagContents, divider: Id, book: Standing, others: List<Standing>, hMm: Double, faceW: Double): Place {
        val taken = on(c, divider, others.filter { it.book != book.book }, hMm, faceW).map { (b, p) -> Arrange.turnedBox(p.xMm, p.yMm, b.wMm, hMm, p.rotDeg) }
        return stand(divider, listOf(book), taken.toMutableList(), hMm, faceW).single().second
    }

    private fun stand(divider: Id, row: List<Standing>, taken: MutableList<MmRect>, h: Double, faceW: Double): List<Pair<Standing, Place>> {
        var x = LEFT; var over = 0; var last: Standing? = null
        return row.map { b ->
            // Spines stand close together, covers with room round them.
            last?.let { x += if (it.spineOut && b.spineOut) SPINE_GAP else GAP }
            last = b
            while (true) { val hit = taken.firstOrNull { it.minX < x + b.wMm && it.maxX > x && it.minY < TOP + h && it.maxY > TOP } ?: break; x = max(x, hit.maxX) + GAP }
            if (x + b.wMm <= faceW - EDGE) (b to Place(divider, x + b.wMm / 2, TOP)).also { x += b.wMm }
            else {
                // No room left: it lies over the others, a step down and along from the last.
                over++
                b to Place(divider, LEFT + (over * STEP) % (faceW - LEFT - EDGE - b.wMm) + b.wMm / 2, TOP + (over % 4) * STEP)
            }
        }
    }
}

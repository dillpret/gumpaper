package app.gumpaper.core.bag

// Spec: BAG-02, BAG-03, BAG-04, BAG-18

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Place
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookPlacesTest {
    private val bag = Id.new()
    private fun divider(icon: String, order: String) = Divider(Id.new(), bag, order, 0, icon, 0f, 1L)
    private val bibles = divider("book", "a"); private val notebooks = divider("notebook", "b"); private val pens = divider("pen", "c")
    private val c = BagContents(bag, listOf(bibles, notebooks, pens), emptyList(), emptyList())
    private fun cover(notebook: Boolean = false) = BookRow.Standing(Id.new(), notebook, W, false)
    private fun on(d: Divider, books: List<BookRow.Standing>) = BookRow.on(c, d.id, books, H, FACE)
    private fun put(b: BookRow.Standing, d: Divider, x: Double, y: Double, rot: Float = 0f, order: Int = 1) =
        c.apply(Op.SetLabel(bag, BagInk.placeOf(b.book), c.labelBytes(BagInk.placeOf(b.book)), BookPlace(Place(d.id, x, y, rot), order).encode()))

    @Test fun aPlaceComesBackAsItWasKept() {
        val p = BookPlace(Place(pens.id, 12.5, 30.25, 270f), 7)
        assertEquals(p, BookPlace.decode(p.encode())); assertNull(BookPlace.decode(null)); assertNull(BookPlace.decode(byteArrayOf(1)))
    }

    @Test fun booksNeverMovedStandInARowOnTheirKindsDivider() {
        val a = cover(); val b = cover(); val n = cover(notebook = true)
        assertEquals(listOf(18 + W / 2, 18 + W + 9 + W / 2), on(bibles, listOf(a, b, n)).map { it.second.xMm })
        assertEquals(listOf(n), on(notebooks, listOf(a, b, n)).map { it.first })
    }

    @Test fun aMovedBookIsWhereItWasPutAndOnTopInTheOrderTheyWereMoved() {
        val a = cover(); val b = cover(); val d = cover(); val all = listOf(a, b, d)
        put(a, pens, 100.0, 20.0, 90f, order = 2); put(b, pens, 110.0, 30.0, order = 1)
        assertEquals(listOf(b, a), on(pens, all).map { it.first }); assertEquals(90f, on(pens, all).last().second.rotDeg)
        assertEquals(listOf(d), on(bibles, all).map { it.first })
    }

    @Test fun aBookGoesHomeWhileItsDividerIsThrownAwayAndBackWhenItReturns() {
        val a = cover(); put(a, pens, 100.0, 20.0)
        c.apply(Op.SetDivider(pens, pens.copy(trashedAt = 5L)))
        assertEquals(1, on(bibles, listOf(a)).size); assertTrue(on(pens, listOf(a)).isEmpty())
        c.apply(Op.SetDivider(pens.copy(trashedAt = 5L), pens))
        assertEquals(100.0, on(pens, listOf(a)).single().second.xMm)
    }

    @Test fun aNewBookStandsClearOfTheOthersAndAFullRowStaysOnTheFace() {
        val a = cover(); val b = cover(); put(a, bibles, 18 + W / 2, 22.0)
        fun box(p: Place) = Arrange.turnedBox(p.xMm, p.yMm, W, H, p.rotDeg)
        val (first, second) = on(bibles, listOf(a, b)).let { l -> box(l.first { it.first == a }.second) to box(l.first { it.first == b }.second) }
        assertTrue(second.minX > first.maxX)
        val many = List(9) { cover() }; val spots = on(bibles, many).map { box(it.second) }
        assertTrue(spots.all { it.minX >= 0 && it.maxX <= FACE && it.minY >= 0 && it.maxY <= 150.0 }, "$spots")
        assertEquals(9, spots.map { it.minX to it.minY }.toSet().size, "none quite hides another")
        assertTrue(BookRow.freeOn(c, bibles.id, b, listOf(a, b), H, FACE).xMm > 18 + W)
    }

    private companion object { const val W = 64.0; const val H = 96.0; const val FACE = 250.0 }
}

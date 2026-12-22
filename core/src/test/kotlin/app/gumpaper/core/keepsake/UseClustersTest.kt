package app.gumpaper.core.keepsake

// Spec: TAG-09

import app.gumpaper.core.MmRect
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UseClustersTest {
    private fun box(x: Double, y: Double, w: Double = 20.0, h: Double = 2.0) = MmRect(x, y, x + w, y + h)

    @Test fun nearbyUsesAreOneResultAndFarOnesAreNot() {
        assertEquals(listOf(listOf(0, 1), listOf(2)), UseClusters.group(listOf(box(10.0, 10.0), box(40.0, 18.0), box(10.0, 80.0))))
        assertEquals(listOf(listOf(0), listOf(1)), UseClusters.group(listOf(box(0.0, 10.0), box(90.0, 10.0))), "apart sideways")
        assertEquals(emptyList<List<Int>>(), UseClusters.group(emptyList()))
    }

    @Test fun aBusyPageGivesSeveralReadableResults() {
        val lines = (0 until 60).map { box(10.0, it * 7.0, 80.0) }
        val groups = UseClusters.group(lines)
        assertTrue(groups.size in 4..8, "${groups.size}")
        for (g in groups) assertTrue(g.map { lines[it] }.reduce(MmRect::union).height <= UseClusters.MAX_H_MM)
        assertEquals(lines.indices.toList(), groups.flatten().sorted())
    }

    @Test fun oneLongMarkTakesWhatIsBesideIt() {
        assertEquals(1, UseClusters.group(listOf(box(5.0, 0.0, 2.0, 200.0), box(10.0, 100.0))).size)
    }

    @Test fun theOrderTheyWereMadeInDoesNotMatter() {
        val r = Random(4)
        val boxes = List(200) { box(r.nextDouble(200.0), r.nextDouble(900.0), 5 + r.nextDouble(40.0), 1 + r.nextDouble(10.0)) }
        val order = boxes.indices.shuffled(r)
        fun sets(g: List<List<Int>>, name: (Int) -> Int) = g.map { it.map(name).toSet() }
        assertEquals(sets(UseClusters.group(boxes)) { it }, sets(UseClusters.group(order.map { boxes[it] })) { order[it] })
    }
}

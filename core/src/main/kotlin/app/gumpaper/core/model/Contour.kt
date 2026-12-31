package app.gumpaper.core.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Outlines found from filled areas: a white border round a freehand cut or a cut-out sticker
 * (Section 9.2 die-cut border, OBJECT-19 print border), and the edge of a picture's own
 * transparent parts. Worked out on a small grid, so odd shapes never cross themselves.
 */
object Contour {
    private const val GRID = 320

    /** [o] grown outwards by [mm] on every side, holes smaller than that closed. */
    fun grown(o: Outline, mm: Double): Outline {
        val b = o.bounds.outset(mm + 1.0)
        val cell = max(b.width, b.height) / GRID
        val w = ceil(b.width / cell).toInt() + 1; val h = ceil(b.height / cell).toInt() + 1
        val inside = BooleanArray(w * h)
        // Fill by scanline: one pass over the edges per row, not a test per cell.
        val xs = ArrayList<Double>()
        for (j in 0 until h) {
            val y = b.minY + j * cell
            xs.clear()
            for (r in o.rings) {
                val n = r.size / 2
                for (i in 0 until n) {
                    val k = (i + 1) % n
                    val y0 = r[2 * i + 1]; val y1 = r[2 * k + 1]
                    if ((y0 > y) != (y1 > y)) xs += r[2 * i] + (y - y0) / (y1 - y0) * (r[2 * k] - r[2 * i])
                }
            }
            xs.sort()
            for (p in 0 until xs.size - 1 step 2) {
                val from = ceil((xs[p] - b.minX) / cell).toInt().coerceAtLeast(0); val to = ((xs[p + 1] - b.minX) / cell).toInt().coerceAtMost(w - 1)
                for (i in from..to) inside[j * w + i] = true
            }
        }
        val rings = around(inside, w, h, (mm / cell).toFloat()).map { r -> DoubleArray(r.size) { i -> r[i] * cell + if (i % 2 == 0) b.minX else b.minY } }
        return if (rings.isEmpty()) o else Outline(rings)
    }

    /**
     * The edge of the solid part of a picture given its [alpha] (0..255, [w] by [h]), grown by
     * [border] pixels, as rings in pixels; empty when the picture is clear everywhere. Specks
     * and pinholes under a few pixels are dropped.
     */
    fun ofAlpha(alpha: IntArray, w: Int, h: Int, border: Float): List<DoubleArray> {
        // A clear margin all round, so shapes that touch the picture's edge still close.
        val m = ceil(border).toInt() + 2
        val pw = w + 2 * m; val ph = h + 2 * m
        val rings = if (border < 0.5f) {
            val f = FloatArray(pw * ph)
            for (y in 0 until h) for (x in 0 until w) f[(y + m) * pw + x + m] = alpha[y * w + x] / 255f
            trace(f, pw, ph, 0.5f)
        } else {
            val inside = BooleanArray(pw * ph)
            for (y in 0 until h) for (x in 0 until w) inside[(y + m) * pw + x + m] = alpha[y * w + x] >= 128
            around(inside, pw, ph, border)
        }
        // Pixel centres to pixel edges.
        return rings.map { r -> DoubleArray(r.size) { i -> r[i] - m + 0.5 } }
    }

    /**
     * [rings] without holes, and without the pieces inside those holes: a drawn face is one
     * sticker with paper behind it, not a ring with two loose eyes.
     */
    fun outside(rings: List<DoubleArray>): List<DoubleArray> =
        rings.filter { r -> rings.none { it !== r && Outline(listOf(it)).contains(r[0], r[1]) } }

    /**
     * What is drawn in a picture with this [alpha] together with everything it goes round, as rings
     * in pixels. A line that all but meets itself, up to [gap] pixels apart, goes round its inside
     * too: hardly anyone closes a heart exactly (TOOL-15). The rest of its edge stays as drawn.
     */
    fun around(alpha: IntArray, w: Int, h: Int, gap: Float): List<DoubleArray> {
        val m = ceil(gap).toInt() + 2; val pw = w + 2 * m; val ph = h + 2 * m
        val f = FloatArray(pw * ph); val solid = BooleanArray(pw * ph)
        for (y in 0 until h) for (x in 0 until w) { val i = (y + m) * pw + x + m; f[i] = alpha[y * w + x] / 255f; solid[i] = f[i] >= 0.5f }
        val near = distance(solid, pw, ph)
        // What the outside can't reach once every line is that much wider is inside; it then grows back to the line.
        val open = flood(BooleanArray(pw * ph) { near[it] > gap / 2 }, pw, ph)
        val inside = BooleanArray(pw * ph) { near[it] > gap / 2 && !open[it] }
        if (inside.any { it }) { val back = distance(inside, pw, ph); for (i in f.indices) if (back[i] <= gap / 2 + 0.7f) f[i] = 1f }
        return outside(trace(f, pw, ph, 0.5f)).map { r -> DoubleArray(r.size) { i -> r[i] - m + 0.5 } }
    }

    /** The cells of [free] that can be reached from the first one, side by side. */
    private fun flood(free: BooleanArray, w: Int, h: Int): BooleanArray {
        val seen = BooleanArray(free.size); val next = IntArray(free.size); var n = 0
        fun reach(i: Int) { if (free[i] && !seen[i]) { seen[i] = true; next[n++] = i } }
        reach(0); var at = 0
        while (at < n) { val i = next[at++]; val x = i % w; if (x > 0) reach(i - 1); if (x < w - 1) reach(i + 1); if (i >= w) reach(i - w); if (i < w * (h - 1)) reach(i + w) }
        return seen
    }

    /** Rings at [reach] cells outside the filled cells. */
    private fun around(inside: BooleanArray, w: Int, h: Int, reach: Float): List<DoubleArray> {
        val d = distance(inside, w, h)
        // Falls with distance, so "at least the level" is the inside of the ring.
        val f = FloatArray(d.size) { -d[it] }
        return trace(f, w, h, -reach)
    }

    /** Distance in cells from each cell to the nearest filled one (exact, two passes). */
    private fun distance(inside: BooleanArray, w: Int, h: Int): FloatArray {
        val far = 1e12
        val g = DoubleArray(w * h) { if (inside[it]) 0.0 else far }
        val n = max(w, h)
        val f = DoubleArray(n); val v = IntArray(n); val z = DoubleArray(n + 1); val out = DoubleArray(n)
        fun line(len: Int, get: (Int) -> Double, set: (Int, Double) -> Unit) {
            for (i in 0 until len) f[i] = get(i)
            var k = 0; v[0] = 0; z[0] = -Double.MAX_VALUE; z[1] = Double.MAX_VALUE
            for (q in 1 until len) {
                var s: Double
                while (true) {
                    val p = v[k]
                    s = ((f[q] + q.toDouble() * q) - (f[p] + p.toDouble() * p)) / (2.0 * (q - p))
                    if (s <= z[k] && k > 0) k-- else break
                }
                if (s <= z[k]) s = z[k]
                k++; v[k] = q; z[k] = s; z[k + 1] = Double.MAX_VALUE
            }
            k = 0
            for (q in 0 until len) { while (z[k + 1] < q) k++; val p = v[k]; out[q] = (q - p).toDouble() * (q - p) + f[p] }
            for (i in 0 until len) set(i, out[i])
        }
        for (x in 0 until w) line(h, { g[it * w + x] }, { i, d -> g[i * w + x] = d })
        for (y in 0 until h) line(w, { g[y * w + it] }, { i, d -> g[y * w + i] = d })
        return FloatArray(w * h) { sqrt(g[it]).toFloat() }
    }

    /** Marching squares: closed rings where field [f] crosses [level], in cell units. */
    fun trace(f: FloatArray, w: Int, h: Int, level: Float): List<DoubleArray> {
        // Each crossing sits on a grid edge: horizontal edges 2*i, vertical edges 2*i+1.
        val next = HashMap<Int, IntArray>()
        fun link(a: Int, b: Int) {
            next.getOrPut(a) { intArrayOf(-1, -1) }.let { if (it[0] < 0) it[0] = b else it[1] = b }
            next.getOrPut(b) { intArrayOf(-1, -1) }.let { if (it[0] < 0) it[0] = a else it[1] = a }
        }
        for (y in 0 until h - 1) for (x in 0 until w - 1) {
            val i = y * w + x
            val a = f[i] >= level; val b = f[i + 1] >= level; val c = f[i + w + 1] >= level; val d = f[i + w] >= level
            val top = 2 * i; val right = 2 * (i + 1) + 1; val bottom = 2 * (i + w); val left = 2 * i + 1
            val cut = ArrayList<Int>(4)
            if (a != b) cut += top; if (b != c) cut += right; if (c != d) cut += bottom; if (d != a) cut += left
            when (cut.size) {
                2 -> link(cut[0], cut[1])
                // A saddle: the middle says which corners belong together.
                4 -> if (((f[i] + f[i + 1] + f[i + w] + f[i + w + 1]) / 4 >= level) == a) { link(top, right); link(bottom, left) } else { link(top, left); link(bottom, right) }
            }
        }
        fun point(e: Int, out: ArrayList<Double>) {
            val i = e / 2; val x = i % w; val y = i / w
            val j = if (e % 2 == 0) i + 1 else i + w
            val t = ((level - f[i]) / (f[j] - f[i])).coerceIn(0f, 1f).toDouble()
            if (e % 2 == 0) { out += x + t; out += y.toDouble() } else { out += x.toDouble(); out += y + t }
        }
        val rings = ArrayList<DoubleArray>()
        val seen = HashSet<Int>()
        for (start in next.keys) {
            if (start in seen) continue
            val pts = ArrayList<Double>()
            var prev = -1; var cur = start
            while (seen.add(cur)) {
                point(cur, pts)
                val n = next.getValue(cur)
                val go = if (n[0] != prev) n[0] else n[1]
                prev = cur; cur = if (go < 0) break else go
            }
            val ring = simplify(pts.toDoubleArray(), 0.35)
            if (ring.size >= 6 && spread(ring) > 3.0) rings += ring
        }
        return rings.sortedByDescending(::spread)
    }

    private fun spread(r: DoubleArray): Double {
        val o = Outline(listOf(r)).bounds
        return hypot(o.width, o.height)
    }

    /** Douglas-Peucker on a closed ring: drops points nearer than [tol] to the line past them. */
    fun simplify(r: DoubleArray, tol: Double): DoubleArray {
        val n = r.size / 2
        if (n < 8) return r
        val keep = BooleanArray(n)
        // Two far-apart anchors close the ring.
        var far = 0; var best = -1.0
        for (i in 1 until n) { val d = hypot(r[2 * i] - r[0], r[2 * i + 1] - r[1]); if (d > best) { best = d; far = i } }
        keep[0] = true; keep[far] = true
        val stack = ArrayDeque<Pair<Int, Int>>(); stack += 0 to far; stack += far to n
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            val ax = r[2 * a]; val ay = r[2 * a + 1]; val bi = b % n; val bx = r[2 * bi]; val by = r[2 * bi + 1]
            val dx = bx - ax; val dy = by - ay; val l = hypot(dx, dy)
            var worst = tol; var at = -1
            for (i in a + 1 until b) {
                val px = r[2 * i] - ax; val py = r[2 * i + 1] - ay
                val d = if (l < 1e-9) hypot(px, py) else abs(px * dy - py * dx) / l
                if (d > worst) { worst = d; at = i }
            }
            if (at >= 0) { keep[at] = true; stack += a to at; stack += at to b }
        }
        val out = DoubleArray(keep.count { it } * 2); var k = 0
        for (i in 0 until n) if (keep[i]) { out[k++] = r[2 * i]; out[k++] = r[2 * i + 1] }
        return out
    }
}

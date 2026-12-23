package app.gumpaper.app

import kotlin.math.sin

/** Plain joined-looking handwriting as pen paths, so pictures show words rather than scribbles. */
object Handwriting {
    // Each letter's strokes on a grid where 0 is the line written on, 4 the top of a small letter
    // and 7 the top of a tall one; the first number is the letter's width.
    private val letters: Map<Char, Pair<Float, List<String>>> = mapOf(
        'a' to (3.6f to listOf("3 3.2 2 4 .8 3.2 .5 1.6 1.2 .2 2.4 .8 3 3 3.1 3.8 3 1 3.5 .1")),
        'b' to (3.4f to listOf("1 7 .7 4 .6 .3 .8 2.6 1.9 3.9 3 2.9 2.8 .9 1.6 0 .7 .7")),
        'c' to (3f to listOf("2.8 3.4 1.9 4 .7 3 .5 1.2 1.4 .1 2.8 .7")),
        'd' to (3.6f to listOf("2.9 3.2 1.9 3.9 .7 3 .5 1.3 1.3 .1 2.5 .9 3.1 3.6 3.2 7 3 2 3.5 .1")),
        'e' to (3.1f to listOf("0.5 1.9 2 2.3 2.7 3.2 1.8 4 .7 3 .5 1.3 1.4 .1 2.8 .8")),
        'f' to (2.6f to listOf("2.6 6.6 1.8 7 1.2 5.8 1.1 3 1 0", ".2 3.7 2.2 3.9")),
        'g' to (3.4f to listOf("2.9 3.2 1.9 4 .7 3.1 .6 1.6 1.4 .5 2.5 1.2 3 3.6 2.9 .5 2.5 -2 1.4 -2.7 .4 -2")),
        'h' to (3.5f to listOf("1 7 .8 4 .6 0 .9 2.4 1.9 3.9 2.8 3.2 2.8 1.2 3.3 .1")),
        'i' to (1.6f to listOf(".8 3.8 .7 1.4 1.4 .1", ".9 5.3 1 5.4")),
        'k' to (3.2f to listOf("1 7 .7 3 .6 0", "2.8 3.8 1 1.9 1.8 1.4 3 .1")),
        'l' to (1.7f to listOf("1 7 .8 3 .8 .8 1.5 .1")),
        'm' to (5f to listOf(".6 3.8 .6 0 .9 2.6 1.7 3.9 2.4 3 2.4 .1 2.7 2.6 3.5 3.9 4.2 3 4.2 1 4.7 .1")),
        'n' to (3.4f to listOf(".6 3.8 .6 0 .9 2.5 1.8 3.9 2.7 3.1 2.7 1.1 3.2 .1")),
        'o' to (3.3f to listOf("1.9 3.9 .8 3.2 .5 1.6 1.4 .1 2.6 .9 2.8 2.7 1.9 3.9 2.3 3.6")),
        'p' to (3.4f to listOf(".7 3.8 .7 0 .5 -2.7 .8 1.6 1.4 3.6 2.5 3.8 3 2.4 2.3 .4 .9 .6")),
        'r' to (2.6f to listOf(".6 3.8 .6 0 .8 2.4 1.5 3.7 2.5 3.8")),
        's' to (2.7f to listOf("2.4 3.4 1.4 4 .6 3.1 1.4 2.1 2.3 1.1 1.4 0 .4 .5")),
        't' to (2.5f to listOf("1.3 6 1.1 2.4 1.3 .3 2.3 .4", ".2 4 2.3 4.1")),
        'u' to (3.5f to listOf(".6 3.8 .5 1.4 1.3 .1 2.4 .9 2.9 3.8 2.8 1.1 3.4 .1")),
        'v' to (3f to listOf(".5 3.8 1.5 .1 2.8 3.9")),
        'w' to (4.4f to listOf(".5 3.8 1.3 .1 2.3 3.2 3.1 .1 4.1 3.9")),
        'y' to (3.4f to listOf(".6 3.8 .8 1.6 1.6 .9 2.6 1.8", "2.9 3.8 2.6 .5 1.8 -2.2 .6 -2.5")),
        'S' to (3.8f to listOf("3.4 6.2 2 7 .7 5.8 1.7 3.9 3.1 2.5 2.4 .5 1 0 .3 .8")),
        'N' to (4.6f to listOf(".6 0 .8 6.9 2.4 3.4 3.9 0 4.1 6.9")),
        'H' to (4.4f to listOf(".7 7 .7 0", "3.7 7 3.6 0", ".6 3.6 3.8 3.7")),
        ',' to (1.6f to listOf(".9 .5 .5 -.9")), '\'' to (1.3f to listOf(".8 6.8 .6 5.8")),
    )

    /** [text] with small letters [xHeight] tall, written along [y] from [x]: one list of points per pen stroke. */
    fun strokes(text: String, x: Float, y: Float, xHeight: Float): List<List<FloatArray>> {
        val u = xHeight / 4f; var at = x; val out = ArrayList<List<FloatArray>>()
        text.forEachIndexed { n, ch ->
            if (ch == ' ') { at += 2.6f * u; return@forEachIndexed }
            val (w, strokes) = letters[ch] ?: error("no letter '$ch'")
            val drop = sin(n * 1.7f) * 0.18f * u // a hand never keeps quite to the line
            for (s in strokes) {
                val p = s.trim().split(' ').map { it.toFloat() }.chunked(2).map { (a, b) -> floatArrayOf(at + (a + b * 0.12f) * u, y - b * u + drop) }
                out += smooth(p)
            }
            at += (w + 0.45f) * u
        }
        return out
    }

    /** Points close together along a smooth curve through [p]. */
    private fun smooth(p: List<FloatArray>): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (i in 0 until p.size - 1) {
            val a = p[maxOf(i - 1, 0)]; val b = p[i]; val c = p[i + 1]; val d = p[minOf(i + 2, p.size - 1)]
            for (k in 0 until 6) {
                val t = k / 6f
                out += FloatArray(2) { j -> 0.5f * (2 * b[j] + (c[j] - a[j]) * t + (2 * a[j] - 5 * b[j] + 4 * c[j] - d[j]) * t * t + (3 * b[j] - a[j] - 3 * c[j] + d[j]) * t * t * t) }
            }
        }
        return out + p.last()
    }
}

package app.gumpaper.core.debug

import java.util.Locale

/**
 * Notes exactly what the tablet says the pen does, before any smoothing, so that the filters can
 * be tuned on real trembling and real glitches (TOOL-10, GATE-11). What is written can be read
 * from it, so it is only on when the owner asked for it as well as debug mode.
 *
 * Like every note it is a few numbers in a list made beforehand: the place and pressure are
 * packed into the note's two numbers and only made words on the log's thread.
 */
object PenTrace {
    /** What the pen did. */
    enum class Did(val code: Long, val word: String) { LANDS(1, "lands"), MOVES(2, "moves"), LIFTS(3, "lifts"), TAKEN(4, "taken-away"), NEARS(5, "nears"), LEAVES(6, "leaves") }

    @Volatile var on = false

    /** The pen was at ([x], [y]) in screen pixels at [timeMs], in the clock of Android's touch events. */
    fun note(did: Did, x: Float, y: Float, pressure: Float, timeMs: Long) {
        val n = Watch.notes ?: return
        n.add(What.PEN, timeMs * 1_000_000, 0, pack(x, y), (pressure.toRawBits().toLong() shl 32) or did.code, null)
    }

    /** One line of the log: PEN, the time in ms, what it did, x and y in pixels, and pressure. */
    fun line(n: Notes.Note): String = "PEN %d %s %.2f %.2f %.3f".format(Locale.ROOT, n.fromNs / 1_000_000, Did.entries.first { it.code == n.b and 0xFF }.word,
        Float.fromBits((n.a ushr 32).toInt()), Float.fromBits(n.a.toInt()), Float.fromBits((n.b ushr 32).toInt()))

    private fun pack(x: Float, y: Float) = (x.toRawBits().toLong() shl 32) or (y.toRawBits().toLong() and 0xFFFFFFFFL)
}

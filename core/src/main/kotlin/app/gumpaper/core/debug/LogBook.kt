package app.gumpaper.core.debug

import java.util.Locale

/**
 * One frame, as Android timed it, in milliseconds: [waited] before the UI thread began, then the UI
 * thread's work ([input] to [draw]), then the thread that draws ([sync] to [swap]) and the graphics
 * chip ([gpu]). [total] runs from when the frame was due to begin; [due] is how long it may take.
 */
class Frame(
    val atNs: Long, val total: Double, val due: Double, val waited: Double, val input: Double, val animation: Double,
    val layout: Double, val draw: Double, val sync: Double, val issue: Double, val swap: Double, val gpu: Double,
)

/** The UI thread was busy for [tookNs] from [fromNs]; [looks] are what it was doing, a few milliseconds apart. */
class Stuck(val fromNs: Long, val tookNs: Long, val looks: List<Array<StackTraceElement>>)

/**
 * Writes debug mode's log (ENG-17): a line for everything slow or done by the owner, the sums every
 * few seconds, and a summary at the end that says where the time went. Used on the log's own thread
 * only, never on one the owner waits for.
 */
class LogBook(private val out: Appendable, private val uiThread: String = "main", private val clock: (Long) -> String) {
    private class Key(val what: What, val ui: Boolean)

    /** What is counted over one stretch of time. */
    private class Sums {
        val tallies = LinkedHashMap<What, Array<Tally?>>()
        val frames = Tally(); var late = 0
        val stuck = Tally()
        fun of(k: Key): Tally = tallies.getOrPut(k.what) { arrayOfNulls(2) }.let { t -> val i = if (k.ui) 0 else 1; t[i] ?: Tally().also { t[i] = it } }
        val empty get() = tallies.isEmpty() && frames.count == 0L && stuck.count == 0L
    }

    private var now = Sums()
    private val all = Sums()
    private val worst = ArrayList<Pair<Double, String>>()
    /** Where the UI thread was found when it was stuck: the innermost of the app's own functions, and every one on the way. */
    private val inside = HashMap<String, Int>()
    private val through = HashMap<String, Int>()
    private var looks = 0
    private var lines = 0
    private var held = 0

    fun line(atNs: Long, words: String) { out.append(clock(atNs)).append("  ").append(words).append('\n') }

    /** A line that may be left out when there are very many: they are counted, and the sums still have them. */
    private fun slowLine(atNs: Long, ms: Double, words: String) {
        if (lines < MOST_LINES) { lines++; line(atNs, words) } else held++
        if (worst.size < WORST || ms > worst.last().first) {
            worst += ms to "${clock(atNs)}  $words"
            worst.sortByDescending { it.first }
            if (worst.size > WORST) worst.removeAt(WORST)
        }
    }

    fun note(n: Notes.Note) {
        val w = n.what
        if (w == What.PEN) { out.append(PenTrace.line(n)).append('\n'); return }
        if (w.slowMs < 0) { line(n.fromNs, did(n)); return }
        val key = Key(w, n.thread == uiThread)
        now.of(key).add(n.ms); all.of(key).add(n.ms)
        if (n.ms >= w.slowMs) slowLine(n.fromNs, n.ms, buildString {
            append("SLOW   ${ms(n.ms)}  ${w.words}")
            if (n.thread != uiThread) append(" (${n.thread})")
            append(numbers(n))
            n.text?.let { append("  ").append(it.replace(SPACES, " ").take(MOST_WORDS)) }
        })
    }

    private fun did(n: Notes.Note) = buildString {
        append(n.what.words)
        n.text?.let { append(": ").append(it) }
        if (n.tookNs > 0) append(", ${n.tookNs / 1_000_000} ms")
        append(numbers(n))
    }

    private fun numbers(n: Notes.Note) = buildString {
        if (n.what.a.isNotEmpty()) append(", ${n.what.a} ${n.a}")
        if (n.what.b.isNotEmpty()) append(", ${n.what.b} ${n.b}")
    }

    fun frame(f: Frame) {
        now.frames.add(f.total); all.frames.add(f.total)
        if (f.total <= f.due) return
        now.late++; all.late++
        // A frame just over its time is common and not seen: it is only counted.
        if (f.total < f.due + SEEN_MS) return
        slowLine(f.atNs, f.total, "FRAME  ${ms(f.total)}  due in ${one(f.due)}: waited ${one(f.waited)}, input ${one(f.input)}, animation ${one(f.animation)}, " +
            "layout ${one(f.layout)}, draw ${one(f.draw)} | sync ${one(f.sync)}, issue ${one(f.issue)}, swap ${one(f.swap)}, gpu ${one(f.gpu)}")
    }

    fun stuck(s: Stuck) {
        val took = s.tookNs / 1e6
        now.stuck.add(took); all.stuck.add(took)
        val ways = LinkedHashMap<String, Int>()
        for (l in s.looks) { ways.merge(way(l), 1, Int::plus); remember(l) }
        slowLine(s.fromNs, took, "STUCK  ${ms(took)}  UI thread busy, looked ${s.looks.size} times" +
            ways.entries.sortedByDescending { it.value }.take(WAYS).joinToString("") { (w, n) -> "\n${" ".repeat(20)}$n x $w" })
    }

    /** Where a look found the UI thread, innermost first: Android's last step, then the app's own. */
    private fun way(l: Array<StackTraceElement>): String {
        val own = l.filter { it.className.startsWith(APP) }.take(DEPTH)
        val top = l.firstOrNull()?.takeIf { !it.className.startsWith(APP) }
        return (listOfNotNull(top) + own.ifEmpty { l.drop(1).take(DEPTH) }).joinToString(" < ", transform = ::place)
    }

    private fun remember(l: Array<StackTraceElement>) {
        looks++
        val own = l.filter { it.className.startsWith(APP) }.map { "${short(it.className)}.${it.methodName}" }
        inside.merge(own.firstOrNull() ?: l.firstOrNull()?.let { "(Android) ${short(it.className)}.${it.methodName}" } ?: "(nothing)", 1, Int::plus)
        own.toSet().forEach { through.merge(it, 1, Int::plus) }
    }

    /** The sums since the last time, and [state], how the app and the tablet are doing. Nothing when nothing happened. */
    fun sums(atNs: Long, state: () -> String) {
        if (now.empty) return
        if (held > 0) line(atNs, "($held more slow ones are only in the sums)")
        line(atNs, "SUMS   ${state()}")
        table(now, "    ")
        now = Sums(); lines = 0; held = 0
    }

    fun summary(atNs: Long) {
        line(atNs, "SUMMARY since GumPaper or this session started, whichever came last")
        if (all.empty) { out.append("    nothing happened\n"); return }
        table(all, "    ")
        out.append("\n  The slowest\n")
        worst.forEach { out.append("    ").append(it.second).append('\n') }
        if (looks == 0) return
        out.append("\n  Where the UI thread was when it was stuck, of $looks looks\n")
        most(inside); out.append("  The same, with everything on the way there\n"); most(through)
    }

    private fun most(m: Map<String, Int>) = m.entries.sortedByDescending { it.value }.take(MOST_PLACES).forEach { (w, n) -> out.append("    ${n.toString().padStart(6)}  $w\n") }

    private fun table(s: Sums, pad: String) {
        fun row(name: String, t: Tally, more: String = "") = out.append(pad).append(name.padEnd(46))
            .append("%7d x  all %9.1f ms  middle %7.2f  95%% within %7.2f  longest %7.1f%s\n".format(Locale.ROOT, t.count, t.totalMs, t.within(0.5), t.within(0.95), t.maxMs, more))
        if (s.frames.count > 0) row("frames", s.frames, "  late ${s.late}")
        if (s.stuck.count > 0) row("UI thread stuck", s.stuck)
        for ((w, t) in s.tallies) {
            t[0]?.let { row("${w.words} [UI thread]", it) }
            t[1]?.let { row(w.words, it) }
        }
    }

    private companion object {
        const val APP = "app.gumpaper."
        /** Slow lines kept between two sums. */
        const val MOST_LINES = 150
        const val MOST_WORDS = 160
        const val WORST = 30
        const val WAYS = 4
        const val DEPTH = 8
        const val MOST_PLACES = 30
        /** Half a frame at 60 a second. */
        const val SEEN_MS = 8.0
        val SPACES = Regex("\\s+")

        fun one(v: Double) = "%.1f".format(Locale.ROOT, v)
        fun ms(v: Double) = "%7.1f ms".format(Locale.ROOT, v)
        fun short(c: String) = c.substringAfterLast('.')
        fun place(e: StackTraceElement) = "${short(e.className)}.${e.methodName}:${e.lineNumber}"
    }
}

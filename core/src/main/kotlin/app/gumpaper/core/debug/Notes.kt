package app.gumpaper.core.debug

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

/**
 * The notes not yet written down: a ring of [size] places (a power of two) made once. Any thread
 * adds, one thread takes. Nobody waits: when the ring is full a note is dropped and counted.
 */
class Notes(size: Int = 1 shl 14) {
    init { require(size > 1 && size and (size - 1) == 0) { "a power of two, not $size" } }

    private val mask = size - 1
    /** Whose turn each place is: the number of the note it waits for, or one more once that note is in it. */
    private val turn = AtomicLongArray(size).also { for (i in 0 until size) it.set(i, i.toLong()) }
    private val whats = arrayOfNulls<What>(size)
    private val texts = arrayOfNulls<String>(size)
    private val threads = arrayOfNulls<String>(size)
    private val numbers = LongArray(size * NUMBERS)
    private val next = AtomicLong()
    private var taken = 0L
    private val lost = AtomicLong()

    /** Notes dropped so far because the ring was full. */
    val dropped: Long get() = lost.get()

    fun add(what: What, fromNs: Long, tookNs: Long, a: Long, b: Long, text: String?) {
        while (true) {
            val at = next.get(); val i = (at and mask.toLong()).toInt()
            val ahead = turn.get(i) - at
            if (ahead < 0) { lost.incrementAndGet(); return }
            if (ahead > 0 || !next.compareAndSet(at, at + 1)) continue
            whats[i] = what; texts[i] = text; threads[i] = Thread.currentThread().name
            val n = i * NUMBERS
            numbers[n] = fromNs; numbers[n + 1] = tookNs; numbers[n + 2] = a; numbers[n + 3] = b
            turn.set(i, at + 1)
            return
        }
    }

    /** One note, only good until the next is taken. */
    class Note {
        lateinit var what: What
        var text: String? = null
        var thread = ""
        var fromNs = 0L
        var tookNs = 0L
        var a = 0L
        var b = 0L
        val ms get() = tookNs / 1e6
    }

    private val out = Note()

    /** Takes out every note there is, oldest first. One thread only. */
    fun take(each: (Note) -> Unit) {
        while (true) {
            val i = (taken and mask.toLong()).toInt()
            if (turn.get(i) != taken + 1) return
            val n = i * NUMBERS
            out.what = whats[i]!!; out.text = texts[i]; out.thread = threads[i].orEmpty()
            out.fromNs = numbers[n]; out.tookNs = numbers[n + 1]; out.a = numbers[n + 2]; out.b = numbers[n + 3]
            turn.set(i, taken + mask + 1)
            taken++
            each(out)
        }
    }

    private companion object { const val NUMBERS = 4 }
}

package app.gumpaper.app.debug

import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.TimeZone

/** The time of day for a moment of [System.nanoTime], so that the log can be compared with what the owner remembers. */
internal class WallClock {
    private val zeroMs = System.currentTimeMillis().let { it + TimeZone.getDefault().getOffset(it) } - System.nanoTime() / 1_000_000

    fun at(ns: Long): String {
        val ms = Math.floorMod(zeroMs + ns / 1_000_000, 86_400_000L)
        return "%02d:%02d:%02d.%03d".format(Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }
}

/** Counts what goes through it, from [bytes] on. */
internal class CountingStream(to: OutputStream, var bytes: Long) : FilterOutputStream(to) {
    override fun write(b: Int) { out.write(b); bytes++ }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); bytes += len }
}

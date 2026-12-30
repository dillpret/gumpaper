package app.gumpaper.app.debug

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Window
import app.gumpaper.core.debug.LogBook
import app.gumpaper.core.debug.Notes
import app.gumpaper.core.debug.PenTrace
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One run of debug mode in this process (ENG-17): everything noted goes into [file], which is
 * carried on when GumPaper was closed or crashed in between.
 *
 * Nothing here works on the threads that write, draw or save. They only drop numbers in a list
 * ([Watch]); this session's own thread, of low priority, takes them out once a second, and every
 * word and every byte of the log is made there.
 */
class DebugSession(val file: File, private val about: Tablet, private val onFull: () -> Unit) {
    private val clock = WallClock()
    private val thread = HandlerThread("gumpaper-log", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val desk = Handler(thread.looper)
    private val counted = CountingStream(FileOutputStream(file, true), file.length())
    private val out: BufferedWriter = counted.bufferedWriter()
    private val book = LogBook(out, Looper.getMainLooper().thread.name, clock::at)
    private val notes = Notes()
    private val frames = FrameWatch(desk) { book.frame(it); stalls.awake() }
    private val stalls: StallWatch = StallWatch { s -> desk.post { book.stuck(s) } }
    private val android = AndroidLog { l -> desk.post { book.line(System.nanoTime(), "ANDROID $l") } }
    private var sumsAt = System.nanoTime()
    private var closed = false
    private val beat = object : Runnable { override fun run() { write(); if (!closed) desk.postDelayed(this, WRITE_MS) } }

    fun start(again: Boolean) {
        desk.post {
            guarded {
                val now = System.nanoTime()
                if (again) book.line(now, "GumPaper started again, and debug mode goes on") else about.header(PenTrace.on).forEach { out.append(it).append('\n') }
                book.line(now, "One note costs ${costNs()} ns of the thread that makes it")
                about.state() // From here on it is counted.
            }
            beat.run()
        }
        Watch.notes = notes
        stalls.start(); android.start()
    }

    /** What is asked about the app every few seconds, once it is open. On the log's thread. */
    fun appState(state: () -> String) { about.app = state }
    /** Something to be told once, worked out on the log's thread. */
    fun tell(words: () -> String) { desk.post { guarded { book.line(System.nanoTime(), words()) } } }

    /** The app is in front, in [w]: its frames are timed. Null: it is put away. */
    fun window(w: Window?) { frames.watch(w); if (w == null) stalls.rest() else stalls.awake() }
    fun touched() = stalls.awake()

    /** The owner marks this moment. What led up to it is summed up at once. */
    fun mark(words: String) { Watch.mark(What.MARK, words); desk.post { sumsAt = 0; write() } }

    /** The app is ending with [error]: the last notes and the crash go in the log before it does. */
    fun crashed(error: Throwable) = lastWords {
        book.line(System.nanoTime(), "CRASH")
        out.append(Log.getStackTraceString(error)).append('\n')
    }

    /** Nothing more is noted. On the UI thread, so that it can't switch off a session started after this one. */
    fun letGo() { window(null); Watch.notes = null }

    /** Ends the log, after [letGo]. It is whole once this returns, so not for the UI thread. */
    fun stop() {
        stalls.stop(); android.stop()
        lastWords { sumsAt = 0; write(); book.summary(System.nanoTime()) }
        desk.post { closed = true; desk.removeCallbacks(beat); guarded { out.close() }; thread.quitSafely() }
        thread.join(PATIENCE_MS)
    }

    private fun lastWords(words: () -> Unit) {
        fun say() = guarded { notes.take(book::note); words(); out.flush() }
        if (Thread.currentThread() === thread) { say(); return }
        val done = CountDownLatch(1)
        desk.postAtFrontOfQueue { say(); done.countDown() }
        done.await(PATIENCE_MS, TimeUnit.MILLISECONDS)
    }

    private fun write() = guarded {
        notes.take(book::note)
        val now = System.nanoTime()
        if (now - sumsAt >= SUMS_NS) { sumsAt = now; book.sums(now) { "${about.state()}, notes lost ${notes.dropped}, stall watch ${stalls.cpuMs} ms" } }
        out.flush()
        if (counted.bytes > MOST_BYTES && !closed) { closed = true; book.line(now, "The log is full"); out.flush(); onFull() }
    }

    /** A full disk or anything else wrong with the log never harms the app: it is only said in Android's own log. */
    private fun guarded(work: () -> Unit) { try { work() } catch (e: Exception) { Log.w("GumPaper", "debug log", e) } }

    /** Measures, on this tablet and right now, what making a note costs. */
    private fun costNs(): Long {
        val spare = Notes(1 shl 12)
        fun round(): Long { val t0 = System.nanoTime(); repeat(ROUND) { spare.add(What.DB_READ, System.nanoTime(), 1, 0, 0, null) }; return (System.nanoTime() - t0) / ROUND.also { spare.take { } } }
        repeat(8) { round() }
        return (0 until 5).minOf { round() }
    }

    companion object {
        /** Says at the top of a log that the pen is recorded in it. */
        const val PEN_TOO = "THE PEN IS RECORDED"
        private const val TOP = 4096

        /** Whether the log in [file] was begun with the pen recorded. */
        fun recordsPen(file: File): Boolean = try {
            file.inputStream().use { i -> ByteArray(TOP).let { b -> PEN_TOO in String(b, 0, i.read(b).coerceAtLeast(0)) } }
        } catch (e: IOException) { Log.w("GumPaper", "a debug log can't be read", e); false }

        private const val WRITE_MS = 1_000L
        private const val SUMS_NS = 10_000_000_000L
        private const val PATIENCE_MS = 3_000L
        private const val ROUND = 2_000
        /** Several hours of use, and still small enough to hand over. */
        private const val MOST_BYTES = 12L shl 20
    }
}

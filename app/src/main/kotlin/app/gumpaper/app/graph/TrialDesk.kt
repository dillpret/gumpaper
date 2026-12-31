package app.gumpaper.app.graph

import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import app.gumpaper.app.bible.Xrefs
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.store.StarterBag
import app.gumpaper.store.TrialBag
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import java.io.File

/**
 * A copy of the bag to try a binding in (CREATE-04, ADR 0043), with everything a study screen needs.
 * It lives in a folder of its own in the cache, which goes when it is closed: nothing done in it can
 * touch the owner's own bag, because it has no way there.
 */
class TrialDesk private constructor(val graph: AppGraph, private val dir: File, val bible: Book, val notebook: Book?) {
    /** What is tried: a [bible]'s choices, opened [at] a book and chapter, and a [notebook]'s when that is what is being bound. */
    class Trying(val bag: Id, val source: Id, val bible: BibleBinding, val notebook: NotebookBinding? = null, val split: Pair<String, String>? = null, val at: Pair<String, Int>? = null)

    /** Throws it away, a moment later: tiles still being drawn may read from it until then. */
    fun close() {
        Xrefs.forget(bible.textSource)
        Handler(Looper.getMainLooper()).postDelayed({ graph.closeTrial { dir.deleteRecursively() } }, LINGER_MS)
    }

    /** The app as the copied bag sees it: with folders of its own. */
    private class Apart(app: Context, private val dir: File) : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(dir, "files").apply { mkdirs() }
        override fun getCacheDir() = File(dir, "cache").apply { mkdirs() }
    }

    companion object {
        private const val LINGER_MS = 10_000L
        private fun home(app: Context) = File(app.cacheDir, "trial")

        /** Clears what a trial left behind when the app was stopped in the middle of it. */
        internal fun clear(app: Context) { home(app).deleteRecursively() }

        /** Copies the bag of [own] and binds the sample. A second or so: never on the UI thread. */
        fun open(context: Context, own: AppGraph, what: Trying): TrialDesk {
            val app = context.applicationContext
            val dir = File(home(app), "${System.nanoTime()}")
            // What was written last is in the copy too.
            own.onSaveThread { own.saves.flush() }
            val graph = AppGraph(Apart(app, dir), own)
            return try {
                val (bible, notebook) = graph.onSaveThread { s ->
                    val now = System.currentTimeMillis()
                    TrialBag.copy(own.reader, s, what.bag, what.source)
                    // At first launch there are no tools yet: the ones the bag will start with.
                    StarterBag.seedIfEmpty(s, what.bag, Id::new, now, night = what.bible.night)
                    what.split?.let { (key, value) -> s.setMeta(key, value) }
                    val bible = TrialBag.bindSample(s, what.bag, what.source, what.bible, PaintMeasurer(graph.fonts), now, Id::new)
                    bible to what.notebook?.let { b -> NotebookShelf.newDraft(s, what.bag, b, now, Id::new).also { NotebookShelf.bind(s, it.id, now, Id::new) } }
                }
                own.reader.pictures(what.bag).forEach { graph.pictures.lend(it.bag, own.pictures.file(it.bag, it.hash)) }
                TrialDesk(graph, dir, bible, notebook)
            } catch (e: Exception) { graph.closeTrial { dir.deleteRecursively() }; throw e }
        }

        /** The magic margin open at [share] of the screen, as the study screen keeps it. */
        fun split(portrait: Boolean, share: Double) = Settings.split(portrait) to "$share,false"
    }
}

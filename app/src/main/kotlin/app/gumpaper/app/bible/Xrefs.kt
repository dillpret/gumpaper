package app.gumpaper.app.bible

import android.content.Context
import android.util.Log
import app.gumpaper.store.Store
import app.gumpaper.core.Id
import app.gumpaper.core.xref.XrefIndex
import app.gumpaper.store.BibleImport
import app.gumpaper.text.CrossReferences
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * The bundled OpenBible snapshot, loaded once per process off the main thread (XREF-09: no
 * network, ever). A Bible's [CrossReferences] reads verse text from that Bible's own package.
 * If the asset is missing or unreadable, [failure] says so and the slip reports it, never
 * fetching or substituting anything.
 */
object Xrefs {
    const val ASSET = "xref/openbible.gpxr"
    /** As About shows it. */
    val SNAPSHOT_LABEL: String = LocalDate.parse(CrossReferences.BUNDLED_SNAPSHOT)
        .format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK))

    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "xref-load").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var index: XrefIndex? = null
    @Volatile var failure: String? = null
        private set
    private var loading: Future<*>? = null

    /** Starts loading in the background (study calls this on open, so a long-press finds it ready). */
    @Synchronized
    fun warm(context: Context) {
        if (index != null || loading != null) return
        val assets = context.applicationContext.assets
        loading = loader.submit {
            try {
                val started = System.nanoTime()
                index = XrefIndex.decode(assets.open(ASSET).use { it.readBytes() })
                Log.i("GumPaper", "cross references loaded in ${(System.nanoTime() - started) / 1_000_000} ms")
            } catch (e: Exception) {
                failure = "The cross-reference data in this copy of GumPaper could not be read (${e.message})."
            }
        }
    }

    /** The index, waiting for the load if it is still running (it takes a fraction of a second). */
    fun index(context: Context): XrefIndex? {
        warm(context)
        index?.let { return it }
        try { loading?.get() } catch (_: Exception) {}
        return index
    }

    private val perSource = HashMap<Id, CrossReferences>()

    /** The bag [source]'s text was read from is about to close: it is read afresh from whichever is open next. */
    @Synchronized
    fun forget(source: Id?) { perSource.remove(source) }

    /** References whose text comes from Bible text source [source] (XREF-06). */
    @Synchronized
    fun forSource(context: Context, reader: Store, source: Id): CrossReferences? {
        perSource[source]?.let { return it }
        val idx = index(context) ?: return null
        val names = BibleImport.books(reader, source).toMap()
        return CrossReferences(idx, names) { book, ch -> BibleImport.chapterItems(reader, source, book, ch) }.also { perSource[source] = it }
    }
}

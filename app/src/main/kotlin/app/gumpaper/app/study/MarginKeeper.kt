package app.gumpaper.app.study

import android.graphics.RectF
import android.util.Log
import android.widget.PopupWindow
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.bible.StudyView
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.notes.MarginLayout
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.NoteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/**
 * Keeps the magic margin in step with the Bible page (WU-13): gathers each note's clipping and
 * writing off the UI thread, stacks the sections, and deletes notes.
 */
internal class MarginKeeper(table: StudyTable, private val reading: ReadingPlace, private val onShare: (MarginView.Section) -> Unit) : StudyPart(table) {
    /** What lies on scroll [s] and, by section, in its margin, lowest first. Any thread. */
    private fun lyingOn(s: Id, notes: List<Annotation>): Pair<List<Placed>, Map<Id, List<Placed>>> {
        val stack = Placed.STACK
        val sections = notes.mapTo(HashSet()) { it.section }
        val clips = doc.clipsInMargin(s, sections); val objects = doc.objectsInMargin(s, sections)
        return (doc.clipsOn(s) + doc.objectsOn(s)).sortedWith(stack) to
            (clips.keys + objects.keys).filter { it in sections }.associateWith { (clips[it].orEmpty() + objects[it].orEmpty()).sortedWith(stack) }
    }

    private fun liveNotes(scroll: Id) = doc.annotations(scroll).filter { it.trashedAt == null }

    /** What lies on the scroll on screen and in its margin. */
    fun refreshClips() {
        val s = page.surface ?: return
        val (onPage, inMargin) = lyingOn(s, liveNotes(s))
        page.layer.set(mapOf(s to onPage)); margin.layer.set(inMargin)
    }

    // Rebuilding the margin reads every note of the book and works out its clipping, on the tablet
    // well over a frame's time. After a stroke it is gathered on [marginWorker] and only laid out
    // here, and never while the pen is down, so the next letter is not held up.
    private val marginWorker = Executors.newSingleThreadExecutor { r -> Ui.worker("gumpaper-margin", r) }
    /** What [marginWorker] is gathering now. */
    private var gathering: MarginAsk? = null
    /** Edits shown so far, and those of them that changed more than strokes. */
    var edits = 0L
    var arranged = 0L
    private val marginRefresh = Runnable { refreshMarginSoon() }
    fun scheduleMarginRefresh() { screen.removeCallbacks(marginRefresh); screen.postDelayed(marginRefresh, MARGIN_REFRESH_MS) }

    fun refreshMarginSoon() {
        if (input.penBusy || gathering != null) { scheduleMarginRefresh(); return }
        val from = marginAsk() ?: return
        val editsThen = edits; val arrangedThen = arranged
        gathering = from
        marginWorker.execute {
            val g = runCatching { Watch.time(What.MARGIN_GATHERED) { gatherMargin(from) } }
            screen.post {
                gathering = null
                if (marginWorker.isShutdown) return@post
                val got = g.getOrNull()
                // Another book, or notes and pictures that changed meanwhile: gathered again. Strokes
                // written meanwhile only make it a moment old, and their own refresh is on its way.
                if (got == null || from.scroll != page.surface || arranged != arrangedThen || notes.focused != from.focused || input.penBusy) {
                    g.exceptionOrNull()?.let { Log.w("GumPaper", "margin refresh failed", it) }
                    staleSections += from.stale
                    if (g.isSuccess) scheduleMarginRefresh()
                } else showMargin(from, got, settled = edits == editsThen)
            }
        }
    }

    /** Shows [note] as the one being written in, or none. The one before may now take its new place (MARGIN-11). */
    fun focus(note: Id?) {
        if (margin.focused != note) scheduleMarginRefresh()
        margin.focused = note; page.focusedNote = note
    }

    /** Rebuilds sections and labels from the notes of the scroll on screen, now. */
    fun refreshMargin() {
        // Anything still being gathered is older than this: it is dropped, and what it was to read again is read here.
        arranged++; gathering?.let { staleSections += it.stale }
        val from = marginAsk() ?: return
        showMargin(from, Watch.time(What.MARGIN_GATHERED) { gatherMargin(from) }, settled = !input.penBusy)
    }

    /** What [gatherMargin] starts from, taken on the UI thread. */
    private class MarginAsk(
        val scroll: Id, val layout: FrozenLayout, val stale: Set<Id>, val focused: Id?, val stacked: Boolean,
        val fragments: Map<Id, List<Clipping.Fragment>>, val keys: Map<Id, String>,
        val ink: Map<Id, List<Pair<InkPortion, BrushStyle>>>,
    )

    /** Everything the margin shows, by note. */
    private class MarginGathered(
        val notes: List<Annotation>, val inputs: List<MarginLayout.Input>,
        val fragments: Map<Id, List<Clipping.Fragment>>, val keys: Map<Id, String>,
        val ink: Map<Id, List<Pair<InkPortion, BrushStyle>>>,
        val onPage: List<Placed>, val inMargin: Map<Id, List<Placed>>,
        /** Notes with no marks left and nothing in their section. */
        val blank: Set<Id>,
    )

    private fun marginAsk(): MarginAsk? {
        // The screen may have closed since this was asked for.
        if (marginWorker.isShutdown) return null
        val scroll = page.surface ?: return null
        val layout = page.layout ?: return null
        if (scroll != inkScroll) { sectionInk = emptyMap(); inkScroll = scroll; liveDepth.clear() }
        val stale = HashSet(staleSections).also { staleSections.removeAll(it) }
        return MarginAsk(scroll, layout, stale, notes.focused, !Ui.clipBeside(context), HashMap(lastFragments), HashMap(sortKeys), sectionInk)
    }

    /** Reads the notes of a scroll and works out their clippings. Any thread. */
    private fun gatherMargin(from: MarginAsk): MarginGathered {
        val all = liveNotes(from.scroll)
        val bounds = doc.noteBounds(from.scroll)
        val (onPage, inMargin) = lyingOn(from.scroll, all)
        val inputs = ArrayList<MarginLayout.Input>()
        val frags = HashMap<Id, List<Clipping.Fragment>>()
        val keys = HashMap<Id, String>()
        val ink = HashMap<Id, List<Pair<InkPortion, BrushStyle>>>()
        val blank = HashSet<Id>()
        for (n in all) {
            val boxes = bounds[n.id].orEmpty().map { Clipping.Box(it.minX, it.minY, it.maxX, it.maxY) }
            // ANNO-08: a note whose marks are all erased keeps its last clipping and label, as long as it is kept itself (dropBlank).
            val f = if (boxes.isEmpty()) from.fragments[n.id].orEmpty() else Clipping.plan(from.layout, boxes)
            frags[n.id] = f
            // MARGIN-11: a focused note keeps the place its first mark gave it; it re-sorts once it loses focus.
            val kept = from.keys[n.id]?.takeIf { n.id == from.focused || boxes.isEmpty() }
            val key = kept ?: NoteOrder.startKey(from.layout, boxes)
            if (key != null) keys[n.id] = key
            // Only sections whose ink changed are read again (PERF-05: a margin refresh after a
            // stroke in a book with hundreds of notes read every section; HeavyBench measures it).
            val written = from.ink[n.id]?.takeIf { n.section !in from.stale }
                ?: doc.inkIn(n.section, EVERYWHERE).map { it.portion to page.styleOn(n.section, it.style) }
            ink[n.id] = written
            // XREF-05, MARGIN-09: what is laid in the section counts as its content too.
            val laid = inMargin[n.section].orEmpty()
            if (boxes.isEmpty() && written.isEmpty() && laid.isEmpty()) blank += n.id
            val bottom = max(written.maxOfOrNull { it.first.bounds.maxY } ?: 0.0, laid.maxOfOrNull { c -> c.corners.maxOf { it.y } } ?: 0.0)
            inputs += MarginLayout.Input(n.id, key ?: n.start, n.createdAt, MarginView.clipHeight(f), bottom, from.stacked)
        }
        return MarginGathered(all, inputs, frags, keys, ink, onPage, inMargin, blank)
    }

    /** Shows what was gathered. [settled]: it holds every stroke, so sections end where their content does. */
    private fun showMargin(from: MarginAsk, g: MarginGathered, settled: Boolean) {
        stacked = from.stacked
        margin.bookName = reading.scroll?.name ?: ""
        page.layer.set(mapOf(from.scroll to g.onPage)); margin.layer.set(g.inMargin)
        lastNotes = g.notes; lastInputs = g.inputs; lastFrags = g.fragments
        for ((n, f) in g.fragments) if (f.isNotEmpty()) lastFragments[n] = f
        sortKeys += g.keys
        sectionInk = g.ink
        if (settled) liveDepth.clear()
        shownScroll = from.scroll; margin.awaited = false
        placeSections()
        landing?.let { if (it.scroll == from.scroll) { landing = null; follow(it) } }
        if (settled) dropBlank(g)
    }

    /**
     * MARGIN-14 (owner, 2026-12-30): a note with nothing left of it, neither its marks on the Bible
     * nor anything in its section, goes once it is not the one being written in. One undo step
     * brings it back, and while there are steps to redo nothing goes, or they would be lost.
     */
    private fun dropBlank(g: MarginGathered) {
        val waiting = margin.layer.pending?.parent
        val blank = g.notes.filter { it.id in g.blank && it.id != notes.focused && it.section != waiting }
        if (blank.isEmpty() || table.history.canRedo) return
        val now = System.currentTimeMillis()
        doc.perform(Edit(Id.new(now), bible.id, blank.map { Op.TrashAnnotation(it.id, null, now) }))
        refreshUndo()
    }

    private var lastNotes: List<Annotation> = emptyList()
    private var lastInputs: List<MarginLayout.Input> = emptyList()
    /** MARGIN-06: clippings above each note's writing (default) or beside it (settings card). */
    var stacked = true
        private set
    private var lastFrags: Map<Id, List<Clipping.Fragment>> = emptyMap()
    /** Each note's writing in the margin, as last read. Never changed in place: [marginWorker] reads it. */
    private var sectionInk: Map<Id, List<Pair<InkPortion, BrushStyle>>> = emptyMap()
    /** Surfaces whose ink changed since the last margin refresh (document listeners may run on any thread). */
    val staleSections: MutableSet<Id> = ConcurrentHashMap.newKeySet()
    /** The scroll [sectionInk] belongs to. */
    private var inkScroll: Id? = null
    /** MARGIN-09: how deep the pen has gone in a section since the margin was last gathered. */
    private val liveDepth = HashMap<Id, Double>()

    /** The pen went [depth] deep in [note]'s section. */
    fun writtenTo(note: Id, depth: Double) {
        if (depth > (liveDepth[note] ?: 0.0) + 1.0) { liveDepth[note] = depth; placeSections() }
    }

    /** Stacks the sections from the last gathered content (cheap: no database reads). */
    private fun placeSections() = Watch.time(What.MARGIN_SHOWN) { stackSections() }

    private fun stackSections() {
        val layout = page.layout ?: return
        val inputs = lastInputs.map { i -> liveDepth[i.note]?.let { d -> if (d > i.contentBottom) MarginLayout.Input(i.note, i.startKey, i.createdAt, i.clippingHeight, d, i.stacked) else i } ?: i }
        val frags = lastFrags
        val placed = MarginLayout.place(inputs)
        val byId = lastNotes.associateBy { it.id }
        margin.setSections(placed.filter { it.note in byId }.map { p -> MarginView.Section(byId.getValue(p.note), p, frags[p.note].orEmpty(), sectionInk[p.note].orEmpty(), stacked) })
        page.labels = placed.mapNotNull { p ->
            val f = frags[p.note]?.minByOrNull { it.firstLine } ?: return@mapNotNull null
            StudyView.Label(p.note, layout.lines[f.firstLine].top, byId.getValue(p.note).argb.let { page.pageInk?.of(it) ?: it })
        }
    }

    /** Where the margin of each scroll was left. */
    private val positions = HashMap<Id, Double>()
    fun keepPlace() { if (landing == null) page.surface?.let { positions[it] = margin.scrollY } }

    /** Where the Bible has just landed on [scroll], until the margin has followed. */
    private class Landing(val scroll: Id, val yMm: Double)
    private var landing: Landing? = null
    /** The scroll whose notes the margin shows. */
    private var shownScroll: Id? = null

    /** MARGIN-13: the margin returns to where it was for this book, or to the note nearest the landing point [yMm]. */
    fun returnTo(yMm: Double) {
        val scroll = page.surface ?: return
        landing = Landing(scroll, yMm)
        // Reading all a book's notes takes up to a third of a second on the tablet, so the Bible does
        // not wait for it. Another book's notes go at once: they would only mislead beside this one.
        if (shownScroll != scroll) {
            lastNotes = emptyList(); lastInputs = emptyList(); lastFrags = emptyMap()
            margin.setSections(emptyList()); page.labels = emptyList()
            margin.awaited = true
        }
        screen.post { refreshMarginSoon() }
    }

    private fun follow(to: Landing) {
        val remembered = positions[to.scroll]
        if (remembered != null) margin.scrollToY(remembered)
        else page.labels.minByOrNull { abs(it.yMm - (to.yMm + page.height / page.pxPerMm / 3)) }?.let { alignMarginTo(it.note) }
    }

    fun release() { screen.removeCallbacks(marginRefresh); marginWorker.shutdown(); deletePopup?.dismiss() }

    private val lastFragments = HashMap<Id, List<Clipping.Fragment>>()
    private val sortKeys = HashMap<Id, String>()


    var deletePopup: PopupWindow? = null

    /** A held note line's menu (MARGIN-14, EXPORT-01) on the shared hold menu: share, or delete. */
    fun offerDelete(sec: MarginView.Section, x: Float, y: Float) {
        deletePopup?.dismiss()
        val d = Ui.dp(context, 22f)
        val at = RectF(margin.left + x - d, y - d, margin.left + x + d, y + d)
        deletePopup = HoldMenu.show(screen, at, "Note", listOf(
            HoldMenu.Item(IconDrawable.Icon.SHARE, "Share…") { onShare(sec) },
            HoldMenu.Item(IconDrawable.Icon.DELETE_NOTE, "Delete note", danger = true) { deleteNote(sec.note.id) },
        ))
    }

    /** Moves the note, its section and its mark links to the wastebasket as one undoable edit; the marks stay as plain marks. */
    fun deleteNote(note: Id) {
        val now = System.currentTimeMillis()
        val marks = doc.marksOf(note)
        val ops = listOf<Op>(Op.TrashAnnotation(note, null, now)) +
            marks.map { Op.SetMarkAnnotation(it, note, null) }
        // Remembered so a restore from the wastebasket links them again (MARGIN-14).
        graph.saves.submit(PendingWrite("note links") { BibleShelf.saveNoteLinks(it, note, marks) })
        doc.perform(Edit(Id.new(), bible.id, ops))
        refreshUndo()
        scheduleMarginRefresh()
    }

    /** MARGIN-12: glides the margin so [note]'s section lines up with its passage on the Bible. */
    fun alignMarginTo(note: Id) {
        val s = margin.sections.firstOrNull { it.note.id == note } ?: return
        val f = s.fragments.firstOrNull() ?: run { margin.glideTo(s.placed.top, margin.height * 0.25f); return }
        margin.glideTo(s.clipTop, page.screenY(f.top))
    }

    /** Brings what lies [yMm] down [note]'s section into view, once the margin has laid its notes out for the scroll. */
    fun showInMargin(note: Id, yMm: Double) {
        margin.postDelayed({
            val s = margin.sections.firstOrNull { it.note.id == note } ?: return@postDelayed
            margin.glideTo(s.originY + yMm, margin.height / 3f)
        }, MARGIN_SETTLE_MS)
    }

    private companion object {
        /** How long after an edit the margin is worked out again. */
        const val MARGIN_REFRESH_MS = 60L
        const val MARGIN_SETTLE_MS = 120L
        val EVERYWHERE = MmRect(-100_000.0, -100_000.0, 100_000.0, 100_000.0)
    }
}

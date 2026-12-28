package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The live document: what is saved plus what is not saved yet (ADR 0021). Every user action is
 * an [Edit]; [perform] shows it at once (readers see it through [inkIn]) and queues it with its
 * undo entry as one save. Until a save commits, its effect lives in an in-memory overlay, so tile
 * threads never wait for the disk and never see half an action.
 *
 * [perform], [undo] and [redo] are called from one thread (the UI thread); [inkIn] from any.
 * [reader] must be its own database connection (WAL lets it read while the save thread writes).
 */
class Document(
    private val reader: Store,
    private val queue: SaveQueue,
    val history: History,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** A portion to draw and the id of its brush style. */
    class Ink(val portion: InkPortion, val style: Id)

    /** Called with each changed surface region, so tiles there can be redrawn. */
    fun interface Listener {
        fun changed(surface: Id, region: MmRect)
        /** Whole strokes were written, or taken back, in [region] and nowhere else: no other ink looks different for it. */
        fun written(surface: Id, region: MmRect) = changed(surface, region)
        /** The eraser, still down, rubbed out [region]. Only what shows the ink itself needs to follow; [rubbedOut] comes when it lifts. */
        fun rubbed(surface: Id, region: MmRect) {}
        /** The eraser lifted, and what it did is kept: [region] holds every stroke it cut. All of it was told of by [rubbed]. */
        fun rubbedOut(surface: Id, region: MmRect) = changed(surface, region)
    }

    private class Entry(val ink: Ink?, val version: Long)

    private val lock = Any()
    /** Portion id -> its unsaved state: present ([Entry.ink] set) or removed (null). */
    private val overlay = HashMap<Id, Entry>()
    /** Mark id -> note id, for unsaved marks that belong to a note. */
    private val markNotes = HashMap<Id, Id>()
    /** Mark id -> style id, for portions whose mark is not on disk yet. */
    private val markStyles = HashMap<Id, Id>()
    /** Mark id -> the Keepsake that drew it, for marks that may not be on disk yet (TAG-04). */
    private val markKeepsakes = HashMap<Id, Id>()
    private var version = 0L
    private val listeners = CopyOnWriteArrayList<Listener>()

    /** Unsaved mark-to-note links and note trash states, with the version that set them. */
    private val markLinks = HashMap<Id, Pair<Id?, Long>>()
    private val trashed = HashMap<Id, Pair<Long?, Long>>()

    /** The marks linked to [note], saved and unsaved. */
    fun marksOf(note: Id): List<Id> {
        val (links, unsaved) = synchronized(lock) { HashMap(markLinks) to HashMap(markNotes) }
        val out = LinkedHashSet<Id>()
        for (m in reader.marksOf(note)) if (links[m]?.let { it.first == note } != false) out += m
        for ((m, n) in unsaved) if (n == note && links[m]?.let { it.first == note } != false) out += m
        for ((m, l) in links) if (l.first == note) out += m
        return out.toList()
    }

    /** Surface id -> its unsaved state: added or reordered (set) or removed (null). Notebook pages. */
    private val surfaces = HashMap<Id, Pair<Surface?, Long>>()

    /**
     * The surfaces of [book] in order, saved and unsaved (notebook pages appear, go and move by
     * edits, NOTE-05). [kind] narrows to one surface kind.
     */
    fun surfaces(book: Id, kind: SurfaceKind? = null): List<Surface> {
        val pending = synchronized(lock) { HashMap(surfaces) }
        val saved = reader.surfaces(book).associateBy { it.id }
        val out = LinkedHashMap<Id, Surface>(saved)
        for ((id, p) in pending) {
            val s = p.first
            if (s == null) out.remove(id) else if (s.book == book) out[id] = s
        }
        // Read after the saved ones: a page in the wastebasket shows nowhere.
        out.keys -= binnedPages()
        return out.values.filter { kind == null || it.kind == kind }.sortedWith(compareBy({ it.orderKey }, { it.id.toString() }))
    }

    /** Page id -> whether it is in the wastebasket (SAFE-18), where that is not saved yet. */
    private val pageTrash = HashMap<Id, Pair<Boolean, Long>>()

    /** The notebook pages in the wastebasket, saved and unsaved: what is on them shows nowhere (CLIP-09). */
    private fun binnedPages(): Set<Id> {
        val pending = synchronized(lock) { HashMap(pageTrash) }
        val saved = reader.trashedPageIds()
        return if (pending.isEmpty()) saved else saved.filterTo(HashSet()) { it !in pending } + pending.filterValues { it.first }.keys
    }

    /** Note id -> its unsaved state: added (set) or removed (null). */
    private val notes = HashMap<Id, Pair<Annotation?, Long>>()

    /** Called on the performing thread after every edit is shown: performed, undone or redone. */
    var onApplied: ((Edit) -> Unit)? = null

    /**
     * The bounds of every visible portion of each note's marks on [scroll] (for clippings and
     * labels): saved portions with unsaved changes applied. Notes with no marks left are absent.
     */
    fun noteBounds(scroll: Id): Map<Id, List<MmRect>> {
        val (pending, notesOf, links) = synchronized(lock) { Triple(LinkedHashMap(overlay), HashMap(markNotes), HashMap(markLinks)) }
        val out = LinkedHashMap<Id, MutableList<MmRect>>()
        fun noteOf(mark: Id, stored: Id?): Id? = if (mark in links) links.getValue(mark).first else stored
        for (p in reader.notePortions(scroll)) if (p.portion !in pending) noteOf(p.mark, p.note)?.let { out.getOrPut(it) { ArrayList() } += p.bounds }
        for (e in pending.values) {
            val ink = e.ink ?: continue
            if (ink.portion.surface != scroll) continue
            val mark = ink.portion.mark
            val note = (if (mark in links) links[mark]?.first else notesOf[mark] ?: reader.mark(mark)?.annotation) ?: continue
            out.getOrPut(note) { ArrayList() } += ink.portion.bounds
        }
        return out
    }

    /** The notes of [scroll], saved and unsaved, in creation order. */
    fun annotations(scroll: Id): List<Annotation> {
        // Both before the read: a trash saved in between is then in the snapshot, the read or both.
        val (pending, trash) = synchronized(lock) { HashMap(notes) to HashMap(trashed) }
        val saved = reader.annotations(scroll).filter { a -> pending[a.id]?.first != null || a.id !in pending }
        val added = pending.values.mapNotNull { it.first }.filter { it.scroll == scroll && saved.none { s -> s.id == it.id } }
        return (saved + added).map { a -> trash[a.id]?.let { a.copy(trashedAt = it.first) } ?: a }
            .sortedWith(compareBy({ it.createdAt }, { it.id.toString() }))
    }

    /** Clipping id -> its unsaved state: placed (set) or removed (null). */
    private val clips = HashMap<Id, Pair<ScriptureClip?, Long>>()

    /** Scripture clippings lying on [parent], saved and unsaved, oldest first (XREF-05, CLIP-01). */
    fun clipsOn(parent: Id): List<ScriptureClip> {
        val pending = synchronized(lock) { HashMap(clips) }
        val saved = reader.clipsOn(parent).filter { it.id !in pending }
        val added = pending.values.mapNotNull { it.first }.filter { it.parent == parent }
        return (saved + added).filter { it.trashedAt == null }.sortedWith(ScriptureClip.STACK)
    }

    /** Clippings in [scroll]'s margin sections by section, saved and unsaved, in one read (PERF-05). */
    fun clipsInMargin(scroll: Id, sections: Set<Id>): Map<Id, List<ScriptureClip>> {
        val pending = synchronized(lock) { HashMap(clips) }
        val saved = reader.clipsInMargin(scroll).filter { it.id !in pending }
        val added = pending.values.mapNotNull { it.first }.filter { it.parent in sections }
        return (saved + added).filter { it.trashedAt == null }.sortedWith(ScriptureClip.STACK).groupBy { it.parent }
    }
    /** Live clippings cut from Bible [source] in this document's books, saved and unsaved (CLIP-08 backlinks). */
    fun clipsFrom(source: Id): List<ScriptureClip> {
        val pending = synchronized(lock) { HashMap(clips) }
        val saved = reader.clipsFrom(source).filter { it.id !in pending }
        val added = pending.values.mapNotNull { it.first }.filter { it.sourceBook == source }
        val binned = binnedPages()
        return (saved + added).filter { it.trashedAt == null && it.parent !in binned }.sortedWith(ScriptureClip.STACK)
    }

    /** Live clippings lying in [book] by parent surface, saved and unsaved, oldest first (one read for a notebook). */
    fun clipsInBook(book: Id): Map<Id, List<ScriptureClip>> {
        val pending = synchronized(lock) { HashMap(clips) }
        val saved = reader.clipsInBook(book).filter { it.id !in pending }
        val added = pending.values.mapNotNull { it.first }.filter { it.book == book }
        val binned = binnedPages()
        return (saved + added).filter { it.trashedAt == null && it.parent !in binned }.sortedWith(ScriptureClip.STACK).groupBy { it.parent }
    }

    /** A clipping as it is now, saved or unsaved (null once removed). */
    fun clip(id: Id): ScriptureClip? {
        synchronized(lock) { clips[id] }?.let { return it.first }
        return reader.clipById(id)
    }

    /** Placed object id -> its unsaved state: placed or changed (set) or removed (null). */
    private val objects = HashMap<Id, Pair<PlacedObject?, Long>>()

    /** Photos, stickers, sticky notes and scraps lying on [parent], saved and unsaved, lowest first (WU-26). */
    fun objectsOn(parent: Id): List<PlacedObject> = withUnsaved({ reader.objectsOn(parent) }) { it.parent == parent }

    /** Live objects lying in [book] by parent surface, saved and unsaved, lowest first (one read for a notebook). */
    fun objectsInBook(book: Id): Map<Id, List<PlacedObject>> = withUnsaved({ reader.objectsInBook(book) }) { it.book == book }.groupBy { it.parent } - binnedPages()

    /** What [read] finds saved, with unsaved changes applied. */
    private fun withUnsaved(read: () -> List<PlacedObject>, here: (PlacedObject) -> Boolean): List<PlacedObject> {
        // Before the read: one saved in between is then in the snapshot, the read or both, never in neither.
        val pending = synchronized(lock) { HashMap(objects) }
        return (read().filter { it.id !in pending } + pending.values.mapNotNull { it.first }.filter(here))
            .filter { it.trashedAt == null }.sortedWith(Placed.STACK)
    }

    /** Objects in [scroll]'s margin sections by section, saved and unsaved, in one read (PERF-05). */
    fun objectsInMargin(scroll: Id, sections: Set<Id>): Map<Id, List<PlacedObject>> =
        withUnsaved({ reader.objectsInMargin(scroll) }) { it.parent in sections }.groupBy { it.parent }

    /** An object as it is now, saved or unsaved (null once removed). */
    fun placedObject(id: Id): PlacedObject? {
        synchronized(lock) { objects[id] }?.let { return it.first }
        return reader.objectById(id)
    }

    /** Heading id -> its unsaved state: placed or changed (set) or removed (null). */
    private val headings = HashMap<Id, Pair<Heading?, Long>>()

    /** The headings in [book]'s pages, saved and unsaved (NOTE-06, NOTE-08). */
    fun headings(book: Id): List<Heading> {
        val pending = synchronized(lock) { HashMap(headings) }
        val out = LinkedHashMap<Id, Heading>()
        reader.headings(book).forEach { out[it.id] = it }
        for ((id, p) in pending) {
            val h = p.first
            if (h == null) out.remove(id) else if (h.surface.book == book) out[id] = h
        }
        val binned = binnedPages()
        return out.values.filter { it.trashedAt == null && it.page !in binned }
    }

    private val headingListeners = CopyOnWriteArrayList<() -> Unit>()

    /** Told (on the performing thread) whenever a heading is placed, changed or removed. */
    fun addHeadingListener(l: () -> Unit) { headingListeners += l }
    fun removeHeadingListener(l: () -> Unit) { headingListeners -= l }

    private val surfaceListeners = CopyOnWriteArrayList<() -> Unit>()

    /** Told (on the performing thread) whenever a page is added, removed or moved. */
    fun addSurfaceListener(l: () -> Unit) { surfaceListeners += l }
    fun removeSurfaceListener(l: () -> Unit) { surfaceListeners -= l }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    /** Records and shows a new action. */
    fun perform(edit: Edit) = perform(edit, rubbed = false)

    /** Keeps what the eraser did ([rub]) as [edit]: it shows already, so nothing is drawn again for it. */
    fun keepRubbed(edit: Edit) { perform(edit, rubbed = true); synchronized(lock) { preview.clear(); previewRemoved.clear() } }

    private fun perform(edit: Edit, rubbed: Boolean) {
        val change = history.record(edit)
        val stamp = show(edit, rubbed)
        queue.submit(Edits.recordWrite(edit, change, clock()) { settle(stamp) })
    }

    /** Undoes the newest done action; false when there is none. */
    fun undo(): Boolean = step(history.undo())

    fun redo(): Boolean = step(history.redo())

    /** The edit the last undo or redo applied (its inverse for undo), so the view can reveal it (SAFE-07). */
    var lastStep: Edit? = null
        private set

    private fun step(r: Pair<Edit, History.Change.Flipped>?): Boolean {
        val (edit, change) = r ?: return false
        lastStep = edit
        val stamp = show(edit)
        queue.submit(Edits.stepWrite(edit, change, clock()) { settle(stamp) })
        return true
    }

    /**
     * What the eraser has done while it is still down: not an edit yet, shown by [inkIn] on top of
     * everything else, never saved. [rub] adds to it; [keepRubbed] or [dropRubbed] ends it.
     */
    private val preview = LinkedHashMap<Id, Entry>()
    private val previewRemoved = ArrayList<InkPortion>()

    /** The eraser moved: shows [change] on top of what it did before. Only the areas it touched are drawn again. */
    fun rub(change: EraseSession.Change, styleOf: (InkPortion) -> Id) {
        synchronized(lock) {
            change.dropped.forEach { preview.remove(it.id) }
            change.removed.forEach { preview[it.id] = Entry(null, Long.MAX_VALUE); previewRemoved += it }
            change.added.forEach { preview[it.id] = Entry(Ink(it, styleOf(it)), Long.MAX_VALUE) }
        }
        for ((surface, area) in change.areas) listeners.forEach { it.rubbed(surface, area) }
    }

    /** The eraser was cancelled: everything it rubbed out shows again. */
    fun dropRubbed() {
        val back = synchronized(lock) { previewRemoved.toList().also { preview.clear(); previewRemoved.clear() } }
        for (p in back) listeners.forEach { it.changed(p.surface, p.bounds) }
    }

    /** Ink of [surface] meeting [region]: saved portions with unsaved changes applied, oldest first. */
    fun inkIn(surface: Id, region: MmRect, withPreview: Boolean = true): List<Ink> {
        // Read the overlay before and after the database: an entry settled in between was
        // committed, so the database read (which began later) already has it.
        val before = snapshot(surface, region)
        val saved = reader.inkIn(surface, region)
        val after = snapshot(surface, region)
        val live = if (withPreview) synchronized(lock) { if (preview.isEmpty()) emptyMap() else LinkedHashMap(preview) } else emptyMap()
        val changes = LinkedHashMap(before + after.filterKeys { it !in before })
        for ((id, e) in live) if (e.ink == null || (e.ink.portion.surface == surface && e.ink.portion.bounds.intersects(region))) changes[id] = e
        val out = ArrayList<Ink>(saved.size + changes.size)
        val seen = HashSet<Id>()
        for ((p, style) in saved) {
            seen += p.id
            val e = changes[p.id]
            if (e == null) out += Ink(p, style) else if (e.ink != null) out += e.ink
        }
        for ((id, e) in changes) if (id !in seen && e.ink != null) out += e.ink
        return out
    }

    /** Whether [inkIn] finds anything on all of [surface], without reading the ink: a full page takes a good part of a frame to read. */
    fun hasInk(surface: Id): Boolean {
        val gone = HashSet<Id>()
        fun live() = synchronized(lock) {
            for (changes in listOf(overlay, preview)) for ((id, e) in changes) { if (e.ink == null) gone += id else if (e.ink.portion.surface == surface) return@synchronized true }
            false
        }
        // As in [inkIn], what is unsaved is looked at before and after the database.
        return live() || reader.hasInk(surface, gone) || live()
    }

    private fun snapshot(surface: Id, region: MmRect): Map<Id, Entry> = synchronized(lock) {
        overlay.filterValues { e -> e.ink == null || (e.ink.portion.surface == surface && e.ink.portion.bounds.intersects(region)) }
            .let { LinkedHashMap(it) }
    }

    private fun tell(p: InkPortion, rubbed: Boolean, written: Boolean) = listeners.forEach {
        when { rubbed -> it.rubbedOut(p.surface, p.bounds); written -> it.written(p.surface, p.bounds); else -> it.changed(p.surface, p.bounds) }
    }

    /** Applies [edit] to the overlay; returns the version stamped on what it touched. */
    private fun show(edit: Edit, rubbed: Boolean = false): Long {
        val touched = ArrayList<InkPortion>()
        // Areas of pages a heading left or now covers: its frame and title redraw there.
        val areas = ArrayList<Pair<Id, MmRect>>()
        val stamp = synchronized(lock) {
            val v = ++version
            for (op in edit.ops) when (op) {
                is Op.AddMark -> {
                    markStyles[op.mark.id] = op.mark.style
                    op.mark.annotation?.let { markNotes[op.mark.id] = it }
                    op.mark.keepsake?.let { markKeepsakes[op.mark.id] = it }
                    op.portions.forEach { overlay[it.id] = Entry(Ink(it, op.mark.style), v); touched += it }
                }
                is Op.RemoveMark -> op.portions.forEach { overlay[it.id] = Entry(null, v); touched += it }
                is Op.ReplacePortions -> {
                    op.removed.forEach { overlay[it.id] = Entry(null, v); touched += it }
                    op.added.forEach { overlay[it.id] = Entry(Ink(it, styleOf(it.mark)), v); touched += it }
                }
                is Op.SetMarkAnnotation -> { markLinks[op.mark] = op.to to v }
                is Op.TrashAnnotation -> trashed[op.note] = op.to to v
                is Op.AddAnnotation -> notes[op.note.id] = op.note to v
                is Op.RemoveAnnotation -> notes[op.note.id] = null to v
                is Op.AddClipping -> clips[op.clip.id] = op.clip to v
                is Op.RemoveClipping -> clips[op.clip.id] = null to v
                is Op.SetClipping -> clips[op.to.id] = op.to to v
                is Op.AddObject -> objects[op.item.id] = op.item to v
                is Op.RemoveObject -> objects[op.item.id] = null to v
                is Op.SetObject -> objects[op.to.id] = op.to to v
                is Op.AddSurface -> surfaces[op.surface.id] = op.surface to v
                is Op.RemoveSurface -> surfaces[op.surface.id] = null to v
                // Its row is set too: a page put back shows before that is saved.
                is Op.TrashSurface -> { pageTrash[op.surface.id] = (op.to != null) to v; surfaces[op.surface.id] = op.surface to v }
                is Op.SetSurfaceOrder -> {
                    val cur = surfaces[op.surface]?.first ?: reader.surfaceById(op.surface)
                    if (cur != null) surfaces[op.surface] = cur.copy(orderKey = op.to) to v
                }
                is Op.AddHeading -> { headings[op.heading.id] = op.heading to v; areas += op.heading.page to op.heading.rect }
                is Op.RemoveHeading -> { headings[op.heading.id] = null to v; areas += op.heading.page to op.heading.rect }
                is Op.SetHeading -> { headings[op.to.id] = op.to to v; areas += op.from.page to op.from.rect; areas += op.to.page to op.to.rect }
                else -> Unit
            }
            v
        }
        for (p in touched) tell(p, rubbed, written = edit.ops.all { it is Op.AddMark || it is Op.RemoveMark })
        for ((page, r) in areas) listeners.forEach { it.changed(page, r) }
        for (op in edit.ops) when (op) {
            is Op.AddSurface, is Op.RemoveSurface, is Op.SetSurfaceOrder -> surfaceListeners.forEach { it() }
            is Op.TrashSurface -> { surfaceListeners.forEach { it() }; headingListeners.forEach { it() } }
            else -> Unit
        }
        if (areas.isNotEmpty()) headingListeners.forEach { it() }
        onApplied?.invoke(edit)
        return stamp
    }

    /** The Keepsake that drew [mark], or null for an ordinary one. */
    fun keepsakeOf(mark: Id): Id? = synchronized(lock) { markKeepsakes[mark] } ?: reader.mark(mark)?.keepsake

    private fun styleOf(mark: Id): Id = markStyles[mark] ?: reader.mark(mark)?.style?.also { markStyles[mark] = it }
        ?: error("mark $mark has no style")

    /** A save holding everything up to [stamp] committed: drop overlay entries it covered. */
    private fun settle(stamp: Long) = synchronized(lock) {
        overlay.values.removeIf { it.version <= stamp }
        notes.values.removeIf { it.second <= stamp }
        markLinks.values.removeIf { it.second <= stamp }
        trashed.values.removeIf { it.second <= stamp }
        clips.values.removeIf { it.second <= stamp }
        objects.values.removeIf { it.second <= stamp }
        surfaces.values.removeIf { it.second <= stamp }
        pageTrash.values.removeIf { it.second <= stamp }
        headings.values.removeIf { it.second <= stamp }
    }

    /** Unsaved overlay entries (for tests and the save indicator). */
    val unsavedPortions: Int get() = synchronized(lock) { overlay.size }
}

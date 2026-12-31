package app.gumpaper.app.study

import android.graphics.RectF
import android.view.View
import android.widget.PopupWindow
import android.widget.Toast
import app.gumpaper.app.bag.swatchBox
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.clip.reference
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.pictures.LookCard
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Overhang
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.Document
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.VerseHit
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.TypedText

/**
 * What lies on the paper and can be moved: clippings, photos, stickers, tape and lettering on the
 * Bible page, in the margin and in notebooks. One set of gestures, menus and undoable changes for
 * all three.
 */
internal class PaperThings(table: StudyTable, private val reading: ReadingPlace, private val panel: MarginPanel, private val marginNotes: MarginKeeper, private val around: Around) : StudyPart(table) {
    /** What can be done with a thing beyond moving it, by the parts that do those things. */
    interface Around {
        /** Types in lettering that already lies there. */
        fun typeIn(place: ClipPlace, o: PlacedObject): Boolean
        /** Opens the paste box on the words of the unfinished clipping [c]. */
        fun changeWords(text: TypedText, style: PasteStyle, paper: ObjectLook?, c: ScriptureClip)
        /** Pasted text [c] rewrapped to its new width, its text typeset as [l]. */
        fun rewrapped(place: ClipPlace, c: ScriptureClip, l: FrozenLayout): ScriptureClip
        fun canChangeVerses(c: ScriptureClip): Boolean
        /** Opens the range picker on the verses of [c]; [got] gets the new ones. */
        fun changeVerses(c: ScriptureClip, got: (code: String, fc: Int, fv: Int, tc: Int, tv: Int) -> Unit)
        /** Opens the references for verse [ch]:[v] of [c], pointing at [anchor]. */
        fun crossReferences(c: ScriptureClip, ch: Int, v: Int, anchor: RectF, x: Float)
        fun readInItsBible(c: ScriptureClip)
    }

    /** The open clipping menu's buttons, for tests. */
    val clipMenuView: View? get() = clipMenu?.takeIf { it.isShowing }?.contentView
    var clipMenu: PopupWindow? = null

    /**
     * Where clippings lie and how a change to one is kept: the Bible page, the margin, or a
     * notebook. All three use the same gestures ([ClipGestures]), the
     * same menu and the same undoable moves (owner 2026-12-21: one clipping system).
     */
    inner class ClipPlace(
        val gestures: ClipGestures,
        val layer: LyingLayer,
        val doc: Document,
        val workspace: Id,
        val painters: () -> List<ClipPainter?>,
        val chromeTop: () -> Float,
        /** [now], a piece that grew where it lies, moved in if its paper would otherwise hide some of it. */
        val inside: (was: Placed, now: Placed) -> Placed = { _, now -> now },
        /** Where a let-go clipping really lies (maybe another page) with ops to run first; null puts it back. */
        val settle: (from: Placed, to: Placed) -> Pair<Placed, List<Op>>?,
    ) {
        val host get() = gestures.host
        /** The host view's top-left in this screen's pixels. */
        fun origin(): Pair<Float, Float> = host.view.left.toFloat() to host.view.top.toFloat()
    }

    /** The scroll on screen: a clipping stays on the page, though it may hang off its edge (OBJECT-27). */
    fun pagePlace() =
        ClipPlace(input.clipGestures, page.layer, doc, bible.id, { listOf(page.clipPainter, margin.clipPainter) }, { page.chromeTopPx }) settle@{ _, to ->
            val l = page.layout ?: return@settle null
            Overhang.settled(to, MmRect(0.0, 0.0, l.widthMm, l.heightMm))?.let { it to emptyList() }
        }

    /** A note's margin section: a clipping stays in its section's writing area. */
    fun marginPlace() =
        ClipPlace(margin.clipGestures, margin.layer, doc, bible.id, { listOf(page.clipPainter, margin.clipPainter) }, { page.chromeTopPx },
            // A frame put on a clipping beside the divider or under a ruled line would be cut off there.
            Overhang::clearOfCorner) settle@{ _, to ->
            val c = to.centre
            if (c.x < 0 || c.y < 0) null else to to emptyList()
        }

    /** An open notebook: a clipping lies on the page under its centre, or that most of it is on (another page keeps its one backlink). */
    fun notebookPlace(n: NotebookMode) =
        ClipPlace(n.input.clipGestures, n.view.layer, n.doc, n.book.id, { listOf(n.view.clipPainter) }, { n.view.chromeTopPx }) settle@{ from, to0 ->
            val (_, to) = n.view.restingPlace(to0) ?: return@settle null
            to to if (to.parent == from.parent) emptyList() else n.input.materialize(to.parent)
        }

    /** Hooks a place's clipping gestures to the menu and to undoable moves. */
    fun wireClips(place: ClipPlace) {
        val g = place.gestures
        // Something still being placed has no menu and nothing to undo yet: it only moves.
        fun placing(c: Placed) = place.layer.pending?.id == c.id
        g.onHeld = { c, vx, vy ->
            if (!placing(c)) {
                if (!isLoose(c)) finishLoose()
                if (c is ScriptureClip) showClipMenu(place, c, vx, vy) else showObjectMenu(place, c, vx, vy)
            }
        }
        g.onDragStart = { clipMenu?.dismiss() }
        g.onPenTap = { c -> (c as? PlacedObject)?.takeIf { it.letters != null && !placing(it) }?.let { around.typeIn(place, it) } == true }
        // Its words are set again as the handle moves; they are stored once it is let go.
        g.rewrap = { o, w -> o.letters?.let(graph.letters::of)?.lettering?.let { l -> Lettered.set(graph, o, graph.letters.set(l.text, l.setting.copy(wrapMm = w))) } ?: o }
        g.onDropped = { from, to -> if (placing(from)) place.host.held = to else { if (!isLoose(from)) finishLoose(); place.host.selected = null; dropClip(place, from, to) } }
    }

    /** Hooks a notebook's clipping gestures, taps and pen hints. */
    fun wireNotebookClips(n: NotebookMode) {
        wireClips(notebookPlace(n))
        n.input.onTap = { clipMenu?.dismiss(); n.view.selected = null }
        n.input.onPenLands = ::penLands; n.input.onTapElsewhere = { finishLoose() }
        n.onClipsChanged = { clipMenu?.dismiss(); refreshUndo() }
    }


    private fun isLoose(c: Placed) = c is ScriptureClip && c.unfinished

    /** Where the unfinished clipping on the paper in view lies, or null when there is none. */
    private fun loosePlace(): ClipPlace? {
        val n = notebook
        return if (n != null) { if (n.view.layer.loose.isEmpty()) null else notebookPlace(n) }
            else if (page.layer.loose.isNotEmpty()) pagePlace() else if (margin.layer.loose.isNotEmpty()) marginPlace() else null
    }

    /** The unfinished clipping on the paper in view, or null. */
    val looseClip: ScriptureClip? get() = loosePlace()?.layer?.loose?.firstOrNull()

    /**
     * Finishes the unfinished clipping: from now on its words never change and it takes ink. One
     * undo step, so Undo makes it loose again. False when there is none.
     */
    fun finishLoose(): Boolean {
        val place = loosePlace() ?: return false
        if (place.gestures.carrying) return false
        commitAll(place, place.layer.loose.map { it to clipArt.finished(it) })
        return true
    }

    /** The pen touches study paper: on an unfinished clipping Done shows itself; anywhere else finishes it, before the stroke begins. */
    fun penLands(onLoose: Boolean) { if (onLoose) looseBar.nudge() else finishLoose() }

    /** Done and what changes its words, beside the unfinished clipping (test hook). */
    val looseBar = LooseBar(context, onDone = { clipMenu?.dismiss(); finishLoose() }, onWords = { loosePlace()?.let { p -> changeWords(p, p.layer.loose.first()) } })
        .apply { elevation = Ui.dp(context, 10f) }
    /** The unfinished clipping that has been on screen: once it is scrolled quite away, it is finished. */
    private var looseSeen: Id? = null
    /** Keeps the bar beside its clipping as the page scrolls and zooms; away while a finger carries it. */
    fun placeLooseBar() {
        val place = loosePlace()
        val c = place?.layer?.loose?.firstOrNull()
        if (c == null) { looseSeen = null; looseBar.visibility = View.INVISIBLE; return }
        if (place.layer.held != null) { looseBar.visibility = View.INVISIBLE; return }
        if (!inSight(place, c)) {
            looseBar.visibility = View.INVISIBLE
            if (looseSeen == c.id) { looseSeen = null; screen.post { finishLoose() } }
            return
        }
        looseSeen = c.id
        looseBar.offer(if (c.pasted != null) "Edit words" else if (canChangeVerses(c)) "Change verses" else null)
        @Suppress("DEPRECATION") val foot = screen.rootWindowInsets?.systemWindowInsetBottom ?: 0
        looseBar.beside(onScreen(place, c), RectF(0f, place.chromeTop(), screen.width.toFloat(), (screen.height - foot).toFloat()))
        looseBar.visibility = View.VISIBLE
    }

    private fun inSight(place: ClipPlace, c: Placed): Boolean {
        val v = place.host.view
        return v.visibility == View.VISIBLE && RectF.intersects(onScreen(place, c), RectF(v.left.toFloat(), v.top + place.chromeTop(), v.right.toFloat(), v.bottom.toFloat()))
    }

    /** SAFE-07: a clipping that Undo made loose again comes into view, so its Done button does too. */
    fun revealLoose(edit: Edit?) {
        val id = edit?.ops?.firstNotNullOfOrNull { (it as? Op.SetClipping)?.to?.takeIf { c -> c.unfinished }?.id } ?: return
        val n = notebook
        val c = (n?.doc ?: doc).clip(id)?.takeIf { it.unfinished && it.trashedAt == null } ?: return
        if (n != null) { if (!inSight(notebookPlace(n), c)) n.view.showArea(n.view.indexOf(c.parent), c.area()); return }
        val note = graph.reader.annotationOf(c.parent)
        val at = reading.scrolls.indexOfFirst { it.surface.id == (note?.scroll ?: c.parent) }
        if (at < 0) return
        val top = (if (note != null) graph.reader.noteTop(note.id, note.scroll) ?: 0.0 else c.yMm) - page.height / page.pxPerMm * 0.3
        if (at != reading.bookIndex) reading.openBook(at, top) else if (note == null && !inSight(pagePlace(), c)) page.jumpTo(top)
        if (note != null) { panel.open(); marginNotes.showInMargin(note.id, c.yMm) }
    }

    private fun canChangeVerses(c: ScriptureClip) = c.pasted == null && around.canChangeVerses(c)

    /** Changes what an unfinished clipping says: its words in the paste box, or its verses in the picker. */
    private fun changeWords(place: ClipPlace, c: ScriptureClip) {
        clipMenu?.dismiss()
        if (c.pasted == null) changeClipVerses(place, c)
        else clipArt.words(c)?.let { (text, style) -> around.changeWords(text, style, c.look.takeIf { it != it.onPaper(ObjectLook()) }, c) }
    }

    /**
     * A clipping let go after moving (OBJECT-09, CLIP-04, CLIP-10): it lies where [ClipPlace.settle]
     * says, rewrapped to a new width if its grip was pulled while unfinished, and the change is one undo step. A clipping
     * dropped where it cannot lie goes back where it was.
     */
    private fun dropClip(place: ClipPlace, from: Placed, to0: Placed) {
        var to = to0
        if (to is PlacedObject && to.letters != (from as? PlacedObject)?.letters) Lettered.store(graph, place.workspace, to)
        val clip = to as? ScriptureClip
        if (clip != null && clip.widthMm != from.widthMm) {
            var l = place.painters().firstNotNullOfOrNull { it?.ready(clip) }
            if (l == null && (clipArt.words(clip)?.first?.plain?.length ?: 0) > LONG_PASTE) {
                // Setting a very long paste again takes a moment: off the UI thread, then this once more.
                PastePreview.worker.execute {
                    val set = clipArt.layout(clip) ?: return@execute
                    screen.post { if (place.host.clipById(from.id) == from) { place.painters().forEach { it?.seed(clip, set) }; dropClip(place, from, to0) } }
                }
                return
            }
            l = l ?: clipArt.layout(clip) ?: return
            to = around.rewrapped(place, clip, l).also { next -> place.painters().forEach { it?.seed(next, l) } }
        }
        val (settled, before) = place.settle(from, to) ?: run { place.host.view.invalidate(); return }
        // OBJECT-09: the last moved clipping lies on top.
        if (settled == from && before.isEmpty()) return
        // OBJECT-13: all it is joined to comes along, in one step.
        val fastening = place.layer.fastening(from.parent)
        val all = fastening.grip(from.id).with.ifEmpty { listOf(from) }
        val moved = all.map { if (it.id == from.id) settled else Fastening.carried(it, from, settled) }
        val was = all.associateBy { it.id }
        commitAll(place, Fastening.restacked(moved, System.currentTimeMillis()).map { was.getValue(it.id) to it }, before)
        place.layer.item(from.id)?.let { place.layer.tellHeld(it) }
    }

    fun commitClip(place: ClipPlace, from: Placed, to: Placed, before: List<Op> = emptyList()) {
        commitAll(place, listOf(from to to), before)
    }

    /** Several things on one paper changed at once: one undo step. */
    private fun commitAll(place: ClipPlace, changes: List<Pair<Placed, Placed>>, before: List<Op> = emptyList()) {
        val now = System.currentTimeMillis()
        val ops = changes.filter { (from, to) -> from != to }.mapNotNull { (from, to) ->
            val next = to.withSurface(to.surface.copy(modifiedAt = now))
            when {
                from is ScriptureClip && next is ScriptureClip -> Op.SetClipping(from, next)
                from is PlacedObject && next is PlacedObject -> Op.SetObject(from, next)
                else -> null
            }
        }
        if (ops.isEmpty()) return
        place.doc.perform(Edit(Id.new(now), place.workspace, before + ops))
        refreshUndo()
    }

    private fun gone(p: Placed, at: Long): Placed = when (p) {
        is ScriptureClip -> p.copy(trashedAt = at)
        is PlacedObject -> p.copy(trashedAt = at)
        else -> p
    }

    /** Takes [p] off with everything that lies on it alone; tape that also holds something else stays. */
    fun takeOff(place: ClipPlace, p: Placed) {
        val now = System.currentTimeMillis()
        commitAll(place, place.layer.fastening(p.parent).withRiders(p.id).ifEmpty { listOf(p) }.map { it to gone(it, now) })
    }

    /**
     * OBJECT-14: what frees [p] from the paper, or null when it is loose: the strips and stickers
     * lying across it and something else come off, and what it was pinned with by its own menu.
     */
    private fun peelOff(place: ClipPlace, p: Placed): HoldMenu.Item? {
        val f = place.layer.fastening(p.parent)
        if (!f.grip(p.id).fixed || Fastening.peels(p) && f.holding(p.id).isEmpty() && !p.taped) return null
        val off = f.holding(p.id).filter { f.stuckTo(it.id).size > 1 }
        // Something further along may be what is fastened: then nothing on this one frees it.
        val label = if (off.any { it.surface.kind != SurfaceKind.TAPE }) "Peel it free" else "Peel the tape off"
        if (off.isEmpty() && !p.taped) return null
        return HoldMenu.Item(IconDrawable.Icon.UNTAPE, label) {
            val now = System.currentTimeMillis()
            val loose = when (p) { is ScriptureClip -> p.copy(taped = false); is PlacedObject -> p.copy(taped = false); else -> p }
            commitAll(place, off.map { it to gone(it, now) } + (p to loose))
        }
    }

    /**
     * A clipping's menu on the shared hold menu (UX-15), the same on the Bible page, in the margin
     * and in notebooks: tape or untape it (CLIP-05), or while it is unfinished change its words or
     * verses (CLIP-14, PASTE-02), cross references for the verse under the finger (XREF-01), read
     * it in its Bible, send it to the back (OBJECT-09), and take it off (Undo or the wastebasket
     * brings it back with its ink, SAFE-08). While the menu is open a loose clipping shows its
     * resize grip (CLIP-04), and the menu lets touches through so it can still be dragged.
     * ([vx], [vy]) is the finger in the place's view.
     */
    private fun showClipMenu(place: ClipPlace, c: ScriptureClip, vx: Float, vy: Float) {
        clipMenu?.dismiss()
        val (ox, oy) = place.origin()
        val sx = vx + ox; val sy = vy + oy
        val items = ArrayList<HoldMenu.Item>()
        fun add(icon: IconDrawable.Icon, label: String, danger: Boolean = false, act: () -> Unit) { items += HoldMenu.Item(icon, label, danger, act = act) }
        // Tape pins it in place, once it is finished (CLIP-05, CLIP-14).
        val fixed = place.layer.fixed(c)
        val peel = peelOff(place, c)
        if (peel != null) items += peel
        else if (!fixed && !c.unfinished) add(IconDrawable.Icon.TAPE, "Tape it down") { commitClip(place, c, c.copy(taped = true)) }
        if (c.unfinished && c.pasted != null) add(IconDrawable.Icon.EDIT, "Edit words") { changeWords(place, c) }
        else if (c.unfinished && canChangeVerses(c)) add(IconDrawable.Icon.CLIP, "Change verses") { changeWords(place, c) }
        // The verse under the finger, in the clipping's own millimetres (pasted text is not scripture, PASTE-05).
        val (px, py) = place.host.toParent(c, vx, vy)
        val local = c.placement.toLocal(px, py)
        val verse = clipArt.layout(c)?.takeIf { c.pasted == null }?.let { l -> VerseHit.at(l, local.x, local.y, 2.5) }
        if (verse != null) add(IconDrawable.Icon.XREF, "Cross references") {
            val d = Ui.dp(context, 14f)
            around.crossReferences(c, verse.first, verse.second, RectF(sx - d, sy - d, sx + d, sy + d), sx)
        }
        if (c.pasted == null) add(IconDrawable.Icon.SOURCE, "Read it in its Bible") { around.readInItsBible(c) }
        items += shapeAndFrame(place, c)
        sendToBack(place, c)?.let { items += it }
        add(IconDrawable.Icon.REMOVE, "Take it off", danger = true) { takeOff(place, c) }
        if (!fixed) place.host.selected = c.id
        val at = onScreen(place, c)
        val name = reading.scrolls.firstOrNull { it.bookId == c.bookCode }?.name ?: c.bookCode
        val ref = if (c.pasted != null) clipArt.sourceLine(c).let { if (it.isEmpty()) "Pasted text" else if (it.length > 40) it.take(39).trimEnd() + "\u2026" else it }
            else c.reference(name)
        // The selection (and its width grip) stays when the menu goes: a tap on the page clears it.
        clipMenu = HoldMenu.show(screen, at, ref, items, passThrough = true, top = place.chromeTop(),
            sides = listOf(HoldMenu.Side.LEFT, HoldMenu.Side.ABOVE, HoldMenu.Side.BELOW, HoldMenu.Side.RIGHT))
    }

    /** [p] as it lies, in this screen's pixels: a menu sits beside it, never over it. */
    private fun onScreen(place: ClipPlace, p: Placed): RectF {
        val (ox, oy) = place.origin()
        val corners = p.corners.map { c -> place.host.toView(p, c.x, c.y).let { (a, b) -> a + ox to b + oy } }
        return RectF(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
    }

    /** OBJECT-09: puts [p] beneath everything else on its paper; null when it already lies there or alone. */
    private fun sendToBack(place: ClipPlace, p: Placed): HoldMenu.Item? {
        val others = (place.doc.clipsOn(p.parent) + place.doc.objectsOn(p.parent)).filter { it.id != p.id }
        if (others.none { it.stackKey < p.stackKey }) return null
        return HoldMenu.Item(IconDrawable.Icon.TO_BACK, "Send to back") {
            val low = others.minOf { Placed.stackValue(it.stackKey) }
            // What lies on it stays on it.
            val all = place.layer.fastening(p.parent).withRiders(p.id).ifEmpty { listOf(p) }; val was = all.associateBy { it.id }
            commitAll(place, Fastening.restacked(all, low - all.size).map { was.getValue(it.id) to it })
        }
    }

    /**
     * A held photo, sticker, sticky note or paper scrap: the same menu every held thing opens
     * (UX-15). While it is open the grip shows, and the thing can still be dragged. Taking it off
     * is an ordinary edit that Undo brings back, with no question asked, and so does the wastebasket
     * when it means something or has writing on it (SAFE-08).
     */
    private fun showObjectMenu(place: ClipPlace, p: Placed, vx: Float, vy: Float) {
        clipMenu?.dismiss()
        val o = p as? PlacedObject ?: return
        val items = ArrayList<HoldMenu.Item>()
        if (o.letters != null) items += HoldMenu.Item(IconDrawable.Icon.EDIT, "Edit the words") { around.typeIn(place, o) }
        if (o.surface.kind == SurfaceKind.PHOTO || o.surface.kind == SurfaceKind.SCRAP) items += shapeAndFrame(place, o)
        if (o.surface.kind == SurfaceKind.PHOTO) items += HoldMenu.Item(IconDrawable.Icon.STICKER, "Make a sticker of it") { stickerOf(o) }
        peelOff(place, o)?.let { items.add(if (o.letters != null) 1 else 0, it) }
        sendToBack(place, o)?.let { items += it }
        val tape = o.surface.kind == SurfaceKind.TAPE
        items += HoldMenu.Item(IconDrawable.Icon.REMOVE, if (tape) "Peel it off" else "Take it off", danger = true) { takeOff(place, o) }
        val fixed = place.layer.fixed(o)
        if (!fixed) place.host.selected = o.id
        val name = when (o.surface.kind) {
            SurfaceKind.PHOTO -> "Photo"
            SurfaceKind.STICKER -> "Sticker"
            SurfaceKind.STICKY_NOTE -> "Sticky note"
            SurfaceKind.TAPE -> "Tape"
            SurfaceKind.LETTERING -> "Lettering"
            else -> "Paper scrap"
        } + if (fixed) ", held down" else ""
        clipMenu = HoldMenu.show(screen, onScreen(place, o), name, items, passThrough = true, top = place.chromeTop(),
            sides = listOf(HoldMenu.Side.LEFT, HoldMenu.Side.BELOW, HoldMenu.Side.ABOVE, HoldMenu.Side.RIGHT))
    }

    fun placeOf(layer: LyingLayer): ClipPlace = when {
        layer === page.layer -> pagePlace(); layer === margin.layer -> marginPlace(); else -> notebookPlace(notebook!!)
    }

    private fun shapeAndFrame(place: ClipPlace, p: Placed) =
        HoldMenu.Item(IconDrawable.Icon.FRAME, "Shape and frame") { openLookCard(place, p) }

    /** A sticker cut and framed like photo [o], kept in the bag's sticker book (Section 9.2). */
    private fun stickerOf(o: PlacedObject) {
        val size = o.surface.size!!
        val k = (o.scale.toDouble()).coerceIn(Sheet.MIN_MM / minOf(size.width, size.height), Sheet.MAX_MM / maxOf(size.width, size.height))
        val d = bagTools.contents.liveDividers.firstOrNull() ?: return
        bagTools.keepSticker(Sheet(o.look.copy(cornerMm = o.look.cornerMm * k, frameMm = o.look.frameMm * k, borderMm = o.look.borderMm * k), size).times(k), Place(d.id, 40.0, 40.0))
        Toast.makeText(context, "The sticker is in your sticker book, in the bag.", Toast.LENGTH_SHORT).show()
    }

    /** The open shape and frame card (test hook), or null. */
    var lookCard: LookCard? = null
        private set

    /** OBJECT-17 to OBJECT-20: changes [p]'s shape, edge, frame or crop with a live preview, as one undo step. */
    private fun openLookCard(place: ClipPlace, p: Placed) {
        closeLookCard(); clipMenu?.dismiss(); place.host.selected = null
        val everywhere = MmRect(-1e6, -1e6, 1e6, 1e6)
        val ink = place.doc.inkIn(p.id, everywhere).mapNotNull { i -> graph.reader.style(i.style)?.let { i.portion to it } }
        val renderer = TileRenderer(graph.meshes)
        val swatches = bagTools.swatchBox()
        val shapes = CutShape.entries
        val v = when (p) {
            is ScriptureClip -> {
                val l = clipArt.layout(p) ?: return
                val size = MmSize(l.widthMm, l.heightMm)
                LookCard(context, "Shape and frame", size, p.look, p.scale, shapes.take(2), canCrop = false, swatches,
                    onStart = "Use for new clippings" to { graph.starting.useClipping(bible.bag, it, p.scale) }, draw = { c, chosen, k, _ ->
                    val look = chosen.roundWords()
                    // Clippings draw in pixels from their padded corner.
                    val pad = clipArt.padOf(look).toFloat()
                    c.save(); c.translate(-pad, -pad); c.scale((1 / k).toFloat(), (1 / k).toFloat())
                    clipArt.drawScrap(c, l, clipArt.binding(p), k.toFloat(), Ui.palette.desk, ink, renderer, look, reference = clipArt.referenceLine(p))
                    c.restore()
                }, onDone = { look -> commitLook(place, p, look) }, onClose = { closeLookCard() })
            }
            is PlacedObject -> {
                val bag = notebook?.book?.bag ?: bible.bag
                LookCard(context, "Shape and frame", p.surface.size!!, p.look, p.scale, shapes, canCrop = true, swatches, finishes = if (p.surface.kind == SurfaceKind.PHOTO) listOf(Finish.MATTE, Finish.GLOSSY) else emptyList(),
                    onStart = if (p.surface.kind == SurfaceKind.PHOTO) "Use for new photos" to { graph.starting.usePhoto(bag, it, p.scale) } else null, draw = { c, look, k, region ->
                    graph.objectArt.draw(c, p.looking(look).copy(rotDeg = 0f), bag, k, region, ink, renderer, Ui.palette.dark)
                }, onDone = { look -> commitLook(place, p, look) }, onClose = { closeLookCard() })
            }
            else -> return
        }
        lookCard = v
        table.layOver(v, 40f)
    }

    private fun commitLook(place: ClipPlace, p: Placed, look: ObjectLook) {
        closeLookCard()
        // As it lies now: it may have been undone or moved meanwhile.
        when (val cur = place.host.clipById(p.id)) {
            is ScriptureClip -> if (cur.look != look.roundWords()) commitClip(place, cur, place.inside(cur, cur.looking(look)))
            is PlacedObject -> if (cur.look != look) commitClip(place, cur, place.inside(cur, cur.looking(look)))
            else -> Unit
        }
    }

    fun closeLookCard(): Boolean { val v = lookCard ?: return false; lookCard = null; screen.removeView(v); return true }

    /** Changes an unfinished clipping's verses in the range picker: one undo step, rewrapped at its width. */
    private fun changeClipVerses(place: ClipPlace, c: ScriptureClip) {
        place.host.selected = null
        around.changeVerses(c) { code, fc, fv, tc, tv ->
            val cur = (place.host.clipById(c.id) as? ScriptureClip)?.takeIf { it.unfinished } ?: return@changeVerses
            val l = clipArt.typeset(cur.sourceBook, code, fc, fv, tc, tv, cur.widthMm) ?: return@changeVerses
            val next = cur.copy(surface = cur.surface.copy(division = "bible:$code"),
                bookCode = code, fromChapter = fc, fromVerse = fv, toChapter = tc, toVerse = tv).sized(MmSize(cur.widthMm, l.heightMm))
            place.painters().forEach { it?.seed(next, l) }
            commitClip(place, cur, next)
        }
    }

    private companion object {
        /** Characters beyond which pasted text is set off the UI thread. */
        const val LONG_PASTE = 12_000
    }
}

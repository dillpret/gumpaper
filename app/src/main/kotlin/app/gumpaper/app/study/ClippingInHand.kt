package app.gumpaper.app.study

import android.graphics.RectF
import android.view.Gravity
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.bible.BookPicker
import app.gumpaper.app.bible.Xrefs
import app.gumpaper.app.clip.reference
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.xref.Verse
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.text.CrossReferences
import app.gumpaper.text.ScriptureItem

/**
 * A passage picked but not yet laid down (XREF-05, CLIP-02): the card it hangs on, where it may
 * come from, and the tap that places it.
 */
internal class ClippingInHand(table: StudyTable, private val things: PaperThings, private val pictures: PicturesIn, private val pasting: NotebookPasting, private val picker: PickerCard) : StudyPart(table), Held {
    /** A picked reference waiting to be laid down (XREF-05). */
    var pending: HeldPassage? = null
        private set
    override val passage get() = pending
    var pendingView: PendingClipView? = null
    val pendingReference: String? get() = pendingView?.referenceText


    fun startPending(book: Id, row: CrossReferences.Row, refs: CrossReferences?) {
        if (row.omitted) return
        startPendingRange(book, row.first.bookId, row.first.chapter, row.first.verse, row.last.chapter, row.last.verse, refs)
    }

    /** Holds verses [fc]:[fv] to [tc]:[tv] of [code] from Bible [book], ready to lay down (XREF-05, CLIP-02). */
    fun startPendingRange(book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int, refs: CrossReferences?) {
        cancel(); things.finishLoose()
        pending = HeldPassage(book, code, fc, fv, tc, tv, refs)
        val v = PendingClipView(context)
        if (notebook != null) v.hintText = "Tap a page to lay it down"
        offerPendingSource(v)
        v.onChange = { changePendingVerses() }
        hangPending(v)
        refreshPending()
        val n = notebook
        if (n != null) n.input.placing = { x, y, _ -> pasting.placeInNotebook(n, x, y) }
        // Reading, it lies on the Bible page or in a note (owner 2026-12-21: no sending to a
        // notebook from here; a notebook takes passages from its own clip button and clippings).
        else input.placing = { x, y, inMargin -> placePending(x, y, inMargin) }
    }

    /** Shows [v], a held clipping, under the top controls. */
    private fun hangPending(v: PendingClipView) {
        v.onCancel = { cancel() }
        pendingView = v
        screen.addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        v.elevation = Ui.dp(context, 30f)
        positionPending()
    }

    /**
     * XREF-06: the held passage comes from the Bible that was pressed, with an explicit override:
     * with two or more Bibles, a "From" button names the source and offers the others.
     */
    private fun offerPendingSource(v: PendingClipView) {
        val p = pending ?: return
        val bibles = clipBibles().filter { it.trashedAt == null }
        if (bibles.size < 2) { v.offerSource(null) {}; return }
        val labels = bibleLabels(bibles)
        v.offerSource("From ${labels[p.book] ?: "another Bible"}") { pill ->
            val loc = IntArray(2); pill.getLocationInWindow(loc); val me = IntArray(2); screen.getLocationInWindow(me)
            val r = RectF((loc[0] - me[0]).toFloat(), (loc[1] - me[1]).toFloat(), (loc[0] - me[0] + pill.width).toFloat(), (loc[1] - me[1] + pill.height).toFloat())
            pendingSourceMenu = HoldMenu.show(screen, r, "Take the words from", bibles.map { b ->
                HoldMenu.Item(if (b.id == p.book) IconDrawable.Icon.DONE else null, labels[b.id] ?: "Bible", enabled = b.id != p.book) {
                    choosePendingSource(b.id)
                }
            }, sides = listOf(HoldMenu.Side.BELOW, HoldMenu.Side.RIGHT, HoldMenu.Side.LEFT))
        }
    }

    var pendingSourceMenu: PopupWindow? = null
    val pendingSource: Id? get() = pending?.book
    val pendingSourceLabel: String? get() = pendingView?.sourceLabel

    /** XREF-06: the held passage now comes from Bible [book]. */
    fun choosePendingSource(book: Id) {
        val p = pending ?: return
        val v = pendingView ?: return
        p.book = book; offerPendingSource(v); refreshPending()
    }

    /** Test hook: holds a passage of the open Bible, as the clip button's picker would. */
    fun holdPassage(code: String, fc: Int, fv: Int, tc: Int, tv: Int) = startPendingRange(bible.id, code, fc, fv, tc, tv, null)

    /** Short names for Bibles: their translation, numbered when two share one (AC-22). */
    private fun bibleLabels(bibles: List<Book>): Map<Id, String> {
        val names = HashMap<String, Int>()
        val base = bibles.associate { it.id to (BibleImport.abbrevOf(graph.reader, it.textSource) ?: "Bible") }
        return bibles.associate { b ->
            val k = base.getValue(b.id); val n = (names[k] ?: 0) + 1; names[k] = n
            b.id to if (base.values.count { it == k } > 1) "$k $n" else k
        }
    }

    /** Hangs the held clipping under the top controls, centred over the Bible panel. */
    private fun positionPending() {
        val v = pendingView ?: return
        v.post {
            val panelLeft = if (notebook != null) 0 else page.left
            val panelW = (if (notebook != null) screen.width else page.width).takeIf { it > 0 } ?: screen.width
            v.x = (panelLeft + (panelW - v.width) / 2f).coerceIn(0f, (screen.width - v.width).toFloat().coerceAtLeast(0f))
            v.y = page.chromeTopPx + Ui.dp(context, 8f)
        }
    }

    private fun refreshPending() {
        val p = pending ?: return
        val v = pendingView ?: return
        val label = p.refs?.label(Verse.of(p.code, p.fc, p.fv)!!, Verse.of(p.code, p.tc, p.tv)!!) ?: "${p.code} ${p.fc}:${p.fv}"
        val k = Ui.dp(context, 1f) * 3.2f // a little smaller than real size, held up off the page
        val l = clipArt.typeset(p.book, p.code, p.fc, p.fv, p.tc, p.tv, PENDING_WIDTH_MM)
        v.show(label, l?.let { clipArt.render(it, clipArt.look(p.book).binding, k, Ui.palette.card, reference = label) })
        positionPending()
    }

    /**
     * XREF-03: the held passage's verses change in the range picker, opened on its range
     * (owner 2026-12-21: steppers for each end felt odd; pick the range as in a date picker).
     */
    private fun changePendingVerses() {
        val p = pending ?: return
        openClipPicker(initial = ClipRange(p.code, p.fc, p.fv, p.tc, p.tv), fixedSource = p.book) { _, code, fc, fv, tc, tv ->
            val q = pending ?: return@openClipPicker
            if (code != q.code) { startPendingRange(q.book, code, fc, fv, tc, tv, q.refs); return@openClipPicker }
            q.fc = fc; q.fv = fv; q.tc = tc; q.tv = tv
            refreshPending()
        }
    }

    /**
     * Before something else is picked up: an unfinished clipping is finished, and a photo, sticker
     * or note still in the hand is laid down where it is, one Undo away, instead of vanishing. A
     * clipping in the hand has no place on the paper yet, so it is put away, and says so.
     */
    override fun settle() {
        things.finishLoose()
        if (pictures.placingLayer() != null && pictures.placeNew()) return
        putAway()
    }

    /** How often that was said (test hook). */
    var putAwayCount = 0
        private set

    /** Drops whatever is in the hand; a clipping never goes without a word. */
    fun putAway() {
        val clipping = pending != null
        if (cancel() && clipping) { putAwayCount++; table.say("The clipping in your hand was put away.") }
    }

    override fun cancel(): Boolean {
        if (pictures.placeBar != null || pictures.placingLayer() != null) {
            pictures.importing++
            for (g in listOfNotNull(notebook?.input?.clipGestures, input.clipGestures, margin.clipGestures)) g.cancel()
            for (l in listOfNotNull(notebook?.view?.layer, page.layer, margin.layer)) if (l.pending != null) l.pending = null
            input.placing = null
            pictures.hideBar()
            if (pending == null) return true
        }
        if (pending == null) return false
        pending = null
        input.placing = null; notebook?.input?.placing = null
        pendingView?.let { it.release(); screen.removeView(it) }
        pendingView = null
        return true
    }

    /**
     * Lays the held clipping where the finger tapped (XREF-05): on the Bible page, or in a note's
     * margin section. No navigation, no new note; one undo step; loose until it is finished (CLIP-14).
     */
    private fun placePending(x: Float, y: Float, inMargin: Boolean): Boolean {
        val p = pending ?: return false
        val now = System.currentTimeMillis()
        val parent: Id; val px: Double; val py: Double; val w: Double
        if (inMargin) {
            val s = margin.writableAt(x, y) ?: return false
            val (lx, ly) = margin.toSection(s, x, y)
            parent = s.note.section
            w = margin.widthFrom(s, lx).minus(3.0).coerceIn(HeldPassage.MIN_WIDTH_MM, MARGIN_CLIP_WIDTH_MM)
            px = lx.coerceAtLeast(1.0); py = ly.coerceAtLeast(1.0)
        } else {
            val l = page.layout ?: return false
            val scroll = page.surface ?: return false
            val (mx, my) = page.toSurface(x, y)
            if (mx < l.leftMm || mx > l.widthMm || my < 0 || my > l.heightMm) return false
            parent = scroll
            w = minOf(PAGE_CLIP_WIDTH_MM, l.paper.width - 4.0).coerceAtLeast(HeldPassage.MIN_WIDTH_MM)
            px = mx.coerceIn(l.leftMm + 2.0, l.widthMm - w - 2.0); py = my
        }
        val layout = clipArt.typeset(p.book, p.code, p.fc, p.fv, p.tc, p.tv, w) ?: return false
        val surface = Surface(Id.new(now), bible.id, SurfaceKind.SCRIPTURE_CLIPPING, parent = parent,
            orderKey = "", size = MmSize(w, layout.heightMm), createdAt = now, modifiedAt = now, division = "bible:${p.code}")
        val clip = ScriptureClip(surface, p.book, p.code, p.fc, p.fv, p.tc, p.tv, px, py, unfinished = true)
            .let { c -> c.looking(graph.starting.clipping(bible.bag, c.look)) }
        page.clipPainter?.seed(clip, layout); margin.clipPainter?.seed(clip, layout)
        cancel()
        doc.perform(Edit(Id.new(now), bible.id, listOf(Op.AddClipping(clip))))
        refreshUndo()
        return true
    }


    /** The Bible clippings are cut from, when another than the default one was chosen (CLIP-01). */
    private var clipSource: Id? = null

    /** The Bibles that can be cut from, in shelf order. */
    fun clipBibles(): List<Book> = BibleShelf.bibles(graph.reader, bible.bag).filter { it.textSource != null }

    fun canChangeVerses(c: ScriptureClip) = c.pasted == null && clipBibles().any { it.id == c.sourceBook && it.trashedAt == null }

    /** Changes the verses of the placed clipping [c] in the range picker. */
    fun changeVerses(c: ScriptureClip, got: (code: String, fc: Int, fv: Int, tc: Int, tv: Int) -> Unit) =
        openClipPicker(initial = ClipRange(c.bookCode, c.fromChapter, c.fromVerse, c.toChapter, c.toVerse), fixedSource = c.sourceBook) { _, code, fc, fv, tc, tv -> got(code, fc, fv, tc, tv) }

    /** A passage of one Bible book: first and last chapter and verse. */
    internal data class ClipRange(val code: String, val fc: Int, val fv: Int, val tc: Int, val tv: Int)

    /**
     * CLIP-02: a compact book, chapter and verse picker over the page (the page and the writing
     * position stay as they are). Verses are chosen as a range, like days in a date range picker
     * (book = year, chapter = month, verse = day; owner 2026-12-21). Over a notebook the passage
     * then lies down under the writing ([landPassage]); over the Bible it is held, ready to lay
     * down with a tap. [initial] opens on a range already chosen (changing the
     * verses of a held or placed clipping) from Bible [fixedSource]; [onRange] gets the new range
     * instead of holding it.
     */
    fun openClipPicker(
        initial: ClipRange? = null,
        fixedSource: Id? = null,
        onRange: ((book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int) -> Unit)? = null,
    ) {
        picker.close()
        val bibles = clipBibles()
        val src = (fixedSource?.let { f -> bibles.firstOrNull { it.id == f } }) ?: bibles.firstOrNull { it.id == clipSource }
            ?: BibleShelf.defaultBible(graph.reader, bible.bag)?.let { d -> bibles.firstOrNull { it.id == d.id } } ?: bibles.firstOrNull() ?: return
        val source = src.textSource ?: return
        val books = BibleImport.books(graph.reader, source)
        val chapterCache = HashMap<Int, List<Int>>()
        fun chapters(b: Int): List<Int> = chapterCache.getOrPut(b) {
            BibleImport.chapterNumbers(graph.reader, source, books[b].first)
        }
        val verseCache = HashMap<Pair<Int, Int>, List<Int>>()
        fun verses(b: Int, ch: Int): List<Int> = verseCache.getOrPut(b to ch) {
            val json = BibleImport.chapterItems(graph.reader, source, books[b].first, ch) ?: return@getOrPut emptyList()
            ScriptureItem.parseChapter(json).mapNotNull { (it as? ScriptureItem.Verse)?.verse }.distinct().sorted()
        }
        // AC-22, AC-24: with several Bibles, a row of their names chooses the source copy.
        val header = if (bibles.size < 2 || fixedSource != null) null else LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); text = "From" },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = Ui.dp(context, 8f).toInt() })
            val names = HashMap<String, Int>()
            for (b in bibles) {
                val base = BibleImport.abbrevOf(graph.reader, b.textSource) ?: "Bible"
                val n = (names[base] ?: 0) + 1; names[base] = n
                val label = if (bibles.count { (BibleImport.abbrevOf(graph.reader, it.textSource) ?: "Bible") == base } > 1) "$base $n" else base
                val pill = Ui.pill(context, label) { clipSource = b.id; openClipPicker() }.apply { contentDescription = "From $label" }
                Ui.selected(pill, b.id == src.id)
                addView(pill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = Ui.dp(context, 6f).toInt() })
            }
        }
        val start = initial?.let { c -> books.indexOfFirst { it.first == c.code }.takeIf { it >= 0 }?.let { BookPicker.Range(it, c.fc, c.fv, c.tc, c.tv) } }
        val p = BookPicker(context, books.map { it.second }, books.map { it.first }, ::chapters, -1,
            onPick = { _, _ -> }, onClose = { picker.close() },
            verses = ::verses,
            onPickRange = { b, fc, fv, tc, tv ->
                picker.close()
                if (onRange != null) onRange(src.id, books[b].first, fc, fv, tc, tv)
                // CLIP-12: in a notebook the passage lies down by itself; reading, a tap says where.
                else if (notebook?.let { pasting.landPassage(it, src.id, books[b].first, fc, fv, tc, tv) } != true)
                    startPendingRange(src.id, books[b].first, fc, fv, tc, tv, Xrefs.forSource(context, graph.reader, source))
            },
            maxVerses = HeldPassage.MAX_VERSES, initial = start,
            header = header, titleText = if (initial != null) "Change the verses" else "Choose a passage to place",
            takeText = if (onRange != null) "Done" else "Place it")
        // Above a held passage (its own card hangs at 30 dp), so changing its verses is never hidden.
        picker.show(p, 34f)
    }

    companion object {
        /** XREF-05: a new clipping's width on the Bible page, in a margin section, and while held. */
        const val PAGE_CLIP_WIDTH_MM = 80.0
        const val MARGIN_CLIP_WIDTH_MM = 70.0
        const val PENDING_WIDTH_MM = 70.0
    }
}

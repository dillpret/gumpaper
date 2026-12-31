package app.gumpaper.app.study

import android.content.ClipboardManager
import android.text.Html
import android.text.Spanned
import android.util.Log
import app.gumpaper.app.bag.swatchBox
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.clip.ClipLanding
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.Settings
import app.gumpaper.store.insertPastedText
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.PasteReader
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.TypedText

/**
 * Words and passages laid in a notebook (PASTE-01 to PASTE-06, CLIP-12): the paste box, text
 * shared from other apps, and finding a clear place on the page.
 */
internal class NotebookPasting(table: StudyTable, private val things: PaperThings, private val pictures: PicturesIn, private val picker: PickerCard, private val held: Held, private val travel: Travel, private val closeBag: () -> Unit) : StudyPart(table) {
    /** Stores words for a pasted clipping, before the edit that shows them (PASTE-05, ENG-16). */
    private fun storeWords(book: Id, text: TypedText, layout: FrozenLayout, style: PasteStyle): Id {
        val row = PastedText(Id.new(), book, text.encode(), layout.encode(), style.encode())
        clipArt.keep(row.id, text, layout, style)
        graph.saves.submit(PendingWrite("pasted text") { it.insertPastedText(row) })
        return row.id
    }

    /** The next paste starts from the same look and width, without this one's source. */
    private fun rememberPaste(style: PasteStyle) = graph.saveMeta(pasteStyleKey, style.copy(source = "").encode())

    /** [c] rewrapped to its new width (CLIP-04, PASTE-02), its text typeset as [l]. */
    fun rewrapped(place: PaperThings.ClipPlace, c: ScriptureClip, l: FrozenLayout): ScriptureClip {
        val (text, style) = clipArt.words(c) ?: return c.sized(MmSize(c.widthMm, l.heightMm))
        val now = style.copy(widthMm = c.widthMm)
        rememberPaste(now)
        return c.copy(pasted = storeWords(place.workspace, text, l, now)).sized(MmSize(c.widthMm, l.heightMm))
    }

    /** Lays the held passage on the notebook page under ([x], [y]) (CLIP-01): one undo step, loose until it is finished. */
    fun placeInNotebook(n: NotebookMode, x: Float, y: Float): Boolean {
        val p = held.passage ?: return false
        val (i, lx, ly) = n.view.pageAt(x, y) ?: return false
        val pageSurface = n.view.pages.getOrNull(i) ?: return false
        val w = notebookClipWidth(n)
        val layout = clipArt.typeset(p.book, p.code, p.fc, p.fv, p.tc, p.tv, w) ?: return false
        // The finger marks the clipping's top centre; it stays on the page.
        var px = lx - w / 2; var py = ly
        px = px.coerceIn(2.0, (n.binding.paperArea.width - w - 2.0).coerceAtLeast(2.0))
        n.binding.heightMm?.let { h -> py = py.coerceIn(2.0, (h - layout.heightMm - 2.0).coerceAtLeast(2.0)) }
        layInNotebook(n, pageSurface, layout, px, py, p.cut)
        return true
    }

    private fun words(id: Id, paper: ObjectLook?) = Cut(SurfaceKind.TEXT_CLIPPING, null) { s, x, y ->
        ScriptureClip.ofPasted(s, id, x, y).let { c -> paper?.let(c::looking) ?: c }
    }

    /** How wide a passage is laid in notebook [n]: the usual width, or what its page holds. */
    private fun notebookClipWidth(n: NotebookMode): Double =
        n.binding.widthMm?.let { minOf(NOTEBOOK_CLIP_WIDTH_MM, it - 8.0).coerceAtLeast(HeldPassage.MIN_WIDTH_MM) } ?: NOTEBOOK_CLIP_WIDTH_MM

    /** CLIP-12: a passage just picked lies down by itself ([land]). False when it must be laid by hand. */
    fun landPassage(n: NotebookMode, book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int): Boolean =
        land(n, clipArt.typeset(book, code, fc, fv, tc, tv, notebookClipWidth(n)) ?: return false, Cut.passage(book, code, fc, fv, tc, tv))

    /**
     * Something picked or pasted lies down by itself under the lowest writing in view, or on the
     * next page when this one is full, with no tap to say where (CLIP-12, PASTE-06). It is loose,
     * so a finger moves it, and one Undo takes it back.
     */
    private fun land(n: NotebookMode, layout: FrozenLayout, cut: Cut): Boolean {
        val view = n.view
        val i = view.currentPage
        if (view.pages.getOrNull(i) == null || view.pxPerMm <= 0f) return false
        held.settle()
        val w = layout.widthMm; val h = layout.heightMm
        val seen = view.seenOf(i)
        var at = i
        var spot = ClipLanding.below(n.boxesOn(i, seen, h), seen, view.areaOf(i), w, h)
        if (spot == null && i + 1 in view.pages.indices) {
            val next = view.areaOf(i + 1)
            spot = ClipLanding.below(n.boxesOn(i + 1, next, h), next, next, w, h)?.also { at = i + 1 }
        }
        val p = spot ?: ClipLanding.atFoot(seen, view.areaOf(i), w, h)
        val id = layInNotebook(n, view.pages[at], layout, p.x, p.y, cut)
        view.glow(id)
        view.makeRoom(at, p.y, p.y + h)
        return true
    }

    /** A new clipping has the edge and frame new ones start with (OBJECT-28), unless its paper brings its own. */
    private fun starting(c: ScriptureClip) = graph.starting.clipping(bible.bag, c.look).let { l -> if (l == c.look) c else c.looking(l) }

    /** Lays [cut] on [pageSurface] with its corner at ([px], [py]): one undo step, loose until it is finished (CLIP-14, PASTE-02). */
    private fun layInNotebook(n: NotebookMode, pageSurface: Surface, layout: FrozenLayout, px: Double, py: Double, cut: Cut): Id {
        val now = System.currentTimeMillis()
        val clip = starting(cut.on(Surface(Id.new(now), n.book.id, cut.kind, parent = pageSurface.id,
            orderKey = "", size = MmSize(layout.widthMm, layout.heightMm), createdAt = now, modifiedAt = now, division = cut.division), px, py)).copy(unfinished = true)
        n.view.clipPainter?.seed(clip, layout)
        held.cancel()
        // Laid on the waiting blank page, the page is kept in the same step (NOTE-05).
        n.doc.perform(Edit(Id.new(now), n.book.id, n.input.materialize(pageSurface.id) + Op.AddClipping(clip)))
        refreshUndo()
        return clip.id
    }


    /** The open preview of pasted text, or null. */
    var pastePreview: PastePreview? = null
        private set
    private val pasteStyleKey get() = Settings.pasteStyle(bible.bag)
    /** Reads the clipboard, only ever when the Paste button is tapped, and opens the preview. */
    fun pasteFromClipboard() {
        // IMPORT-01: a copied picture is held over the page to be placed; words open the preview.
        pictures.copiedPicture()?.let { pictures.takePicture(it); return }
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val items = (0 until (clip?.itemCount ?: 0)).map { clip!!.getItemAt(it) }
        val rich = items.firstNotNullOfOrNull { it.htmlText ?: (it.text as? Spanned)?.let { s -> Html.toHtml(s, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE) } }
        pasteText(rich, items.mapNotNull { it.text?.toString() }.joinToString("\n\n"))
    }

    /**
     * Opens the preview on [html] or [plain] text over the open notebook page (PASTE-01, PASTE-04).
     * The page and the writing position stay as they are. [source] starts off the source line.
     */
    fun pasteText(html: String?, plain: String?, source: String = "") {
        PastePreview.worker.execute {
            val t = PasteReader.read(html, plain)
            screen.post {
                if (notebook == null || !screen.isAttachedToWindow) return@post
                if (t.isEmpty) { table.say("There is no copied text to paste. Copy some words in another app first."); return@post }
                val last = graph.reader.meta(pasteStyleKey)?.let { runCatching { PasteStyle.decode(it) }.onFailure { e -> Log.w("GumPaper", "the last paste's look can't be read", e) }.getOrNull() } ?: PasteStyle()
                openPastePreview(t, last.copy(source = source))
            }
        }
    }

    /** Opens the paste box on [text], or on the words of the unfinished clipping [editing]. */
    fun openPastePreview(text: TypedText, style: PasteStyle, paper: ObjectLook? = null, editing: ScriptureClip? = null) {
        val n = notebook ?: return
        closePastePreview(); picker.close(); things.clipMenu?.dismiss(); closeBag()
        val v = PastePreview(context, graph.fonts, clipArt, text, style, n.binding, bagTools.swatchBox(), bagPapers(), paper, graph.objectArt, bible.bag, editing != null,
            onPlace = { t, s, l, p ->
                if (editing != null) reword(things.notebookPlace(n), editing.id, t, s, l, p)
                else if (!land(n, l, words(storeWords(n.book.id, t, l, s), p))) return@PastePreview
                rememberPaste(s)
                closePastePreview()
            }, onClose = { closePastePreview() })
        pastePreview = v
        table.layOver(v, 34f)
    }

    /** Clipping [id] says [t] instead, on [paper]: one undo step, or none when nothing changed. Its shape and frame stay. */
    private fun reword(place: PaperThings.ClipPlace, id: Id, t: TypedText, s: PasteStyle, l: FrozenLayout, paper: ObjectLook?) {
        val cur = place.host.clipById(id) as? ScriptureClip ?: return
        if (!cur.unfinished) return
        val plain = ObjectLook()
        // Paper with an edge of its own brings that along, unless this piece was given a shape already.
        val look = if (paper != null && cur.look.copy(paperArgb = plain.paperArgb) == plain) paper else cur.look.onPaper(paper ?: plain)
        if (clipArt.words(cur) == t to s && look == cur.look) return
        val next = cur.copy(pasted = storeWords(place.workspace, t, l, s)).looking(look).sized(MmSize(l.widthMm, l.heightMm))
        place.painters().forEach { it?.seed(next, l) }
        things.commitClip(place, cur, next)
    }

    /** The papers in the bag that words can be printed on (PASTE-01): not the see-through ones, nor those patterned with a picture. */
    private fun bagPapers(): List<Sheet> = bagTools.contents.items
        .filter { it.stationery.tool == ToolType.SCRAP && it.stationery.trashedAt == null }
        .mapNotNull { it.stationery.style?.let { s -> graph.reader.look(s) } as? Sheet }
        .filter { it.look.opaque && it.look.pattern != SheetPattern.PICTURE }

    fun closePastePreview(): Boolean {
        val v = pastePreview ?: return false
        pastePreview = null
        v.hideKeyboard(); screen.removeView(v)
        return true
    }

    /**
     * PASTE-01: text shared from another app goes into the open notebook, else the one last open
     * beside this Bible. With no notebook yet it waits for one to be made.
     */
    fun takeShared() {
        if (SharedText.waiting == null) return
        screen.post {
            val t = SharedText.waiting ?: return@post
            if (notebook == null) {
                val book = lastNotebook() ?: NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull()
                if (book == null) {
                    if (!t.told) table.say("Pasted text goes in a notebook. Make one from your bag, and your shared text will be waiting there.")
                    t.told = true
                    return@post
                }
                travel.openNotebook(book) // which asks again
                return@post
            }
            SharedText.waiting = null
            pasteText(t.html, t.plain, t.source)
        }
    }

    /** The notebook last open beside this Bible: a passage held while reading can be laid in it. */
    private fun lastNotebook(): Book? = graph.reader.meta(Settings.lastNotebook(bible.id))?.let { id ->
        NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }
    }

    private companion object {
        /** A new clipping's width on a notebook page (CLIP-01), narrower pages permitting. */
        const val NOTEBOOK_CLIP_WIDTH_MM = 90.0
    }
}

package app.gumpaper.app.study

import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.core.model.ColourName
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.SpokenPage
import app.gumpaper.text.letter.Lettering
import kotlin.math.abs

/**
 * What screen readers find on the papers of the study screen: every verse in view with its words,
 * the headings, the labels of notes, whatever is laid on the page, the notes in the margin and an
 * open notebook's pages. Handwriting can't be read out, so it is only said to be there.
 */
internal class PageWords(table: StudyTable, private val reading: ReadingPlace, private val hold: (x: Float, y: Float) -> Boolean) : StudyPart(table) {
    private var over: Pair<View, SpokenParts>? = null

    /** Moves most of a screen on, so the last lines are still there to go on from; false at the end. */
    private fun turn(view: View, forward: Boolean, at: () -> Double, pan: (Float) -> Unit): Boolean {
        val was = at()
        pan(view.height * (if (forward) -0.8f else 0.8f))
        return abs(at() - was) > 0.5
    }

    val onBible = SpokenParts(page, table.ipv, { f -> turn(page, f, { page.oy }) { page.panBy(0f, it) } }) { onPage() }
    val inNotes = SpokenParts(margin, table.ipv, { f -> turn(margin, f, { margin.scrollY }) { margin.panBy(0f, it) } }) { inMargin() }

    /** What a screen reader finds in the open notebook, or null with none open. */
    val pages: SpokenParts? get() = over?.second

    fun open(n: NotebookMode?) {
        over = n?.let { it.view to SpokenParts(it.view, table.ipv, { f -> turn(it.view, f, { it.view.oy }) { d -> it.view.panBy(0f, d) } }) { inNotebook(it) } }
    }

    /** The papers were redrawn. */
    fun drawn(view: View) { (if (view === page) onBible else if (view === margin) inNotes else over?.takeIf { it.first === view }?.second)?.drawn() }

    /** A finger exploring over the ink view: passed on to the paper under it. */
    fun hover(e: MotionEvent): Boolean {
        val (v, parts) = over ?: if (margin.visibility == View.VISIBLE && e.x >= margin.left && e.x < margin.right) margin to inNotes else page to onBible
        val other = if (v === page) inNotes else if (v === margin) onBible else null
        other?.hover(0f, 0f, MotionEvent.ACTION_HOVER_EXIT)
        return parts.hover(e.x - v.left, e.y - v.top, e.actionMasked)
    }

    private fun onPage(): List<SpokenParts.Part> {
        val l = page.layout ?: return emptyList()
        val k = page.pxPerMm
        if (k <= 0f) return emptyList()
        fun px(x0: Double, y0: Double, x1: Double, y1: Double) = RectF(((x0 - page.ox) * k).toFloat(), ((y0 - page.oy) * k).toFloat(), ((x1 - page.ox) * k).toFloat(), ((y1 - page.oy) * k).toFloat())
        val out = ArrayList<SpokenParts.Part>()
        val name = reading.scrollName
        for (p in SpokenPage.parts(l, page.oy, page.oy + page.height / k)) {
            val lines = p.boxes.map { px(it.left, it.top, it.right, it.bottom) }
            val all = RectF(); lines.forEach(all::union)
            // Pressed on one of its own lines that is in view, not on a neighbour sharing the line.
            val on = lines.firstOrNull { it.centerY() > 0 && it.centerY() < page.height } ?: continue
            if (!p.isVerse) { out += SpokenParts.Part("heading" to p.text, p.text, all, heading = true, tappable = false); continue }
            val x = on.centerX().coerceIn(1f, page.width - 1f); val y = on.centerY()
            out += SpokenParts.Part(Triple(page.surface, p.chapter, p.verse), "$name ${p.chapter}:${p.verse}. ${p.text}", all, x to y,
                // A plain tap on scripture does nothing (XREF-01), unless something is being laid down.
                tappable = table.placing, pressLabel = "Lay it here", holdLabel = "Cross references", hold = { hold(x, y) }, shape = lines)
        }
        page.labelBoxes().forEach { (note, r) -> out += SpokenParts.Part("label" to note, "Label of a note", r, pressLabel = "Show the note") }
        page.surface?.let { s -> out += lying(page.layer.on(s)) { x, y -> ((x - page.ox) * k).toFloat() to ((y - page.oy) * k).toFloat() } }
        return out
    }

    private fun inMargin(): List<SpokenParts.Part> {
        val k = margin.pxPerMm
        if (k <= 0f || margin.visibility != View.VISIBLE) return emptyList()
        return margin.sections.map { s ->
            val where = s.fragments.firstOrNull()?.let { f -> page.layout?.let { Clipping.reference(it, f, margin.bookName) } }
            val label = (if (where != null) "Note on $where" else "Note") + if (s.ink.isEmpty()) ", nothing written yet" else ", handwritten"
            val top = margin.screenY(s.placed.top); val bottom = margin.screenY(s.placed.bottom)
            SpokenParts.Part(s.note.id, label, RectF(0f, top, margin.width.toFloat(), bottom), selected = margin.focused == s.note.id,
                pressLabel = "Write on this note", press = { margin.onSectionTapped?.invoke(s, null) })
        }
    }

    private fun inNotebook(n: NotebookMode): List<SpokenParts.Part> {
        val v = n.view; val k = v.pxPerMm
        if (k <= 0f) return emptyList()
        val out = ArrayList<SpokenParts.Part>()
        for ((i, p) in v.pages.withIndex()) {
            val (l, t) = v.pageScreen(i, 0.0, 0.0)
            val r = v.pageBox(i)
            if (r.bottom < 0 || r.top > v.height) continue
            val lying = v.layer.on(p.id); val heads = v.headingsOn(p.id)
            val written = n.doc.hasInkOn(p.id)
            val what = if (written) "handwriting on it" else if (lying.isEmpty() && heads.isEmpty()) "empty" else "no handwriting on it"
            out += SpokenParts.Part(p.id, (if (n.binding.paged) "Page ${i + 1} of ${v.pages.size}, " else "Endless page, ") + what, r, tappable = false)
            heads.forEach { h -> out += SpokenParts.Part(h.id, "Heading ${h.level}, handwritten", RectF(l + (h.xMm * k).toFloat(), t + (h.yMm * k).toFloat(), l + ((h.xMm + h.rect.width) * k).toFloat(), t + ((h.yMm + h.rect.height) * k).toFloat()), heading = true, tappable = false) }
            out += lying(lying) { x, y -> v.pageScreen(i, x, y) }
        }
        return out
    }

    /** Clippings with their words, and photos, stickers, tape and paper by what they are. */
    private fun lying(all: List<Placed>, view: (Double, Double) -> Pair<Float, Float>) = all.map { o ->
        val c = listOf(0.0 to 0.0, o.widthMm to 0.0, o.widthMm to o.heightMm, 0.0 to o.heightMm).map { (x, y) -> o.placement.toView(x, y).let { view(it.x, it.y) } }
        val r = RectF(c.minOf { it.first }, c.minOf { it.second }, c.maxOf { it.first }, c.maxOf { it.second })
        SpokenParts.Part(o.id, words(o), r, tappable = table.placing, pressLabel = "Lay it here")
    }

    private fun words(o: Placed): String = when (o) {
        is ScriptureClip -> {
            val text = clipArt.layout(o)?.let(SpokenPage::all).orEmpty()
            if (o.pasted != null) "Pasted text. $text"
            else "Clipping of ${reading.nameOf(o.bookCode)} ${o.fromChapter}:${o.fromVerse}" + (if (o.toChapter != o.fromChapter) " to ${o.toChapter}:${o.toVerse}" else if (o.toVerse != o.fromVerse) " to ${o.toVerse}" else "") + ". $text"
        }
        is PlacedObject -> o.letters?.let { graph.letters.of(it)?.lettering?.layout?.let(SpokenPage::all) }?.let { "Lettering. $it" } ?: when (o.surface.kind) {
            SurfaceKind.PHOTO -> "Photo"
            SurfaceKind.STICKER -> o.look.art?.let { "Sticker, ${it.replace('-', ' ')}" } ?: "Sticker"
            SurfaceKind.TAPE -> "Strip of tape, ${ColourName.of(o.look.paperArgb)}"
            SurfaceKind.STICKY_NOTE -> "Sticky note, ${ColourName.of(o.look.paperArgb)}"
            else -> "Piece of paper, ${ColourName.of(o.look.paperArgb)}"
        }
        else -> "Something laid on the page"
    }
}

package app.gumpaper.app.study

import app.gumpaper.app.letters.LetterEditor
import app.gumpaper.app.surface.LetterPen
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.insertPastedText
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.letter.Lettering
import app.gumpaper.text.paste.TypedText

/**
 * Typed lettering on the paper (Section 9.4): opening the typing box, and storing what was typed.
 */
internal class LetteringOnPaper(study: StudyScreen) : StudyPart(study) {

    /** The lettering being typed, or null. */
    var letterEditor: LetterEditor? = null
        private set

    /** A finger tapped the paper with a lettering style in hand. False when it only lets go of what was selected. */
    fun fingerLetters(x: Float, y: Float, inMargin: Boolean): Boolean {
        val st = study.hand.letterStyle?.let(study.hand::letterStyleOf) ?: return false
        if (study.things.clipMenu?.isShowing == true || listOfNotNull(notebook?.view?.layer, page.layer, margin.layer).any { it.selected != null }) return false
        fun begin(layer: LyingLayer, paper: Id, area: MmRect, px: Double, py: Double, before: List<Op>): Boolean {
            if (px < area.minX || px > area.maxX || py < area.minY || py > area.maxY) return false
            beginLetters(LetterPen.Begin(layer, paper, area, px, py, null, before, LetterPen.lettering(layer, paper, px, py)), st)
            return true
        }
        val n = notebook
        if (n != null) {
            val (i, px, py) = n.view.pageAt(x, y) ?: return false
            val id = n.view.pages.getOrNull(i)?.id ?: return false
            return begin(n.view.layer, id, MmRect(if (n.binding.widthMm == null) -1e9 else 0.0, if (n.binding.heightMm == null) -1e9 else 0.0, n.binding.widthMm ?: 1e9, n.binding.heightMm ?: 1e9), px, py, n.input.materialize(id))
        }
        if (inMargin) {
            val s = margin.writableAt(x, y) ?: return false; val (px, py) = margin.toSection(s, x, y)
            return begin(margin.layer, s.note.section, MmRect(0.0, 0.0, margin.widthFrom(s, 0.0), 1e9), px, py, emptyList())
        }
        val l = page.layout ?: return false; val (px, py) = page.toSurface(x, y)
        return begin(page.layer, page.surface ?: return false, MmRect(0.0, 0.0, l.widthMm, l.heightMm), px, py, emptyList())
    }

    fun beginLetters(b: LetterPen.Begin) { study.hand.letterStyle?.let(study.hand::letterStyleOf)?.let { beginLetters(b, it) } }

    /** Opens the typing box where the pen or finger began (LETTER-01), or in the lettering it tapped. */
    private fun beginLetters(b: LetterPen.Begin, style: LetterStyle) {
        val place = study.things.placeOf(b.layer)
        if (b.on != null) { typeIn(place, b.on); return }
        // The words run to the edge of their paper before they wrap; on endless paper, to the edge of the screen.
        val seen = place.host.view.width / place.host.pxPerMm.toDouble()
        val left = b.xMm - b.area.minX - EDGE_MM; val right = b.area.maxX - b.xMm - EDGE_MM
        val room = when (style.align) {
            LetterAlign.LEFT -> right; LetterAlign.CENTRE -> 2 * minOf(left, right); LetterAlign.RIGHT -> left
        }.coerceIn(MIN_LETTER_ROOM_MM, maxOf(MIN_LETTER_ROOM_MM, minOf(seen * 0.8, LetterSetting.MAX_WRAP_MM)))
        // The line stands with the pen's point half way up its letters.
        val y = maxOf(b.yMm - LetterTypesetter.baselineOf(style.sizeMm) + style.sizeMm * 0.33, b.area.minY)
        val setting = LetterSetting(style, b.wrapMm)
        // A box pulled out keeps its place; words begun with a tap grow from where they line up.
        val spot = LetterEditor.Spot(b.xMm, y, roomMm = room, fresh = b.wrapMm == null)
        openLetters(place, b.paper, TypedText.EMPTY, setting, spot) { typed ->
            if (typed == null) return@openLetters
            val now = System.currentTimeMillis()
            val surface = Surface(Id.new(now), place.workspace, SurfaceKind.LETTERING, parent = b.paper,
                orderKey = Placed.stackKeyOf(now), size = MmSize(typed.lettering.widthMm, typed.lettering.heightMm), createdAt = now, modifiedAt = now)
            val o = lettered(PlacedObject(surface, ObjectLook(), typed.xMm, typed.yMm), typed.lettering)
            storeLetters(place, o)
            place.doc.perform(Edit(Id.new(now), place.workspace, b.before + Op.AddObject(o)))
            b.layer.land(o)
            study.refreshUndo()
        }
    }

    /** Types in lettering that already lies there (LETTER-03): one undo step, or none when nothing changed. */
    fun typeIn(place: PaperThings.ClipPlace, o: PlacedObject): Boolean {
        val was = o.letters?.let(graph.letters::of)?.lettering ?: return false
        study.things.clipMenu?.dismiss(); place.host.selected = null
        val seen = place.host.view.width / place.host.pxPerMm.toDouble()
        val spot = LetterEditor.Spot(o.xMm, o.yMm, o.rotDeg, o.scale, roomMm = maxOf(seen * 0.8 / o.scale, was.widthMm))
        openLetters(place, o.parent, was.text, was.setting, spot) { typed ->
            val cur = place.host.clipById(o.id) as? PlacedObject ?: return@openLetters
            if (typed == null) study.things.takeOff(place, cur)
            else if (typed.lettering.text != was.text || typed.lettering.setting != was.setting) {
                val next = lettered(cur, typed.lettering).placedAt(xMm = typed.xMm, yMm = typed.yMm)
                storeLetters(place, next)
                study.things.commitClip(place, cur, next)
                place.layer.item(o.id)?.let(place.layer::land)
            } else place.layer.land(cur)
        }
        place.layer.typing = o.id
        return true
    }

    /** [o] showing [l] instead: its words under a new id, since what is stored never changes (ENG-16). */
    fun lettered(o: PlacedObject, l: Lettering): PlacedObject {
        val id = Id.new(); graph.letters.keep(id, l)
        return o.copy(surface = o.surface.copy(size = MmSize(l.widthMm, l.heightMm), outline = null), look = o.look.copy(letters = id))
    }

    /** Saves the words of [o], before the edit that shows them (ENG-16, LETTER-07). */
    fun storeLetters(place: PaperThings.ClipPlace, o: PlacedObject) {
        val id = o.letters ?: return; val l = graph.letters.of(id)?.lettering ?: return
        val row = PastedText(id, place.workspace, l.text.encode(), l.layout.encode(), l.setting.encode())
        graph.saves.submit(PendingWrite("lettering") { it.insertPastedText(row) })
    }

    /** The typing box over [paper]; [done] gets what was typed, or null when no words are left. */
    private fun openLetters(place: PaperThings.ClipPlace, paper: Id, text: TypedText, setting: LetterSetting, spot: LetterEditor.Spot, done: (LetterEditor.Typed?) -> Unit) {
        finishLetters(); study.things.clipMenu?.dismiss(); study.hand.eraserPopup?.dismiss()
        val view = place.host.view; val layer = place.layer
        val lies = object : LetterEditor.Paper {
            private var last = 0f to 0f
            override fun at(xMm: Double, yMm: Double): Pair<Float, Float> { layer.toView(paper, xMm, yMm)?.let { (x, y) -> last = x + view.left to y + view.top }; return last }
            override val pxPerMm get() = place.host.pxPerMm
            override val argb get() = layer.paperArgb
            override fun slide(dyPx: Float) { when { view === margin -> margin.panBy(0f, dyPx); view === page -> page.panBy(0f, dyPx); else -> notebook?.view?.panBy(0f, dyPx) } }
        }
        val insets = study.rootWindowInsets
        @Suppress("DEPRECATION") val top = insets?.systemWindowInsetTop ?: 0
        val styles = bagTools.contents.lettering().mapNotNull { it.stationery.style?.let(graph.reader::look) as? LetterStyle }
        val v = LetterEditor(context, graph.letters, lies, text, setting, spot, styles, bagTools.contents.swatches, top) { typed ->
            letterEditor?.let(study::removeView); letterEditor = null
            done(typed)
            layer.typing = null
        }
        letterEditor = v
        study.layOver(v, 40f)
    }

    /** Keeps what is being typed and closes the typing box (Back, or going elsewhere). */
    fun finishLetters(): Boolean { (letterEditor ?: return false).finish(); return true }

    private companion object {
        /** New lettering keeps this far from its paper's edge, and always has room for a word. */
        const val EDGE_MM = 4.0
        const val MIN_LETTER_ROOM_MM = 30.0
    }
}

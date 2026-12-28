package app.gumpaper.app.study

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.bible.XrefSlip
import app.gumpaper.app.bible.Xrefs
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.xref.Verse
import app.gumpaper.store.BibleImport
import app.gumpaper.text.CrossReferences
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.Markers
import app.gumpaper.text.layout.VerseHit

/**
 * Cross references and footnote markers (XREF-01 to XREF-10): what a finger held on a verse opens,
 * and the light on the verses it speaks of.
 */
internal class CrossRefSlips(table: StudyTable, private val reading: ReadingPlace, private val inHand: ClippingInHand, private val links: ClippingLinks, private val travel: Travel) : StudyPart(table) {

    var xrefSlip: XrefSlip? = null
    /** The open slip, for tests. */
    val slip: XrefSlip? get() = xrefSlip
    /** The verse (chapter, verse) under Bible panel point ([x], [y]), or null. */
    private fun verseAt(x: Float, y: Float): Pair<Int, Int>? {
        val l = page.layout ?: return null
        val (mx, my) = page.toSurface(x, y)
        return VerseHit.at(l, mx, my, reachMm = (10f / page.pxPerMm.coerceAtLeast(1f)).toDouble().coerceAtMost(2.5))
    }

    fun canHoldAt(x: Float, y: Float): Boolean = inHand.pending == null && (page.lyingAt(x, y).isNotEmpty() || verseAt(x, y) != null)

    /** A finger held on the Bible: a clipping's menu, a marker's slip, or the verse's cross references. */
    fun holdAt(x: Float, y: Float): Boolean {
        if (inHand.pending != null) return false
        if (showMarker(x, y)) return true
        val (ch, v) = verseAt(x, y) ?: return false
        val l = page.layout ?: return false
        val code = reading.scroll?.bookId ?: return false
        page.lit = VerseHit.boxes(l, ch, v)
        val r = page.litBounds() ?: return false
        r.offset(page.left.toFloat(), page.top.toFloat())
        openXref(bible.id, code, ch, v, r, x + page.left, lightsPage = true)
        return true
    }

    /**
     * Opens the slip for [code] [ch]:[v] with text from Bible [book] (XREF-06), pointing at [anchor]
     * (screen-view pixels). Never changes note focus (XREF-01).
     */
    fun openXref(book: Id, code: String, ch: Int, v: Int, anchor: RectF, x: Float, lightsPage: Boolean, notice: String? = null) {
        val verse = Verse.of(code, ch, v) ?: return
        val source = clipArt.look(book).source
        val refs = source?.let { Xrefs.forSource(context, graph.reader, it) }
        val name = reading.nameOf(code)
        val note = when {
            source == null -> "This Bible's text is not available."
            refs == null -> Xrefs.failure ?: "Cross references are not available in this copy of GumPaper."
            else -> notice
        }
        raiseSlip(book, refs, lightsPage) {
            it.show("$name $ch:$v", refs?.count(verse) ?: 0, anchor, x, note, "OpenBible.info", "No cross references are listed for this verse.") { from, limit ->
                refs?.rows(verse, from, limit).orEmpty()
            }
        }
    }

    /** Puts up a slip in Bible [book]'s own paper and print, whose rows open or clip passages of that Bible; [fill] says what it lists. */
    private fun raiseSlip(book: Id, refs: CrossReferences?, lightsPage: Boolean, fill: (XrefSlip) -> Unit) {
        closeXref(animated = false)
        val look = clipArt.look(book)
        val lb = look.binding
        val slip = XrefSlip(context, lb.paperArgb, lb.bodyArgb, lb.chapterNumberArgb,
            graph.fonts.typeface(FontRef(lb.bodyFamily)), graph.fonts.typeface(FontRef(lb.headingFamily, 600)))
        slip.abbrev = BibleImport.abbrevOf(graph.reader, look.source) ?: "ESV"
        slip.elevation = Ui.dp(context, 30f)
        slip.topClear = page.top + page.chromeTopPx + Ui.dp(context, 6f)
        slip.onOpen = { row -> openReference(book, row) }
        slip.onClip = { row -> closeXref(animated = true); inHand.startPending(book, row, refs) }
        slip.onGone = { screen.removeView(slip); if (xrefSlip === slip) xrefSlip = null; if (lightsPage) { page.lit = emptyList(); page.litLevel = 0f } }
        screen.addView(slip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        xrefSlip = slip
        fill(slip)
        if (lightsPage) animateLit(1f)
    }

    /**
     * XREF-05: reads [row]'s passage in Bible [book], the one the references came from. Back returns
     * to where the verse was pressed, in one press, a notebook page included (NAV-11).
     */
    private fun openReference(book: Id, row: CrossReferences.Row) {
        if (row.omitted) return
        val own = if (book == bible.id) bible else graph.reader.books(bible.bag).firstOrNull { it.id == book && it.trashedAt == null } ?: return
        // It leaves with the page it was on: there is no verse left to slide back into.
        closeXref(animated = false)
        travel.recordHop(link = true)
        if (own.id == bible.id) landOnVerses(row.first, row.last)
        else { inHand.settle(); travel.openBible(own) { it.atVerses(row.first, row.last) } }
    }

    /** Shows [first] near the top of the Bible panel, with [first] to [last] softly lit for a moment. */
    fun landOnVerses(first: Verse, last: Verse) {
        if (!links.landOnVerse(first.bookId, first.chapter, first.verse)) return
        val l = page.layout ?: return
        // A chapter bound as its own page shows only its part of a longer range.
        fun order(ch: Int, v: Int) = ch * 1000 + v
        val range = order(first.chapter, first.verse)..order(last.chapter, last.verse)
        glow(l.verses.filter { order(it.chapter, it.verse) in range }.distinctBy { order(it.chapter, it.verse) }.take(HeldPassage.MAX_VERSES)
            .flatMap { VerseHit.boxes(l, it.chapter, it.verse) })
    }

    private var litAnim: ValueAnimator? = null
    /** A glow belongs to the page being left. */
    fun putOut() { litAnim?.cancel(); page.lit = emptyList() }
    private fun animateLit(to: Float) {
        litAnim?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) { page.litLevel = to; return }
        litAnim = ValueAnimator.ofFloat(page.litLevel, to).apply { duration = 200; addUpdateListener { page.litLevel = it.animatedValue as Float }; start() }
    }

    fun closeXref(animated: Boolean): Boolean {
        val s = xrefSlip ?: return false
        if (animated) { animateLit(0f); s.dismiss() } else { screen.removeView(s); xrefSlip = null; page.lit = emptyList(); page.litLevel = 0f }
        return true
    }

    /** XREF-01: a finger held on a margin clipping opens references for the verse under it. */
    fun holdOnMarginClipping(sec: MarginView.Section, scrollX: Double, scrollY: Double, vx: Float, vy: Float): Boolean {
        if (inHand.pending != null) return false
        val l = page.layout ?: return false
        val code = reading.scroll?.bookId ?: return false
        val (ch, v) = VerseHit.at(l, scrollX, scrollY, 2.0) ?: return false
        val sx = vx + margin.left; val sy = vy + margin.top
        // The pressed line of the clipping, in screen terms.
        val line = l.lines.getOrNull(l.linesIn(scrollY, scrollY + 0.01).firstOrNull() ?: -1)
        val k = margin.pxPerMm
        val top = if (line != null) sy - ((scrollY - line.top) * k).toFloat() else sy - 10f
        val bottom = if (line != null) sy + ((line.bottom - scrollY) * k).toFloat() else sy + 10f
        openXref(bible.id, code, ch, v, RectF(sx - 40f, top, sx + 40f, bottom), sx, lightsPage = false)
        return true
    }

    private var markerSlip: PopupWindow? = null

    fun dismissMarker() { markerSlip?.dismiss(); markerSlip = null }

    /**
     * A finger held on a footnote marker or cross-reference letter shows what it stands for on a
     * paper slip (CREATE-10): a footnote's words, or the letter's references, which open and clip
     * like a verse's own (XREF-05). [x], [y] are Bible panel coordinates. False when no marker is there.
     */
    fun showMarker(x: Float, y: Float): Boolean {
        val layout = page.layout ?: return false
        val scroll = reading.scroll ?: return false
        val source = bible.textSource ?: return false
        val (xMm, yMm) = page.toSurface(x, y)
        val run = Markers.at(layout, xMm, yMm, reachMm = 18.0 / page.pxPerMm.coerceAtLeast(1f) + 1.5) ?: return false
        val json = BibleImport.chapterItems(graph.reader, source, scroll.bookId, run.chapter) ?: return false
        val found = Markers.find(run, ScriptureItem.parseChapter(json)) ?: return false
        if (found.footnote == null && showLetter(found, scroll.name, x)) return true
        val where = "${scroll.name} ${found.chapter}:${found.verse}"
        val footnote = found.footnote
        val title = if (footnote != null) "Footnote ${found.letter}, $where" else "Related verses ${found.letter}, $where"
        val body = footnote ?: found.refs.joinToString("; ").ifEmpty { "None listed." }
        markerSlip?.dismiss()
        val pad = Ui.dp(context, 14f).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            // A slip of paper, warm whatever the theme (UX-11).
            background = GradientDrawable().apply { setColor(0xFFFBF6EA.toInt()); setStroke(Ui.dp(context, 1f).toInt(), 0x336B4A2A) }
            elevation = Ui.dp(context, 8f)
            addView(TextView(context).apply { typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.PAPER_INK); alpha = 0.65f; text = title })
            addView(TextView(context).apply { typeface = Ui.font(context); textSize = 16f; setTextColor(Ui.PAPER_INK); text = body; setPadding(0, pad / 2, 0, 0) })
        }
        val w = Ui.dp(context, 320f).toInt()
        markerSlip = PopupWindow(card, w, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            elevation = Ui.dp(context, 8f)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val loc = IntArray(2); page.getLocationInWindow(loc)
            val sx = (loc[0] + x - w / 2).toInt().coerceIn(pad, (screen.width - w - pad).coerceAtLeast(pad))
            val sy = (loc[1] + y + Ui.dp(context, 24f)).toInt()
            showAtLocation(screen, Gravity.TOP or Gravity.START, sx, sy)
        }
        return true
    }

    /**
     * The references printed for cross-reference letter [found], on the slip a verse's own
     * references use. False when they can't be looked up, so they are only shown as printed.
     */
    private fun showLetter(found: Markers.Found, bookName: String, x: Float): Boolean {
        val l = page.layout ?: return false
        val refs = bible.textSource?.let { Xrefs.forSource(context, graph.reader, it) } ?: return false
        val rows = found.refs.map { it to refs.printed(it) }
        if (rows.none { it.second != null }) return false
        val unread = rows.filter { it.second == null }.map { it.first }
        closeXref(animated = false)
        page.lit = VerseHit.boxes(l, found.chapter, found.verse)
        val anchor = page.litBounds() ?: return false
        anchor.offset(page.left.toFloat(), page.top.toFloat())
        val known = rows.mapNotNull { it.second }
        raiseSlip(bible.id, refs, lightsPage = true) {
            it.show("Related verses ${found.letter}, $bookName ${found.chapter}:${found.verse}", known.size, anchor, x + page.left,
                note = unread.takeIf { u -> u.isNotEmpty() }?.joinToString("; ", prefix = "Also: "), source = null, empty = "None listed.") { from, limit ->
                known.drop(from).take(limit)
            }
        }
        return true
    }

    /** Lights [mine] on the Bible page, fading after a moment. */
    fun glow(mine: List<VerseHit.Box>) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        litAnim?.cancel(); page.lit = mine
        litAnim = ValueAnimator.ofFloat(1f, 1f, 0f).apply {
            duration = LIGHT_MS; addUpdateListener { if (page.lit === mine) page.litLevel = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { if (page.lit === mine) { page.lit = emptyList(); page.litLevel = 0f } } })
            start()
        }
    }

    private companion object {
        const val LIGHT_MS = 1800L
    }
}

package app.gumpaper.app.study

import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.nav.TopChrome

/**
 * The controls along the top edge (owner, 2026-12-20: no side buttons): the reference with its
 * previous and next pills, and New note, Undo, Redo and the rest in one row (CTRL-01). It shows
 * how things stand and says what was pressed; what that does is up to [press].
 */
internal class TopRow(table: StudyTable, private val press: Press) : StudyPart(table) {
    interface Press {
        fun reference()
        /** The finger landed on the reference and is still there. */
        fun referenceTouched()
        fun referenceHeld()
        fun step(by: Int)
        fun newNote()
        fun clip()
        fun picture()
        fun paste()
        fun undo()
        fun redo()
        fun help()
    }

    private val reference = Ui.pill(context, "") { press.reference() }
    val prev = Ui.pill(context, "‹") { press.step(-1) }
    val next = Ui.pill(context, "›") { press.step(1) }
    private val gap = Ui.dp(context, 8f).toInt()
    /** The reference pill with its previous and next pills, kept centred over the Bible panel. */
    val nav = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        listOf(prev, reference, next).forEach { addView(it, wrapped(gap / 2, gap / 2)) }
    }

    // CTRL-01: New note, with a swatch of the colour the next note takes; lit while armed.
    private val newNote = Ui.iconPill(context, IconDrawable.Icon.NOTE, "New note") { press.newNote() }
    /** CLIP-02: choose a passage from a Bible to place on the page as a clipping. */
    private val clip = Ui.iconPill(context, IconDrawable.Icon.CLIP, "Place a passage") { press.clip() }
    /** IMPORT-01: add a picture from the tablet's files (Paste takes a copied one). */
    private val picture = Ui.iconPill(context, IconDrawable.Icon.PICTURE, "Add a picture") { press.picture() }
    /** PASTE-01: lay copied text, or a copied picture, on the page. Only in a notebook, where New note stands in the Bible. */
    private val paste = Ui.iconPill(context, IconDrawable.Icon.PASTE, "Paste") { press.paste() }.apply { visibility = GONE }
    /** ANNO-14: the focused note's colour, beside New note. */
    private val focusSwatch = View(context).apply { visibility = GONE; contentDescription = "Focused note" }
    private val undo = Ui.iconPill(context, IconDrawable.Icon.UNDO, "Undo") { press.undo() }
    private val redo = Ui.iconPill(context, IconDrawable.Icon.REDO, "Redo") { press.redo() }
    /** SCOPE-12: the help guide, always in reach at the end of the row. */
    private val help = Ui.iconPill(context, IconDrawable.Icon.HELP, "Help guide") { press.help() }

    // CTRL-01: New note, Undo and Redo in one row along the top, on the writing-hand side of
    // the Bible panel (owner, 2026-12-20). The focused note's swatch sits on the inner end, so
    // the buttons never move when it comes and goes.
    val buttons = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        val sw = Ui.dp(context, 22f).toInt()
        if (!leftHanded) addView(focusSwatch, LinearLayout.LayoutParams(sw, sw).apply { rightMargin = gap / 2 })
        listOf(newNote, paste, clip, picture, undo, redo, help).forEach { addView(it, wrapped(gap / 2, gap / 2)) }
        if (leftHanded) addView(focusSwatch, LinearLayout.LayoutParams(sw, sw).apply { leftMargin = gap / 2 })
    }

    private fun wrapped(l: Int, r: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(l, 0, r, 0) }

    init {
        @Suppress("ClickableViewAccessibility") // Only listens; the pill still takes the touch.
        reference.setOnTouchListener { v, e ->
            // After the pill has shown it is pressed.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) v.post { if (v.isPressed) press.referenceTouched() }
            false
        }
        reference.setOnLongClickListener { press.referenceHeld(); true }
    }

    fun addNav() = screen.addView(nav, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = gap * 2 })
    fun addButtons() = screen.addView(buttons, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, (if (leftHanded) Gravity.START else Gravity.END) or Gravity.TOP).apply { leftMargin = gap * 2; rightMargin = gap * 2; topMargin = gap * 2 })

    /** Keeps both clear of the system bar, [t] pixels high. */
    fun clear(t: Int) {
        for (v in listOf(nav, buttons)) v.layoutParams = (v.layoutParams as LayoutParams).apply { topMargin = gap * 2 + t }
    }

    // ---- What they show ----

    /** What the reference pill shows, e.g. "Psalms 23". */
    val referenceText: String get() = reference.text.toString()

    fun showReference(text: String) {
        // Setting a TextView's text, even the same text, lays out the whole screen again: on every
        // scroll frame that was a full measure and layout of the study screen.
        if (referenceText != text) reference.text = text
    }

    /** Whether the pills beside the reference lead anywhere. */
    fun showSteps(back: Boolean, on: Boolean) { prev.alpha = if (back) 1f else 0.3f; next.alpha = if (on) 1f else 0.3f }

    fun showUndo(canUndo: Boolean, canRedo: Boolean) { undo.alpha = if (canUndo) 1f else 0.4f; redo.alpha = if (canRedo) 1f else 0.4f }

    /** New note: armed or not, and the colour the next note takes. */
    fun showNewNote(armed: Boolean, colour: Int) {
        Ui.selected(newNote, armed)
        // The tab icon takes the colour the next note will have.
        (newNote.compoundDrawablesRelative[0] as? IconDrawable)?.let { it.fill = colour; it.ink = if (armed) Ui.ACCENT else Ui.INK; it.invalidateSelf() }
    }

    /** The focused note's swatch in its [colour], or none (ANNO-14). */
    fun showFocus(colour: Int?) {
        focusSwatch.visibility = if (colour != null) VISIBLE else GONE
        if (colour != null) focusSwatch.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(colour); setStroke(Ui.dp(context, 2f).toInt(), Ui.CARD)
        }
    }

    /** The buttons for writing in a notebook, whose pages can be turned when [paged]. */
    fun forNotebook(paged: Boolean) {
        newNote.visibility = GONE; focusSwatch.visibility = GONE; paste.visibility = VISIBLE; picture.visibility = VISIBLE
        prev.visibility = if (paged) VISIBLE else GONE; next.visibility = prev.visibility
    }

    fun forBible() {
        newNote.visibility = VISIBLE; paste.visibility = GONE
        prev.visibility = VISIBLE; next.visibility = VISIBLE
    }

    // ---- Where they lie ----

    /** The picture button on the screen. */
    fun pictureSpot(): RectF {
        val x = buttons.left + buttons.translationX; val y = buttons.top + buttons.translationY
        return RectF(x + picture.left, y + picture.top, x + picture.right, y + picture.bottom)
    }

    /**
     * All the chrome is along the top edge (owner, 2026-12-20), so the Bible panel keeps its whole
     * width: the satchel on the non-writing-hand side, New note, Undo and Redo at the panel's
     * writing-hand edge, and the reference pills between them. When the panel is too narrow for
     * one row, they drop to rows below the satchel, so nothing ever covers a button
     * ([TopChrome]). The book's first line rests clear of all of it.
     * An open notebook covers the whole screen, so its controls spread over the whole width.
     */
    fun place() {
        val w = screen.width
        if (w == 0) return
        page.chromeLeftPx = 0f; page.chromeRightPx = 0f
        val open = notebook
        val (panelStart, panelEnd) = panelSpan(w)
        val clusterW = (buttons.width + hiddenSwatch()).toFloat()
        val p = TopChrome.place(
            screenWidth = w.toFloat(), panelLeft = panelStart, panelRight = panelEnd,
            satchelRight = satchelEnd(w),
            satchelBottom = satchel.bottom.toFloat(),
            clusterWidth = clusterW, clusterHeight = buttons.height.toFloat(),
            navWidth = nav.width.toFloat(), navHeight = nav.height.toFloat(),
            restTop = buttons.top.toFloat(), edge = (buttons.layoutParams as LayoutParams).rightMargin.toFloat(), gap = Ui.dp(context, 12f), rowGap = Ui.dp(context, 4f),
        )
        // The swatch is on the inner end, so the cluster's outer edge is the one that stays put.
        val outer = p.clusterLeft + clusterW
        buttons.translationX = if (leftHanded) w - outer - buttons.left else outer - buttons.right
        buttons.translationY = p.clusterTop - buttons.top
        nav.translationX = (if (leftHanded) w - p.navLeft - nav.width else p.navLeft) - nav.left
        nav.translationY = p.navTop - nav.top
        if (open != null) open.view.chromeTopPx = p.bottom.coerceAtLeast(Ui.dp(context, 72f)) else page.chromeTopPx = p.bottom
    }

    /** From where to where the open book's panel runs, seen from the side the satchel hangs on. */
    private fun panelSpan(w: Int): Pair<Float, Float> {
        val (start, end) = if (notebook != null) 0 to w else if (leftHanded) w - page.right to w - page.left else page.left to page.right
        return start.toFloat() to end.toFloat()
    }

    private fun satchelEnd(w: Int): Float = if (satchel.width == 0) 0f else (if (leftHanded) w - satchel.left else satchel.right).toFloat()

    /**
     * Room is kept for the focused note's swatch even while it is hidden, so the buttons never
     * change rows when it comes and goes.
     */
    private fun hiddenSwatch(): Int {
        if (notebook != null || focusSwatch.visibility != GONE) return 0
        val swatch = focusSwatch.layoutParams as LinearLayout.LayoutParams
        return swatch.width + swatch.leftMargin + swatch.rightMargin
    }

    /**
     * Printed words on screen that the satchel or a chrome button covers, for the screenshot
     * checks: "<control> over '<word>'". Text the page could rest clear of always counts. When
     * the text column is wider than the clear part of the panel, only the line-start side
     * counts, because the line ends must then sit somewhere off the clear area until panned.
     * [withTop] also checks the reference pills, which text passes under while scrolling.
     */
    fun textUnderChrome(withTop: Boolean = false): List<String> {
        val l = page.layout ?: return emptyList()
        val k = page.pxPerMm
        if (k <= 0f || page.width == 0) return emptyList()
        fun rectOf(v: View): RectF? {
            if (!v.isShown || v.width == 0 || v.alpha < 0.05f) return null
            val at = IntArray(2).also(v::getLocationInWindow)
            val me = IntArray(2).also(screen::getLocationInWindow)
            return RectF((at[0] - me[0]).toFloat(), (at[1] - me[1]).toFloat(), (at[0] - me[0] + v.width).toFloat(), (at[1] - me[1] + v.height).toFloat())
        }
        val chrome = buildList<Pair<String, View>> {
            // Everything is along the top edge, which text passes under while scrolling (owner,
            // 2026-12-20); at the top of a book it rests clear of all of it.
            if (withTop) {
                add("satchel" to satchel); add("new note" to newNote); add("undo" to undo); add("redo" to redo)
                add("previous" to prev); add("reference" to reference); add("next" to next)
            }
        }.mapNotNull { (name, v) -> rectOf(v)?.let { name to it } }
        // The text column's width against the clear part of the panel decides which side counts.
        val runs = l.runs.asSequence().take(400)
        val span = ((runs.maxOfOrNull { it.x + it.width } ?: 0.0) - (runs.minOfOrNull { it.x } ?: 0.0)) * k
        val fitsClear = span <= page.width - page.chromeLeftPx - page.chromeRightPx + 1f
        val out = ArrayList<String>()
        val inset = Ui.dp(context, 2f)
        for (li in l.linesIn(page.oy, page.oy + page.height / k)) {
            val line = l.lines[li]
            val top = ((line.top - page.oy) * k).toFloat(); val bottom = ((line.bottom - page.oy) * k).toFloat()
            for (ri in line.firstRun until line.firstRun + line.runCount) {
                val r = l.runs[ri]
                if (r.text.isBlank()) continue
                val left = (page.left + (r.x - page.ox) * k).toFloat().coerceAtLeast(page.left.toFloat())
                val right = (page.left + (r.x + r.width - page.ox) * k).toFloat().coerceAtMost(page.right.toFloat())
                if (right <= left) continue
                for ((name, c) in chrome) {
                    if (left >= c.right - inset || right <= c.left + inset || top >= c.bottom - inset || bottom <= c.top + inset) continue
                    val onLeft = c.centerX() < page.left + page.width / 2f
                    // Lines start on the left, so the left side always counts.
                    val counts = fitsClear || onLeft
                    if (counts) out += "$name over '${r.text}' at ${left.toInt()},${top.toInt()}"
                }
            }
        }
        return out
    }
}

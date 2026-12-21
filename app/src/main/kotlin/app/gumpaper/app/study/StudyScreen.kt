package app.gumpaper.app.study

import app.gumpaper.core.nav.back
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.AppGraph
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.edit.History
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.Document
import app.gumpaper.store.Edits
import app.gumpaper.store.PendingWrite
import app.gumpaper.text.layout.FrozenLayout
import kotlin.math.max

/**
 * The Bible study screen (WU-09, WU-10 first cut): one bound Bible, one book scroll at a time,
 * a reference pill that opens the book and chapter grids, next and previous book pills beside
 * it (BIBLE-03), pen and eraser, undo and redo. Each Bible reopens where it was left.
 */
class StudyScreen(context: Context, private val graph: AppGraph, val bible: Book) : FrameLayout(context) {
    /** Starts a new Bible draft like this one (CREATE-06); set by the activity. */
    var onNewBible: (() -> Unit)? = null
    /** Opens another Bible picked in the bag. */
    var onOpenBible: ((Book) -> Unit)? = null
    /** Starts a new notebook draft in the book-creation workshop (WU-21); set by the activity. */
    var onNewNotebook: (() -> Unit)? = null

    /** The extra notebook open full screen over the Bible (NOTE-02), or null while reading the Bible. */
    var notebook: app.gumpaper.app.notebook.NotebookMode? = null
        private set
    private val scrolls = BibleShelf.scrolls(graph.reader, bible)
    private val history: History = Edits.loadHistory(graph.reader, bible.id, HISTORY_DEPTH)
    val doc = Document(graph.reader, graph.saves, history)
    internal val page = StudyView(context, graph.budget, graph.meshes, graph.reader, doc)
    internal val ipv = InProgressStrokesView(context)
    private val input = StudyInput(page, ipv, doc, bible.id)
    /** The magic margin and the divider between it and the Bible (MARGIN-02). */
    internal val margin = MarginView(context, page, app.gumpaper.ink.TileRenderer(graph.meshes))
    private val divider = Divider(context)
    private var split = 1.0 / 3
    var marginCollapsed = true
        private set
    /** Which note new marks join (Section 6, WU-12). */
    val notes = app.gumpaper.core.notes.NoteFocus()
    private val look = BibleShelf.binding(graph.reader, bible.id) ?: app.gumpaper.text.layout.BibleBinding()

    /** CTRL-01, CTRL-02: handedness, read once (changing it recreates the screen). */
    internal val leftHanded = Ui.leftHanded(context)
    /** The non-writing-hand side, where the satchel hangs from the top edge. */
    private val side = if (leftHanded) Gravity.END else Gravity.START
    private val colours = TextColours(look.bodyArgb, look.verseNumberArgb, look.headingArgb, look.christArgb, look.chapterNumberArgb)
    init {
        margin.paperArgb = look.marginPaperArgb; margin.ruling = look.marginRuling
        page.edgeArgb = when (look.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> look.edgeArgb; else -> 0xFFE7DFCF.toInt() }
        page.coverArgb = look.coverArgb
    }
    private val layouts = HashMap<Id, FrozenLayout>()
    private var index = 0
    val bookIndex get() = index

    private val reference = Ui.pill(context, "") { if (notebook != null) openContents() else openPicker() }
    /** The reference pill with its previous and next pills, kept centred over the Bible panel. */
    private val navPills = LinearLayout(context)

    /** What the reference pill shows, e.g. "Psalms 23". */
    val referenceText: String get() = reference.text.toString()
    private val prevBook = Ui.pill(context, "‹") {
        // Before the first page lies the contents (NOTE-08: "at the front").
        notebook?.let { n -> if (n.view.currentPage == 0 || !n.binding.paged) openContents() else n.view.showPage(n.view.currentPage - 1); return@pill }
        if (index > 0) changeBook(index - 1) { recordHop(); openBook(index - 1, 0.0) }
    }
    private val nextBook = Ui.pill(context, "›") {
        notebook?.let { n -> n.view.showPage(n.view.currentPage + 1); return@pill }
        if (index < scrolls.lastIndex) changeBook(index + 1) { recordHop(); openBook(index + 1, 0.0) }
    }
    // The bag's ink tools in bag order (WU-11); study only reads them (BAG-10).
    private val bagTools = graph.workshop(bible.bag)
    private var tools = emptyList<Pair<BrushStyle, Id>>()
    private var current = 0
    private var toolItems = emptyList<Id>()
    internal val satchel = app.gumpaper.app.bag.SatchelView(context, { bagTools.contents }, { graph.reader.style(it) }, { pickFromBag(it) }, { openBag() })
    val bibleBag: Id get() = bible.bag
    var openBagView: app.gumpaper.app.bag.OpenBagView? = null
        private set
    private var bagDivider: Id? = null
    private val toolsChanged: () -> Unit = { post { loadTools() } }
    // CTRL-01: New note, with a swatch of the colour the next note takes; lit while armed.
    private val newNoteButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.NOTE, "New note") { notes.newNotePressed() }
    /** ANNO-14: the focused note's colour, beside New note. */
    private val focusSwatch = View(context).apply { visibility = GONE; contentDescription = "Focused note" }
    /** The New note / Undo / Redo row along the top edge, set once in init. */
    private var clusterView: View? = null
    private val undoButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.UNDO, "Undo") { undo() }
    private val redoButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.REDO, "Redo") { redo() }
    private val debug = TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
        textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE; setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xB0202020.toInt()); val p = Ui.dp(context, 6f).toInt(); setPadding(p, p, p, p); visibility = GONE
    }
    private var picker: View? = null
    var workshop: app.gumpaper.app.bag.WorkshopView? = null
        private set

    /** Opens the bag workshop over study; study keeps its place, focus and tool. */
    fun openWorkshop(): app.gumpaper.app.bag.WorkshopView = workshop ?: app.gumpaper.app.bag.WorkshopView(
        context, bagTools, graph.meshes, { graph.reader.style(it) }, { backToBag() },
        onNewBible = { closeWorkshop(); onNewBible?.invoke() },
        onNewNotebook = { closeWorkshop(); onNewNotebook?.invoke() },
        desk = desk,
        onThemeChoice = { c -> Ui.setThemeChoice(context, c); (context as? android.app.Activity)?.recreate() },
        leftHanded = leftHanded,
        onHandChoice = { left -> Ui.setLeftHanded(context, left); (context as? android.app.Activity)?.recreate() },
        satchelLook = { satchel.look },
        onSatchelLook = { l -> satchel.look = l; graph.saveMeta(app.gumpaper.core.bag.SatchelLook.key(bible.bag.toString()), l.encode()) },
    ).also { w ->
        workshop = w
        // Above every study control (they are elevated too).
        w.elevation = Ui.dp(context, 40f)
        addView(w, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        w.requestApplyInsets()
    }

    fun closeWorkshop() {
        val w = workshop ?: return
        w.release(); removeView(w); workshop = null
        // The settings card may have moved margin clippings above or beside the writing.
        if (Ui.clipBeside(context) == stacked) refreshMargin()
        loadTools(); if (input.tool == StudyInput.Tool.PEN) chooseInk(current.coerceAtMost((tools.size - 1).coerceAtLeast(0)))
    }

    /** Back inside the workshop: the bench first, then back to the open bag. */
    fun backInWorkshop(): Boolean {
        val w = workshop ?: return false
        if (!w.back()) backToBag()
        return true
    }

    /**
     * Done in the workshop: back to the open bag it was reached from, on the divider the
     * workshop was showing (owner, 2026-12-20: not jarringly back to the page).
     */
    fun backToBag() {
        val d = workshop?.divider
        closeWorkshop()
        if (d != null) { bagDivider = d; graph.saveMeta("bag.open.divider.${bible.bag}", d.toString()) }
        openBag(animate = false)
    }

    init {
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(margin, LayoutParams(0, LayoutParams.MATCH_PARENT))
        addView(divider, LayoutParams(Ui.dp(context, DIVIDER_DP).toInt(), LayoutParams.MATCH_PARENT))
        // The ink view covers both panels and never changes size (an Ink resize mid-stroke crashes).
        addView(ipv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ipv.eagerInit()
        ipv.setOnTouchListener(input)
        ipv.setOnHoverListener { _, e -> notebook?.input?.onHover(e) ?: input.onHover(e) }

        val gap = Ui.dp(context, 8f).toInt()
        val top = navPills.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            listOf(prevBook, reference, nextBook).forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(gap / 2, 0, gap / 2, 0) }) }
        }
        addView(top, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = gap * 2 })
        // BAG-01, BAG-06: the satchel hangs from the top edge on the non-writing-hand side, its
        // quick-slot tools poking down (owner, 2026-12-20: the side edge took horizontal space a
        // writing app can't spare).
        satchel.elevation = Ui.dp(context, 3f)
        // CTRL-02: for left-handed use the satchel hangs at the top right, drawn mirrored.
        if (leftHanded) satchel.scaleX = -1f
        satchel.look = app.gumpaper.core.bag.SatchelLook.decode(graph.reader.meta(app.gumpaper.core.bag.SatchelLook.key(bible.bag.toString())))
        addView(satchel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or side).apply { leftMargin = gap; rightMargin = gap })

        // CTRL-01: New note, Undo and Redo in one row along the top, on the writing-hand side of
        // the Bible panel (owner, 2026-12-20). The focused note's swatch sits on the inner end, so
        // the buttons never move when it comes and goes.
        val sw = Ui.dp(context, 22f).toInt()
        val cluster = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val swatchFirst = !leftHanded
            fun lp(l: Int = gap / 2, r: Int = gap / 2) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(l, 0, r, 0) }
            if (swatchFirst) addView(focusSwatch, LinearLayout.LayoutParams(sw, sw).apply { rightMargin = gap / 2 })
            addView(newNoteButton, lp()); addView(undoButton, lp()); addView(redoButton, lp())
            if (!swatchFirst) addView(focusSwatch, LinearLayout.LayoutParams(sw, sw).apply { leftMargin = gap / 2 })
        }
        clusterView = cluster
        addView(cluster, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, (if (leftHanded) Gravity.START else Gravity.END) or Gravity.TOP).apply { leftMargin = gap * 2; rightMargin = gap * 2; topMargin = gap * 2 })
        input.notes = notes
        page.leftHanded = leftHanded

        // The page runs under the system bars; the chrome keeps clear of them. The satchel hangs
        // from just under the status bar (run up under it, the clock sat on the leather).
        val base = Pair(top.layoutParams as LayoutParams, cluster.layoutParams as LayoutParams)
        val baseMargins = intArrayOf(base.first.topMargin, base.second.topMargin)
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val t = if (android.os.Build.VERSION.SDK_INT >= 30)
                insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()).top
            else insets.systemWindowInsetTop
            base.first.topMargin = baseMargins[0] + t
            base.second.topMargin = baseMargins[1] + t
            (satchel.layoutParams as LayoutParams).let { it.topMargin = t; satchel.layoutParams = it }
            top.layoutParams = base.first; cluster.layoutParams = base.second
            insets
        }
        // Diagnostics for the Ink front-buffer crash: log every change of the ink view's size.
        ipv.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) android.util.Log.i("GumPaper", "ink view size ${or - ol}x${ob - ot} -> ${r - l}x${b - t}")
        }
        doc.onApplied = { e ->
            val created = notes.state == app.gumpaper.core.notes.NoteFocus.State.Armed
            notes.applied(e)
            // ANNO-11: the new note's section opens, glides into place and lines up with the passage.
            e.ops.filterIsInstance<app.gumpaper.core.edit.Op.AddAnnotation>().firstOrNull()?.let { op ->
                if (created) post { refreshMargin(); openMargin(); alignMarginTo(op.note.id) }
            }
            scheduleMarginRefresh()
        }
        doc.addListener { surface, _ -> staleSections += surface; scheduleMarginRefresh() }
        notes.onChanged = { refreshNotes(); margin.focused = notes.focused; page.focusedNote = notes.focused }
        input.margin = margin
        input.onSectionWriting = { sec, depth ->
            if (depth == null) { notes.focus(sec.note.id); liveDepth.clear() }
            else if (depth > (liveDepth[sec.note.id] ?: 0.0) + 1.0) { liveDepth[sec.note.id] = depth; placeSections() }
        }
        input.onLabelTap = { note -> notes.focus(note); openMargin(); alignMarginTo(note) }
        input.onHold = { x, y -> showMarker(x, y) }
        margin.noteMarks = { note -> doc.marksOf(note).toSet() }
        margin.bibleArgb = look.paperArgb
        page.paperArgb = look.paperArgb or 0xFF000000.toInt()
        margin.onSectionTapped = { s, fragment ->
            notes.focus(s.note.id)
            // MARGIN-12: tapping a clipping glides the Bible so the passage lines up with it.
            if (fragment != null) page.glideTo(s.fragments[fragment].top, margin.screenY(s.fragmentTops()[fragment]))
        }
        margin.onRuledLineLongPress = { sec, x, y -> offerDelete(sec, x, y) }
        divider.onDrag = { x -> setSplit(shareAt(x), collapsed = false, drag = true) }
        divider.onRelease = { x ->
            val share = shareAt(x)
            if (share < COLLAPSE_SHARE) setSplit(split, collapsed = true) else setSplit(share, collapsed = false)
        }
        divider.onTapCollapsed = { openMargin() }
        loadSplit()

        // Debug overlay (frame, tile and ink timings): long-press the reference pill.
        addView(debug, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { topMargin = gap * 8; leftMargin = gap })
        reference.setOnLongClickListener {
            debug.visibility = if (debug.visibility == VISIBLE) GONE else VISIBLE
            watchFrames(debug.visibility == VISIBLE)
            page.invalidate(); true
        }
        page.onFrame = {
            if (debug.visibility == VISIBLE) debug.text = page.stats.summary(page.tiles.busy, graph.budget.usedBytes / 1048576.0,
                page.gestureLevel ?: app.gumpaper.core.tiles.TileGrid.levelFor(page.pxPerMm.toDouble()), page.pxPerMm) +
                "\n" + page.tiles.timing.summary() + "\n" + page.stats.windowSummary()
        }

        loadTools()
        bagTools.addListener(toolsChanged)
        graph.reader.meta("study.eraser.px")?.toFloatOrNull()?.let { input.eraserRadiusPx = it }
        input.onEdited = { refreshUndo(); liveDepth.clear() }
        chooseInk(0)

        page.onCameraChanged = { refreshReference(); scheduleRemember() }
        restore()
        // NAV-02: a notebook left open reopens where it was.
        graph.reader.meta(openNotebookKey)?.takeIf { it.isNotEmpty() }?.let { id ->
            app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }?.let { post { if (notebook == null) openNotebook(it) } }
        }
        refreshUndo()
    }

    /** Rebuilds the tray from the bag, keeping the chosen tool when it still exists. */
    private fun loadTools() {
        val keep = tools.getOrNull(current)?.second
        tools = bagTools.contents.inkTools().mapNotNull { item ->
            val id = item.stationery.style ?: return@mapNotNull null
            graph.reader.style(id)?.let { it to id }
        }
        toolItems = bagTools.contents.inkTools().filter { it.stationery.style != null && graph.reader.style(it.stationery.style!!) != null }.map { it.stationery.id }
        current = tools.indexOfFirst { it.second == keep }.coerceAtLeast(0)
        satchel.requestLayout(); satchel.invalidate()
    }

    /** A tool picked from the satchel or the open bag (BAG-06, BAG-07). */
    fun pickFromBag(item: app.gumpaper.core.bag.BagContents.Item) {
        if (item.stationery.tool == ToolType.HEADING) { pickStencil(item); closeBag(); return }
        // BAG-11: picking the eraser again while it is in hand offers its sizes.
        if (item.stationery.tool == ToolType.ERASER && input.tool == StudyInput.Tool.ERASER && openBagView == null) { offerEraserSizes(); return }
        if (item.stationery.tool == ToolType.ERASER) choose(StudyInput.Tool.ERASER)
        else toolItems.indexOf(item.stationery.id).takeIf { it >= 0 }?.let { chooseInk(it) }
        closeBag()
    }

    var eraserPopup: android.widget.PopupWindow? = null
        private set

    // ---- Heading stencil (NOTE-07) ----

    /** The heading stencil in hand, if any. */
    var stencil: Id? = null
        private set
    /** The level the stencil draws (1 to 3), remembered. */
    var headingLevel: Int = graph.reader.meta("study.heading.level")?.toIntOrNull()?.coerceIn(1, 3) ?: 1
        private set

    /**
     * Picks the heading stencil: in a notebook the stylus then draws heading areas; picking it
     * again while in hand offers the level. On the Bible it says where headings go.
     */
    fun pickStencil(item: app.gumpaper.core.bag.BagContents.Item) {
        val n = notebook
        if (n == null) {
            android.widget.Toast.makeText(context, "Headings go in notebooks. Open a notebook from the bag's book divider, then draw a heading box on a page.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (stencil == item.stationery.id && openBagView == null) { offerHeadingLevels(); return }
        stencil = item.stationery.id
        n.input.stencilLevel = headingLevel; n.input.erasing = false
        satchel.chosen = item.stationery.id
    }

    private fun dropStencil() { stencil = null; notebook?.input?.stencilLevel = null }

    /** Sets the stencil's level (tests; the level popup does the same). */
    fun setHeadingLevel(level: Int) {
        headingLevel = level.coerceIn(1, 3)
        notebook?.input?.let { if (it.stencilLevel != null) it.stencilLevel = headingLevel }
        graph.saveMeta("study.heading.level", headingLevel.toString())
    }

    /** Heading level 1, 2 or 3, as three sample boxes under the satchel (UX-13: words, it is rare). */
    fun offerHeadingLevels() {
        eraserPopup?.dismiss()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val p = Ui.dp(context, 10f).toInt(); setPadding(p, p / 2, p, p / 2)
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 28f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        }
        var popup: android.widget.PopupWindow? = null
        for (l in 1..3) row.addView(Ui.pill(context, "Heading $l") { setHeadingLevel(l); popup?.dismiss() }.also { Ui.selected(it, l == headingLevel) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = Ui.dp(context, 6f).toInt() })
        popup = android.widget.PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 6f); isOutsideTouchable = true
            val cx = stencil?.let { satchel.toolCentreX(it) } ?: 0f
            val x = if (leftHanded) satchel.right - cx else satchel.left + cx
            row.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            showAtLocation(this@StudyScreen, Gravity.TOP or Gravity.START, (x - row.measuredWidth / 2f).toInt().coerceIn(0, (this@StudyScreen.width - row.measuredWidth).coerceAtLeast(0)), satchel.bottom + Ui.dp(context, 6f).toInt())
        }
        eraserPopup = popup
    }

    /**
     * The eraser's size (BAG-11): a small popup with a slider beside the satchel, opened by tapping
     * the eraser again while it is in hand. The size is fixed on screen, whatever the zoom
     * (owner, 2026-12-18), and remembered.
     */
    fun offerEraserSizes() {
        eraserPopup?.dismiss()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val p = Ui.dp(context, 12f).toInt(); setPadding(p, p / 2, p, p / 2)
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 28f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        }
        val dot = object : View(context) {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; color = Ui.ACCENT }
            override fun onDraw(c: android.graphics.Canvas) {
                paint.strokeWidth = Ui.dp(context, 2f)
                c.drawCircle(width / 2f, height / 2f, input.eraserRadiusPx.coerceAtMost(width / 2f - 2f), paint)
            }
        }
        val side = (ERASER_MAX_PX * 2 + Ui.dp(context, 8f)).toInt()
        row.addView(dot, LinearLayout.LayoutParams(side, side))
        val slider = android.widget.SeekBar(context).apply {
            contentDescription = "Eraser size"
            max = (ERASER_MAX_PX - ERASER_MIN_PX).toInt()
            progress = (input.eraserRadiusPx - ERASER_MIN_PX).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) { input.eraserRadiusPx = ERASER_MIN_PX + v; dot.invalidate() }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) { graph.saveMeta("study.eraser.px", input.eraserRadiusPx.toString()) }
            })
        }
        row.addView(slider, LinearLayout.LayoutParams(Ui.dp(context, 220f).toInt(), Ui.dp(context, 48f).toInt()))
        eraserPopup = android.widget.PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 6f); isOutsideTouchable = true
            setOnDismissListener { graph.saveMeta("study.eraser.px", input.eraserRadiusPx.toString()) }
            // Just under the eraser on the satchel (critique 2026-12-19: a shadowed name sent it to
            // the middle of the screen, far from the eraser it belongs to).
            val ex = bagTools.contents.eraser?.stationery?.id?.let { satchel.toolCentreX(it) } ?: 0f
            val x = if (leftHanded) satchel.right - ex else satchel.left + ex
            row.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            showAtLocation(this@StudyScreen, Gravity.TOP or Gravity.START, (x - row.measuredWidth / 2f).toInt().coerceIn(0, (this@StudyScreen.width - row.measuredWidth).coerceAtLeast(0)), satchel.bottom + Ui.dp(context, 6f).toInt())
        }
    }

    /**
     * Opens the bag over the page where it was last left (BAG-01, BAG-05). Focus is kept. It
     * opens out of the satchel at the top edge, the cover flap swinging up, unless [animate] is
     * off (coming back from the workshop, where the bag was already open).
     */
    fun openBag(animate: Boolean = true): app.gumpaper.app.bag.OpenBagView = openBagView ?: run {
        val c = bagTools.contents
        if (bagDivider == null) bagDivider = graph.reader.meta("bag.open.divider.${bible.bag}")?.let { k -> c.liveDividers.firstOrNull { it.id.toString() == k }?.id }
        if (bagDivider?.let { c.divider(it)?.trashedAt == null } != true) bagDivider = c.liveDividers.getOrNull(2)?.id ?: c.liveDividers.firstOrNull()?.id
        val openKey = "bag.open.container.${bible.bag}"
        val open = graph.reader.meta(openKey)?.let { k -> c.containers.firstOrNull { it.container.id.toString() == k && it.place.divider == bagDivider }?.container?.id }
        app.gumpaper.app.bag.OpenBagView(context, { bagTools.contents }, { graph.reader.style(it) }, bagDivider, open,
            bibles = { bookCovers() },
            onBible = { b ->
                closeBag()
                if (b.kind == app.gumpaper.core.model.BookKind.NOTEBOOK) openNotebook(b)
                else if (notebook != null && b.id == bible.id) closeNotebook()
                else onOpenBible?.invoke(b)
            },
            onPick = { pickFromBag(it) },
            onDivider = { d -> bagDivider = d; graph.saveMeta("bag.open.divider.${bible.bag}", d.toString()) },
            onContainer = { id -> graph.saveMeta(openKey, id?.toString() ?: "") },
            onWorkshop = { closeBag(); openWorkshop() },
            onDismiss = { closeBag() },
            inkArt = app.gumpaper.app.bag.BagInkArt(graph.meshes) { graph.reader.style(it) },
            // The bag opens out of the satchel: its flap is the same flap, quick slots and all.
            from = if (!animate || satchel.width == 0) null else app.gumpaper.app.bag.OpenBagView.SatchelOrigin(
                if (leftHanded) satchel.right - satchel.flapLeft - app.gumpaper.app.bag.CoverFlap.W * satchel.k else satchel.left + satchel.flapLeft,
                satchel.top + satchel.flapBottom, satchel.k),
            look = satchel.look,
            chosen = satchel.chosen,
            activeLeft = leftHanded,
        ).also { v ->
            v.elevation = Ui.dp(context, 30f)
            openBagView = v
            addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addBagChrome()
            satchel.visibility = INVISIBLE
        }
    }

    /**
     * Two plain controls on the open bag (owner, 2026-12-19): "Edit bag" opens the bag workshop
     * (BAG-15; the stitched tag alone wasn't obvious) and the cog opens the settings card. Neither
     * creates anything, so the study bag stays safe to tap (BAG-13).
     */
    private var bagChrome: android.widget.LinearLayout? = null
    internal var bagSettings: android.widget.PopupWindow? = null
        private set

    private fun addBagChrome() {
        val gap = Ui.dp(context, 10f).toInt()
        val row = android.widget.LinearLayout(context).apply { orientation = android.widget.LinearLayout.HORIZONTAL; elevation = Ui.dp(context, 32f) }
        lateinit var cog: View
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.EDIT, "Edit bag") { closeBag(); openWorkshop() }.apply { contentDescription = "Edit bag" })
        cog = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.SETTINGS, "Settings") { openBagSettings(cog) }
        row.addView(cog, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        bagChrome = row
        // In the bottom corner: the top corner is where the tool in hand stands beside the bag.
        val bottom = rootWindowInsets?.let { @Suppress("DEPRECATION") it.systemWindowInsetBottom } ?: 0
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.END).apply { bottomMargin = bottom + gap * 2; rightMargin = gap * 2; marginEnd = gap * 2 })
    }

    fun openBagSettings(anchor: View = bagChrome ?: this) {
        bagSettings?.dismiss()
        lateinit var card: app.gumpaper.app.SettingsCard
        card = app.gumpaper.app.SettingsCard(context, Ui.themeChoice(context), leftHanded,
            onTheme = { c -> bagSettings?.dismiss(); Ui.setThemeChoice(context, c); (context as? android.app.Activity)?.recreate() },
            onHand = { left -> bagSettings?.dismiss(); Ui.setLeftHanded(context, left); (context as? android.app.Activity)?.recreate() },
            onCrashLogs = { bagSettings?.dismiss(); app.gumpaper.app.CrashLogView.open(context) },
            onTestBible = { bagSettings?.dismiss(); closeBag(); openWorkshop().confirmTestBible(bible) })
        bagSettings = app.gumpaper.app.SettingsCard.show(anchor, card)
        // Margin clippings above or beside: picked up when the card closes.
        bagSettings?.setOnDismissListener { if (Ui.clipBeside(context) == stacked) refreshMargin() }
    }

    /** The bag's bound Bibles with their cover looks, for the book divider (BAG-02). */
    private fun cover(b: Book): app.gumpaper.app.bag.BookCover {
        val l = BibleShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.BibleBinding()
        return app.gumpaper.app.bag.BookCover(b, l.coverArgb, l.pageEdges, l.edgeArgb, b.id == bible.id, graph.workshop(b.bag).contents.label(b.id))
    }

    /** The bag's Bibles for the bag views (BIBLE-08 to BIBLE-10), saved on the save thread. */
    val desk = object : app.gumpaper.app.bag.BibleDesk {
        override fun covers() = BibleShelf.bibles(graph.reader, bible.bag).map(::cover)
        override fun defaultId() = BibleShelf.defaultBible(graph.reader, bible.bag)?.id
        override fun setDefault(book: Id) { graph.onSaveThread { BibleShelf.setDefaultBible(it, bible.bag, book) } }
        override fun canTrash(book: Book) = BibleShelf.canTrash(graph.reader, book)
        override fun trash(book: Book, newDefault: Id?) {
            if (!graph.onSaveThread { BibleShelf.trash(it, book, newDefault, System.currentTimeMillis()) }) return
            workshop?.invalidateBooks()
            // NAV-10: deleting the open Bible lands on the default one, read-first, never on nothing.
            if (book.id == bible.id) BibleShelf.defaultBible(graph.reader, bible.bag)?.let { next -> post { closeWorkshop(); onOpenBible?.invoke(next) } }
        }
        override fun trashed() = BibleShelf.trashed(graph.reader, bible.bag).map(::cover)
        override fun restore(book: Id) { graph.onSaveThread { BibleShelf.restore(it, book) }; workshop?.invalidateBooks() }
        override fun dispose(book: Book) { graph.onSaveThread { BibleShelf.dispose(it, book) } }

        override fun wastebasketBytes(): Long = graph.reader.wastebasketBytes(bible.bag)

        override fun makeTestBible(like: Book, done: (Book?) -> Unit) {
            Thread({
                val made = runCatching {
                    graph.onSaveThread { store ->
                        graph.saves.flush()
                        val now = System.currentTimeMillis()
                        val draft = BibleShelf.newDraft(store, like.bag, like.textSource!!, BibleShelf.binding(store, like.id) ?: app.gumpaper.text.layout.BibleBinding(), now, Id::new)
                        val book = BibleShelf.bindDraft(store, draft.id, app.gumpaper.ink.text.PaintMeasurer(graph.fonts), now, Id::new)
                        app.gumpaper.store.HeavyDataset.populate(store, book, now = now)
                        book
                    }
                }.onFailure { android.util.Log.e("GumPaper", "test Bible failed", it) }.getOrNull()
                post { workshop?.invalidateBooks(); done(made) }
            }, "gumpaper-test-bible").start()
        }

        override fun restyleCover(book: Id, coverArgb: Int?, coverMaterial: String?) {
            graph.onSaveThread { BibleShelf.restyleCover(it, book, coverArgb, coverMaterial) }
        }

        override fun trashedNotes(): List<app.gumpaper.app.bag.NoteEntry> {
            graph.onSaveThread { graph.saves.flush() }
            return BibleShelf.trashedNotes(graph.reader, bible.bag).map { app.gumpaper.app.bag.NoteEntry(it.id, it.book, it.bookName, it.argb, it.at) }
        }

        override fun restoreNote(note: app.gumpaper.app.bag.NoteEntry) {
            val links = BibleShelf.noteLinks(graph.reader, note.id)
            val ops = listOf<app.gumpaper.core.edit.Op>(app.gumpaper.core.edit.Op.TrashAnnotation(note.id, note.at, null)) +
                links.map { app.gumpaper.core.edit.Op.SetMarkAnnotation(it, null, note.id) }
            val edit = app.gumpaper.core.edit.Edit(Id.new(), note.book, ops)
            if (note.book == bible.id) { doc.perform(edit); refreshUndo(); scheduleMarginRefresh(); graph.onSaveThread { graph.saves.flush() } }
            // A note of another Bible comes back without an undo step there (its history isn't loaded).
            else graph.onSaveThread { s -> s.db.transaction { app.gumpaper.store.Edits.apply(s, edit) } }
        }

        override fun disposeNote(note: app.gumpaper.app.bag.NoteEntry) {
            graph.onSaveThread { graph.saves.flush(); it.disposeNote(note.id); it.setMeta(BibleShelf.noteLinksKey(note.id), "") }
            // SAFE-12: the Bible's undo history went with it.
            if (note.book == bible.id) { history.clear(); refreshUndo(); scheduleMarginRefresh() }
        }
    }

    fun bibleCovers(): List<app.gumpaper.app.bag.BookCover> = BibleShelf.bibles(graph.reader, bible.bag).map { b ->
        val l = BibleShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.BibleBinding()
        app.gumpaper.app.bag.BookCover(b, l.coverArgb, l.pageEdges, l.edgeArgb, b.id == bible.id && notebook == null, graph.workshop(b.bag).contents.label(b.id))
    }

    /** Every book on the bag's book divider: the Bibles, then the extra notebooks. */
    fun bookCovers(): List<app.gumpaper.app.bag.BookCover> = bibleCovers() + app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).map { b ->
        // Extra notebooks stand on the same book divider after the Bibles (BAG-02).
        val l = app.gumpaper.store.NotebookShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.NotebookBinding()
        app.gumpaper.app.bag.BookCover(b, l.coverArgb or 0xFF000000.toInt(), l.pageEdges, l.edgeArgb, b.id == notebook?.book?.id, graph.workshop(b.bag).contents.label(b.id))
    }

    /** The Bible bag's contents as the study screen sees them. */
    fun workshopContents(): app.gumpaper.core.bag.BagContents = bagTools.contents

    fun closeBag(): Boolean {
        val v = openBagView ?: return false
        openBagView = null
        bagChrome?.let { removeView(it) }; bagChrome = null
        // It turns back into the satchel, which shows again once it has.
        v.close { removeView(v); if (openBagView == null) satchel.visibility = VISIBLE }
        return true
    }

    fun selectPen() = selectInk(0)
    fun selectEraser() = choose(StudyInput.Tool.ERASER)
    /** Picks the bag's first tool of kind [i]: 0 pen, 1 pencil, 2 highlighter, 3 wax. */
    fun selectInk(i: Int) {
        val kind = listOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX)[i]
        chooseInk(tools.indexOfFirst { it.first.tool == kind }.coerceAtLeast(0))
    }

    private fun chooseInk(i: Int) {
        if (tools.isEmpty()) return
        current = i
        input.pen = tools[i]
        notebook?.input?.pen = tools[i]
        choose(StudyInput.Tool.PEN)
        refreshNotes()
    }

    /** New note: armed state, next-note swatch; the focused note's swatch (ANNO-14). */
    private fun refreshNotes() {
        val armed = notes.state == app.gumpaper.core.notes.NoteFocus.State.Armed
        Ui.selected(newNoteButton, armed)
        // (Outside apply: inside it, `current` would be the drawable's own getCurrent().)
        val nextColour = (tools.getOrNull(current)?.first?.let { app.gumpaper.ink.Brushes.argb(it) } ?: 0xFF1F2A44.toInt()) or 0xFF000000.toInt()
        // The tab icon takes the colour the next note will have.
        (newNoteButton.compoundDrawablesRelative[0] as? app.gumpaper.app.IconDrawable)?.let { it.fill = nextColour; it.ink = if (armed) Ui.ACCENT else Ui.INK; it.invalidateSelf() }
        val focused = notes.focused
        val colour = focused?.let { id -> page.surface?.let { s -> doc.annotations(s).firstOrNull { it.id == id }?.argb } }
        focusSwatch.visibility = if (colour != null) VISIBLE else GONE
        if (colour != null) focusSwatch.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(colour); setStroke(Ui.dp(context, 2f).toInt(), Ui.CARD)
        }
    }

    // ---- Magic margin (WU-13) ----

    private fun splitKey() = "study.split." + if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) "portrait" else "landscape"

    private fun loadSplit() {
        val saved = graph.reader.meta(splitKey())?.split(',')
        split = saved?.getOrNull(0)?.toDoubleOrNull() ?: if (splitKey().endsWith("portrait")) 0.5 else 2.0 / 3
        // Collapsed until the first note opens it, then remembered (MARGIN-02).
        marginCollapsed = saved?.getOrNull(1)?.toBooleanStrictOrNull() ?: true
        requestLayout()
    }

    /** [share] is the margin's share of the width. Collapsing clears focus (ANNO-13, AC-40). */
    internal fun setSplit(share: Double, collapsed: Boolean, drag: Boolean = false) {
        val wasCollapsed = marginCollapsed
        split = share.coerceIn(0.05, MAX_SPLIT)
        marginCollapsed = collapsed
        if (collapsed && !wasCollapsed) notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.MARGIN_COLLAPSED)
        if (!collapsed) margin.ensureZoom(page.pxPerMm)
        layoutPanels(sliding = drag)
        if (!drag) graph.saves.submit(PendingWrite("split") { it.setMeta(splitKey(), "$split,$marginCollapsed") })
    }

    fun openMargin() { if (marginCollapsed) setSplit(split, collapsed = false) }
    fun collapseMargin() { if (!marginCollapsed) setSplit(split, collapsed = true) }

    /**
     * The Bible panel, divider and margin are measured at their real widths: measured at the full
     * width, every layout pass resized the Bible panel twice and lost the reader's sideways pan.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = measuredWidth; val h = measuredHeight
        if (w == 0) return
        val dw = divider.layoutParams.width
        val marginW = if (marginCollapsed) 0 else (w * split).toInt()
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v.coerceAtLeast(0), MeasureSpec.EXACTLY)
        page.measure(exact(w - marginW - dw), exact(h))
        divider.measure(exact(dw), exact(h))
        margin.measure(exact(marginW), exact(h))
    }

    /**
     * While the divider is dragged the margin slides instead of being resized on every move (the
     * prototype's way; owner 2026-12-20: margin resizing was especially clunky). It is laid out
     * once at its widest, then only moved (right-handed) or clipped (left-handed): both are
     * properties of its drawn picture, so it is not drawn again while the divider moves. The
     * release lays it out at its real width.
     */
    private fun slideMargin(sliding: Boolean, w: Int, h: Int, marginW: Int, marginLeft: Int) {
        if (!sliding) {
            margin.translationX = 0f
            margin.clipBounds = null
            return
        }
        val widest = (w * MAX_SPLIT).toInt()
        if (leftHanded) {
            if (margin.left != 0 || margin.width != widest) margin.layout(0, 0, widest, h)
            margin.translationX = 0f
            margin.clipBounds = android.graphics.Rect(0, 0, marginW, h)
        } else {
            if (margin.right != w || margin.width != widest) margin.layout(w - widest, 0, w, h)
            margin.translationX = (marginLeft - (w - widest)).toFloat()
            margin.clipBounds = null
        }
    }

    /** Layout passes of the study screen (HeavyScrollTest: scrolling must not lay out the screen). */
    var layoutPasses = 0L
        private set

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        layoutPasses++
        super.onLayout(changed, l, t, r, b)
        layoutPanels()
    }

    /** Places the Bible panel, divider and margin; the Bible never rescales (MARGIN-03). The margin
     * is on the writing-hand side: right for right-handed use, left for left-handed (CTRL-02). */
    private fun layoutPanels(sliding: Boolean = false) {
        val w = width; val h = height
        if (w == 0) return
        val dw = divider.layoutParams.width
        val marginW = if (marginCollapsed) 0 else (w * split).toInt()
        val bibleW = w - marginW - dw
        slideMargin(sliding, w, h, marginW, bibleW + dw)
        if (leftHanded) {
            if (!sliding) margin.layout(0, 0, marginW, h)
            divider.layout(marginW, 0, marginW + dw, h)
            page.layout(marginW + dw, 0, w, h)
            input.marginLeft = if (marginCollapsed) Float.MAX_VALUE else 0f
            input.marginRight = marginW.toFloat()
            input.dividerSpan = marginW.toFloat()..(marginW + dw).toFloat()
        } else {
            page.layout(0, 0, bibleW, h)
            divider.layout(bibleW, 0, bibleW + dw, h)
            if (!sliding) margin.layout(bibleW + dw, 0, w, h)
            input.marginLeft = if (marginCollapsed) Float.MAX_VALUE else (bibleW + dw).toFloat()
            input.marginRight = Float.MAX_VALUE
            input.dividerSpan = bibleW.toFloat()..(bibleW + dw).toFloat()
        }
        margin.visibility = if (marginCollapsed) INVISIBLE else VISIBLE
        divider.collapsed = marginCollapsed
        placeTopChrome()
    }

    /**
     * All the chrome is along the top edge now (owner, 2026-12-20), so the Bible panel keeps its
     * whole width: the satchel on the non-writing-hand side, New note, Undo and Redo at the
     * panel's writing-hand edge (never over the magic margin), and the reference pills centred
     * between them over the Bible. When the panel is too narrow for all three in one row, the
     * reference pills drop just below. The book's first line rests clear of all of it.
     */
    private fun placeTopChrome() {
        val w = width
        if (w == 0) return
        page.chromeLeftPx = 0f; page.chromeRightPx = 0f
        val cl = clusterView ?: return
        // The cluster's outer edge sits at the Bible panel's writing-hand edge.
        cl.translationX = if (leftHanded) page.left.toFloat() else (page.right - w).toFloat()
        val gap = Ui.dp(context, 12f)
        val satchelInner = if (satchel.width == 0) page.left.toFloat() else if (leftHanded) satchel.left.toFloat() else satchel.right.toFloat()
        val clusterInner = if (cl.width == 0) page.right.toFloat() else if (leftHanded) cl.right + cl.translationX else cl.left + cl.translationX
        val l = if (leftHanded) clusterInner + gap else max(satchelInner, page.left.toFloat()) + gap
        val r = if (leftHanded) kotlin.math.min(satchelInner, page.right.toFloat()) - gap else clusterInner - gap
        val nw = navPills.width.toFloat()
        val fits = r - l >= nw
        val centre = if (fits) (l + r) / 2f else (page.left + page.right) / 2f
        navPills.translationX = (centre - w / 2f).coerceIn(-w / 2f + nw / 2f, w / 2f - nw / 2f)
        navPills.translationY = if (fits || navPills.height == 0) 0f else (satchel.bottom + Ui.dp(context, 4f) - navPills.top).coerceAtLeast(0f)
        val bottoms = listOf(satchel.bottom.toFloat(), cl.bottom.toFloat(), if (navPills.height > 0) navPills.bottom + navPills.translationY else 0f)
        page.chromeTopPx = bottoms.max()
    }

    private var markerSlip: android.widget.PopupWindow? = null

    internal fun dismissMarker() { markerSlip?.dismiss(); markerSlip = null }

    /**
     * A finger held on a footnote marker or cross-reference letter shows what it stands for on a
     * small paper slip (owner, 2026-12-19: a marker with nothing behind it is odd). [x], [y] are
     * Bible panel coordinates. False when no marker is there.
     */
    internal fun showMarker(x: Float, y: Float): Boolean {
        val layout = page.layout ?: return false
        val scroll = scrolls.getOrNull(index) ?: return false
        val source = bible.textSource ?: return false
        val (xMm, yMm) = page.toSurface(x, y)
        val run = app.gumpaper.text.layout.Markers.at(layout, xMm, yMm, reachMm = 18.0 / page.pxPerMm.coerceAtLeast(1f) + 1.5) ?: return false
        val json = app.gumpaper.store.BibleImport.chapterItems(graph.reader, source, scroll.bookId, run.chapter) ?: return false
        val found = app.gumpaper.text.layout.Markers.find(run, app.gumpaper.text.ScriptureItem.parseChapter(json)) ?: return false
        val where = "${scroll.name} ${found.chapter}:${found.verse}"
        val footnote = found.footnote
        val title = if (footnote != null) "Footnote ${found.letter}, $where" else "Related verses ${found.letter}, $where"
        val body = footnote ?: found.refs.joinToString("; ").ifEmpty { "None listed." }
        markerSlip?.dismiss()
        val pad = Ui.dp(context, 14f).toInt()
        val card = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            // A slip of paper, warm whatever the theme (UX-11).
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFBF6EA.toInt()); setStroke(Ui.dp(context, 1f).toInt(), 0x336B4A2A) }
            elevation = Ui.dp(context, 8f)
            addView(android.widget.TextView(context).apply { typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.PAPER_INK); alpha = 0.65f; text = title })
            addView(android.widget.TextView(context).apply { typeface = Ui.font(context); textSize = 16f; setTextColor(Ui.PAPER_INK); text = body; setPadding(0, pad / 2, 0, 0) })
        }
        val w = Ui.dp(context, 320f).toInt()
        markerSlip = android.widget.PopupWindow(card, w, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            elevation = Ui.dp(context, 8f)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            val loc = IntArray(2); page.getLocationInWindow(loc)
            val sx = (loc[0] + x - w / 2).toInt().coerceIn(pad, (this@StudyScreen.width - w - pad).coerceAtLeast(pad))
            val sy = (loc[1] + y + Ui.dp(context, 24f)).toInt()
            showAtLocation(this@StudyScreen, android.view.Gravity.TOP or android.view.Gravity.START, sx, sy)
        }
        return true
    }

    /** The margin's share of the width with the divider dragged to [x]. */
    private fun shareAt(x: Float): Double = if (leftHanded) x / width.toDouble() else 1.0 - x / width.toDouble()

    private val marginRefresh = Runnable { refreshMargin() }
    private fun scheduleMarginRefresh() { removeCallbacks(marginRefresh); postDelayed(marginRefresh, 60) }

    /** Rebuilds sections and labels from the notes of the scroll on screen. */
    fun refreshMargin() {
        stacked = !Ui.clipBeside(context)
        val scroll = page.surface ?: return
        val layout = page.layout ?: return
        val all = doc.annotations(scroll).filter { it.trashedAt == null }
        val bounds = doc.noteBounds(scroll)
        if (scroll != inkScroll) { sectionInk.clear(); inkScroll = scroll }
        val stale = HashSet(staleSections).also { staleSections.removeAll(it) }
        margin.bookName = scrolls.getOrNull(index)?.name ?: ""
        val inputs = ArrayList<app.gumpaper.core.notes.MarginLayout.Input>()
        val frags = HashMap<Id, List<app.gumpaper.text.layout.Clipping.Fragment>>()
        for (n in all) {
            val boxes = bounds[n.id].orEmpty().map { app.gumpaper.text.layout.Clipping.Box(it.minX, it.minY, it.maxX, it.maxY) }
            // ANNO-08: a note whose marks are all erased keeps its last clipping and label.
            val f = if (boxes.isEmpty()) lastFragments[n.id].orEmpty() else app.gumpaper.text.layout.Clipping.plan(layout, boxes)
            if (boxes.isNotEmpty()) lastFragments[n.id] = f
            frags[n.id] = f
            val clipH = MarginView.clipHeight(f)
            // MARGIN-11: a focused note keeps its place; it re-sorts once it loses focus.
            val key = if (n.id == notes.focused) sortKeys[n.id] else app.gumpaper.text.layout.Clipping.startKey(layout, f)
            if (key != null) sortKeys[n.id] = key
            // Only sections whose ink changed are read again (PERF-05: a margin refresh after a
            // stroke in a book with hundreds of notes read every section; HeavyBench measures it).
            val written = sectionInk[n.id]?.takeIf { n.section !in stale }
                ?: doc.inkIn(n.section, EVERYWHERE).map { it.portion to page.style(it.style) }.also { sectionInk[n.id] = it }
            val bottom = written.maxOfOrNull { it.first.bounds.maxY } ?: 0.0
            inputs += app.gumpaper.core.notes.MarginLayout.Input(n.id, key ?: n.start, n.createdAt, clipH, max(bottom, liveDepth[n.id] ?: 0.0), stacked)
        }
        lastInputs = inputs
        lastFrags = frags
        placeSections()
    }

    private var lastInputs: List<app.gumpaper.core.notes.MarginLayout.Input> = emptyList()
    /** MARGIN-06: clippings above each note's writing (default) or beside it (settings card). */
    private var stacked = true
    private var lastFrags: Map<Id, List<app.gumpaper.text.layout.Clipping.Fragment>> = emptyMap()
    private val sectionInk = HashMap<Id, List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>>()
    /** Surfaces whose ink changed since the last margin refresh (document listeners may run on any thread). */
    private val staleSections: MutableSet<Id> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** The scroll [sectionInk] belongs to. */
    private var inkScroll: Id? = null
    /** MARGIN-09: how deep the pen has gone in a section during the current stroke. */
    private val liveDepth = HashMap<Id, Double>()

    /** Stacks the sections from the last gathered content (cheap: no database reads). */
    private fun placeSections() {
        val layout = page.layout ?: return
        val scroll = page.surface ?: return
        val all = doc.annotations(scroll).filter { it.trashedAt == null }
        val inputs = lastInputs.map { i -> liveDepth[i.note]?.let { d -> if (d > i.contentBottom) app.gumpaper.core.notes.MarginLayout.Input(i.note, i.startKey, i.createdAt, i.clippingHeight, d, i.stacked) else i } ?: i }
        val frags = lastFrags
        val placed = app.gumpaper.core.notes.MarginLayout.place(inputs)
        val byId = all.associateBy { it.id }
        margin.setSections(placed.filter { it.note in byId }.map { p -> MarginView.Section(byId.getValue(p.note), p, frags[p.note].orEmpty(), sectionInk[p.note].orEmpty(), stacked) })
        page.labels = placed.mapNotNull { p ->
            val f = frags[p.note]?.minByOrNull { it.firstLine } ?: return@mapNotNull null
            StudyView.Label(p.note, layout.lines[f.firstLine].top, byId.getValue(p.note).argb)
        }
    }
    private val marginPositions = HashMap<Id, Double>()
    private val lastFragments = HashMap<Id, List<app.gumpaper.text.layout.Clipping.Fragment>>()
    private val sortKeys = HashMap<Id, String>()

    // ---- Deleting a note (MARGIN-14) ----

    private var deletePopup: android.widget.PopupWindow? = null

    private fun offerDelete(sec: MarginView.Section, x: Float, y: Float) {
        deletePopup?.dismiss()
        val pill = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.DELETE_NOTE, "Delete note") { deletePopup?.dismiss(); deleteNote(sec.note.id) }
        val popup = android.widget.PopupWindow(pill, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true; elevation = Ui.dp(context, 6f)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        }
        deletePopup = popup
        popup.showAtLocation(this, Gravity.TOP or Gravity.START, (margin.left + x).toInt(), (y - Ui.dp(context, 56f)).toInt().coerceAtLeast(0))
    }

    /** Moves the note, its section and its mark links to the wastebasket as one undoable edit; the marks stay as plain marks. */
    fun deleteNote(note: Id) {
        val now = System.currentTimeMillis()
        val marks = doc.marksOf(note)
        val ops = listOf<app.gumpaper.core.edit.Op>(app.gumpaper.core.edit.Op.TrashAnnotation(note, null, now)) +
            marks.map { app.gumpaper.core.edit.Op.SetMarkAnnotation(it, note, null) }
        // Remembered so a restore from the wastebasket links them again (MARGIN-14).
        graph.saves.submit(app.gumpaper.store.PendingWrite("note links") { BibleShelf.saveNoteLinks(it, note, marks) })
        doc.perform(app.gumpaper.core.edit.Edit(Id.new(), bible.id, ops))
        refreshUndo()
        scheduleMarginRefresh()
    }

    /** MARGIN-12: glides the margin so [note]'s section lines up with its passage on the Bible. */
    fun alignMarginTo(note: Id) {
        val s = margin.sections.firstOrNull { it.note.id == note } ?: return
        val f = s.fragments.firstOrNull() ?: run { margin.glideTo(s.placed.top, margin.height * 0.25f); return }
        margin.glideTo(s.clipTop, page.screenY(f.top))
    }

    /** Arms New note (for tests; the button does the same). */
    fun pressNewNote() = notes.newNotePressed()

    private fun choose(t: StudyInput.Tool) {
        dropStencil()
        input.tool = t
        notebook?.input?.erasing = t == StudyInput.Tool.ERASER
        satchel.chosen = if (t == StudyInput.Tool.ERASER) bagTools.contents.eraser?.stationery?.id else toolItems.getOrNull(current)
    }

    // ---- Extra notebooks (WU-21) ----

    private val openNotebookKey get() = "study.notebook.${bible.id}"

    /**
     * Opens [book] full screen over the Bible (NOTE-02). The satchel, bag, quick slots, Undo and
     * Redo stay where they are and act on the notebook; the reference pill names the page and
     * opens the page overview, the side pills turn pages (NOTE-03).
     */
    fun openNotebook(book: Book) {
        if (notebook?.book?.id == book.id) return
        notebook?.let { it.release(); removeView(it.view) }
        notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
        val n = app.gumpaper.app.notebook.NotebookMode(context, graph, book, ipv)
        notebook = n
        addView(n.view, indexOfChild(ipv), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        listOf(page, margin, divider).forEach { it.visibility = INVISIBLE }
        newNoteButton.visibility = GONE; focusSwatch.visibility = GONE
        n.input.pen = tools.getOrNull(current); n.input.erasing = input.tool == StudyInput.Tool.ERASER; n.input.eraserRadiusPx = input.eraserRadiusPx
        n.input.onEdited = { refreshUndo() }
        n.onEdited = { refreshUndo() }
        // After drawing a heading box the pen comes back, ready for the title (NOTE-06).
        n.onHeadingDrawn = { chooseInk(current) }
        n.view.chromeTopPx = (satchel.bottom).toFloat().coerceAtLeast(Ui.dp(context, 72f))
        n.view.onCameraChanged = { refreshReference(); refreshPagePills(); scheduleRemember() }
        n.onPagesChanged = { refreshReference(); refreshPagePills() }
        ipv.setOnTouchListener(n.input)
        graph.saveMeta(openNotebookKey, book.id.toString())
        refreshUndo(); refreshReference(); refreshPagePills()
        prevBook.visibility = if (n.binding.paged) VISIBLE else GONE; nextBook.visibility = prevBook.visibility
    }

    /** Back to the Bible from a notebook. */
    fun closeNotebook() {
        val n = notebook ?: return
        closePageOverview(); closeContents(); contentsReturn = false
        dropStencil(); choose(input.tool)
        n.release(); removeView(n.view); notebook = null
        listOf(page, margin, divider).forEach { it.visibility = VISIBLE }
        newNoteButton.visibility = VISIBLE
        prevBook.visibility = VISIBLE; nextBook.visibility = VISIBLE
        ipv.setOnTouchListener(input)
        graph.saveMeta(openNotebookKey, "")
        prevBook.alpha = if (index > 0) 1f else 0.3f
        nextBook.alpha = if (index < scrolls.lastIndex) 1f else 0.3f
        refreshUndo(); refreshNotes(); refreshReference(); page.invalidate()
    }

    private fun refreshPagePills() {
        val n = notebook ?: return
        val i = n.view.currentPage
        prevBook.alpha = if (i > 0) 1f else 0.3f
        nextBook.alpha = if (i < n.pages.all.lastIndex) 1f else 0.3f
    }

    /** The page overview card (NOTE-05), when open. */
    internal var pageOverview: app.gumpaper.app.notebook.PageOverview? = null
        private set

    internal fun openPageOverview() {
        val n = notebook ?: return
        if (!n.binding.paged) return
        closePageOverview()
        val o = app.gumpaper.app.notebook.PageOverview(context, n, onPick = { i -> closePageOverview(); n.view.showPage(i, animate = false) }, onClose = { closePageOverview() })
        o.elevation = Ui.dp(context, 36f)
        pageOverview = o
        addView(o, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** The notebook's contents page (NOTE-08), when open. */
    internal var contents: app.gumpaper.app.notebook.ContentsPage? = null
        private set
    /** Set after a jump from the contents: Back returns there in one press (WU-22). */
    private var contentsReturn = false

    internal fun openContents() {
        val n = notebook ?: return
        closeContents(); closePageOverview()
        contentsReturn = false
        val c = app.gumpaper.app.notebook.ContentsPage(context, n,
            onPick = { h -> closeContents(); n.showHeading(h); contentsReturn = true },
            onPages = if (n.binding.paged) ({ closeContents(); openPageOverview() }) else null,
            onClose = { closeContents() })
        c.elevation = Ui.dp(context, 36f)
        contents = c
        addView(c, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    internal fun closeContents(): Boolean {
        val c = contents ?: return false
        c.release(); removeView(c); contents = null
        return true
    }

    internal fun closePageOverview(): Boolean {
        val o = pageOverview ?: return false
        o.release(); removeView(o); pageOverview = null
        refreshUndo()
        return true
    }

    // ---- Undo with reveal (WU-14, SAFE-07) ----

    fun undo(): Boolean = notebook?.let { n -> n.undo().also { refreshUndo() } } ?: doc.undo().also { if (it) afterStep() }
    fun redo(): Boolean = notebook?.let { n -> n.redo().also { refreshUndo() } } ?: doc.redo().also { if (it) afterStep() }

    private fun afterStep() { page.clearFresh(); margin.clearFresh(); refreshUndo(); reveal(doc.lastStep) }

    /**
     * SAFE-07: if a step changed something off screen, in another book or in a collapsed margin,
     * the view pans (and opens the margin) to show it: read-first, no focus, no history entry.
     */
    private fun reveal(edit: app.gumpaper.core.edit.Edit?) {
        edit ?: return
        val portions = edit.ops.flatMap { op ->
            when (op) {
                is app.gumpaper.core.edit.Op.AddMark -> op.portions
                is app.gumpaper.core.edit.Op.RemoveMark -> op.portions
                is app.gumpaper.core.edit.Op.ReplacePortions -> op.removed + op.added
                else -> emptyList()
            }
        }
        val noteIds = edit.ops.mapNotNull { op ->
            when (op) {
                is app.gumpaper.core.edit.Op.AddAnnotation -> op.note.id
                is app.gumpaper.core.edit.Op.RemoveAnnotation -> op.note.id
                is app.gumpaper.core.edit.Op.TrashAnnotation -> op.note
                else -> null
            }
        }.toMutableSet()
        // Ink on a Bible scroll: this book or another one.
        val onScroll = portions.groupBy { p -> scrolls.indexOfFirst { it.surface.id == p.surface } }.filterKeys { it >= 0 }
        val target = onScroll[index]?.let { index to it } ?: onScroll.entries.firstOrNull()?.let { it.key to it.value }
        if (target != null) {
            val (i, ps) = target
            val top = ps.minOf { it.bounds.minY }; val bottom = ps.maxOf { it.bounds.maxY }
            val viewH = page.height / page.pxPerMm
            if (i != index) { notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED); openBook(i, top - viewH * 0.3) }
            else if (bottom < page.oy || top > page.oy + viewH) page.jumpTo(top - viewH * 0.3)
        }
        // Ink in a margin section: open the margin and line the section up.
        margin.sections.filter { s -> portions.any { it.surface == s.note.section } }.forEach { noteIds += it.note.id }
        // A collapsed margin may hold no laid-out sections, so also ask the document (AC-36).
        scrolls.getOrNull(index)?.let { sc -> doc.annotations(sc.surface.id).filter { n -> portions.any { it.surface == n.section } }.forEach { noteIds += it.id } }
        val note = noteIds.firstOrNull { id -> margin.sections.any { it.note.id == id } } ?: noteIds.firstOrNull() ?: return
        openMargin()
        post {
            refreshMargin()
            val s = margin.sections.firstOrNull { it.note.id == note } ?: return@post
            val f = s.fragments.firstOrNull()
            if (f != null) {
                val viewH = page.height / page.pxPerMm
                if (f.top < page.oy || f.top > page.oy + viewH) page.jumpTo(f.top - viewH * 0.3)
            }
            alignMarginTo(note)
        }
    }

    // ---- Navigation history and Back (WU-16, NAV-03 to NAV-11) ----

    private val navKey get() = "study.nav.${bible.id}"
    val nav: app.gumpaper.core.nav.NavHistory by lazy { app.gumpaper.core.nav.NavHistory.decode(graph.reader.meta(navKey)) }

    /** The index of the scroll for [bookId], or -1. */
    fun scrollIndex(bookId: String) = scrolls.indexOfFirst { it.bookId == bookId }

    private fun here(): app.gumpaper.core.nav.NavLocation? = scrolls.getOrNull(index)?.let {
        app.gumpaper.core.nav.NavLocation(it.key, page.oy, page.pxPerMm, page.ox)
    }

    /** A chapter or book jump: the place being left joins the history (NAV-04). */
    private fun recordHop() {
        val h = here() ?: return
        val last = nav.peek()
        if (last != null && last.book == h.book && kotlin.math.abs(last.yMm - h.yMm) < 1.0) return
        nav.push(h); saveNav()
    }

    private fun saveNav() = graph.saveMeta(navKey, nav.encode())

    /**
     * NAV-11 step 7: returns to the previous location without recording a new one. Deleted
     * destinations are skipped (NAV-08); one that fails to load is reported by name and kept in
     * the history so the next Back retries it (NAV-09).
     */
    fun goBack(): Boolean {
        val step = nav.back({ to -> scrolls.any { it.key == to.book } }) { to ->
            val i = scrolls.indexOfFirst { it.key == to.book }
            layoutOf(i) // loads (and checks) the frozen layout before anything moves
            if (i != index) notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
            openBook(i, to.yMm, to.zoom)
            page.panBy(((page.ox - to.xMm) * page.pxPerMm).toFloat(), 0f)
        }
        saveNav()
        return when (step) {
            is app.gumpaper.core.nav.BackStep.Went -> { scheduleRemember(); true }
            app.gumpaper.core.nav.BackStep.Empty -> false
            is app.gumpaper.core.nav.BackStep.Failed -> {
                val name = scrolls.firstOrNull { it.key == step.to.book }?.let { s -> s.name + (s.chapter?.let { " $it" } ?: "") } ?: step.to.book
                showLoadFailure(name, step.error)
                false
            }
        }
    }

    /** NAV-09: an unexpected load failure is said out loud, never skipped silently. */
    internal var lastLoadFailure: String? = null
        private set

    private fun showLoadFailure(what: String, error: Throwable) {
        val message = "$what could not be opened (${error.message ?: error.javaClass.simpleName}). It stays in your history: press Back to try again."
        lastLoadFailure = message
        android.util.Log.w("GumPaper", message, error)
        android.app.AlertDialog.Builder(context).setMessage(message).setPositiveButton("OK", null).show()
    }

    /** The state the Back priority list decides on. */
    fun backState() = app.gumpaper.core.nav.BackPriority.State(
        overlay = picker != null || pageOverview != null || contents != null || openBagView != null || workshop?.overlayOpen == true || eraserPopup?.isShowing == true || deletePopup?.isShowing == true,
        workshop = workshop != null,
        focused = notes.state != app.gumpaper.core.notes.NoteFocus.State.Idle,
        history = !nav.isEmpty,
    )

    /** Android Back (NAV-11). Always consumed: GumPaper never exits on Back (NAV-03). */
    fun back(): app.gumpaper.core.nav.BackPriority.Action {
        val state = backState()
        // From a notebook, Back returns to the Bible it was opened over (NAV-04: one hop).
        if (notebook != null && !state.overlay && !state.workshop) {
            if (contentsReturn) openContents() else closeNotebook()
            return app.gumpaper.core.nav.BackPriority.Action.GO_BACK
        }
        val a = app.gumpaper.core.nav.BackPriority.decide(state)
        when (a) {
            app.gumpaper.core.nav.BackPriority.Action.DISMISS_OVERLAY -> {
                eraserPopup?.dismiss(); deletePopup?.dismiss()
                closePicker() || closeContents() || closePageOverview() || closeBag() || workshop?.back() == true
            }
            // Out of the workshop, Back lands on the open bag, like Done (owner, 2026-12-20).
            app.gumpaper.core.nav.BackPriority.Action.EXIT_WORKSHOP -> backToBag()
            app.gumpaper.core.nav.BackPriority.Action.CLEAR_FOCUS -> notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BACK)
            app.gumpaper.core.nav.BackPriority.Action.GO_BACK -> goBack()
            else -> Unit
        }
        return a
    }

    private fun refreshUndo() {
        val h = notebook?.history ?: history
        undoButton.alpha = if (h.canUndo) 1f else 0.4f
        redoButton.alpha = if (h.canRedo) 1f else 0.4f
    }

    private fun layoutOf(i: Int): FrozenLayout = layouts.getOrPut(scrolls[i].surface.id) {
        BibleShelf.layout(graph.reader, scrolls[i].surface) ?: error("scroll ${scrolls[i].bookId} has no layout")
    }

    /** Opens Bible book [i] at [yMm] (and [zoom] when restoring). */
    fun openBook(i: Int, yMm: Double, zoom: Float = page.pxPerMm) {
        if (i !in scrolls.indices) return
        page.surface?.let { marginPositions[it] = margin.scrollY }
        index = i
        val l = layoutOf(i)
        page.show(scrolls[i].surface.id, l, BibleArt(PrintedText(l, graph.fonts, colours), look.paperArgb, look.paperTexture), yMm, zoom)
        post {
            refreshMargin()
            // MARGIN-13: the margin returns to where it was for this book, or to the note nearest the landing point.
            val remembered = marginPositions[scrolls[i].surface.id]
            if (remembered != null) margin.scrollToY(remembered)
            else page.labels.minByOrNull { kotlin.math.abs(it.yMm - (yMm + page.height / page.pxPerMm / 3)) }?.let { alignMarginTo(it.note) }
        }
        prevBook.alpha = if (i > 0) 1f else 0.3f
        nextBook.alpha = if (i < scrolls.lastIndex) 1f else 0.3f
        refreshReference()
    }

    /** ANNO-15: deliberately changing book clears focus; moving within a book never does. */
    private fun changeBook(target: Int, go: () -> Unit) {
        if (target in scrolls.indices && target != index) notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
        go()
    }

    private val frameWatcher = android.view.Window.OnFrameMetricsAvailableListener { _, m, _ -> page.stats.window(m) }
    private var watching = false

    /** Whole-frame timings for the debug overlay, only while it shows. */
    private fun watchFrames(on: Boolean) {
        val w = (context as? android.app.Activity)?.window ?: return
        if (on && !watching) w.addOnFrameMetricsAvailableListener(frameWatcher, handler)
        else if (!on && watching) w.removeOnFrameMetricsAvailableListener(frameWatcher)
        watching = on
    }

    /** The index of the book [bookId] (such as "PSA"), or -1 (tests). */
    internal fun bookIndex(bookId: String) = scrolls.indexOfFirst { it.bookId == bookId }

    fun jumpTo(book: Int, chapter: Int) {
        if (book !in scrolls.indices) return
        recordHop()
        if (book != index) notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
        val l = layoutOf(book)
        val y = (l.chapterTop(chapter) ?: 0.0) - 6.0
        if (book != index) openBook(book, y) else page.jumpTo(y)
    }

    private fun currentChapter(): Int {
        val l = page.layout ?: return 1
        val probe = page.oy + (page.height / page.pxPerMm) * 0.2
        return l.chapters.lastOrNull { it.top <= probe }?.chapter ?: l.chapters.firstOrNull()?.chapter ?: 1
    }

    private fun refreshReference() {
        notebook?.let { n ->
            val text = n.pageText() ?: "Notebook"
            if (reference.text.toString() != text) reference.text = text
            return
        }
        if (scrolls.isEmpty()) return
        val s = scrolls[index]
        val chapters = page.layout?.chapters?.size ?: 0
        val text = when {
            s.chapter != null -> "${s.name} ${s.chapter}"
            chapters > 1 -> "${s.name} ${currentChapter()}"
            else -> s.name
        }
        // Setting a TextView's text, even the same text, lays out the whole screen again: on every
        // scroll frame that was a full measure and layout of the study screen.
        if (!app.gumpaper.ink.PerfFlags.tuned || reference.text.toString() != text) reference.text = text
    }

    // ---- Remembering the place (WU-09 acceptance 3) ----

    private val rememberTask = Runnable { remember() }
    private fun scheduleRemember() { removeCallbacks(rememberTask); postDelayed(rememberTask, 1500) }

    fun remember() {
        notebook?.remember()
        val s = scrolls.getOrNull(index) ?: return
        val value = "${s.key},${page.oy},${page.pxPerMm},${page.ox}"
        graph.saves.submit(PendingWrite("position") { it.setMeta(positionKey(), value) })
    }

    private fun restore() {
        val saved = graph.reader.meta(positionKey())?.split(',')
        val i = saved?.getOrNull(0)?.let { id -> scrolls.indexOfFirst { it.key == id } }?.takeIf { it >= 0 }
        if (i != null) {
            openBook(i, saved[1].toDoubleOrNull() ?: 0.0, saved.getOrNull(2)?.toFloatOrNull() ?: 0f)
            saved.getOrNull(3)?.toDoubleOrNull()?.let { page.panBy(((page.ox - it) * page.pxPerMm).toFloat(), 0f) }
        }
        else if (scrolls.isNotEmpty()) openBook(0, 0.0, 0f)
    }

    private fun positionKey() = "study.position.${bible.id}"

    // ---- Book and chapter grids (NAV-01) ----

    internal fun openPicker() {
        closePicker()
        // One entry per Bible book, even when each chapter is its own page (BIBLE-03).
        val books = scrolls.map { it.bookId }.distinct()
        fun pagesOf(b: Int) = scrolls.indices.filter { scrolls[it].bookId == books[b] }
        val p = BookPicker(context, books.map { b -> scrolls.first { it.bookId == b }.name }, books,
            { b -> pagesOf(b).flatMap { i -> scrolls[i].chapter?.let(::listOf) ?: layoutOf(i).chapters.map { it.chapter } } },
            books.indexOf(scrolls.getOrNull(index)?.bookId).coerceAtLeast(0),
            onPick = { b, c -> closePicker(); jumpTo(pagesOf(b).firstOrNull { scrolls[it].chapter == c } ?: pagesOf(b).first(), c) }, onClose = ::closePicker)
        picker = p
        addView(p, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun closePicker(): Boolean {
        val p = picker ?: return false
        removeView(p); picker = null
        return true
    }

    /**
     * Printed words on screen that the satchel or a chrome button covers, for the screenshot
     * checks: "<control> over '<word>'". Text the page could rest clear of always counts. When
     * the text column is wider than the clear part of the panel, only the line-start side
     * counts, because the line ends must then sit somewhere off the clear area until panned.
     * [withTop] also checks the reference pills, which text passes under while scrolling.
     */
    internal fun textUnderChrome(withTop: Boolean = false): List<String> {
        val l = page.layout ?: return emptyList()
        val k = page.pxPerMm
        if (k <= 0f || page.width == 0) return emptyList()
        fun rectOf(v: View): android.graphics.RectF? {
            if (!v.isShown || v.width == 0 || v.alpha < 0.05f) return null
            val at = IntArray(2).also(v::getLocationInWindow)
            val me = IntArray(2).also(this::getLocationInWindow)
            return android.graphics.RectF((at[0] - me[0]).toFloat(), (at[1] - me[1]).toFloat(), (at[0] - me[0] + v.width).toFloat(), (at[1] - me[1] + v.height).toFloat())
        }
        val chrome = buildList<Pair<String, View>> {
            // Everything is along the top edge, which text passes under while scrolling (owner,
            // 2026-12-20); at the top of a book it rests clear of all of it.
            if (withTop) {
                add("satchel" to satchel); add("new note" to newNoteButton); add("undo" to undoButton); add("redo" to redoButton)
                add("previous book" to prevBook); add("reference" to reference); add("next book" to nextBook)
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

    fun release() {
        watchFrames(false)
        eraserPopup?.dismiss()
        dismissMarker()
        workshop?.release()
        bagTools.removeListener(toolsChanged)
        remember()
        notebook?.release(); notebook = null
        margin.release()
        deletePopup?.dismiss()
        page.release()
    }

    private companion object {
        /** The widest share of the screen the margin may take. */
        const val MAX_SPLIT = 0.85
        /** BAG-11: eraser radius range in screen pixels (fixed on screen at any zoom). */
        const val ERASER_MIN_PX = 6f
        const val ERASER_MAX_PX = 60f
        const val HISTORY_DEPTH = 500
        val EVERYWHERE = app.gumpaper.core.MmRect(-100_000.0, -100_000.0, 100_000.0, 100_000.0)
        const val DIVIDER_DP = 18f
        /** Dragging the margin narrower than this share of the screen collapses it. */
        const val COLLAPSE_SHARE = 0.12
    }
}

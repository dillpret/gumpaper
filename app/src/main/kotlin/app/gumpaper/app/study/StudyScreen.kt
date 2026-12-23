package app.gumpaper.app.study

import app.gumpaper.core.model.Fastening
import app.gumpaper.app.bag.KeepsakeArt
import app.gumpaper.app.keepsake.CollectionView
import app.gumpaper.app.keepsake.reference
import app.gumpaper.core.nav.back
import app.gumpaper.store.KeepsakeUses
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
import app.gumpaper.store.BibleImport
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
    /** Opens another Bible of the bag, then goes to a place in it on its own study screen (NAV-04, TAG-11). */
    var onOpenBibleThen: ((Book, (StudyScreen) -> Unit) -> Unit)? = null
    /** Starts a new notebook draft in the book-creation workshop (WU-21); set by the activity. */
    var onNewNotebook: (() -> Unit)? = null

    /** The extra notebook open full screen over the Bible (NOTE-02), or null while reading the Bible. */
    var notebook: app.gumpaper.app.notebook.NotebookMode? = null
        private set
    private val scrolls = BibleShelf.scrolls(graph.reader, bible)
    private val history: History = Edits.loadHistory(graph.reader, bible.id, HISTORY_DEPTH)
    val doc = Document(graph.reader, graph.saves, history)
    internal val page = StudyView(context, graph.budget, graph.meshes, graph.reader, doc, graph.standIns)
    internal val ipv = InProgressStrokesView(context)
    private val input = StudyInput(page, ipv, doc, bible.id)
    /** The magic margin and the divider between it and the Bible (MARGIN-02). */
    internal val margin = MarginView(context, page, app.gumpaper.ink.TileRenderer(graph.meshes), doc)
    private val divider = Divider(context)
    /** The page, the margin and the notebook for screen readers. */
    internal val pageWords = PageWords(this)
    /** Android's clock and battery take their colour from the paper they sit on. */
    internal val statusBar = app.gumpaper.app.StatusBarInk(this) { x, y -> paperBehind(x, y) }
    /** The margin divider and its handle, for tests. */
    internal val marginHandle: Divider get() = divider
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
    /** How placed scripture clippings look (XREF-05); before init, which hands it to the painters. */
    internal val clipArt = ClipArt(graph)
    private var index = 0
    val bookIndex get() = index

    private val reference = Ui.pill(context, "") { if (notebook != null) openContents() else openPicker() }
    /** The reference pill with its previous and next pills, kept centred over the Bible panel. */
    private val navPills = LinearLayout(context)
    /** The reference pill with its previous and next pills, for tests. */
    internal val navView: View get() = navPills

    /** What the reference pill shows, e.g. "Psalms 23". */
    val referenceText: String get() = reference.text.toString()
    internal val prevPill = Ui.pill(context, "‹") {
        // Before the first page lies the contents (NOTE-08: "at the front").
        notebook?.let { n -> if (n.view.currentPage == 0 || !n.binding.paged) openContents() else n.view.showPage(n.view.currentPage - 1); return@pill }
        step(-1)
    }
    internal val nextPill = Ui.pill(context, "›") {
        notebook?.let { n -> n.view.showPage(n.view.currentPage + 1); return@pill }
        step(1)
    }
    // The bag's ink tools in bag order (WU-11); study only reads them (BAG-10).
    private val bagTools = graph.workshop(bible.bag)
    private var tools = emptyList<app.gumpaper.app.surface.Pen>()
    private var current = 0
    /** The ink tool in hand, for tests. */
    internal val held: app.gumpaper.app.surface.Pen? get() = input.pen
    private var toolItems = emptyList<Id>()
    internal val satchel = app.gumpaper.app.bag.SatchelView(context, { bagTools.contents }, { graph.reader.look(it) }, { pickFromBag(it) }, { openBag() }, { openCollection(it) }, { prints[it] ?: 0 })
    val bibleBag: Id get() = bible.bag
    var openBagView: app.gumpaper.app.bag.OpenBagView? = null
        private set
    private var bagDivider: Id? = null
    private val toolsChanged: () -> Unit = { post { loadTools(); forgetCollections(); countPrints() } }
    // CTRL-01: New note, with a swatch of the colour the next note takes; lit while armed.
    private val newNoteButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.NOTE, "New note") { notes.newNotePressed() }
    /** CLIP-02: choose a passage from a Bible to place on the page as a clipping. */
    private val clipButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.CLIP, "Place a passage") { openClipPicker() }
    /** IMPORT-01: add a picture from the tablet's files (Paste takes a copied one). Notebooks only so far. */
    private val pictureButton: View = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.PICTURE, "Add a picture") { addPicture() }
    /** PASTE-01: lay copied text, or a copied picture, on the page. Only in a notebook, where New note stands in the Bible. */
    private val pasteButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.PASTE, "Paste") { pasteFromClipboard() }.apply { visibility = GONE }
    /** ANNO-14: the focused note's colour, beside New note. */
    private val focusSwatch = View(context).apply { visibility = GONE; contentDescription = "Focused note" }
    /** The New note / Undo / Redo row along the top edge, set once in init. */
    private var clusterView: View? = null
    private val undoButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.UNDO, "Undo") { undo() }
    private val redoButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.REDO, "Redo") { redo() }
    /** SCOPE-12: the help guide, always in reach at the end of the row. */
    private val helpButton = Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.HELP, "Help guide") { openGuide("top") }
    private val debug = TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
        textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE; setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xB0202020.toInt()); val p = Ui.dp(context, 6f).toInt(); setPadding(p, p, p, p); visibility = GONE
    }
    private var picker: View? = null
    /** The open picker card, for tests. */
    internal val pickerView: View? get() = picker
    /** The open clipping menu's buttons, for tests. */
    /** What the placing card says, or null when it is away (test hook). */
    internal val placeBarText: String? get() = placeBar?.text
    internal val clipMenuView: View? get() = clipMenu?.takeIf { it.isShowing }?.contentView
    var workshop: app.gumpaper.app.bag.WorkshopView? = null
        private set

    /** Opens the bag workshop over study; study keeps its place, focus and tool. */
    fun openWorkshop(): app.gumpaper.app.bag.WorkshopView = workshop ?: app.gumpaper.app.bag.WorkshopView(
        context, bagTools, graph.meshes, { graph.reader.look(it) }, { backToBag() },
        onNewBible = { closeWorkshop(); onNewBible?.invoke() },
        onNewNotebook = { closeWorkshop(); onNewNotebook?.invoke() },
        desk = desk,
        onThemeChoice = { c -> Ui.setThemeChoice(context, c); (context as? android.app.Activity)?.recreate() },
        leftHanded = leftHanded,
        onHandChoice = { left -> Ui.setLeftHanded(context, left); (context as? android.app.Activity)?.recreate() },
        satchelLook = { satchel.look },
        onSatchelLook = { l -> satchel.look = l; graph.saveMeta(app.gumpaper.core.bag.SatchelLook.key(bible.bag.toString()), l.encode()) },
        pictures = pictureDesk,
        onCollection = { openCollection(it) }, prints = { prints[it] ?: 0 }, onHelp = { openGuide("workshop") },
    ).also { w ->
        workshop = w
        countPrints()
        // Above every study control (they are elevated too).
        w.elevation = Ui.dp(context, 40f)
        addView(w, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        w.requestApplyInsets()
    }

    /** CREATE-11: shows [book], just bound and open here, closed and ready to write on; leaving that leads back to it. */
    fun finishCover(book: Book) {
        val cover = (desk.covers() + desk.notebooks()).firstOrNull { it.book.id == book.id } ?: return
        openWorkshop().finishBook(cover) { closeWorkshop() }
    }

    fun closeWorkshop() {
        val w = workshop ?: return
        w.release(); removeView(w); workshop = null
        // The settings card may have moved margin clippings above or beside the writing.
        if (Ui.clipBeside(context) == stacked) refreshMargin()
        loadTools(); if (input.tool == StudyInput.Tool.PEN) chooseInk(current.coerceAtMost((tools.size - 1).coerceAtLeast(0)))
    }

    /** The open help guide (SCOPE-12), or null. */
    internal var guide: app.gumpaper.app.guide.GuideView? = null
        private set

    /**
     * Opens the help guide over whatever is open here, which stays exactly as it is. It opens at
     * the page last read since GumPaper started, so a step can be tried and the guide taken up
     * again where it was; otherwise at [page], which suits where it was asked for.
     */
    internal fun openGuide(page: String) {
        if (guide != null) return
        eraserPopup?.dismiss(); clipMenu?.dismiss()
        val g = app.gumpaper.app.guide.GuideView(context, app.gumpaper.app.guide.GuideView.lastPage ?: page) { closeGuide() }
        guide = g
        addView(g, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); g.requestApplyInsets()
    }

    internal fun closeGuide(): Boolean { removeView(guide ?: return false); guide = null; return true }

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
        // The ink view lies over the papers and has nothing to say itself: a finger exploring with
        // a screen reader is passed on to the paper beneath it.
        ipv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ipv.setOnHoverListener { _, e -> pageWords.hover(e) || (notebook?.input?.onHover(e) ?: input.onHover(e)) }

        val gap = Ui.dp(context, 8f).toInt()
        val top = navPills.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            listOf(prevPill, reference, nextPill).forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(gap / 2, 0, gap / 2, 0) }) }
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
            addView(newNoteButton, lp()); addView(pasteButton, lp()); addView(clipButton, lp()); addView(pictureButton, lp()); addView(undoButton, lp()); addView(redoButton, lp()); addView(helpButton, lp())
            if (!swatchFirst) addView(focusSwatch, LinearLayout.LayoutParams(sw, sw).apply { leftMargin = gap / 2 })
        }
        clusterView = cluster
        addView(cluster, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, (if (leftHanded) Gravity.START else Gravity.END) or Gravity.TOP).apply { leftMargin = gap * 2; rightMargin = gap * 2; topMargin = gap * 2 })
        input.notes = notes
        page.leftHanded = leftHanded

        addView(statusBar, indexOfChild(ipv) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // The page runs under the system bars; the chrome keeps clear of them. The satchel hangs
        // from just under the status bar (run up under it, the clock sat on the leather).
        val base = Pair(top.layoutParams as LayoutParams, cluster.layoutParams as LayoutParams)
        val baseMargins = intArrayOf(base.first.topMargin, base.second.topMargin)
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val t = if (android.os.Build.VERSION.SDK_INT >= 30)
                insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()).top
            else insets.systemWindowInsetTop
            statusBar.barPx = t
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
            if (e.ops.any { it is app.gumpaper.core.edit.Op.AddClipping || it is app.gumpaper.core.edit.Op.RemoveClipping || it is app.gumpaper.core.edit.Op.SetClipping ||
                    it is app.gumpaper.core.edit.Op.AddObject || it is app.gumpaper.core.edit.Op.RemoveObject || it is app.gumpaper.core.edit.Op.SetObject }) {
                // What lies on the page and in the margin at once (a moved one is let go in the same frame), the rest after.
                refreshClips(); post { refreshMarginSoon(); refreshBacklinks() }
            }
            // More than strokes changed: notes, links or what lies on the paper.
            if (!e.ops.all { it is app.gumpaper.core.edit.Op.AddMark || it is app.gumpaper.core.edit.Op.RemoveMark || it is app.gumpaper.core.edit.Op.ReplacePortions }) { arranged++; margin.dropClips() }
            edits++
            scheduleMarginRefresh()
        }
        doc.addListener { surface, region ->
            staleSections += surface
            if (surface == page.surface) { if (android.os.Looper.getMainLooper().isCurrentThread) margin.bibleInkChanged(region) else post { margin.bibleInkChanged(region) } }
            scheduleMarginRefresh()
        }
        notes.onChanged = { refreshNotes(); margin.focused = notes.focused; page.focusedNote = notes.focused }
        input.margin = margin
        input.onSectionWriting = { sec, depth ->
            if (depth == null) notes.focus(sec.note.id)
            else if (depth > (liveDepth[sec.note.id] ?: 0.0) + 1.0) { liveDepth[sec.note.id] = depth; placeSections() }
        }
        input.onLabelTap = { note -> notes.focus(note); openMargin(); alignMarginTo(note) }
        input.onBacklinkTap = { clip -> goToClip(clip) }
        input.onHold = { x, y -> holdAt(x, y) }
        input.canHold = { x, y -> canHoldAt(x, y) }
        for ((v, l) in listOf(page to page.layer, margin to margin.layer)) {
            l.clipPainter = ClipPainter(v, clipArt, graph.meshes).apply {
                inkOf = { id, r -> page.inkFor(id, r) }
                epochNow = { page.tiles.epochNow }
            }
            l.objectArt = graph.objectArt; l.bag = bible.bag
        }
        input.onPenLands = ::penLands; input.onTapElsewhere = { finishLoose() }; margin.onTapElsewhere = { finishLoose() }
        margin.onClippingHold = { sec, _, sx, sy, vx, vy -> holdOnMarginClipping(sec, sx, sy, vx, vy) }
        wireClips(pagePlace()); wireClips(marginPlace())
        input.onTap = { clipMenu?.dismiss(); page.layer.selected = null; margin.layer.selected = null }
        Xrefs.warm(context)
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
        @Suppress("ClickableViewAccessibility") // Only listens; the pill still takes the touch.
        reference.setOnTouchListener { v, e ->
            // After the pill has shown it is pressed.
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) v.post { if (v.isPressed) readyPicker() }
            false
        }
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
        input.onEdited = { refreshUndo(); peekPrints() }
        input.onFingerDrag = ::hintStylus; margin.onFingerDrag = ::hintStylus
        chooseInk(0)

        page.onDrawn = { pageWords.drawn(page) }; margin.onDrawn = { pageWords.drawn(margin) }
        page.onCameraChanged = { refreshReference(); scheduleRemember() }
        restore()
        // NAV-02: a notebook left open reopens where it was.
        graph.reader.meta(openNotebookKey)?.takeIf { it.isNotEmpty() }?.let { id ->
            app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }?.let { post { if (notebook == null) openNotebook(it, record = false) } }
        }
        refreshUndo()
        post { countPrints() }
    }

    /** Rebuilds the tray from the bag, keeping the chosen tool when it still exists. */
    private fun loadTools() {
        // Kept by the tool itself: a Keepsake and its copy share a look but are not the same pen (TOOL-07).
        val keep = toolItems.getOrNull(current)
        val inks = bagTools.contents.inkTools().mapNotNull { item ->
            val id = item.stationery.style ?: return@mapNotNull null
            graph.reader.style(id)?.let { item.stationery.id to app.gumpaper.app.surface.Pen(it, id, item.stationery.keepsake) }
        }
        tools = inks.map { it.second }; toolItems = inks.map { it.first }
        // Their grain is made ready now, or the first pencil stroke would wait for it.
        val looks = tools.map { it.style }
        // The bag's pictures too, or opening it for the first time would draw every tool there.
        val c = bagTools.contents
        val things = (c.quickSlots + c.items).distinctBy { it.stationery.id }.filter { it.stationery.trashedAt == null }.map { it.stationery.tool to it.stationery.style }
        kotlin.concurrent.thread(name = "gumpaper-warm", priority = Thread.MIN_PRIORITY) {
            looks.forEach(app.gumpaper.ink.Grain::warm)
            for ((tool, style) in things) if (!runCatching { app.gumpaper.app.bag.ToolArt.warm(tool, style?.let { graph.reader.look(it) }) }.getOrDefault(true)) break
        }
        current = toolItems.indexOf(keep).coerceAtLeast(0)
        // The pen in hand has just become a Keepsake: what it writes from now on is collected.
        input.pen = tools.getOrNull(current); notebook?.input?.pen = input.pen
        // The roll in hand follows its workbench, or is put down when it left the bag.
        tapeRoll?.let { if (rollOf(it) != null) useTape(it) else choose(input.tool) }
        letterStyle?.let { if (letterStyleOf(it) != null) useLetters(it) else choose(input.tool) }
        satchel.requestLayout(); satchel.invalidate()
    }

    /** CTRL-05: says once that writing needs a stylus; the drag itself still pans. */
    private fun hintStylus() { if (graph.stylusHint.fingerDragged()) say("Writing needs a stylus. A finger moves the page.") }

    /** A tool picked from the satchel or the open bag (BAG-06, BAG-07). */
    fun pickFromBag(item: app.gumpaper.core.bag.BagContents.Item) {
        graph.stylusHint.picked(item.stationery.tool)
        if (item.stationery.tool == ToolType.HEADING) { pickStencil(item); closeBag(); return }
        if (item.stationery.tool == ToolType.TWEEZERS) { pickTweezers(item.stationery.id); closeBag(); return }
        if (item.stationery.tool == ToolType.TAPE) { pickTape(item.stationery.id); closeBag(); return }
        if (item.stationery.tool == ToolType.LETTERING) { pickLetters(item.stationery.id); closeBag(); return }
        if (item.stationery.tool in app.gumpaper.core.model.SHEET_TOOLS) { pickSheet(item); closeBag(); return }
        // BAG-11: picking the eraser again while it is in hand offers its sizes.
        if (item.stationery.tool == ToolType.ERASER && input.tool == StudyInput.Tool.ERASER && openBagView == null) { offerEraserSizes(); return }
        if (item.stationery.tool == ToolType.ERASER) choose(StudyInput.Tool.ERASER)
        else toolItems.indexOf(item.stationery.id).takeIf { it >= 0 }?.let { chooseInk(it) }
        closeBag()
    }

    /**
     * A sticky note, a piece of paper or a sticker off its pad or sheet: held over the page to be
     * placed (OBJECT-16), with the tool in hand unchanged, so it can be written on straight after.
     */
    private fun pickSheet(item: app.gumpaper.core.bag.BagContents.Item) {
        val sheet = item.stationery.style?.let { graph.reader.look(it) } as? app.gumpaper.core.model.Sheet ?: return
        settleHeld()
        // Every torn or deckled piece tears its own way.
        // Over the Bible a big piece is a smaller one of its kind, not a shrunken one, so the pen writes on it at its own width.
        val k = if (notebook != null) 1.0 else minOf(1.0, bibleRoom() / maxOf(sheet.size.width, sheet.size.height)).coerceAtLeast(app.gumpaper.core.model.Sheet.MIN_MM / minOf(sheet.size.width, sheet.size.height))
        val piece = if (k == 1.0) sheet else sheet.times(k)
        holdNew(app.gumpaper.app.pictures.ObjectArt.kindOf(item.stationery.tool), piece.look.copy(seed = 1 + kotlin.random.Random.nextInt(1_000_000)), piece.size, item.stationery.keepsake)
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
            android.widget.Toast.makeText(context, "Headings go in notebooks. Open a notebook from the bag, then draw a heading box on a page.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (stencil == item.stationery.id && openBagView == null) { offerHeadingLevels(); return }
        useTweezers(null); useTape(null); useLetters(null)
        stencil = item.stationery.id
        n.input.stencilLevel = headingLevel; n.input.erasing = false
        satchel.chosen = item.stationery.id
    }

    /**
     * The tweezers in hand, if any (OBJECT-06, the arrange mode): the stylus picks up what lies on
     * the paper as a finger's long press does. Back, or picking them again, goes back to the pen.
     */
    var tweezers: Id? = null
        private set

    fun pickTweezers(id: Id) {
        if (tweezers == id && openBagView == null) { choose(input.tool); return }
        dropStencil(); useTape(null); useLetters(null); useTweezers(id)
        satchel.chosen = id
    }

    private fun useTweezers(id: Id?) {
        tweezers = id
        val on = id != null
        input.arranging = on; notebook?.input?.arranging = on
        for (l in listOfNotNull(page.layer, margin.layer, notebook?.view?.layer)) { l.tweezers = on; if (!on) l.selected = null }
    }

    /** The roll of tape in hand, if any: the pen pulls strips off it (Section 9.2). */
    var tapeRoll: Id? = null
        private set

    /**
     * Picks a roll of tape: the pen then pulls a strip from where it lands to where it lifts. The
     * roll stays in hand for the next strip; picking it again, or any other tool, puts it back.
     */
    fun pickTape(id: Id) {
        if (tapeRoll == id && openBagView == null) { choose(input.tool); return }
        if (rollOf(id) == null) return
        // The pen's barrel button still rubs out.
        choose(StudyInput.Tool.PEN); settleHeld()
        useTape(id)
        satchel.chosen = id
    }

    private fun rollOf(id: Id) = bagTools.contents.item(id)?.stationery?.style?.let { graph.reader.look(it) } as? app.gumpaper.core.model.Sheet

    private fun useTape(id: Id?) {
        tapeRoll = id
        val roll = id?.let(::rollOf)
        for (t in listOfNotNull(input.tape, notebook?.input?.tape)) {
            t.roll = roll; t.keepsake = id?.let { bagTools.contents.item(it)?.stationery?.keepsake }
            t.onLaid = { refreshUndo() }
            t.onTooShort = { say("Pull the pen across the paper to lay tape.") }
        }
    }

    /** The lettering style in hand, if any: the pen or a finger taps the paper to type there (LETTER-02). */
    var letterStyle: Id? = null
        private set

    /** Picks a lettering style from the type case; picking it again, or any other tool, puts it back. */
    fun pickLetters(id: Id) {
        if (letterStyle == id && openBagView == null) { choose(input.tool); return }
        if (letterStyleOf(id) == null) return
        choose(StudyInput.Tool.PEN); settleHeld()
        useLetters(id)
        satchel.chosen = id
    }

    private fun letterStyleOf(id: Id) = bagTools.contents.item(id)?.stationery?.style?.let { graph.reader.look(it) } as? app.gumpaper.core.model.LetterStyle

    private fun useLetters(id: Id?) {
        letterStyle = id
        val st = id?.let(::letterStyleOf)
        for (l in listOfNotNull(input.letters, notebook?.input?.letters)) { l.style = st; l.onBegin = ::beginLetters }
        input.fingerLetters = if (st == null) null else { x, y, inMargin -> fingerLetters(x, y, inMargin) }
        notebook?.input?.fingerLetters = if (st == null) null else { x, y -> fingerLetters(x, y, false) }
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
        row.addView(android.widget.TextView(context).apply { typeface = Ui.font(context); text = "Eraser size"; textSize = 15f; setTextColor(Ui.INK); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(context, 6f).toInt(); marginEnd = Ui.dp(context, 8f).toInt() })
        row.addView(dot, LinearLayout.LayoutParams(side, side))
        val slider = android.widget.SeekBar(context).apply {
            contentDescription = "Eraser size"
            // In the chrome's own colours: the system's track can't be seen on the dark card.
            thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT); progressTintList = thumbTintList
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf((Ui.INK and 0x00FFFFFF) or 0x88000000.toInt())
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
        if (c.liveDividers.none { it.id == bagDivider }) bagDivider = c.liveDividers.getOrNull(2)?.id ?: c.liveDividers.firstOrNull()?.id
        val openKey = "bag.open.container.${bible.bag}"
        val open = graph.reader.meta(openKey)?.let { k -> c.containers.firstOrNull { it.container.id.toString() == k && it.place.divider == bagDivider }?.container?.id }
        app.gumpaper.app.bag.OpenBagView(context, { bagTools.contents }, { graph.reader.look(it) }, bagDivider, open,
            bibles = { bookCovers() },
            onBible = { b ->
                closeBag()
                // Switching books through the bag is a history hop (NAV-04).
                if (b.kind == app.gumpaper.core.model.BookKind.NOTEBOOK) openNotebook(b)
                else if (notebook != null && b.id == bible.id) { recordHop(); closeNotebook() }
                else if (b.id != bible.id) { settleHeld(); recordHop(); onOpenBible?.invoke(b) }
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
            onCollection = { openCollection(it) }, prints = { prints[it] ?: 0 },
        ).also { v ->
            countPrints()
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
            onTestBible = { bagSettings?.dismiss(); closeBag(); openWorkshop().confirmTestBible(bible) }, storage = bagStorage)
        bagSettings = app.gumpaper.app.SettingsCard.show(anchor, card)
        // Margin clippings above or beside: picked up when the card closes.
        bagSettings?.setOnDismissListener { if (Ui.clipBeside(context) == stacked) refreshMargin() }
    }

    /** The bag's bound Bibles with their cover looks, for the book divider (BAG-02). */
    private fun cover(b: Book): app.gumpaper.app.bag.BookCover {
        val l = BibleShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.BibleBinding()
        return app.gumpaper.app.bag.BookCover(b, l.coverArgb, l.pageEdges, l.edgeArgb, b.id == bible.id, graph.workshop(b.bag).contents)
    }

    private fun notebookCover(b: Book): app.gumpaper.app.bag.BookCover {
        val l = app.gumpaper.store.NotebookShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.NotebookBinding()
        return app.gumpaper.app.bag.BookCover(b, l.coverArgb or 0xFF000000.toInt(), l.pageEdges, l.edgeArgb, b.id == notebook?.book?.id, graph.workshop(b.bag).contents)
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
            forget(book.id) // NAV-08
            // NAV-10: deleting the open Bible lands on the most recent remaining history place in
            // another Bible, else on the default one, read-first, never on nothing.
            if (book.id == bible.id) post {
                closeWorkshop()
                if (!goBack(biblesOnly = true)) BibleShelf.defaultBible(graph.reader, bible.bag)?.let { next -> onOpenBible?.invoke(next) }
            }
        }
        // The wastebasket holds deleted notebooks beside deleted Bibles (SAFE-09).
        override fun trashed() = (BibleShelf.trashed(graph.reader, bible.bag).map(::cover) +
            app.gumpaper.store.NotebookShelf.trashed(graph.reader, bible.bag).map(::notebookCover)).sortedByDescending { it.book.trashedAt }
        override fun restore(book: Id) {
            val nb = graph.reader.books(bible.bag).firstOrNull { it.id == book }?.kind == app.gumpaper.core.model.BookKind.NOTEBOOK
            graph.onSaveThread { if (nb) app.gumpaper.store.NotebookShelf.restore(it, book) else BibleShelf.restore(it, book) }
            workshop?.invalidateBooks(); refreshBacklinks(); page.invalidate()
        }
        override fun dispose(book: Book) {
            graph.onSaveThread { graph.saves.flush(); if (book.kind == app.gumpaper.core.model.BookKind.NOTEBOOK) app.gumpaper.store.NotebookShelf.dispose(it, book) else BibleShelf.dispose(it, book) }
            refreshBacklinks(); page.invalidate()
        }

        override fun notebooks() = app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).map(::notebookCover)
        override fun trashNotebook(book: Book) {
            if (notebook?.book?.id == book.id) closeNotebook()
            graph.onSaveThread { graph.saves.flush(); app.gumpaper.store.NotebookShelf.trash(it, book.id, System.currentTimeMillis()) }
            forget(book.id) // NAV-08: restoring it does not bring these back
            workshop?.invalidateBooks(); refreshBacklinks(); page.invalidate()
        }
        override fun restyleNotebookCover(book: Id, coverArgb: Int) { graph.onSaveThread { app.gumpaper.store.NotebookShelf.restyleCover(it, book, coverArgb = coverArgb) } }
        override fun clippingsFrom(book: Id): Int { graph.onSaveThread { graph.saves.flush() }; return BibleShelf.clippingsElsewhere(graph.reader, book) }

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

        private val art by lazy { app.gumpaper.app.bag.TakenOffArt(graph, bible.bag, clipArt) }
        override fun drawTakenOff(t: app.gumpaper.app.bag.Kept, w: Int, h: Int, lifePx: Float) = art.draw(t, w, h, lifePx)

        override fun takenOff(): List<app.gumpaper.app.bag.Kept> {
            graph.onSaveThread { graph.saves.flush() }
            return TakenOffList(graph, bible.bag, bagTools, satchel.look.argb).all()
        }

        override fun putBack(t: app.gumpaper.app.bag.Kept) {
            if (t.stays != null) return
            val edit = when (t) {
                is app.gumpaper.app.bag.TakenOffThing -> { t.onBag?.let { bagTools.putBack(it); return }; app.gumpaper.store.TakenOffPaper.putBack(t.thing) }
                is app.gumpaper.app.bag.TakenOffPage -> {
                    val book = t.binned.book
                    if (book.trashedAt != null) restore(book.id)
                    app.gumpaper.store.NotebookShelf.putBack(t.binned, graph.reader.surfaces(book.id).filter { it.kind == app.gumpaper.core.model.SurfaceKind.PAGE })
                }
            }
            when (edit.workspace) {
                notebook?.book?.id -> notebook!!.doc.perform(edit)
                bible.id -> { doc.perform(edit); scheduleMarginRefresh() }
                // Like a note of another Bible: no undo step there, as its history isn't loaded.
                else -> graph.onSaveThread { s -> s.db.transaction { app.gumpaper.store.Edits.apply(s, edit) } }
            }
            graph.onSaveThread { graph.saves.flush() }
            refreshUndo(); refreshBacklinks(); page.invalidate()
        }

        override fun throwAway(things: List<app.gumpaper.app.bag.Kept>) {
            val (onBag, onPaper) = things.filterIsInstance<app.gumpaper.app.bag.TakenOffThing>().partition { it.onBag != null }
            val pages = things.filterIsInstance<app.gumpaper.app.bag.TakenOffPage>().map { it.binned }
            bagTools.disposeTakenOff(onBag.map { it.onBag!! })
            // SAFE-12: an undo history that knew one of them went with it.
            val cleared = graph.onSaveThread { s -> graph.saves.flush(); s.disposeThings(onPaper.map { it.thing }) + pages.filter { s.disposePage(it.page.id) }.map { it.book.id } }
            if (bible.id in cleared) history.clear()
            notebook?.let { if (it.book.id in cleared) it.history.clear() }
            refreshUndo()
        }
    }

    fun bibleCovers(): List<app.gumpaper.app.bag.BookCover> = BibleShelf.bibles(graph.reader, bible.bag).map { b ->
        val l = BibleShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.BibleBinding()
        app.gumpaper.app.bag.BookCover(b, l.coverArgb, l.pageEdges, l.edgeArgb, b.id == bible.id && notebook == null, graph.workshop(b.bag).contents)
    }

    /** Every book in the bag: the Bibles, then the extra notebooks. */
    fun bookCovers(): List<app.gumpaper.app.bag.BookCover> = bibleCovers() + app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).map { b ->
        val l = app.gumpaper.store.NotebookShelf.binding(graph.reader, b.id) ?: app.gumpaper.text.layout.NotebookBinding()
        app.gumpaper.app.bag.BookCover(b, l.coverArgb or 0xFF000000.toInt(), l.pageEdges, l.edgeArgb, b.id == notebook?.book?.id, graph.workshop(b.bag).contents)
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
        chooseInk(tools.indexOfFirst { it.style.tool == kind }.coerceAtLeast(0))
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
        val nextColour = (tools.getOrNull(current)?.style?.let { app.gumpaper.ink.Brushes.argb(it) } ?: 0xFF1F2A44.toInt()) or 0xFF000000.toInt()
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
     * All the chrome is along the top edge (owner, 2026-12-20), so the Bible panel keeps its whole
     * width: the satchel on the non-writing-hand side, New note, Undo and Redo at the panel's
     * writing-hand edge, and the reference pills between them. When the panel is too narrow for
     * one row, they drop to rows below the satchel, so nothing ever covers a button
     * ([app.gumpaper.core.nav.TopChrome]). The book's first line rests clear of all of it.
     * An open notebook covers the whole screen, so its controls spread over the whole width.
     */
    private fun placeTopChrome() {
        val w = width
        if (w == 0) return
        page.chromeLeftPx = 0f; page.chromeRightPx = 0f
        val cl = clusterView ?: return
        val open = notebook
        val panelStart = if (open != null) 0 else if (leftHanded) w - page.right else page.left
        val panelEnd = if (open != null) w else if (leftHanded) w - page.left else page.right
        val clusterMargin = (cl.layoutParams as LayoutParams).rightMargin.toFloat()
        // Room is kept for the focused note's swatch even while it is hidden, so the buttons
        // never change rows when it comes and goes.
        val swatch = focusSwatch.layoutParams as LinearLayout.LayoutParams
        val hidden = if (open == null && focusSwatch.visibility == GONE) swatch.width + swatch.leftMargin + swatch.rightMargin else 0
        val clusterW = (cl.width + hidden).toFloat()
        val p = app.gumpaper.core.nav.TopChrome.place(
            screenWidth = w.toFloat(), panelLeft = panelStart.toFloat(), panelRight = panelEnd.toFloat(),
            satchelRight = if (satchel.width == 0) 0f else (if (leftHanded) w - satchel.left else satchel.right).toFloat(),
            satchelBottom = satchel.bottom.toFloat(),
            clusterWidth = clusterW, clusterHeight = cl.height.toFloat(),
            navWidth = navPills.width.toFloat(), navHeight = navPills.height.toFloat(),
            restTop = cl.top.toFloat(), edge = clusterMargin, gap = Ui.dp(context, 12f), rowGap = Ui.dp(context, 4f),
        )
        // The swatch is on the inner end, so the cluster's outer edge is the one that stays put.
        val outer = p.clusterLeft + clusterW
        cl.translationX = if (leftHanded) w - outer - cl.left else outer - cl.right
        cl.translationY = p.clusterTop - cl.top
        navPills.translationX = (if (leftHanded) w - p.navLeft - navPills.width else p.navLeft) - navPills.left
        navPills.translationY = p.navTop - navPills.top
        if (open != null) open.view.chromeTopPx = p.bottom.coerceAtLeast(Ui.dp(context, 72f)) else page.chromeTopPx = p.bottom
    }

    /** Under the open bag, the workshop or a card with its shade, screen readers skip what can't be used. */
    private val quieted = HashMap<View, Int>()
    private fun quietSoon() { post { quiet() } }
    private fun quiet() {
        val drawn = (0 until childCount).map(::getChildAt).sortedBy { it.elevation }
        val top = drawn.indexOfLast { it.isShown && (it === workshop || it is app.gumpaper.app.StatusBarInk.Sheet || it.background is android.graphics.drawable.ColorDrawable && it.layoutParams.width == LayoutParams.MATCH_PARENT && it.layoutParams.height == LayoutParams.MATCH_PARENT) }
        drawn.forEachIndexed { i, v ->
            if (i < top) { if (v !in quieted) { quieted[v] = v.importantForAccessibility; v.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS } }
            else quieted.remove(v)?.let { v.importantForAccessibility = it }
        }
        quieted.keys.retainAll(drawn.toSet())
    }

    /** The colour of the paper, or of the desk beside it, at a point of the screen. */
    private fun paperBehind(x: Float, y: Float): Int {
        notebook?.let { return it.view.paperAt(x, y) }
        return if (!marginCollapsed && x >= margin.left && x < margin.right) margin.paperArgb or 0xFF000000.toInt()
        else page.paperAt(x - page.left, y)
    }

    /**
     * The collapsed margin handle keeps Android's edge swipe off itself (see [Divider]), but only
     * while it can be reached: under the workshop, the bag or a card, the whole edge is Back's.
     */
    private fun refreshHandleGuard() {
        divider.reachable = (0 until childCount).map(::getChildAt).none { v ->
            v !== page && v !== margin && v !== divider && v !== ipv && v !== statusBar &&
                v.layoutParams.width == LayoutParams.MATCH_PARENT && v.layoutParams.height == LayoutParams.MATCH_PARENT
        }
    }

    override fun onViewAdded(child: View) { super.onViewAdded(child); refreshHandleGuard(); quietSoon() }
    override fun onViewRemoved(child: View) { super.onViewRemoved(child); refreshHandleGuard(); quietSoon() }

    // ---- Cross references (XREF-01 to XREF-10) and laying down clippings (XREF-05) ----

    private var xrefSlip: XrefSlip? = null
    /** A picked reference waiting to be laid down (XREF-05). */
    private class Pending(var book: Id, val code: String, var fc: Int, var fv: Int, var tc: Int, var tv: Int, val refs: app.gumpaper.text.CrossReferences?) {
        val cut get() = passage(book, code, fc, fv, tc, tv)
    }
    private var pending: Pending? = null
    /** What a new clipping will be: its kind of paper, and itself once it has a place. */
    private class Cut(val kind: app.gumpaper.core.model.SurfaceKind, val division: String?, val on: (app.gumpaper.core.model.Surface, Double, Double) -> app.gumpaper.core.model.ScriptureClip)
    internal var pendingView: PendingClipView? = null
    private var clipMenu: android.widget.PopupWindow? = null

    /** The open slip, for tests. */
    internal val slip: XrefSlip? get() = xrefSlip
    internal val pendingReference: String? get() = pendingView?.referenceText

    /** The name of the book of the Bible on screen, and of any book by its code, for screen readers. */
    internal val scrollName: String get() = scrolls.getOrNull(index)?.name ?: "Bible"
    internal fun nameOf(code: String): String = scrolls.firstOrNull { it.bookId == code }?.name ?: code
    /** Something in the hand waits for a tap to be laid down. */
    internal val placing: Boolean get() = (notebook?.input?.placing ?: input.placing) != null
    internal fun wordsOf(letters: Id): String? = graph.letters.of(letters)?.lettering?.layout?.let(app.gumpaper.text.layout.SpokenPage::all)

    /** The verse (chapter, verse) under Bible panel point ([x], [y]), or null. */
    private fun verseAt(x: Float, y: Float): Pair<Int, Int>? {
        val l = page.layout ?: return null
        val (mx, my) = page.toSurface(x, y)
        return app.gumpaper.text.layout.VerseHit.at(l, mx, my, reachMm = (10f / page.pxPerMm.coerceAtLeast(1f)).toDouble().coerceAtMost(2.5))
    }

    private fun canHoldAt(x: Float, y: Float): Boolean = pending == null && (page.lyingAt(x, y).isNotEmpty() || verseAt(x, y) != null)

    /** A finger held on the Bible: a clipping's menu, a marker's slip, or the verse's cross references. */
    internal fun holdAt(x: Float, y: Float): Boolean {
        if (pending != null) return false
        if (showMarker(x, y)) return true
        val (ch, v) = verseAt(x, y) ?: return false
        val l = page.layout ?: return false
        val code = scrolls.getOrNull(index)?.bookId ?: return false
        page.lit = app.gumpaper.text.layout.VerseHit.boxes(l, ch, v)
        val r = page.litBounds() ?: return false
        r.offset(page.left.toFloat(), page.top.toFloat())
        openXref(bible.id, code, ch, v, r, x + page.left, lightsPage = true)
        return true
    }

    /**
     * Opens the slip for [code] [ch]:[v] with text from Bible [book] (XREF-06), pointing at [anchor]
     * (screen-view pixels). Never changes note focus (XREF-01).
     */
    private fun openXref(book: Id, code: String, ch: Int, v: Int, anchor: android.graphics.RectF, x: Float, lightsPage: Boolean, notice: String? = null) {
        closeXref(animated = false)
        val verse = app.gumpaper.core.xref.Verse.of(code, ch, v) ?: return
        val look = clipArt.look(book)
        val source = look.source
        val refs = source?.let { Xrefs.forSource(context, graph, it) }
        val name = scrolls.firstOrNull { it.bookId == code }?.name ?: code
        val note = when {
            source == null -> "This Bible's text is not available."
            refs == null -> Xrefs.failure ?: "Cross references are not available in this copy of GumPaper."
            else -> notice
        }
        val lb = look.binding
        val slip = XrefSlip(context, lb.paperArgb, lb.bodyArgb, lb.chapterNumberArgb,
            graph.fonts.typeface(app.gumpaper.text.layout.FontRef(lb.bodyFamily)), graph.fonts.typeface(app.gumpaper.text.layout.FontRef(lb.headingFamily, 600)))
        slip.abbrev = BibleImport.abbrevOf(graph.reader, source) ?: "ESV"
        slip.elevation = Ui.dp(context, 30f)
        slip.topClear = page.top + page.chromeTopPx + Ui.dp(context, 6f)
        slip.onOpen = { row -> openReference(book, row) }
        slip.onClip = { row -> closeXref(animated = true); startPending(book, row, refs) }
        slip.onGone = { removeView(slip); if (xrefSlip === slip) xrefSlip = null; if (lightsPage) { page.lit = emptyList(); page.litLevel = 0f } }
        addView(slip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        xrefSlip = slip
        slip.show("$name $ch:$v", refs, verse, anchor, x, note)
        if (lightsPage) animateLit(1f)
    }

    /**
     * XREF-05: reads [row]'s passage in Bible [book], the one the references came from. Back returns
     * to where the verse was pressed, in one press, a notebook page included (NAV-11).
     */
    private fun openReference(book: Id, row: app.gumpaper.text.CrossReferences.Row) {
        if (row.omitted) return
        val own = if (book == bible.id) bible else graph.reader.books(bible.bag).firstOrNull { it.id == book && it.trashedAt == null } ?: return
        // It leaves with the page it was on: there is no verse left to slide back into.
        closeXref(animated = false)
        recordHop(link = true)
        if (own.id == bible.id) landOnVerses(row.first, row.last)
        else { settleHeld(); onOpenBibleThen?.invoke(own) { it.landOnVerses(row.first, row.last) } }
    }

    /** Shows [first] near the top of the Bible panel, with [first] to [last] softly lit for a moment. */
    private fun landOnVerses(first: app.gumpaper.core.xref.Verse, last: app.gumpaper.core.xref.Verse) {
        if (!landOnVerse(first.bookId, first.chapter, first.verse)) return
        val l = page.layout ?: return
        // A chapter bound as its own page shows only its part of a longer range.
        fun order(ch: Int, v: Int) = ch * 1000 + v
        val range = order(first.chapter, first.verse)..order(last.chapter, last.verse)
        glow(l.verses.filter { order(it.chapter, it.verse) in range }.distinctBy { order(it.chapter, it.verse) }.take(MAX_CLIP_VERSES)
            .flatMap { app.gumpaper.text.layout.VerseHit.boxes(l, it.chapter, it.verse) })
    }

    private var litAnim: android.animation.ValueAnimator? = null
    private fun animateLit(to: Float) {
        litAnim?.cancel()
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { page.litLevel = to; return }
        litAnim = android.animation.ValueAnimator.ofFloat(page.litLevel, to).apply { duration = 200; addUpdateListener { page.litLevel = it.animatedValue as Float }; start() }
    }

    private fun closeXref(animated: Boolean): Boolean {
        val s = xrefSlip ?: return false
        if (animated) { animateLit(0f); s.dismiss() } else { removeView(s); xrefSlip = null; page.lit = emptyList(); page.litLevel = 0f }
        return true
    }

    // ---- The held clipping (XREF-05) ----

    private fun startPending(book: Id, row: app.gumpaper.text.CrossReferences.Row, refs: app.gumpaper.text.CrossReferences?) {
        if (row.omitted) return
        startPendingRange(book, row.first.bookId, row.first.chapter, row.first.verse, row.last.chapter, row.last.verse, refs)
    }

    /** Holds verses [fc]:[fv] to [tc]:[tv] of [code] from Bible [book], ready to lay down (XREF-05, CLIP-02). */
    internal fun startPendingRange(book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int, refs: app.gumpaper.text.CrossReferences?) {
        cancelPending(); finishLoose()
        pending = Pending(book, code, fc, fv, tc, tv, refs)
        val v = PendingClipView(context)
        if (notebook != null) v.hintText = "Tap a page to lay it down"
        offerPendingSource(v)
        v.onChange = { changePendingVerses() }
        hangPending(v)
        refreshPending()
        val n = notebook
        if (n != null) n.input.placing = { x, y -> placeInNotebook(n, x, y) }
        // Reading, it lies on the Bible page or in a note (owner 2026-12-21: no sending to a
        // notebook from here; a notebook takes passages from its own clip button and clippings).
        else input.placing = { x, y, inMargin -> placePending(x, y, inMargin) }
    }

    /** Shows [v], a held clipping, under the top controls. */
    private fun hangPending(v: PendingClipView) {
        v.onCancel = { cancelPending() }
        pendingView = v
        addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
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
            val loc = IntArray(2); pill.getLocationInWindow(loc); val me = IntArray(2); getLocationInWindow(me)
            val r = android.graphics.RectF((loc[0] - me[0]).toFloat(), (loc[1] - me[1]).toFloat(), (loc[0] - me[0] + pill.width).toFloat(), (loc[1] - me[1] + pill.height).toFloat())
            pendingSourceMenu = app.gumpaper.app.surface.HoldMenu.show(this, r, "Take the words from", bibles.map { b ->
                app.gumpaper.app.surface.HoldMenu.Item(if (b.id == p.book) app.gumpaper.app.IconDrawable.Icon.DONE else null, labels[b.id] ?: "Bible", enabled = b.id != p.book) {
                    choosePendingSource(b.id)
                }
            }, sides = listOf(app.gumpaper.app.surface.HoldMenu.Side.BELOW, app.gumpaper.app.surface.HoldMenu.Side.RIGHT, app.gumpaper.app.surface.HoldMenu.Side.LEFT))
        }
    }

    internal var pendingSourceMenu: android.widget.PopupWindow? = null
    internal val pendingSource: Id? get() = pending?.book
    internal val pendingSourceLabel: String? get() = pendingView?.sourceLabel

    /** XREF-06: the held passage now comes from Bible [book]. */
    internal fun choosePendingSource(book: Id) {
        val p = pending ?: return
        val v = pendingView ?: return
        p.book = book; offerPendingSource(v); refreshPending()
    }

    /** Test hook: holds a passage of the open Bible, as the clip button's picker would. */
    internal fun holdPassage(code: String, fc: Int, fv: Int, tc: Int, tv: Int) = startPendingRange(bible.id, code, fc, fv, tc, tv, null)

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
            val panelW = (if (notebook != null) width else page.width).takeIf { it > 0 } ?: width
            v.x = (panelLeft + (panelW - v.width) / 2f).coerceIn(0f, (width - v.width).toFloat().coerceAtLeast(0f))
            v.y = page.chromeTopPx + Ui.dp(context, 8f)
        }
    }

    private fun refreshPending() {
        val p = pending ?: return
        val v = pendingView ?: return
        val label = p.refs?.label(app.gumpaper.core.xref.Verse.of(p.code, p.fc, p.fv)!!, app.gumpaper.core.xref.Verse.of(p.code, p.tc, p.tv)!!) ?: "${p.code} ${p.fc}:${p.fv}"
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
    private fun settleHeld() {
        finishLoose()
        if (placingLayer() != null && placeNew()) return
        putAway()
    }

    /** How often that was said (test hook). */
    internal var putAwayCount = 0
        private set

    /** Drops whatever is in the hand; a clipping never goes without a word. */
    private fun putAway() {
        val clipping = pending != null
        if (cancelPending() && clipping) { putAwayCount++; say("The clipping in your hand was put away.") }
    }

    private fun cancelPending(): Boolean {
        if (placeBar != null || placingLayer() != null) {
            importing++
            for (g in listOfNotNull(notebook?.input?.clipGestures, input.clipGestures, margin.clipGestures)) g.cancel()
            for (l in listOfNotNull(notebook?.view?.layer, page.layer, margin.layer)) if (l.pending != null) l.pending = null
            input.placing = null
            hideBar()
            if (pending == null) return true
        }
        if (pending == null) return false
        pending = null
        input.placing = null; notebook?.input?.placing = null
        pendingView?.let { it.release(); removeView(it) }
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
            w = margin.widthFrom(s, lx).minus(3.0).coerceIn(MIN_CLIP_WIDTH_MM, MARGIN_CLIP_WIDTH_MM)
            px = lx.coerceAtLeast(1.0); py = ly.coerceAtLeast(1.0)
        } else {
            val l = page.layout ?: return false
            val scroll = page.surface ?: return false
            val (mx, my) = page.toSurface(x, y)
            if (mx < 0 || mx > l.widthMm || my < 0 || my > l.heightMm) return false
            parent = scroll
            w = minOf(PAGE_CLIP_WIDTH_MM, l.widthMm - 4.0).coerceAtLeast(MIN_CLIP_WIDTH_MM)
            px = mx.coerceIn(2.0, l.widthMm - w - 2.0); py = my
        }
        val layout = clipArt.typeset(p.book, p.code, p.fc, p.fv, p.tc, p.tv, w) ?: return false
        val surface = app.gumpaper.core.model.Surface(Id.new(now), bible.id, app.gumpaper.core.model.SurfaceKind.SCRIPTURE_CLIPPING, parent = parent,
            orderKey = "", size = app.gumpaper.core.MmSize(w, layout.heightMm), createdAt = now, modifiedAt = now, division = "bible:${p.code}")
        val clip = app.gumpaper.core.model.ScriptureClip(surface, p.book, p.code, p.fc, p.fv, p.tc, p.tv, px, py, unfinished = true)
        page.clipPainter?.seed(clip, layout); margin.clipPainter?.seed(clip, layout)
        cancelPending()
        doc.perform(app.gumpaper.core.edit.Edit(Id.new(now), bible.id, listOf(app.gumpaper.core.edit.Op.AddClipping(clip))))
        refreshUndo()
        return true
    }

    /** What lies on scroll [s] and, by section, in its margin, lowest first. Any thread. */
    private fun lyingOn(s: Id, notes: List<app.gumpaper.core.model.Annotation>): Pair<List<app.gumpaper.core.model.Placed>, Map<Id, List<app.gumpaper.core.model.Placed>>> {
        val stack = app.gumpaper.core.model.Placed.STACK
        val sections = notes.mapTo(HashSet()) { it.section }
        val clips = doc.clipsInMargin(s, sections); val objects = doc.objectsInMargin(s, sections)
        return (doc.clipsOn(s) + doc.objectsOn(s)).sortedWith(stack) to
            (clips.keys + objects.keys).filter { it in sections }.associateWith { (clips[it].orEmpty() + objects[it].orEmpty()).sortedWith(stack) }
    }

    private fun liveNotes(scroll: Id) = doc.annotations(scroll).filter { it.trashedAt == null }

    /** What lies on the scroll on screen and in its margin. */
    private fun refreshClips() {
        val s = page.surface ?: return
        val (onPage, inMargin) = lyingOn(s, liveNotes(s))
        page.layer.set(mapOf(s to onPage)); margin.layer.set(inMargin)
    }

    /** XREF-01: a finger held on a margin clipping opens references for the verse under it. */
    private fun holdOnMarginClipping(sec: MarginView.Section, scrollX: Double, scrollY: Double, vx: Float, vy: Float): Boolean {
        if (pending != null) return false
        val l = page.layout ?: return false
        val code = scrolls.getOrNull(index)?.bookId ?: return false
        val (ch, v) = app.gumpaper.text.layout.VerseHit.at(l, scrollX, scrollY, 2.0) ?: return false
        val sx = vx + margin.left; val sy = vy + margin.top
        // The pressed line of the clipping, in screen terms.
        val line = l.lines.getOrNull(l.linesIn(scrollY, scrollY + 0.01).firstOrNull() ?: -1)
        val k = margin.pxPerMm
        val top = if (line != null) sy - ((scrollY - line.top) * k).toFloat() else sy - 10f
        val bottom = if (line != null) sy + ((line.bottom - scrollY) * k).toFloat() else sy + 10f
        openXref(bible.id, code, ch, v, android.graphics.RectF(sx - 40f, top, sx + 40f, bottom), sx, lightsPage = false)
        return true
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

    // Rebuilding the margin reads every note of the book and works out its clipping, on the tablet
    // well over a frame's time. After a stroke it is gathered on [marginWorker] and only laid out
    // here, and never while the pen is down, so the next letter is not held up.
    private val marginWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-margin") }
    /** What [marginWorker] is gathering now. */
    private var gathering: MarginAsk? = null
    /** Edits shown so far, and those of them that changed more than strokes. */
    private var edits = 0L
    private var arranged = 0L
    private val marginRefresh = Runnable { refreshMarginSoon() }
    private fun scheduleMarginRefresh() { removeCallbacks(marginRefresh); postDelayed(marginRefresh, MARGIN_REFRESH_MS) }

    private fun refreshMarginSoon() {
        if (input.penBusy || gathering != null) { scheduleMarginRefresh(); return }
        val from = marginAsk() ?: return
        val editsThen = edits; val arrangedThen = arranged
        gathering = from
        marginWorker.execute {
            val g = runCatching { gatherMargin(from) }
            post {
                gathering = null
                if (marginWorker.isShutdown) return@post
                val got = g.getOrNull()
                // Another book, or notes and pictures that changed meanwhile: gathered again. Strokes
                // written meanwhile only make it a moment old, and their own refresh is on its way.
                if (got == null || from.scroll != page.surface || arranged != arrangedThen || notes.focused != from.focused || input.penBusy) {
                    g.exceptionOrNull()?.let { android.util.Log.w("GumPaper", "margin refresh failed", it) }
                    staleSections += from.stale
                    if (g.isSuccess) scheduleMarginRefresh()
                } else showMargin(from, got, settled = edits == editsThen)
            }
        }
    }

    /** Rebuilds sections and labels from the notes of the scroll on screen, now. */
    fun refreshMargin() {
        // Anything still being gathered is older than this: it is dropped, and what it was to read again is read here.
        arranged++; gathering?.let { staleSections += it.stale }
        val from = marginAsk() ?: return
        showMargin(from, gatherMargin(from), settled = !input.penBusy)
    }

    /** What [gatherMargin] starts from, taken on the UI thread. */
    private class MarginAsk(
        val scroll: Id, val layout: FrozenLayout, val stale: Set<Id>, val focused: Id?, val stacked: Boolean,
        val fragments: Map<Id, List<app.gumpaper.text.layout.Clipping.Fragment>>, val keys: Map<Id, String>,
        val ink: Map<Id, List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>>,
    )

    /** Everything the margin shows, by note. */
    private class MarginGathered(
        val notes: List<app.gumpaper.core.model.Annotation>, val inputs: List<app.gumpaper.core.notes.MarginLayout.Input>,
        val fragments: Map<Id, List<app.gumpaper.text.layout.Clipping.Fragment>>, val keys: Map<Id, String>,
        val ink: Map<Id, List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>>,
        val onPage: List<app.gumpaper.core.model.Placed>, val inMargin: Map<Id, List<app.gumpaper.core.model.Placed>>,
    )

    private fun marginAsk(): MarginAsk? {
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
        val inputs = ArrayList<app.gumpaper.core.notes.MarginLayout.Input>()
        val frags = HashMap<Id, List<app.gumpaper.text.layout.Clipping.Fragment>>()
        val keys = HashMap<Id, String>()
        val ink = HashMap<Id, List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>>()
        for (n in all) {
            val boxes = bounds[n.id].orEmpty().map { app.gumpaper.text.layout.Clipping.Box(it.minX, it.minY, it.maxX, it.maxY) }
            // ANNO-08: a note whose marks are all erased keeps its last clipping and label.
            val f = if (boxes.isEmpty()) from.fragments[n.id].orEmpty() else app.gumpaper.text.layout.Clipping.plan(from.layout, boxes)
            frags[n.id] = f
            // MARGIN-11: a focused note keeps its place; it re-sorts once it loses focus.
            val key = if (n.id == from.focused) from.keys[n.id] else app.gumpaper.text.layout.Clipping.startKey(from.layout, f)
            if (key != null) keys[n.id] = key
            // Only sections whose ink changed are read again (PERF-05: a margin refresh after a
            // stroke in a book with hundreds of notes read every section; HeavyBench measures it).
            val written = from.ink[n.id]?.takeIf { n.section !in from.stale }
                ?: doc.inkIn(n.section, EVERYWHERE).map { it.portion to page.style(it.style) }
            ink[n.id] = written
            // XREF-05, MARGIN-09: what is laid in the section counts as its content too.
            val laid = inMargin[n.section].orEmpty()
            val bottom = max(written.maxOfOrNull { it.first.bounds.maxY } ?: 0.0, laid.maxOfOrNull { c -> c.corners.maxOf { it.y } } ?: 0.0)
            inputs += app.gumpaper.core.notes.MarginLayout.Input(n.id, key ?: n.start, n.createdAt, MarginView.clipHeight(f), bottom, from.stacked)
        }
        return MarginGathered(all, inputs, frags, keys, ink, onPage, inMargin)
    }

    /** Shows what was gathered. [settled]: it holds every stroke, so sections end where their content does. */
    private fun showMargin(from: MarginAsk, g: MarginGathered, settled: Boolean) {
        stacked = from.stacked
        margin.bookName = scrolls.getOrNull(index)?.name ?: ""
        page.layer.set(mapOf(from.scroll to g.onPage)); margin.layer.set(g.inMargin)
        lastNotes = g.notes; lastInputs = g.inputs; lastFrags = g.fragments
        for ((n, f) in g.fragments) if (f.isNotEmpty()) lastFragments[n] = f
        sortKeys += g.keys
        sectionInk = g.ink
        if (settled) liveDepth.clear()
        placeSections()
    }

    private var lastNotes: List<app.gumpaper.core.model.Annotation> = emptyList()
    private var lastInputs: List<app.gumpaper.core.notes.MarginLayout.Input> = emptyList()
    /** MARGIN-06: clippings above each note's writing (default) or beside it (settings card). */
    private var stacked = true
    private var lastFrags: Map<Id, List<app.gumpaper.text.layout.Clipping.Fragment>> = emptyMap()
    /** Each note's writing in the margin, as last read. Never changed in place: [marginWorker] reads it. */
    private var sectionInk: Map<Id, List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>> = emptyMap()
    /** Surfaces whose ink changed since the last margin refresh (document listeners may run on any thread). */
    private val staleSections: MutableSet<Id> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** The scroll [sectionInk] belongs to. */
    private var inkScroll: Id? = null
    /** MARGIN-09: how deep the pen has gone in a section since the margin was last gathered. */
    private val liveDepth = HashMap<Id, Double>()

    /** Stacks the sections from the last gathered content (cheap: no database reads). */
    private fun placeSections() {
        val layout = page.layout ?: return
        val inputs = lastInputs.map { i -> liveDepth[i.note]?.let { d -> if (d > i.contentBottom) app.gumpaper.core.notes.MarginLayout.Input(i.note, i.startKey, i.createdAt, i.clippingHeight, d, i.stacked) else i } ?: i }
        val frags = lastFrags
        val placed = app.gumpaper.core.notes.MarginLayout.place(inputs)
        val byId = lastNotes.associateBy { it.id }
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

    /** A held note line's menu (MARGIN-14, EXPORT-01) on the shared hold menu: share, or delete. */
    private fun offerDelete(sec: MarginView.Section, x: Float, y: Float) {
        deletePopup?.dismiss()
        val d = Ui.dp(context, 22f)
        val at = android.graphics.RectF(margin.left + x - d, y - d, margin.left + x + d, y + d)
        deletePopup = app.gumpaper.app.surface.HoldMenu.show(this, at, "Note", listOf(
            app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.SHARE, "Share…") { openNoteExport(sec) },
            app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.DELETE_NOTE, "Delete note", danger = true) { deleteNote(sec.note.id) },
        ))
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
        dropStencil(); useTweezers(null); useTape(null); useLetters(null)
        input.tool = t
        notebook?.input?.erasing = t == StudyInput.Tool.ERASER
        satchel.chosen = if (t == StudyInput.Tool.ERASER) bagTools.contents.eraser?.stationery?.id else toolItems.getOrNull(current)
    }

    // ---- Scripture clippings in notebooks (WU-23: CLIP-01 to CLIP-08, OBJECT-09) ----

    /** The Bible clippings are cut from (CLIP-01): the one open, unless another was chosen. */
    private var clipSource: Id? = null

    /** The Bibles that can be cut from, in shelf order. */
    private fun clipBibles(): List<Book> = BibleShelf.bibles(graph.reader, bible.bag).filter { it.textSource != null }

    /**
     * CLIP-02: a compact book, chapter and verse picker over the page (the page and the writing
     * position stay as they are). Verses are chosen as a range, like days in a date range picker
     * (book = year, chapter = month, verse = day; owner 2026-12-21). Over a notebook the passage
     * then lies down under the writing ([landPassage]); over the Bible it is held, ready to lay
     * down with a tap. [initial] opens on a range already chosen (changing the
     * verses of a held or placed clipping) from Bible [fixedSource]; [onRange] gets the new range
     * instead of holding it.
     */
    /** A passage of one Bible book: first and last chapter and verse. */
    internal data class ClipRange(val code: String, val fc: Int, val fv: Int, val tc: Int, val tv: Int)

    internal fun openClipPicker(
        initial: ClipRange? = null,
        fixedSource: Id? = null,
        onRange: ((book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int) -> Unit)? = null,
    ) {
        closePicker()
        val bibles = clipBibles()
        val src = (fixedSource?.let { f -> bibles.firstOrNull { it.id == f } }) ?: bibles.firstOrNull { it.id == clipSource } ?: bibles.firstOrNull { it.id == bible.id } ?: bibles.firstOrNull() ?: return
        val source = src.textSource ?: return
        val books = BibleImport.books(graph.reader, source)
        val chapterCache = HashMap<Int, List<Int>>()
        fun chapters(b: Int): List<Int> = chapterCache.getOrPut(b) {
            BibleImport.chapterNumbers(graph.reader, source, books[b].first)
        }
        val verseCache = HashMap<Pair<Int, Int>, List<Int>>()
        fun verses(b: Int, ch: Int): List<Int> = verseCache.getOrPut(b to ch) {
            val json = BibleImport.chapterItems(graph.reader, source, books[b].first, ch) ?: return@getOrPut emptyList()
            app.gumpaper.text.ScriptureItem.parseChapter(json).mapNotNull { (it as? app.gumpaper.text.ScriptureItem.Verse)?.verse }.distinct().sorted()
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
            onPick = { _, _ -> }, onClose = ::closePicker,
            verses = ::verses,
            onPickRange = { b, fc, fv, tc, tv ->
                closePicker()
                if (onRange != null) onRange(src.id, books[b].first, fc, fv, tc, tv)
                // CLIP-12: in a notebook the passage lies down by itself; reading, a tap says where.
                else if (notebook?.let { landPassage(it, src.id, books[b].first, fc, fv, tc, tv) } != true)
                    startPendingRange(src.id, books[b].first, fc, fv, tc, tv, Xrefs.forSource(context, graph, source))
            },
            maxVerses = MAX_CLIP_VERSES, initial = start,
            header = header, titleText = if (initial != null) "Change the verses" else "Choose a passage to place",
            takeText = if (onRange != null) "Done" else "Place it")
        // Above a held passage (its own card hangs at 30 dp), so changing its verses is never hidden.
        p.elevation = Ui.dp(context, 34f)
        picker = p
        addView(p, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * Where clippings lie and how a change to one is kept: the Bible page, the margin, or a
     * notebook. All three use the same gestures ([app.gumpaper.app.surface.ClipGestures]), the
     * same menu and the same undoable moves (owner 2026-12-21: one clipping system).
     */
    private inner class ClipPlace(
        val gestures: app.gumpaper.app.surface.ClipGestures,
        val layer: app.gumpaper.app.surface.LyingLayer,
        val doc: app.gumpaper.store.Document,
        val workspace: Id,
        val painters: () -> List<ClipPainter?>,
        val chromeTop: () -> Float,
        /** Where a let-go clipping really lies (maybe another page) with ops to run first; null puts it back. */
        val settle: (from: app.gumpaper.core.model.Placed, to: app.gumpaper.core.model.Placed) -> Pair<app.gumpaper.core.model.Placed, List<app.gumpaper.core.edit.Op>>?,
    ) {
        val host get() = gestures.host
        /** The host view's top-left in this screen's pixels. */
        fun origin(): Pair<Float, Float> = host.view.left.toFloat() to host.view.top.toFloat()
    }

    /** The scroll on screen: a clipping stays on the page, its centre within it. */
    private fun pagePlace() =
        ClipPlace(input.clipGestures, page.layer, doc, bible.id, { listOf(page.clipPainter, margin.clipPainter) }, { page.chromeTopPx }) settle@{ _, to ->
            val l = page.layout ?: return@settle null
            val c = to.centre
            if (c.x < 0 || c.x > l.widthMm || c.y < 0 || c.y > l.heightMm) null else to to emptyList()
        }

    /** A note's margin section: a clipping stays in its section's writing area. */
    private fun marginPlace() =
        ClipPlace(margin.clipGestures, margin.layer, doc, bible.id, { listOf(page.clipPainter, margin.clipPainter) }, { page.chromeTopPx }) settle@{ _, to ->
            val c = to.centre
            if (c.x < 0 || c.y < 0) null else to to emptyList()
        }

    /** An open notebook: a clipping lies on the page under its centre (another page keeps its one backlink). */
    private fun notebookPlace(n: app.gumpaper.app.notebook.NotebookMode) =
        ClipPlace(n.input.clipGestures, n.view.layer, n.doc, n.book.id, { listOf(n.view.clipPainter) }, { n.view.chromeTopPx }) settle@{ _, to0 ->
            var to = to0
            val i0 = n.view.indexOf(to.parent)
            if (i0 < 0) return@settle null
            val c = to.centre
            val spreadY = n.view.pageY(i0) + c.y
            if (n.binding.paged) {
                val i = n.view.pageIndexAt(spreadY)
                val pageH = n.binding.heightMm ?: 0.0; val pageW = n.binding.widthMm ?: 0.0
                val localY = spreadY - n.view.pageY(i)
                if (c.x < 0 || c.x > pageW || localY < 0 || localY > pageH) return@settle null
                if (i != i0) {
                    val target = n.view.pages[i]
                    to = to.withSurface(to.surface.copy(parent = target.id)).placedAt(yMm = to.yMm + n.view.pageY(i0) - n.view.pageY(i))
                    return@settle to to n.input.materialize(target.id)
                }
            } else {
                val w = n.binding.widthMm; val h = n.binding.heightMm
                if ((w != null && (c.x < 0 || c.x > w)) || (h != null && (c.y < 0 || c.y > h))) return@settle null
            }
            to to emptyList()
        }

    /** Hooks a place's clipping gestures to the menu and to undoable moves. */
    private fun wireClips(place: ClipPlace) {
        val g = place.gestures
        // Something still being placed has no menu and nothing to undo yet: it only moves.
        fun placing(c: app.gumpaper.core.model.Placed) = place.layer.pending?.id == c.id
        g.onHeld = { c, vx, vy ->
            if (!placing(c)) {
                if (!isLoose(c)) finishLoose()
                if (c is app.gumpaper.core.model.ScriptureClip) showClipMenu(place, c, vx, vy) else showObjectMenu(place, c, vx, vy)
            }
        }
        g.onDragStart = { clipMenu?.dismiss() }
        g.onPenTap = { c -> (c as? app.gumpaper.core.model.PlacedObject)?.takeIf { it.letters != null && !placing(it) }?.let { typeIn(place, it) } == true }
        // Its words are set again as the handle moves; they are stored once it is let go.
        g.rewrap = { o, w -> o.letters?.let(graph.letters::of)?.lettering?.let { l -> lettered(o, graph.letters.set(l.text, l.setting.copy(wrapMm = w))) } ?: o }
        g.onDropped = { from, to -> if (placing(from)) place.host.held = to else { if (!isLoose(from)) finishLoose(); place.host.selected = null; dropClip(place, from, to) } }
    }

    /** Hooks a notebook's clipping gestures, taps and pen hints. */
    private fun wireNotebookClips(n: app.gumpaper.app.notebook.NotebookMode) {
        wireClips(notebookPlace(n))
        n.input.onTap = { _, _ -> clipMenu?.dismiss(); n.view.selected = null }
        n.input.onPenLands = ::penLands; n.input.onTapElsewhere = { finishLoose() }
        n.onClipsChanged = { clipMenu?.dismiss(); refreshUndo() }
    }

    // ---- Unfinished clippings (CLIP-14, PASTE-03) ----

    private fun isLoose(c: app.gumpaper.core.model.Placed) = c is app.gumpaper.core.model.ScriptureClip && c.unfinished

    /** Where the unfinished clipping on the paper in view lies, or null when there is none. */
    private fun loosePlace(): ClipPlace? {
        val n = notebook
        return if (n != null) { if (n.view.layer.loose.isEmpty()) null else notebookPlace(n) }
            else if (page.layer.loose.isNotEmpty()) pagePlace() else if (margin.layer.loose.isNotEmpty()) marginPlace() else null
    }

    /** The unfinished clipping on the paper in view, or null. */
    internal val looseClip: app.gumpaper.core.model.ScriptureClip? get() = loosePlace()?.layer?.loose?.firstOrNull()

    /**
     * Finishes the unfinished clipping: from now on its words never change and it takes ink. One
     * undo step, so Undo makes it loose again. False when there is none.
     */
    internal fun finishLoose(): Boolean {
        val place = loosePlace() ?: return false
        if (place.gestures.carrying) return false
        commitAll(place, place.layer.loose.map { it to it.copy(unfinished = false) })
        return true
    }

    /** The pen touches study paper: on an unfinished clipping Done shows itself; anywhere else finishes it, before the stroke begins. */
    private fun penLands(onLoose: Boolean) { if (onLoose) looseBar.nudge() else finishLoose() }

    /** Done and what changes its words, beside the unfinished clipping (test hook). */
    internal val looseBar = LooseBar(context, onDone = { clipMenu?.dismiss(); finishLoose() }, onWords = { loosePlace()?.let { p -> changeWords(p, p.layer.loose.first()) } })
        .also { it.elevation = Ui.dp(context, 10f); addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }
    /** The unfinished clipping that has been on screen: once it is scrolled quite away, it is finished. */
    private var looseSeen: Id? = null
    private val beforeDraw = android.view.ViewTreeObserver.OnPreDrawListener { placeLooseBar(); true }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(beforeDraw) }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnPreDrawListener(beforeDraw); super.onDetachedFromWindow() }

    /** Keeps the bar beside its clipping as the page scrolls and zooms; away while a finger carries it. */
    private fun placeLooseBar() {
        val place = loosePlace()
        val c = place?.layer?.loose?.firstOrNull()
        if (c == null) { looseSeen = null; looseBar.visibility = INVISIBLE; return }
        if (place.layer.held != null) { looseBar.visibility = INVISIBLE; return }
        if (!inSight(place, c)) {
            looseBar.visibility = INVISIBLE
            if (looseSeen == c.id) { looseSeen = null; post { finishLoose() } }
            return
        }
        looseSeen = c.id
        looseBar.offer(if (c.pasted != null) "Edit words" else if (canChangeVerses(c)) "Change verses" else null)
        @Suppress("DEPRECATION") val foot = rootWindowInsets?.systemWindowInsetBottom ?: 0
        looseBar.beside(onScreen(place, c), android.graphics.RectF(0f, place.chromeTop(), width.toFloat(), (height - foot).toFloat()))
        looseBar.visibility = VISIBLE
    }

    private fun inSight(place: ClipPlace, c: app.gumpaper.core.model.Placed): Boolean {
        val v = place.host.view
        return v.visibility == VISIBLE && android.graphics.RectF.intersects(onScreen(place, c), android.graphics.RectF(v.left.toFloat(), v.top + place.chromeTop(), v.right.toFloat(), v.bottom.toFloat()))
    }

    /** SAFE-07: a clipping that Undo made loose again comes into view, so its Done button does too. */
    private fun revealLoose(edit: app.gumpaper.core.edit.Edit?) {
        val id = edit?.ops?.firstNotNullOfOrNull { (it as? app.gumpaper.core.edit.Op.SetClipping)?.to?.takeIf { c -> c.unfinished }?.id } ?: return
        val n = notebook
        val c = (n?.doc ?: doc).clip(id)?.takeIf { it.unfinished && it.trashedAt == null } ?: return
        if (n != null) { if (!inSight(notebookPlace(n), c)) n.view.showArea(n.view.indexOf(c.parent), c.area()); return }
        val note = graph.reader.annotationOf(c.parent)
        val at = scrolls.indexOfFirst { it.surface.id == (note?.scroll ?: c.parent) }
        if (at < 0) return
        val top = (if (note != null) graph.reader.noteTop(note.id, note.scroll) ?: 0.0 else c.yMm) - page.height / page.pxPerMm * 0.3
        if (at != index) openBook(at, top) else if (note == null && !inSight(pagePlace(), c)) page.jumpTo(top)
        if (note != null) { openMargin(); showInMargin(note.id, c.yMm) }
    }

    private fun canChangeVerses(c: app.gumpaper.core.model.ScriptureClip) = c.pasted == null && clipBibles().any { it.id == c.sourceBook && it.trashedAt == null }

    /** Changes what an unfinished clipping says: its words in the paste box, or its verses in the picker. */
    private fun changeWords(place: ClipPlace, c: app.gumpaper.core.model.ScriptureClip) {
        clipMenu?.dismiss()
        if (c.pasted == null) changeClipVerses(place, c)
        else clipArt.words(c)?.let { (text, style) -> openPastePreview(text, style, c.look.takeIf { it != it.onPaper(app.gumpaper.core.model.ObjectLook()) }, c) }
    }

    /** Stores words for a pasted clipping, before the edit that shows them (PASTE-05, ENG-16). */
    private fun storeWords(book: Id, text: app.gumpaper.text.paste.TypedText, layout: FrozenLayout, style: app.gumpaper.text.paste.PasteStyle): Id {
        val row = app.gumpaper.core.model.PastedText(Id.new(), book, text.encode(), layout.encode(), style.encode())
        clipArt.keep(row.id, text, layout, style)
        graph.saves.submit(app.gumpaper.store.PendingWrite("pasted text") { it.insertPastedText(row) })
        return row.id
    }

    /** The next paste starts from the same look and width, without this one's source. */
    private fun rememberPaste(style: app.gumpaper.text.paste.PasteStyle) = graph.saveMeta(pasteStyleKey, style.copy(source = "").encode())

    /** [c] rewrapped to its new width (CLIP-04, PASTE-02), its text typeset as [l]. */
    private fun rewrapped(place: ClipPlace, c: app.gumpaper.core.model.ScriptureClip, l: FrozenLayout): app.gumpaper.core.model.ScriptureClip {
        val (text, style) = clipArt.words(c) ?: return c.sized(app.gumpaper.core.MmSize(c.widthMm, l.heightMm))
        val now = style.copy(widthMm = c.widthMm)
        rememberPaste(now)
        return c.copy(pasted = storeWords(place.workspace, text, l, now)).sized(app.gumpaper.core.MmSize(c.widthMm, l.heightMm))
    }

    /** Lays the held passage on the notebook page under ([x], [y]) (CLIP-01): one undo step, loose until it is finished. */
    private fun placeInNotebook(n: app.gumpaper.app.notebook.NotebookMode, x: Float, y: Float): Boolean {
        val p = pending ?: return false
        val (i, lx, ly) = n.view.pageAt(x, y) ?: return false
        val pageSurface = n.view.pages.getOrNull(i) ?: return false
        val pageW = n.binding.widthMm
        val w = notebookClipWidth(n)
        val layout = clipArt.typeset(p.book, p.code, p.fc, p.fv, p.tc, p.tv, w) ?: return false
        // The finger marks the clipping's top centre; it stays on the page.
        var px = lx - w / 2; var py = ly
        if (pageW != null) px = px.coerceIn(2.0, (pageW - w - 2.0).coerceAtLeast(2.0))
        n.binding.heightMm?.let { h -> if (n.binding.paged) py = py.coerceIn(2.0, (h - layout.heightMm - 2.0).coerceAtLeast(2.0)) }
        layInNotebook(n, pageSurface, layout, px, py, p.cut)
        return true
    }

    private fun words(id: Id, paper: app.gumpaper.core.model.ObjectLook?) = Cut(app.gumpaper.core.model.SurfaceKind.TEXT_CLIPPING, null) { s, x, y ->
        app.gumpaper.core.model.ScriptureClip.ofPasted(s, id, x, y).let { c -> paper?.let(c::looking) ?: c }
    }

    /** How wide a passage is laid in notebook [n]: the usual width, or what its page holds. */
    private fun notebookClipWidth(n: app.gumpaper.app.notebook.NotebookMode): Double =
        n.binding.widthMm?.let { minOf(NOTEBOOK_CLIP_WIDTH_MM, it - 8.0).coerceAtLeast(MIN_CLIP_WIDTH_MM) } ?: NOTEBOOK_CLIP_WIDTH_MM

    /** CLIP-12: a passage just picked lies down by itself ([land]). False when it must be laid by hand. */
    private fun landPassage(n: app.gumpaper.app.notebook.NotebookMode, book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int): Boolean =
        land(n, clipArt.typeset(book, code, fc, fv, tc, tv, notebookClipWidth(n)) ?: return false, passage(book, code, fc, fv, tc, tv))

    /**
     * Something picked or pasted lies down by itself under the lowest writing in view, or on the
     * next page when this one is full, with no tap to say where (CLIP-12, PASTE-06). It is loose,
     * so a finger moves it, and one Undo takes it back.
     */
    private fun land(n: app.gumpaper.app.notebook.NotebookMode, layout: FrozenLayout, cut: Cut): Boolean {
        val view = n.view
        val i = view.currentPage
        if (view.pages.getOrNull(i) == null || view.pxPerMm <= 0f) return false
        settleHeld()
        val w = layout.widthMm; val h = layout.heightMm
        val seen = view.seenOf(i)
        var at = i
        var spot = app.gumpaper.core.clip.ClipLanding.below(n.boxesOn(i, seen, h), seen, view.areaOf(i), w, h)
        if (spot == null && i + 1 in view.pages.indices) {
            val next = view.areaOf(i + 1)
            spot = app.gumpaper.core.clip.ClipLanding.below(n.boxesOn(i + 1, next, h), next, next, w, h)?.also { at = i + 1 }
        }
        val p = spot ?: app.gumpaper.core.clip.ClipLanding.atFoot(seen, view.areaOf(i), w, h)
        val id = layInNotebook(n, view.pages[at], layout, p.x, p.y, cut)
        view.glow(id)
        view.makeRoom(at, p.y, p.y + h)
        return true
    }

    /** Lays [cut] on [pageSurface] with its corner at ([px], [py]): one undo step, loose until it is finished (CLIP-14, PASTE-02). */
    private fun layInNotebook(n: app.gumpaper.app.notebook.NotebookMode, pageSurface: app.gumpaper.core.model.Surface, layout: FrozenLayout, px: Double, py: Double, cut: Cut): Id {
        val now = System.currentTimeMillis()
        val clip = cut.on(app.gumpaper.core.model.Surface(Id.new(now), n.book.id, cut.kind, parent = pageSurface.id,
            orderKey = "", size = app.gumpaper.core.MmSize(layout.widthMm, layout.heightMm), createdAt = now, modifiedAt = now, division = cut.division), px, py).copy(unfinished = true)
        n.view.clipPainter?.seed(clip, layout)
        cancelPending()
        // Laid on the waiting blank page, the page is kept in the same step (NOTE-05).
        n.doc.perform(app.gumpaper.core.edit.Edit(Id.new(now), n.book.id, n.input.materialize(pageSurface.id) + app.gumpaper.core.edit.Op.AddClipping(clip)))
        refreshUndo()
        return clip.id
    }

    // ---- Pasted text (PASTE-01 to PASTE-05) ----

    /** The open preview of pasted text, or null. */
    internal var pastePreview: PastePreview? = null
        private set
    private val pasteStyleKey get() = "paste.style.${bible.bag}"
    private fun say(message: String) = android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()

    /** Reads the clipboard, only ever when the Paste button is tapped, and opens the preview. */
    private fun pasteFromClipboard() {
        // IMPORT-01: a copied picture is held over the page to be placed; words open the preview.
        copiedPicture()?.let { takePicture(it); return }
        val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
        val items = (0 until (clip?.itemCount ?: 0)).map { clip!!.getItemAt(it) }
        val rich = items.firstNotNullOfOrNull { it.htmlText ?: (it.text as? android.text.Spanned)?.let { s -> android.text.Html.toHtml(s, android.text.Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE) } }
        pasteText(rich, items.mapNotNull { it.text?.toString() }.joinToString("\n\n"))
    }

    /**
     * Opens the preview on [html] or [plain] text over the open notebook page (PASTE-01, PASTE-04).
     * The page and the writing position stay as they are. [source] starts off the source line.
     */
    internal fun pasteText(html: String?, plain: String?, source: String = "") {
        PastePreview.worker.execute {
            val t = app.gumpaper.text.paste.PasteReader.read(html, plain)
            post {
                if (notebook == null || !isAttachedToWindow) return@post
                if (t.isEmpty) { say("There is no copied text to paste. Copy some words in another app first."); return@post }
                val last = graph.reader.meta(pasteStyleKey)?.let { runCatching { app.gumpaper.text.paste.PasteStyle.decode(it) }.getOrNull() } ?: app.gumpaper.text.paste.PasteStyle()
                openPastePreview(t, last.copy(source = source))
            }
        }
    }

    /** Opens the paste box on [text], or on the words of the unfinished clipping [editing]. */
    private fun openPastePreview(text: app.gumpaper.text.paste.TypedText, style: app.gumpaper.text.paste.PasteStyle, paper: app.gumpaper.core.model.ObjectLook? = null, editing: app.gumpaper.core.model.ScriptureClip? = null) {
        val n = notebook ?: return
        closePastePreview(); closePicker(); clipMenu?.dismiss(); closeBag()
        val v = PastePreview(context, graph.fonts, clipArt, text, style, n.binding, bagTools.contents.swatches, bagPapers(), paper, graph.objectArt, bible.bag, editing != null,
            onPlace = { t, s, l, p ->
                if (editing != null) reword(notebookPlace(n), editing.id, t, s, l, p)
                else if (!land(n, l, words(storeWords(n.book.id, t, l, s), p))) return@PastePreview
                rememberPaste(s)
                closePastePreview()
            }, onClose = { closePastePreview() })
        v.elevation = Ui.dp(context, 34f)
        pastePreview = v
        addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Clipping [id] says [t] instead, on [paper]: one undo step, or none when nothing changed. Its shape and frame stay. */
    private fun reword(place: ClipPlace, id: Id, t: app.gumpaper.text.paste.TypedText, s: app.gumpaper.text.paste.PasteStyle, l: FrozenLayout, paper: app.gumpaper.core.model.ObjectLook?) {
        val cur = place.host.clipById(id) as? app.gumpaper.core.model.ScriptureClip ?: return
        if (!cur.unfinished) return
        val plain = app.gumpaper.core.model.ObjectLook()
        // Paper with an edge of its own brings that along, unless this piece was given a shape already.
        val look = if (paper != null && cur.look.copy(paperArgb = plain.paperArgb) == plain) paper else cur.look.onPaper(paper ?: plain)
        if (clipArt.words(cur) == t to s && look == cur.look) return
        val next = cur.copy(pasted = storeWords(place.workspace, t, l, s)).looking(look).sized(app.gumpaper.core.MmSize(l.widthMm, l.heightMm))
        place.painters().forEach { it?.seed(next, l) }
        commitClip(place, cur, next)
    }

    /** The papers in the bag that words can be printed on (PASTE-01): not the see-through ones, nor those patterned with a picture. */
    private fun bagPapers(): List<app.gumpaper.core.model.Sheet> = bagTools.contents.items
        .filter { it.stationery.tool == ToolType.SCRAP && it.stationery.trashedAt == null }
        .mapNotNull { it.stationery.style?.let { s -> graph.reader.look(s) } as? app.gumpaper.core.model.Sheet }
        .filter { it.look.opaque && it.look.pattern != app.gumpaper.core.model.SheetPattern.PICTURE }

    private fun closePastePreview(): Boolean {
        val v = pastePreview ?: return false
        pastePreview = null
        v.hideKeyboard(); removeView(v)
        return true
    }

    /**
     * PASTE-01: text shared from another app goes into the open notebook, else the one last open
     * beside this Bible. With no notebook yet it waits for one to be made.
     */
    internal fun takeShared() {
        if (app.gumpaper.app.SharedText.waiting == null) return
        post {
            val t = app.gumpaper.app.SharedText.waiting ?: return@post
            if (notebook == null) {
                val book = lastNotebook() ?: app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull()
                if (book == null) {
                    if (!t.told) say("Pasted text goes in a notebook. Make one from your bag, and your shared text will be waiting there.")
                    t.told = true
                    return@post
                }
                openNotebook(book) // which asks again
                return@post
            }
            app.gumpaper.app.SharedText.waiting = null
            pasteText(t.html, t.plain, t.source)
        }
    }

    /**
     * A clipping let go after moving (OBJECT-09, CLIP-04, CLIP-10): it lies where [ClipPlace.settle]
     * says, rewrapped to a new width if its grip was pulled while unfinished, and the change is one undo step. A clipping
     * dropped where it cannot lie goes back where it was.
     */
    private fun dropClip(place: ClipPlace, from: app.gumpaper.core.model.Placed, to0: app.gumpaper.core.model.Placed) {
        var to = to0
        if (to is app.gumpaper.core.model.PlacedObject && to.letters != (from as? app.gumpaper.core.model.PlacedObject)?.letters) storeLetters(place, to)
        val clip = to as? app.gumpaper.core.model.ScriptureClip
        if (clip != null && clip.widthMm != from.widthMm) {
            var l = place.painters().firstNotNullOfOrNull { it?.ready(clip) }
            if (l == null && (clipArt.words(clip)?.first?.plain?.length ?: 0) > LONG_PASTE) {
                // Setting a very long paste again takes a moment: off the UI thread, then this once more.
                PastePreview.worker.execute {
                    val set = clipArt.layout(clip) ?: return@execute
                    post { if (place.host.clipById(from.id) == from) { place.painters().forEach { it?.seed(clip, set) }; dropClip(place, from, to0) } }
                }
                return
            }
            l = l ?: clipArt.layout(clip) ?: return
            to = rewrapped(place, clip, l).also { next -> place.painters().forEach { it?.seed(next, l) } }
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

    private fun commitClip(place: ClipPlace, from: app.gumpaper.core.model.Placed, to: app.gumpaper.core.model.Placed, before: List<app.gumpaper.core.edit.Op> = emptyList()) {
        commitAll(place, listOf(from to to), before)
    }

    /** Several things on one paper changed at once: one undo step. */
    private fun commitAll(place: ClipPlace, changes: List<Pair<app.gumpaper.core.model.Placed, app.gumpaper.core.model.Placed>>, before: List<app.gumpaper.core.edit.Op> = emptyList()) {
        val now = System.currentTimeMillis()
        val ops = changes.filter { (from, to) -> from != to }.mapNotNull { (from, to) ->
            val next = to.withSurface(to.surface.copy(modifiedAt = now))
            when {
                from is app.gumpaper.core.model.ScriptureClip && next is app.gumpaper.core.model.ScriptureClip -> app.gumpaper.core.edit.Op.SetClipping(from, next)
                from is app.gumpaper.core.model.PlacedObject && next is app.gumpaper.core.model.PlacedObject -> app.gumpaper.core.edit.Op.SetObject(from, next)
                else -> null
            }
        }
        if (ops.isEmpty()) return
        place.doc.perform(app.gumpaper.core.edit.Edit(Id.new(now), place.workspace, before + ops))
        refreshUndo()
    }

    private fun gone(p: app.gumpaper.core.model.Placed, at: Long): app.gumpaper.core.model.Placed = when (p) {
        is app.gumpaper.core.model.ScriptureClip -> p.copy(trashedAt = at)
        is app.gumpaper.core.model.PlacedObject -> p.copy(trashedAt = at)
        else -> p
    }

    /** Takes [p] off with everything that lies on it alone; tape that also holds something else stays. */
    private fun takeOff(place: ClipPlace, p: app.gumpaper.core.model.Placed) {
        val now = System.currentTimeMillis()
        commitAll(place, place.layer.fastening(p.parent).withRiders(p.id).ifEmpty { listOf(p) }.map { it to gone(it, now) })
    }

    /**
     * OBJECT-14: what frees [p] from the paper, or null when it is loose: the strips and stickers
     * lying across it and something else come off, and what it was pinned with by its own menu.
     */
    private fun peelOff(place: ClipPlace, p: app.gumpaper.core.model.Placed): app.gumpaper.app.surface.HoldMenu.Item? {
        val f = place.layer.fastening(p.parent)
        if (!f.grip(p.id).fixed || Fastening.peels(p) && f.holding(p.id).isEmpty() && !p.taped) return null
        val off = f.holding(p.id).filter { f.stuckTo(it.id).size > 1 }
        // Something further along may be what is fastened: then nothing on this one frees it.
        val label = if (off.any { it.surface.kind != app.gumpaper.core.model.SurfaceKind.TAPE }) "Peel it free" else "Peel the tape off"
        if (off.isEmpty() && !p.taped) return null
        return app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.UNTAPE, label) {
            val now = System.currentTimeMillis()
            val loose = when (p) { is app.gumpaper.core.model.ScriptureClip -> p.copy(taped = false); is app.gumpaper.core.model.PlacedObject -> p.copy(taped = false); else -> p }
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
    private fun showClipMenu(place: ClipPlace, c: app.gumpaper.core.model.ScriptureClip, vx: Float, vy: Float) {
        clipMenu?.dismiss()
        val (ox, oy) = place.origin()
        val sx = vx + ox; val sy = vy + oy
        val items = ArrayList<app.gumpaper.app.surface.HoldMenu.Item>()
        fun add(icon: app.gumpaper.app.IconDrawable.Icon, label: String, danger: Boolean = false, act: () -> Unit) { items += app.gumpaper.app.surface.HoldMenu.Item(icon, label, danger, act = act) }
        // Tape pins it in place, once it is finished (CLIP-05, CLIP-14).
        val fixed = place.layer.fixed(c)
        val peel = peelOff(place, c)
        if (peel != null) items += peel
        else if (!fixed && !c.unfinished) add(app.gumpaper.app.IconDrawable.Icon.TAPE, "Tape it down") { commitClip(place, c, c.copy(taped = true)) }
        if (c.unfinished && c.pasted != null) add(app.gumpaper.app.IconDrawable.Icon.EDIT, "Edit words") { changeWords(place, c) }
        else if (c.unfinished && canChangeVerses(c)) add(app.gumpaper.app.IconDrawable.Icon.CLIP, "Change verses") { changeWords(place, c) }
        // The verse under the finger, in the clipping's own millimetres (pasted text is not scripture, PASTE-05).
        val (px, py) = place.host.toParent(c, vx, vy)
        val local = c.placement.toLocal(px, py)
        val verse = clipArt.layout(c)?.takeIf { c.pasted == null }?.let { l -> app.gumpaper.text.layout.VerseHit.at(l, local.x, local.y, 2.5) }
        if (verse != null) add(app.gumpaper.app.IconDrawable.Icon.XREF, "Cross references") {
            val d = Ui.dp(context, 14f)
            val (from, notice) = xrefBible(c)
            openXref(from, c.bookCode, verse.first, verse.second, android.graphics.RectF(sx - d, sy - d, sx + d, sy + d), sx, lightsPage = false, notice = notice)
        }
        if (c.pasted == null) add(app.gumpaper.app.IconDrawable.Icon.SOURCE, "Read it in its Bible") { showPassage(c) }
        items += shapeAndFrame(place, c)
        sendToBack(place, c)?.let { items += it }
        add(app.gumpaper.app.IconDrawable.Icon.REMOVE, "Take it off", danger = true) { takeOff(place, c) }
        if (!fixed) place.host.selected = c.id
        val at = onScreen(place, c)
        val name = scrolls.firstOrNull { it.bookId == c.bookCode }?.name ?: c.bookCode
        val ref = if (c.pasted != null) clipArt.sourceLine(c).let { if (it.isEmpty()) "Pasted text" else if (it.length > 40) it.take(39).trimEnd() + "\u2026" else it }
            else c.reference(name)
        // The selection (and its width grip) stays when the menu goes: a tap on the page clears it.
        clipMenu = app.gumpaper.app.surface.HoldMenu.show(this, at, ref, items, passThrough = true, top = place.chromeTop(),
            sides = listOf(app.gumpaper.app.surface.HoldMenu.Side.LEFT, app.gumpaper.app.surface.HoldMenu.Side.ABOVE, app.gumpaper.app.surface.HoldMenu.Side.BELOW, app.gumpaper.app.surface.HoldMenu.Side.RIGHT))
    }

    /** [p] as it lies, in this screen's pixels: a menu sits beside it, never over it. */
    private fun onScreen(place: ClipPlace, p: app.gumpaper.core.model.Placed): android.graphics.RectF {
        val (ox, oy) = place.origin()
        val corners = p.corners.map { c -> place.host.toView(p, c.x, c.y).let { (a, b) -> a + ox to b + oy } }
        return android.graphics.RectF(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
    }

    /** OBJECT-09: puts [p] beneath everything else on its paper; null when it already lies there or alone. */
    private fun sendToBack(place: ClipPlace, p: app.gumpaper.core.model.Placed): app.gumpaper.app.surface.HoldMenu.Item? {
        val others = (place.doc.clipsOn(p.parent) + place.doc.objectsOn(p.parent)).filter { it.id != p.id }
        if (others.none { it.stackKey < p.stackKey }) return null
        return app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.TO_BACK, "Send to back") {
            val low = others.minOf { app.gumpaper.core.model.Placed.stackValue(it.stackKey) }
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
    private fun showObjectMenu(place: ClipPlace, p: app.gumpaper.core.model.Placed, vx: Float, vy: Float) {
        clipMenu?.dismiss()
        val o = p as? app.gumpaper.core.model.PlacedObject ?: return
        val items = ArrayList<app.gumpaper.app.surface.HoldMenu.Item>()
        if (o.letters != null) items += app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.EDIT, "Edit the words") { typeIn(place, o) }
        if (o.surface.kind == app.gumpaper.core.model.SurfaceKind.PHOTO || o.surface.kind == app.gumpaper.core.model.SurfaceKind.SCRAP) items += shapeAndFrame(place, o)
        if (o.surface.kind == app.gumpaper.core.model.SurfaceKind.PHOTO) items += app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.STICKER, "Make a sticker of it") { stickerOf(o) }
        peelOff(place, o)?.let { items.add(if (o.letters != null) 1 else 0, it) }
        sendToBack(place, o)?.let { items += it }
        val tape = o.surface.kind == app.gumpaper.core.model.SurfaceKind.TAPE
        items += app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.REMOVE, if (tape) "Peel it off" else "Take it off", danger = true) { takeOff(place, o) }
        val fixed = place.layer.fixed(o)
        if (!fixed) place.host.selected = o.id
        val name = when (o.surface.kind) {
            app.gumpaper.core.model.SurfaceKind.PHOTO -> "Photo"
            app.gumpaper.core.model.SurfaceKind.STICKER -> "Sticker"
            app.gumpaper.core.model.SurfaceKind.STICKY_NOTE -> "Sticky note"
            app.gumpaper.core.model.SurfaceKind.TAPE -> "Tape"
            app.gumpaper.core.model.SurfaceKind.LETTERING -> "Lettering"
            else -> "Paper scrap"
        } + if (fixed) ", held down" else ""
        clipMenu = app.gumpaper.app.surface.HoldMenu.show(this, onScreen(place, o), name, items, passThrough = true, top = place.chromeTop(),
            sides = listOf(app.gumpaper.app.surface.HoldMenu.Side.LEFT, app.gumpaper.app.surface.HoldMenu.Side.BELOW, app.gumpaper.app.surface.HoldMenu.Side.ABOVE, app.gumpaper.app.surface.HoldMenu.Side.RIGHT))
    }

    // ---- Lettering (Section 9.4) ----

    /** The lettering being typed, or null. */
    internal var letterEditor: app.gumpaper.app.letters.LetterEditor? = null
        private set

    /** A finger tapped the paper with a lettering style in hand. False when it only lets go of what was selected. */
    private fun fingerLetters(x: Float, y: Float, inMargin: Boolean): Boolean {
        val st = letterStyle?.let(::letterStyleOf) ?: return false
        if (clipMenu?.isShowing == true || listOfNotNull(notebook?.view?.layer, page.layer, margin.layer).any { it.selected != null }) return false
        fun begin(layer: app.gumpaper.app.surface.LyingLayer, paper: Id, area: app.gumpaper.core.MmRect, px: Double, py: Double, before: List<app.gumpaper.core.edit.Op>): Boolean {
            if (px < area.minX || px > area.maxX || py < area.minY || py > area.maxY) return false
            beginLetters(app.gumpaper.app.surface.LetterPen.Begin(layer, paper, area, px, py, null, before, app.gumpaper.app.surface.LetterPen.lettering(layer, paper, px, py)), st)
            return true
        }
        val n = notebook
        if (n != null) {
            val (i, px, py) = n.view.pageAt(x, y) ?: return false
            val id = n.view.pages.getOrNull(i)?.id ?: return false
            return begin(n.view.layer, id, app.gumpaper.core.MmRect(if (n.binding.widthMm == null) -1e9 else 0.0, if (n.binding.heightMm == null) -1e9 else 0.0, n.binding.widthMm ?: 1e9, n.binding.heightMm ?: 1e9), px, py, n.input.materialize(id))
        }
        if (inMargin) {
            val s = margin.writableAt(x, y) ?: return false; val (px, py) = margin.toSection(s, x, y)
            return begin(margin.layer, s.note.section, app.gumpaper.core.MmRect(0.0, 0.0, margin.widthFrom(s, 0.0), 1e9), px, py, emptyList())
        }
        val l = page.layout ?: return false; val (px, py) = page.toSurface(x, y)
        return begin(page.layer, page.surface ?: return false, app.gumpaper.core.MmRect(0.0, 0.0, l.widthMm, l.heightMm), px, py, emptyList())
    }

    private fun placeOf(layer: app.gumpaper.app.surface.LyingLayer): ClipPlace = when {
        layer === page.layer -> pagePlace(); layer === margin.layer -> marginPlace(); else -> notebookPlace(notebook!!)
    }

    private fun beginLetters(b: app.gumpaper.app.surface.LetterPen.Begin) { letterStyle?.let(::letterStyleOf)?.let { beginLetters(b, it) } }

    /** Opens the typing box where the pen or finger began (LETTER-01), or in the lettering it tapped. */
    private fun beginLetters(b: app.gumpaper.app.surface.LetterPen.Begin, style: app.gumpaper.core.model.LetterStyle) {
        val place = placeOf(b.layer)
        if (b.on != null) { typeIn(place, b.on); return }
        // The words run to the edge of their paper before they wrap; on endless paper, to the edge of the screen.
        val seen = place.host.view.width / place.host.pxPerMm.toDouble()
        val left = b.xMm - b.area.minX - EDGE_MM; val right = b.area.maxX - b.xMm - EDGE_MM
        val room = when (style.align) {
            app.gumpaper.core.model.LetterAlign.LEFT -> right; app.gumpaper.core.model.LetterAlign.CENTRE -> 2 * minOf(left, right); app.gumpaper.core.model.LetterAlign.RIGHT -> left
        }.coerceIn(MIN_LETTER_ROOM_MM, maxOf(MIN_LETTER_ROOM_MM, minOf(seen * 0.8, app.gumpaper.text.letter.LetterSetting.MAX_WRAP_MM)))
        // The line stands with the pen's point half way up its letters.
        val y = maxOf(b.yMm - app.gumpaper.text.letter.LetterTypesetter.baselineOf(style.sizeMm) + style.sizeMm * 0.33, b.area.minY)
        val setting = app.gumpaper.text.letter.LetterSetting(style, b.wrapMm)
        // A box pulled out keeps its place; words begun with a tap grow from where they line up.
        val spot = app.gumpaper.app.letters.LetterEditor.Spot(b.xMm, y, roomMm = room, fresh = b.wrapMm == null)
        openLetters(place, b.paper, app.gumpaper.text.paste.TypedText.EMPTY, setting, spot) { typed ->
            if (typed == null) return@openLetters
            val now = System.currentTimeMillis()
            val surface = app.gumpaper.core.model.Surface(Id.new(now), place.workspace, app.gumpaper.core.model.SurfaceKind.LETTERING, parent = b.paper,
                orderKey = app.gumpaper.core.model.Placed.stackKeyOf(now), size = app.gumpaper.core.MmSize(typed.lettering.widthMm, typed.lettering.heightMm), createdAt = now, modifiedAt = now)
            val o = lettered(app.gumpaper.core.model.PlacedObject(surface, app.gumpaper.core.model.ObjectLook(), typed.xMm, typed.yMm), typed.lettering)
            storeLetters(place, o)
            place.doc.perform(app.gumpaper.core.edit.Edit(Id.new(now), place.workspace, b.before + app.gumpaper.core.edit.Op.AddObject(o)))
            b.layer.land(o)
            refreshUndo()
        }
    }

    /** Types in lettering that already lies there (LETTER-03): one undo step, or none when nothing changed. */
    private fun typeIn(place: ClipPlace, o: app.gumpaper.core.model.PlacedObject): Boolean {
        val was = o.letters?.let(graph.letters::of)?.lettering ?: return false
        clipMenu?.dismiss(); place.host.selected = null
        val seen = place.host.view.width / place.host.pxPerMm.toDouble()
        val spot = app.gumpaper.app.letters.LetterEditor.Spot(o.xMm, o.yMm, o.rotDeg, o.scale, roomMm = maxOf(seen * 0.8 / o.scale, was.widthMm))
        openLetters(place, o.parent, was.text, was.setting, spot) { typed ->
            val cur = place.host.clipById(o.id) as? app.gumpaper.core.model.PlacedObject ?: return@openLetters
            if (typed == null) takeOff(place, cur)
            else if (typed.lettering.text != was.text || typed.lettering.setting != was.setting) {
                val next = lettered(cur, typed.lettering).placedAt(xMm = typed.xMm, yMm = typed.yMm)
                storeLetters(place, next)
                commitClip(place, cur, next)
                place.layer.item(o.id)?.let(place.layer::land)
            } else place.layer.land(cur)
        }
        place.layer.typing = o.id
        return true
    }

    /** [o] showing [l] instead: its words under a new id, since what is stored never changes (ENG-16). */
    private fun lettered(o: app.gumpaper.core.model.PlacedObject, l: app.gumpaper.text.letter.Lettering): app.gumpaper.core.model.PlacedObject {
        val id = Id.new(); graph.letters.keep(id, l)
        return o.copy(surface = o.surface.copy(size = app.gumpaper.core.MmSize(l.widthMm, l.heightMm), outline = null), look = o.look.copy(letters = id))
    }

    /** Saves the words of [o], before the edit that shows them (ENG-16, LETTER-07). */
    private fun storeLetters(place: ClipPlace, o: app.gumpaper.core.model.PlacedObject) {
        val id = o.letters ?: return; val l = graph.letters.of(id)?.lettering ?: return
        val row = app.gumpaper.core.model.PastedText(id, place.workspace, l.text.encode(), l.layout.encode(), l.setting.encode())
        graph.saves.submit(app.gumpaper.store.PendingWrite("lettering") { it.insertPastedText(row) })
    }

    /** The typing box over [paper]; [done] gets what was typed, or null when no words are left. */
    private fun openLetters(place: ClipPlace, paper: Id, text: app.gumpaper.text.paste.TypedText, setting: app.gumpaper.text.letter.LetterSetting, spot: app.gumpaper.app.letters.LetterEditor.Spot, done: (app.gumpaper.app.letters.LetterEditor.Typed?) -> Unit) {
        finishLetters(); clipMenu?.dismiss(); eraserPopup?.dismiss()
        val view = place.host.view; val layer = place.layer
        val lies = object : app.gumpaper.app.letters.LetterEditor.Paper {
            private var last = 0f to 0f
            override fun at(xMm: Double, yMm: Double): Pair<Float, Float> { layer.toView(paper, xMm, yMm)?.let { (x, y) -> last = x + view.left to y + view.top }; return last }
            override val pxPerMm get() = place.host.pxPerMm
            override val argb get() = layer.paperArgb
            override fun slide(dyPx: Float) { when { view === margin -> margin.panBy(0f, dyPx); view === page -> page.panBy(0f, dyPx); else -> notebook?.view?.panBy(0f, dyPx) } }
        }
        val insets = rootWindowInsets
        @Suppress("DEPRECATION") val top = insets?.systemWindowInsetTop ?: 0
        val styles = bagTools.contents.lettering().mapNotNull { it.stationery.style?.let(graph.reader::look) as? app.gumpaper.core.model.LetterStyle }
        val v = app.gumpaper.app.letters.LetterEditor(context, graph.letters, lies, text, setting, spot, styles, bagTools.contents.swatches, top) { typed ->
            letterEditor?.let(::removeView); letterEditor = null
            done(typed)
            layer.typing = null
        }
        v.elevation = Ui.dp(context, 40f)
        letterEditor = v
        addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Keeps what is being typed and closes the typing box (Back, or going elsewhere). */
    internal fun finishLetters(): Boolean { (letterEditor ?: return false).finish(); return true }

    private fun shapeAndFrame(place: ClipPlace, p: app.gumpaper.core.model.Placed) =
        app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.FRAME, "Shape and frame") { openLookCard(place, p) }

    /** A sticker cut and framed like photo [o], kept in the bag's sticker book (Section 9.2). */
    private fun stickerOf(o: app.gumpaper.core.model.PlacedObject) {
        val size = o.surface.size!!
        val k = (o.scale.toDouble()).coerceIn(app.gumpaper.core.model.Sheet.MIN_MM / minOf(size.width, size.height), app.gumpaper.core.model.Sheet.MAX_MM / maxOf(size.width, size.height))
        val d = bagTools.contents.liveDividers.firstOrNull() ?: return
        bagTools.keepSticker(app.gumpaper.core.model.Sheet(o.look.copy(cornerMm = o.look.cornerMm * k, frameMm = o.look.frameMm * k, borderMm = o.look.borderMm * k), size).times(k), app.gumpaper.core.model.Place(d.id, 40.0, 40.0))
        android.widget.Toast.makeText(context, "The sticker is in your sticker book, in the bag.", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** The open shape and frame card (test hook), or null. */
    internal var lookCard: app.gumpaper.app.pictures.LookCard? = null
        private set

    /** OBJECT-17 to OBJECT-20: changes [p]'s shape, edge, frame or crop with a live preview, as one undo step. */
    private fun openLookCard(place: ClipPlace, p: app.gumpaper.core.model.Placed) {
        closeLookCard(); clipMenu?.dismiss(); place.host.selected = null
        val everywhere = app.gumpaper.core.MmRect(-1e6, -1e6, 1e6, 1e6)
        val ink = place.doc.inkIn(p.id, everywhere).mapNotNull { i -> graph.reader.style(i.style)?.let { i.portion to it } }
        val renderer = app.gumpaper.ink.TileRenderer(graph.meshes)
        val swatches = bagTools.contents.swatches
        val shapes = app.gumpaper.core.model.CutShape.entries
        val v = when (p) {
            is app.gumpaper.core.model.ScriptureClip -> {
                val l = clipArt.layout(p) ?: return
                val size = app.gumpaper.core.MmSize(l.widthMm, l.heightMm)
                app.gumpaper.app.pictures.LookCard(context, "Shape and frame", size, p.look, p.scale, shapes.take(2), canCrop = false, swatches, draw = { c, look, k, _ ->
                    // Clippings draw in pixels from their padded corner.
                    val pad = clipArt.padOf(look).toFloat()
                    c.save(); c.translate(-pad, -pad); c.scale((1 / k).toFloat(), (1 / k).toFloat())
                    clipArt.drawScrap(c, l, clipArt.binding(p), k.toFloat(), Ui.palette.desk, ink, renderer, look, reference = clipArt.referenceLine(p))
                    c.restore()
                }, onDone = { look -> commitLook(place, p, look) }, onClose = { closeLookCard() })
            }
            is app.gumpaper.core.model.PlacedObject -> {
                val bag = notebook?.book?.bag ?: bible.bag
                app.gumpaper.app.pictures.LookCard(context, "Shape and frame", p.surface.size!!, p.look, p.scale, shapes, canCrop = true, swatches, draw = { c, look, k, region ->
                    graph.objectArt.draw(c, p.looking(look).copy(rotDeg = 0f), bag, k, region, ink, renderer, Ui.palette.dark)
                }, onDone = { look -> commitLook(place, p, look) }, onClose = { closeLookCard() })
            }
            else -> return
        }
        lookCard = v
        v.elevation = Ui.dp(context, 40f)
        addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun commitLook(place: ClipPlace, p: app.gumpaper.core.model.Placed, look: app.gumpaper.core.model.ObjectLook) {
        closeLookCard()
        // As it lies now: it may have been undone or moved meanwhile.
        when (val cur = place.host.clipById(p.id)) {
            is app.gumpaper.core.model.ScriptureClip -> if (cur.look != look) commitClip(place, cur, cur.looking(look))
            is app.gumpaper.core.model.PlacedObject -> if (cur.look != look) commitClip(place, cur, cur.looking(look))
            else -> Unit
        }
    }

    private fun closeLookCard(): Boolean { val v = lookCard ?: return false; lookCard = null; removeView(v); return true }

    // ---- Bringing in pictures (IMPORT-01, WU-26) ----

    /** Asks Android's file picker for a picture; it comes back through [takePicture]. Set by the activity. */
    var onPickPicture: (() -> Unit)? = null

    /** The picture on the clipboard, or null when what was copied is not one. */
    private fun copiedPicture(): android.net.Uri? {
        val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val uri = clip.getItemAt(0).uri ?: return null
        val types = (0 until clip.description.mimeTypeCount).map { clip.description.getMimeType(it) } + listOfNotNull(runCatching { context.contentResolver.getType(uri) }.getOrNull())
        return uri.takeIf { types.any { it.startsWith("image/") } }
    }

    /** The picture button: straight to the tablet's files. A copied picture comes in with Paste. */
    private fun addPicture() {
        fun pick() { pictureWanted = null; onPickPicture?.invoke() }
        // The Bible has no Paste button (words go in notebooks), so a copied picture is offered here.
        val copied = if (notebook == null) copiedPicture() else null
        if (copied == null) { pick(); return }
        val bar = clusterView ?: return pick()
        val x = bar.left + bar.translationX; val y = bar.top + bar.translationY
        val r = android.graphics.RectF(x + pictureButton.left, y + pictureButton.top, x + pictureButton.right, y + pictureButton.bottom)
        app.gumpaper.app.surface.HoldMenu.show(this, r, "Add a picture", listOf(
            app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.PASTE, "Paste the copied one") { takePicture(copied) },
            app.gumpaper.app.surface.HoldMenu.Item(app.gumpaper.app.IconDrawable.Icon.PICTURE, "Choose from the tablet") { pick() },
        ), sides = listOf(app.gumpaper.app.surface.HoldMenu.Side.BELOW, app.gumpaper.app.surface.HoldMenu.Side.LEFT))
    }

    /** Who asked for the picture being picked; null means it goes on the page. */
    private var pictureWanted: ((app.gumpaper.core.model.Picture) -> Unit)? = null

    /** Makes a stored picture off the UI thread and lists it in the bag. */
    private fun bringPicture(make: () -> app.gumpaper.core.model.Picture, got: (app.gumpaper.core.model.Picture) -> Unit) {
        fun say(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
        if (graph.saves.refuseImports) { say("Storage is full, so no pictures can be added until space is freed."); return }
        importer.execute {
            val made = runCatching(make)
            post {
                made.onSuccess { p -> graph.saves.submit(app.gumpaper.store.PendingWrite("picture") { it.insertPicture(p) }); got(p) }
                    .onFailure { e -> android.util.Log.w("GumPaper", "picture not imported", e); say("That file could not be read as a picture.") }
            }
        }
    }

    /** What this bag takes on the tablet, and freeing pictures nothing uses (IMPORT-04, IMPORT-05). */
    private val bagStorage by lazy {
        app.gumpaper.app.pictures.BagStorage(graph, bible.bag) {
            // Still in the hand: not on a page yet, so nothing in the store says it is used.
            listOfNotNull(page.layer, margin.layer, notebook?.view?.layer).mapNotNullTo(HashSet()) { it.pending?.look?.picture }
        }
    }

    /** Pictures for the workshop: patterns and stickers made from them (Section 9.2). */
    internal val pictureDesk = object : app.gumpaper.app.bag.PictureDesk {
        override val bag: Id get() = bible.bag
        override val art get() = graph.objectArt
        override fun pick(got: (app.gumpaper.core.model.Picture) -> Unit) { pictureWanted = got; onPickPicture?.invoke() }
        override fun copied(): (((app.gumpaper.core.model.Picture) -> Unit) -> Unit)? = copiedPicture()?.let { uri -> { got -> bringPicture({ graph.pictures.import(bag, uri, System.currentTimeMillis()) }, got) } }
        override fun keep(drawn: android.graphics.Bitmap, got: (app.gumpaper.core.model.Picture) -> Unit) = bringPicture({ graph.pictures.keepBitmap(bag, drawn, System.currentTimeMillis()) }, got)
        override val storage get() = bagStorage
        override fun outline(picture: app.gumpaper.core.model.Picture, got: (List<DoubleArray>) -> Unit) {
            importer.execute { val rings = runCatching { graph.pictures.outline(bag, picture.hash) }.getOrDefault(emptyList()); post { got(rings) } }
        }
    }

    private val importer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-import").apply { isDaemon = true } }
    /** The import running now; a newer one, or cancelling, makes it lay nothing down. */
    private var importing = 0
    private var placeBar: app.gumpaper.app.pictures.PlaceBar? = null

    /** Reads the picture at [uri] into the bag off the UI thread, then holds it over the page to be placed. */
    fun takePicture(uri: android.net.Uri) {
        pictureWanted?.let { got -> pictureWanted = null; bringPicture({ graph.pictures.import(bible.bag, uri, System.currentTimeMillis()) }, got); return }
        val n = notebook
        settleHeld()
        // SAVE-06: while storage is full, new imports are refused first.
        if (graph.saves.refuseImports) { showBar().fail("Storage is full, so no pictures can be added until space is freed."); return }
        val job = ++importing
        showBar().wait("Getting the picture ready…")
        val bag = n?.book?.bag ?: bible.bag
        importer.execute {
            val got = runCatching { graph.pictures.import(bag, uri, System.currentTimeMillis()) }
            // Read its display copy now, so it shows the moment it is held.
            got.getOrNull()?.let { p -> graph.pictures.copy(bag, p.hash, app.gumpaper.core.model.PictureSizes.halving(p.widthPx, 900.0)) }
            post {
                got.getOrNull()?.let { p -> graph.saves.submit(app.gumpaper.store.PendingWrite("picture") { it.insertPicture(p) }) }
                if (job != importing || notebook !== n) return@post
                got.onSuccess { p -> holdNew(app.gumpaper.core.model.SurfaceKind.PHOTO, app.gumpaper.core.model.ObjectLook(picture = p.hash), photoSize(p.widthPx, p.heightPx)) }
                    .onFailure { e -> android.util.Log.w("GumPaper", "picture not imported", e); showBar().fail("That file could not be read as a picture.") }
            }
        }
    }

    /** A photo starts a comfortable size for its page: up to about a postcard, never wider than most of the page. */
    private fun photoSize(w: Int, h: Int): app.gumpaper.core.MmSize {
        val n = notebook
        val room = if (n == null) bibleRoom() else minOf(n.binding.widthMm?.let { it * 0.62 } ?: 110.0, 110.0)
        val k = room / maxOf(w, h)
        return app.gumpaper.core.MmSize(w * k, h * k)
    }

    /** The longest side of something new held over the Bible: small enough to leave its text in sight while it finds its place. */
    private fun bibleRoom(): Double = minOf((page.layout?.widthMm ?: 110.0) * 0.4, page.width / page.pxPerMm.toDouble() * 0.6, 60.0).coerceAtLeast(20.0)

    /**
     * Holds something new over the middle of the screen, ready to be dragged, pinched and twisted
     * (OBJECT-09). It is laid down by "Place it", a tap beside it, or the pen landing; Back or the
     * cross puts it away with nothing created (NAV-11).
     */
    internal fun holdNew(kind: app.gumpaper.core.model.SurfaceKind, look: app.gumpaper.core.model.ObjectLook, size: app.gumpaper.core.MmSize, keepsake: Id? = null) {
        val n = notebook
        val now = System.currentTimeMillis()
        val layer: app.gumpaper.app.surface.LyingLayer; val parent: Id; val x: Double; val y: Double
        if (n != null) {
            val v = n.view; val i = v.currentPage
            parent = v.pages.getOrNull(i)?.id ?: return
            val m = v.screenToPage(i); val at = floatArrayOf(v.width / 2f, v.chromeTopPx + (v.height - v.chromeTopPx) / 2f); m.mapPoints(at)
            layer = v.layer; x = at[0].toDouble(); y = at[1].toDouble()
        } else {
            parent = page.surface ?: return
            layer = page.layer
            val (cx, cy) = page.toSurface(page.width / 2f, page.chromeTopPx + (page.height - page.chromeTopPx) / 2f); x = cx; y = cy
        }
        val surface = app.gumpaper.core.model.Surface(Id.new(now), n?.book?.id ?: bible.id, kind, parent = parent, orderKey = "", size = size, createdAt = now, modifiedAt = now)
        layer.pending = app.gumpaper.core.model.PlacedObject(surface, look, x - size.width / 2, y - size.height / 2, keepsake = keepsake).looking(look)
        if (n != null) n.input.onPlace = { placeNew() }
        else {
            input.onPlace = { placeNew() }
            input.placing = { tx, ty, inMargin -> tapWhilePlacing(tx, ty, inMargin) }
        }
        val beside = n == null && margin.visibility == VISIBLE && margin.width > 0 && margin.sections.isNotEmpty()
        showBar().ready(if (beside) "Drag it, pinch and twist it, or tap a note to put it there" else "Drag it, pinch and twist it")
    }

    /** The paper something new is still being placed on, or null. */
    private fun placingLayer(): app.gumpaper.app.surface.LyingLayer? =
        listOfNotNull(notebook?.view?.layer, page.layer, margin.layer).firstOrNull { it.pending != null }

    /**
     * A tap beside something still being placed over the Bible or its margin: on the other side of
     * the divider it comes over to the finger, still in the hand; on its own side it is laid down
     * where it is, as in a notebook.
     */
    private fun tapWhilePlacing(x: Float, y: Float, inMargin: Boolean): Boolean {
        val from = placingLayer() ?: return false
        val to = if (inMargin) margin.layer else page.layer
        if (from === to) return placeNew()
        val o = from.pending!!
        val parent: Id; val px: Double; val py: Double; val room: Double
        if (inMargin) {
            val sec = margin.writableAt(x, y) ?: return false
            val (lx, ly) = margin.toSection(sec, x, y)
            parent = sec.note.section; px = lx; py = ly; room = margin.widthFrom(sec, 0.0) - 4.0
        } else {
            parent = page.surface ?: return false
            val (lx, ly) = page.toSurface(x, y); px = lx; py = ly; room = page.layout?.widthMm ?: return false
        }
        // It keeps its size unless the margin is narrower than it.
        val v = o.visible
        val scale = minOf(o.scale.toDouble(), room / v.width).toFloat().coerceAtLeast(0.1f)
        val w = v.width * scale / 2; val h = v.height * scale / 2
        val cx = if (px < w + 1) w + 1 else px; val cy = if (py < h + 1) h + 1 else py
        val moved = o.withSurface(o.surface.copy(parent = parent)).placedAt(scale = scale)
        val c = moved.centre
        from.pending = null
        to.pending = moved.placedAt(xMm = moved.xMm + cx - c.x, yMm = moved.yMm + cy - c.y) as app.gumpaper.core.model.PlacedObject
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        return true
    }

    /** Lays down what is being placed, on the paper under its middle: one undo step. */
    internal fun placeNew(): Boolean {
        val layer = placingLayer() ?: return false
        val o = layer.pending ?: return false
        val n = notebook
        val c = o.centre
        // Its middle stays on paper, however far it was dragged.
        val parent: Id; val x: Double; val y: Double
        if (n != null) {
            val v = n.view
            val i0 = v.indexOf(o.parent).coerceAtLeast(0)
            val i = v.pageIndexAt(v.pageY(i0) + c.y)
            parent = v.pages.getOrNull(i)?.id ?: return false
            val cy = c.y + v.pageY(i0) - v.pageY(i)
            x = n.binding.widthMm?.let { c.x.coerceIn(0.0, it) } ?: c.x; y = n.binding.heightMm?.let { cy.coerceIn(0.0, it) } ?: cy
        } else {
            parent = o.parent
            val l = page.layout ?: return false
            if (layer === page.layer) { x = c.x.coerceIn(0.0, l.widthMm); y = c.y.coerceIn(0.0, l.heightMm) }
            else { x = c.x.coerceAtLeast(0.0); y = c.y.coerceAtLeast(0.0) }
        }
        val now = System.currentTimeMillis()
        val laid = o.withSurface(o.surface.copy(parent = parent, orderKey = app.gumpaper.core.model.Placed.stackKeyOf(now), createdAt = now, modifiedAt = now))
            .placedAt(xMm = o.xMm + x - c.x, yMm = o.yMm + y - c.y).let { app.gumpaper.app.surface.ClipGestures.gentleSnap(it) } as app.gumpaper.core.model.PlacedObject
        val add = app.gumpaper.core.edit.Op.AddObject(laid)
        if (n != null) n.doc.perform(app.gumpaper.core.edit.Edit(Id.new(now), n.book.id, n.input.materialize(parent) + add))
        else doc.perform(app.gumpaper.core.edit.Edit(Id.new(now), bible.id, listOf(add)))
        layer.land(laid); layer.tellHeld(laid)
        layer.pending = null
        input.placing = null
        hideBar(); refreshUndo()
        return true
    }

    /** Another scroll came on screen: what is still being placed comes along, to the middle of it. */
    private fun carryPlacing() {
        if (notebook != null) return
        val l = placingLayer() ?: return
        val s = page.surface ?: return
        val o = l.pending!!
        val (x, y) = page.toSurface(page.width / 2f, page.height / 2f); val c = o.centre
        l.pending = null
        page.layer.pending = o.withSurface(o.surface.copy(parent = s)).placedAt(xMm = o.xMm + x - c.x, yMm = o.yMm + y - c.y) as app.gumpaper.core.model.PlacedObject
    }

    private fun showBar(): app.gumpaper.app.pictures.PlaceBar {
        val b = placeBar ?: app.gumpaper.app.pictures.PlaceBar(context, onPlace = { placeNew() }, onCancel = { cancelPending() }).also {
            placeBar = it; it.elevation = Ui.dp(context, 30f)
            addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                // Clear of Android's own bar, which draws over the app.
                bottomMargin = (rootWindowInsets?.let { @Suppress("DEPRECATION") it.systemWindowInsetBottom } ?: 0) + Ui.dp(context, 28f).toInt()
            })
        }
        return b
    }

    private fun hideBar() { placeBar?.let { removeView(it) }; placeBar = null }

    /** Changes an unfinished clipping's verses in the range picker: one undo step, rewrapped at its width. */
    private fun changeClipVerses(place: ClipPlace, c: app.gumpaper.core.model.ScriptureClip) {
        place.host.selected = null
        openClipPicker(initial = ClipRange(c.bookCode, c.fromChapter, c.fromVerse, c.toChapter, c.toVerse), fixedSource = c.sourceBook) { _, code, fc, fv, tc, tv ->
            val cur = (place.host.clipById(c.id) as? app.gumpaper.core.model.ScriptureClip)?.takeIf { it.unfinished } ?: return@openClipPicker
            val l = clipArt.typeset(cur.sourceBook, code, fc, fv, tc, tv, cur.widthMm) ?: return@openClipPicker
            val next = cur.copy(surface = cur.surface.copy(division = "bible:$code"),
                bookCode = code, fromChapter = fc, fromVerse = fv, toChapter = tc, toVerse = tv).sized(app.gumpaper.core.MmSize(cur.widthMm, l.heightMm))
            place.painters().forEach { it?.seed(next, l) }
            commitClip(place, cur, next)
        }
    }

    /**
     * XREF-07: where a clipping's cross references come from: its own Bible, or the default one
     * (named in the slip) while its own is in the wastebasket or thrown away.
     */
    private fun xrefBible(c: app.gumpaper.core.model.ScriptureClip): Pair<Id, String?> {
        val own = graph.reader.books(bible.bag).firstOrNull { it.id == c.sourceBook }
        if (own != null && own.trashedAt == null) return c.sourceBook to null
        val d = BibleShelf.defaultBible(graph.reader, bible.bag) ?: return c.sourceBook to null
        val n = BibleShelf.bibles(graph.reader, bible.bag).indexOfFirst { it.id == d.id } + 1
        return d.id to "From your default Bible (Bible $n)"
    }

    /** Opens a clipping's passage in its Bible (from the notebook: Back returns to the notebook's Bible view). */
    internal fun showPassage(c: app.gumpaper.core.model.ScriptureClip) {
        // CLIP-11: the link pauses while its Bible is in the wastebasket and ends when it is thrown away.
        val own = graph.reader.books(bible.bag).firstOrNull { it.id == c.sourceBook }
        if (own == null || own.trashedAt != null) {
            val why = if (own == null) "The Bible this clipping was cut from was thrown away. The clipping keeps its words and reference."
                else "The Bible this clipping was cut from is in the wastebasket. Put it back to follow the link again."
            android.widget.Toast.makeText(context, why, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (c.sourceBook != bible.id) {
            // That Bible opens at the passage; Back returns to the clipping (NAV-11).
            recordHop(link = true)
            settleHeld()
            onOpenBibleThen?.invoke(own) { it.landOnPassage(c) }
            return
        }
        if (scrollOf(c.bookCode, c.fromChapter) >= 0) { recordHop(link = true); landOnPassage(c) }
    }

    private fun scrollOf(code: String, ch: Int) = scrolls.indexOfFirst { it.bookId == code && (it.chapter == null || it.chapter == ch) }

    /** Shows the passage [c] was cut from in this Bible. Where it was left from is already in the history. */
    internal fun landOnPassage(c: app.gumpaper.core.model.ScriptureClip) {
        landOnVerse(c.bookCode, c.fromChapter, c.fromVerse)
    }

    /** Shows [code] [ch]:[v] just below the top controls, closing a notebook lying over the Bible. False when this Bible has no such page. */
    private fun landOnVerse(code: String, ch: Int, v: Int): Boolean {
        val i = scrollOf(code, ch)
        if (i < 0) return false
        val l = layoutOf(i)
        closeNotebook()
        val k = page.pxPerMm
        val above = if (k > 0f) maxOf(8.0, page.chromeTopPx / k + 3.0) else 8.0
        val y = (l.verses.firstOrNull { it.chapter == ch && it.verse == v }?.top ?: l.chapterTop(ch) ?: 0.0) - above
        if (i != index) { notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED); openBook(i, y) } else page.jumpTo(y)
        return true
    }

    // ---- Backlinks (CLIP-08, LABEL-04) ----

    /**
     * Every live clipping cut from this Bible gets a small scrap beside its first verse on the
     * scroll on screen, tinted with the cover of the notebook it lies in (accent when it lies in
     * this Bible). Clippings in a notebook that is in the wastebasket show none (CLIP-09).
     */
    internal fun refreshBacklinks() {
        val l = page.layout ?: run { page.backlinks = emptyList(); return }
        val s = scrolls.getOrNull(index) ?: return
        val clips = doc.clipsFrom(bible.id).filter { it.bookCode == s.bookId && (s.chapter == null || s.chapter == it.fromChapter) }
        if (clips.isEmpty()) { page.backlinks = emptyList(); return }
        val books = graph.reader.books(bible.bag).associateBy { it.id }
        val covers = HashMap<Id, Int>()
        page.backlinks = clips.mapNotNull { c ->
            val home = books[c.book] ?: return@mapNotNull null
            if (home.trashedAt != null) return@mapNotNull null
            val y = l.verses.firstOrNull { it.chapter == c.fromChapter && it.verse == c.fromVerse }?.top ?: return@mapNotNull null
            val argb = if (home.kind == app.gumpaper.core.model.BookKind.NOTEBOOK)
                covers.getOrPut(home.id) { app.gumpaper.store.NotebookShelf.binding(graph.reader, home.id)?.coverArgb ?: Ui.ACCENT }
            else Ui.ACCENT
            StudyView.Backlink(c.id, y, argb)
        }.sortedBy { it.yMm }
    }

    /** CLIP-08: a backlink leads to its clipping, wherever it lies; Back returns here in one press (NAV-11). */
    internal fun goToClip(id: Id) {
        val c = doc.clip(id) ?: graph.reader.clipById(id) ?: return
        if (c.book == bible.id) {
            // On this Bible's page or in one of its notes' margin sections.
            if (c.parent == page.surface) { recordHop(link = true); page.glideTo(c.yMm, page.height / 3f); return }
            var note = page.surface?.let { sc -> doc.annotations(sc) }?.firstOrNull { it.section == c.parent }
            if (note == null) {
                // It lies in another of this Bible's books.
                note = graph.reader.annotationOf(c.parent)
                val at = scrolls.indexOfFirst { it.surface.id == (note?.scroll ?: c.parent) }
                if (at < 0) return
                recordHop(link = true)
                notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
                val top = note?.let { graph.reader.noteTop(it.id, it.scroll) } ?: c.yMm
                openBook(at, top - page.height / 3.0 / page.pxPerMm)
            } else recordHop(link = true)
            // The note is shown, not taken up: arriving by a link never moves the focus (ANNO-17).
            if (note != null) { openMargin(); showInMargin(note.id, c.yMm) }
            return
        }
        val book = app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id == c.book } ?: return
        recordHop(link = true); openNotebook(book, record = false)
        val n = notebook ?: return
        n.view.post {
            val i = n.view.indexOf(c.parent)
            if (i >= 0) {
                val centre = c.placement.toView(c.widthMm / 2, c.heightMm / 2)
                n.view.showPage(i, animate = false, atMm = centre.x to centre.y)
                n.view.glow(c.id)
            }
        }
    }

    // ---- Keepsake collections (Section 11, WU-28) ----

    /** The open collection, over everything else. */
    internal var collection: CollectionView? = null
        private set
    /** It was reopened by Back: the place it was first opened from is already in the history. */
    private var collectionReturned = false
    /** How many places each Keepsake was used, up to the few its pocket shows (TAG-05). */
    private val prints = HashMap<Id, Int>()

    private fun keepsake(id: String) = bagTools.contents.items.firstOrNull { it.stationery.keepsake?.toString() == id && it.stationery.trashedAt == null }

    /** Empties a Keepsake's clipping pocket over the screen (TAG-05, TAG-11), at [from] when Back returns to it. */
    internal fun openCollection(keepsake: Id, from: CollectionView.Place? = null) {
        val item = keepsake(keepsake.toString()) ?: return
        closeCollection(); collectionReturned = from != null
        val v = CollectionView(context, graph, item.stationery, bagTools.contents.container(keepsake)?.container?.argb ?: KeepsakeArt.paperFor(item.stationery.style?.let { graph.reader.look(it) }),
            bookCovers(), from, onOpen = { openUse(it) }, onClose = { closeCollection() })
        v.elevation = Ui.dp(context, 42f)
        collection = v
        addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        v.requestApplyInsets()
    }

    internal fun closeCollection(): Boolean {
        val v = collection ?: return false
        v.release(); removeView(v); collection = null
        return true
    }

    /** TAG-12: goes to where the Keepsake was used; Back returns to the collection as it was (AC-27). */
    private fun openUse(r: KeepsakeUses.Result) {
        val v = collection ?: return
        if (!collectionReturned) recordHop()
        val at = v.place
        nav.push(app.gumpaper.core.nav.NavLocation("${v.keepsake}$COLLECTION${at.book ?: ""}/${at.scroll ?: ""}", at.rows, 0f, 0.0, link = true)); saveNav()
        closeCollection(); closeBag(); closeWorkshop(); contentsReturn = false
        // TAG-14: a cover opens its book where it was left.
        if (r.book.kind == app.gumpaper.core.model.BookKind.NOTEBOOK) { openNotebook(r.book, record = false); if (r.paper != null) showUseOnPage(r) }
        else if (r.book.id != bible.id) { settleHeld(); if (r.paper == null) onOpenBible?.invoke(r.book) else onOpenBibleThen?.invoke(r.book) { it.showUseOnScroll(r) } }
        else if (r.paper == null) closeNotebook()
        else showUseOnScroll(r)
    }

    private fun showUseOnPage(r: KeepsakeUses.Result) {
        val n = notebook ?: return
        n.view.post {
            val i = n.view.indexOf(r.paper!!.id)
            if (i < 0) return@post
            n.view.showPage(i, animate = false, atMm = (r.box.minX + r.box.maxX) / 2 to (r.box.minY + r.box.maxY) / 2)
            (r.clip?.id ?: r.uses.singleOrNull()?.id)?.let { n.view.glow(it) }
        }
    }

    private fun showUseOnScroll(r: KeepsakeUses.Result) {
        val i = scrolls.indexOfFirst { it.key == r.scroll?.key }
        if (i < 0) return
        closeNotebook()
        if (i != index) notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
        val note = r.note
        val top = if (note == null) r.box.minY else r.noteY
        // A third of the way down, with what comes before it still in view.
        val y = top - page.height / 3.0 / page.pxPerMm
        if (i != index) openBook(i, y) else page.jumpTo(y)
        if (note == null) { lightUses(r); return }
        openMargin() // shown, not taken up (ANNO-17)
        // The margin lays its notes out for the scroll first.
        showInMargin(note, r.box.minY)
    }

    /** Brings what lies [yMm] down [note]'s section into view, once the margin has laid its notes out for the scroll. */
    private fun showInMargin(note: Id, yMm: Double) {
        margin.postDelayed({
            val s = margin.sections.firstOrNull { it.note.id == note } ?: return@postDelayed
            margin.glideTo(s.originY + yMm, margin.height / 3f)
        }, MARGIN_SETTLE_MS)
    }

    /** Lamplight falls on the uses for a moment, so the eye finds them. */
    private fun lightUses(r: KeepsakeUses.Result) =
        glow(r.uses.map { app.gumpaper.text.layout.VerseHit.Box(it.box.minX, it.box.minY - 0.6, it.box.maxX, it.box.maxY + 0.6) })

    /** Lights [mine] on the Bible page, fading after a moment. */
    private fun glow(mine: List<app.gumpaper.text.layout.VerseHit.Box>) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
        litAnim?.cancel(); page.lit = mine
        litAnim = android.animation.ValueAnimator.ofFloat(1f, 1f, 0f).apply {
            duration = LIGHT_MS; addUpdateListener { if (page.lit === mine) page.litLevel = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { if (page.lit === mine) { page.lit = emptyList(); page.litLevel = 0f } } })
            start()
        }
    }

    /** Back to a collection it left by one of its clippings: the same part of it, as far down. */
    private fun returnToCollection(to: app.gumpaper.core.nav.NavLocation) {
        val k = keepsake(to.book.substringBefore(':'))?.stationery?.keepsake ?: error("the Keepsake is gone")
        val (book, scroll) = to.book.substringAfter(COLLECTION).split('/').let { it[0] to it.getOrElse(1) { "" } }
        openCollection(k, CollectionView.Place(book.takeIf { it.isNotEmpty() }?.let(Id::parse), scroll.ifEmpty { null }, to.yMm))
    }

    /** NAV-08: a deleted Keepsake's collection leaves the history for good. */
    private fun forgetCollections() {
        val was = nav.size
        nav.removeIf { it.book.contains(COLLECTION) && keepsake(it.book.substringBefore(':')) == null }
        if (nav.size != was) saveNav()
    }

    /** Counts what peeks out of each clipping pocket, from what is on the pages now. */
    private fun countPrints() {
        val all = bagTools.contents.items.mapNotNull { it.stationery.keepsake }
        if (all.isEmpty()) return
        graph.saveHandler.post {
            graph.saves.flush()
            val found = runCatching { all.associateWith { KeepsakeUses.count(graph.reader, bible.bag, it, KeepsakeArt.PEEKING) } }.getOrNull() ?: return@post
            post { if (found != prints) { prints.clear(); prints.putAll(found); satchel.invalidate(); openBagView?.invalidate(); workshop?.refreshPrints() } }
        }
    }

    private val countLater = Runnable { countPrints() }
    /** Writing with a Keepsake whose pocket is not full yet: its first prints appear as they are made. */
    private fun peekPrints() {
        val k = input.pen?.keepsake ?: return
        if ((prints[k] ?: 0) < KeepsakeArt.PEEKING) { removeCallbacks(countLater); postDelayed(countLater, PEEK_MS) }
    }

    // ---- Extra notebooks (WU-21) ----

    private val openNotebookKey get() = "study.notebook.${bible.id}"
    /** The notebook last open beside this Bible: a passage held while reading can be laid in it. */
    private val lastNotebookKey get() = "study.notebook.last.${bible.id}"
    private fun lastNotebook(): Book? = graph.reader.meta(lastNotebookKey)?.let { id ->
        app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }
    }

    /**
     * Opens [book] full screen over the Bible (NOTE-02). The satchel, bag, quick slots, Undo and
     * Redo stay where they are and act on the notebook; the reference pill names the page and
     * opens the page overview, the side pills turn pages (NOTE-03).
     */
    fun openNotebook(book: Book, record: Boolean = true) {
        if (notebook?.book?.id == book.id) return
        if (record) recordHop() // NAV-04: opening a notebook is a book switch
        finishLetters(); settleHeld()
        notebook?.let { it.release(); removeView(it.view) }
        notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
        val n = app.gumpaper.app.notebook.NotebookMode(context, graph, book, ipv, clipArt)
        notebook = n; pageWords.open(n)
        addView(n.view, indexOfChild(ipv), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        listOf(page, margin, divider).forEach { it.visibility = INVISIBLE }
        newNoteButton.visibility = GONE; focusSwatch.visibility = GONE; pasteButton.visibility = VISIBLE; pictureButton.visibility = VISIBLE
        closePastePreview(); cancelPending()
        wireNotebookClips(n)
        n.input.pen = tools.getOrNull(current); n.input.erasing = input.tool == StudyInput.Tool.ERASER; n.input.eraserRadiusPx = input.eraserRadiusPx
        n.input.onEdited = { refreshUndo(); peekPrints() }
        n.input.onFingerDrag = ::hintStylus
        n.onEdited = { refreshUndo(); peekPrints() }
        useTweezers(tweezers); useTape(tapeRoll); useLetters(letterStyle)
        // After drawing a heading box the pen comes back, ready for the title (NOTE-06).
        n.onHeadingDrawn = { chooseInk(current) }
        placeTopChrome()
        n.view.onDrawn = { pageWords.drawn(n.view) }
        n.view.onCameraChanged = { refreshReference(); refreshPagePills(); scheduleRemember() }
        n.onPagesChanged = { refreshReference(); refreshPagePills() }
        ipv.setOnTouchListener(n.input)
        graph.saveMeta(openNotebookKey, book.id.toString())
        graph.saveMeta(lastNotebookKey, book.id.toString())
        refreshUndo(); refreshReference(); refreshPagePills()
        prevPill.visibility = if (n.binding.paged) VISIBLE else GONE; nextPill.visibility = prevPill.visibility
        takeShared()
    }

    /** Back to the Bible from a notebook. */
    fun closeNotebook() {
        val n = notebook ?: return
        finishLetters(); settleHeld()
        closePageOverview(); closeContents(); contentsReturn = false
        dropStencil(); choose(input.tool)
        closeLookCard(); closePastePreview(); cancelPending(); clipMenu?.dismiss(); n.input.cancelLift()
        n.release(); removeView(n.view); notebook = null; pageWords.open(null)
        listOf(page, margin, divider).forEach { it.visibility = VISIBLE }
        newNoteButton.visibility = VISIBLE; pasteButton.visibility = GONE
        refreshBacklinks()
        prevPill.visibility = VISIBLE; nextPill.visibility = VISIBLE
        ipv.setOnTouchListener(input)
        graph.saveMeta(openNotebookKey, "")
        refreshUndo(); refreshNotes(); refreshReference(); page.invalidate()
    }

    private fun refreshPagePills() {
        val n = notebook ?: return
        val i = n.view.currentPage
        prevPill.alpha = if (i > 0) 1f else 0.3f
        nextPill.alpha = if (i < n.pages.all.lastIndex) 1f else 0.3f
    }

    /** The page overview card (NOTE-05), when open. */
    internal var pageOverview: app.gumpaper.app.notebook.PageOverview? = null
        private set

    internal fun openPageOverview() {
        val n = notebook ?: return
        if (!n.binding.paged) return
        closePageOverview(); finishLoose()
        val o = app.gumpaper.app.notebook.PageOverview(context, n, onPick = { i -> closePageOverview(); n.view.showPage(i, animate = false) }, onClose = { closePageOverview() },
            onShare = { i -> openNotebookExport(i) })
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
            onClose = { closeContents() },
            onShare = { closeContents(); openNotebookExport() })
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

    // ---- Sharing as PDF or PNG (WU-30, EXPORT-01) ----

    /** The share card, when open. */
    internal var exportCard: app.gumpaper.app.export.ExportCard? = null
        private set

    private fun showExport(card: app.gumpaper.app.export.ExportCard) {
        closeExport()
        card.elevation = Ui.dp(context, 44f)
        exportCard = card
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    internal fun closeExport(): Boolean {
        val c = exportCard ?: return false
        removeView(c); exportCard = null
        return true
    }

    /** How many things on [paper] show a picture. */
    private fun photosOn(layer: app.gumpaper.app.surface.LyingLayer, paper: Id) = layer.on(paper).count { (it as? app.gumpaper.core.model.PlacedObject)?.look?.picture != null }

    /**
     * The share card for the open notebook: pages of a paged notebook, starting from [pageIndex]
     * (or the page on screen), or the whole canvas of a continuous one.
     */
    internal fun openNotebookExport(pageIndex: Int? = null) {
        val n = notebook ?: return
        closePageOverview()
        val stored = n.stored.size
        val current = ((pageIndex ?: n.view.currentPage) + 1).coerceIn(1, stored.coerceAtLeast(1))
        val paged = n.binding.paged
        fun photosIn(range: IntRange) = n.stored.filterIndexed { i, _ -> !paged || i + 1 in range }.sumOf { s -> photosOn(n.view.layer, s.id) }
        showExport(app.gumpaper.app.export.ExportCard(context, if (paged) "Share pages" else "Share this notebook", if (paged) stored else 0, current,
            export = { range, format, _, quality ->
                val sheets = if (paged) app.gumpaper.app.notebook.NotebookSheets.pages(n, range) else app.gumpaper.app.notebook.NotebookSheets.canvas(n)
                val words = if (paged) app.gumpaper.core.export.ExportPlan.rangeWords(range, stored) else "canvas"
                app.gumpaper.app.export.Exporter.write(context, graph.meshes, sheets, format, listOf("notebook"), words, quality = quality, photos = photosIn(range))
            },
            onClose = { closeExport() }, hasPhotos = { r, _ -> photosIn(r) > 0 }))
    }

    /**
     * The share card for the Bible book on screen (EXPORT-04): its chapters as bound, with their
     * marks, and optionally their margin notes beside them. A chapter-per-page binding shares the
     * chapter on screen.
     */
    internal fun openBibleExport() {
        closePicker()
        val layout = page.layout ?: return
        val s = scrolls.getOrNull(index) ?: return
        val anchors = layout.chapters
        val count = anchors.size.coerceAtLeast(1)
        val currentChapter = currentChapter()
        val current = (anchors.indexOfFirst { it.chapter == currentChapter } + 1).coerceIn(1, count)
        // Counted for the whole book on screen: near enough to share out the memory photos take.
        fun photosIn(notes: Boolean) = photosOn(page.layer, s.surface.id) + if (notes) margin.sections.sumOf { photosOn(margin.layer, it.note.section) } else 0
        showExport(app.gumpaper.app.export.ExportCard(context, "Share ${s.name}", if (count > 1) count else 0, current,
            export = { range, format, notes, quality ->
                val sheets = java.util.concurrent.FutureTask { BibleSheets.chapters(page, margin, range, notes) }.also { post(it) }.get()
                val first = anchors.getOrNull(range.first - 1)?.chapter ?: s.chapter
                val last = anchors.getOrNull(range.last - 1)?.chapter ?: s.chapter
                val words = when {
                    first == null -> s.name
                    first == last -> "${s.name} $first"
                    else -> "${s.name} $first-$last"
                }
                app.gumpaper.app.export.Exporter.write(context, graph.meshes, sheets, format, listOf(words), if (notes) "with notes" else "", quality = quality, photos = photosIn(notes))
            },
            onClose = { closeExport() }, unit = "chapter", option = "With margin notes", hasPhotos = { _, notes -> photosIn(notes) > 0 }))
    }

    /** The share card for one note (EXPORT-01): its margin section as it looks. */
    internal fun openNoteExport(sec: MarginView.Section) {
        val sheet = margin.exportSheet(sec) ?: return
        val photos = photosOn(margin.layer, sec.note.section)
        val where = sec.fragments.firstOrNull()?.let { f -> page.layout?.let { l -> app.gumpaper.text.layout.Clipping.reference(l, f, margin.bookName) } } ?: margin.bookName
        showExport(app.gumpaper.app.export.ExportCard(context, "Share note", 0, 1,
            export = { _, format, _, quality -> app.gumpaper.app.export.Exporter.write(context, graph.meshes, listOf(sheet), format, listOf("note"), where, quality = quality, photos = photos) },
            onClose = { closeExport() }, hasPhotos = { _, _ -> photos > 0 }))
    }

    // ---- Undo with reveal (WU-14, SAFE-07) ----

    fun undo(): Boolean = notebook?.let { n -> n.undo().also { refreshUndo(); if (it) revealLoose(n.doc.lastStep) } } ?: doc.undo().also { if (it) { afterStep(); revealLoose(doc.lastStep) } }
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

    /**
     * One history for the whole bag (NAV-04): its Bibles and notebooks share it. A place names its
     * book and page as "<book id>:<scroll key>" (a notebook's page key is empty; its camera says
     * where). A Bible's history from before notebooks joined is read in once.
     */
    private val navKey get() = "study.nav.bag.${bible.bag}"
    val nav: app.gumpaper.core.nav.NavHistory by lazy {
        graph.nav(bible.bag, navKey) {
            graph.reader.meta("study.nav.${bible.id}")?.split(';')?.filter { it.isNotEmpty() }?.joinToString(";") { "${bible.id}:$it" }
        }
    }

    /** The index of the scroll for [key] ("PSA", "PSA/23" or a history place), or -1. */
    fun scrollIndex(key: String): Int {
        val k = key.substringAfter(':')
        return scrolls.indexOfFirst { it.key == k }.takeIf { it >= 0 } ?: scrolls.indexOfFirst { it.bookId == k }
    }

    private fun here(): app.gumpaper.core.nav.NavLocation? {
        notebook?.let { n -> return app.gumpaper.core.nav.NavLocation("${n.book.id}:", n.view.oy, n.view.pxPerMm, n.view.ox) }
        return scrolls.getOrNull(index)?.let { app.gumpaper.core.nav.NavLocation("${bible.id}:${it.key}", page.oy, page.pxPerMm, page.ox) }
    }

    /** NAV-08: a deleted book's places leave the history for good. */
    private fun forget(book: Id) { nav.removeIf { it.book.startsWith("$book:") }; saveNav() }

    /** A chapter or book jump: the place being left joins the history (NAV-04). */
    private fun recordHop(link: Boolean = false) {
        val h = here()?.copy(link = link) ?: return
        val last = nav.peek()
        if (last != null && last.book == h.book && kotlin.math.abs(last.yMm - h.yMm) < 1.0) { if (last.link == link) return; nav.pop() }
        nav.push(h); saveNav()
    }

    private fun saveNav() = graph.saveMeta(navKey, nav.encode())

    /**
     * NAV-11 step 7: returns to the previous location without recording a new one. Deleted
     * destinations are skipped (NAV-08); one that fails to load is reported by name and kept in
     * the history so the next Back retries it (NAV-09).
     */
    fun goBack(biblesOnly: Boolean = false): Boolean {
        // Only bound, live books: drafts and the wastebasket are never history places (NAV-08).
        val books = (BibleShelf.bibles(graph.reader, bible.bag) + app.gumpaper.store.NotebookShelf.notebooks(graph.reader, bible.bag)).associateBy { it.id.toString() }
        val step = nav.back({ to ->
            val id = to.book.substringBefore(':')
            when {
                biblesOnly && books[id]?.kind != app.gumpaper.core.model.BookKind.BIBLE -> false
                to.book.contains(COLLECTION) -> keepsake(id) != null
                id == bible.id.toString() -> !biblesOnly && scrollIndex(to.book) >= 0
                else -> id in books
            }
        }) { to -> arrive(to, books[to.book.substringBefore(':')]) }
        saveNav()
        return when (step) {
            is app.gumpaper.core.nav.BackStep.Went -> { scheduleRemember(); true }
            app.gumpaper.core.nav.BackStep.Empty -> false
            is app.gumpaper.core.nav.BackStep.Failed -> {
                val book = books[step.to.book.substringBefore(':')]
                val name = if (book?.kind == app.gumpaper.core.model.BookKind.NOTEBOOK) "The notebook"
                    else scrolls.getOrNull(scrollIndex(step.to.book))?.let { s -> s.name + (s.chapter?.let { " $it" } ?: "") } ?: step.to.book
                showLoadFailure(name, step.error)
                false
            }
        }
    }

    /**
     * Goes to a history place: in this Bible, in one of the bag's notebooks (opened over this
     * Bible), or in another Bible, whose own study screen then opens there.
     */
    internal fun arrive(to: app.gumpaper.core.nav.NavLocation, book: Book? = null) {
        if (to.book.contains(COLLECTION)) { returnToCollection(to); return }
        if (book != null && book.id != bible.id) {
            if (book.kind == app.gumpaper.core.model.BookKind.NOTEBOOK) {
                openNotebook(book, record = false)
                notebook?.view?.restore(Triple(to.xMm, to.yMm, to.zoom))
            } else {
                settleHeld()
                (onOpenBibleThen ?: error("no way to open another Bible")).invoke(book) { it.arrive(to) }
            }
            return
        }
        val i = scrollIndex(to.book)
        layoutOf(i) // loads (and checks) the frozen layout before anything moves
        if (notebook != null) closeNotebook()
        if (i != index) notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BOOK_CHANGED)
        openBook(i, to.yMm, to.zoom)
        page.panBy(((page.ox - to.xMm) * page.pxPerMm).toFloat(), 0f)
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
        overlay = guide != null || collection != null || letterEditor != null || picker != null || lookCard != null || pastePreview != null || pageOverview != null || exportCard != null || openBagView != null || workshop?.overlayOpen == true || eraserPopup?.isShowing == true || deletePopup?.isShowing == true || contents != null ||
            xrefSlip != null || clipMenu?.isShowing == true,
        placement = pending != null || placeBar != null,
        arrangeTool = tweezers != null,
        workshop = workshop != null,
        linkHop = nav.peek()?.link == true,
        focused = notes.state != app.gumpaper.core.notes.NoteFocus.State.Idle,
        history = !nav.isEmpty,
    )

    /** Android Back (NAV-11). Always consumed: GumPaper never exits on Back (NAV-03). */
    fun back(): app.gumpaper.core.nav.BackPriority.Action {
        val state = backState()
        if (closeGuide()) return app.gumpaper.core.nav.BackPriority.Action.DISMISS_OVERLAY // it lies over everything else
        if (state.arrangeTool && !state.overlay && !state.placement && !state.workshop) { choose(input.tool); return app.gumpaper.core.nav.BackPriority.Action.RESTORE_DRAWING_TOOL }
        // From a notebook, Back returns to the Bible it was opened over (NAV-04: one hop).
        if (notebook != null && !state.overlay && !state.workshop && !state.placement) {
            // A contents jump returns to the contents first (AC-28), then the shared history.
            if (contentsReturn) openContents() else if (!goBack()) closeNotebook()
            return app.gumpaper.core.nav.BackPriority.Action.GO_BACK
        }
        val a = app.gumpaper.core.nav.BackPriority.decide(state)
        when (a) {
            app.gumpaper.core.nav.BackPriority.Action.DISMISS_OVERLAY -> {
                eraserPopup?.dismiss(); deletePopup?.dismiss(); clipMenu?.dismiss()
                closeCollection() || finishLetters() || closeExport() || lookCard?.back() == true || closeLookCard() || closePastePreview() || closeXref(animated = true) || closePicker() || closeContents() || closePageOverview() || closeBag() || workshop?.back() == true
            }
            // Out of the workshop, Back lands on the open bag, like Done (owner, 2026-12-20).
            app.gumpaper.core.nav.BackPriority.Action.CANCEL_PLACEMENT -> cancelPending()
            app.gumpaper.core.nav.BackPriority.Action.EXIT_WORKSHOP -> backToBag()
            app.gumpaper.core.nav.BackPriority.Action.CLEAR_FOCUS -> notes.clear(app.gumpaper.core.notes.NoteFocus.Reason.BACK)
            app.gumpaper.core.nav.BackPriority.Action.GO_BACK, app.gumpaper.core.nav.BackPriority.Action.RETURN_FROM_LINK -> goBack()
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
        finishLoose()
        page.surface?.let { marginPositions[it] = margin.scrollY }
        index = i
        val l = layoutOf(i)
        litAnim?.cancel(); page.lit = emptyList() // a glow belongs to the page being left
        page.show(scrolls[i].surface.id, l, BibleArt(PrintedText(l, graph.fonts, colours), look.paperArgb, look.paperTexture), yMm, zoom)
        refreshClips(); carryPlacing()
        refreshBacklinks()
        post {
            refreshMargin()
            // MARGIN-13: the margin returns to where it was for this book, or to the note nearest the landing point.
            val remembered = marginPositions[scrolls[i].surface.id]
            if (remembered != null) margin.scrollToY(remembered)
            else page.labels.minByOrNull { kotlin.math.abs(it.yMm - (yMm + page.height / page.pxPerMm / 3)) }?.let { alignMarginTo(it.note) }
        }
        refreshReference()
        layNeighbours(i)
    }

    /** Reads the books either side of [i] in the background, so turning to the next one is instant. */
    private fun layNeighbours(i: Int) {
        val next = listOf(i + 1, i - 1).filter { it in scrolls.indices && scrolls[it].surface.id !in layouts }.map { scrolls[it].surface }
        if (next.isEmpty()) return
        kotlin.concurrent.thread(name = "gumpaper-neighbours", priority = Thread.MIN_PRIORITY) {
            for (s in next) runCatching { BibleShelf.layout(graph.reader, s) }.getOrNull()?.let { l -> post { layouts.getOrPut(s.id) { l } } }
        }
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
        // The chapter's first line lands just below the controls along the top, never under them.
        val controls = if (page.pxPerMm > 0f) page.chromeTopPx / page.pxPerMm else 0f
        val y = (l.chapterTop(chapter) ?: 0.0) - controls - 1.0
        if (book != index) openBook(book, y) else page.jumpTo(y)
        landed = Landing(scrolls[book].surface.id, page.oy, chapter)
        refreshReference()
    }

    /** Where the last chapter jump came to rest, until the page moves. */
    private class Landing(val surface: Id, val yMm: Double, val chapter: Int)
    private var landed: Landing? = null

    internal fun currentChapter(): Int {
        val l = page.layout ?: return 1
        // A short chapter at the end of a book cannot scroll up to the probe: the one jumped to counts.
        landed?.let { if (it.surface == page.surface && it.yMm == page.oy) return it.chapter }
        val probe = page.oy + maxOf(page.height * 0.2f / page.pxPerMm, page.chromeTopPx / page.pxPerMm + 3f)
        return l.chapters.lastOrNull { it.top <= probe }?.chapter ?: l.chapters.firstOrNull()?.chapter ?: 1
    }

    /** The chapter [by] places along in the whole-book page on screen, or null past the book's ends. */
    private fun chapterBeside(by: Int): Int? {
        val chapters = page.layout?.chapters ?: return null
        val now = currentChapter()
        return chapters.getOrNull(chapters.indexOfFirst { it.chapter == now } + by)?.chapter
    }

    /**
     * BIBLE-03: the pills beside the reference step by chapter. In a whole-book binding they stop at
     * the book's ends, so a single tap never switches books; bound by chapter they turn the page.
     */
    private fun step(by: Int) {
        val s = scrolls.getOrNull(index) ?: return
        if (s.chapter == null) chapterBeside(by)?.let { jumpTo(index, it) }
        else if (index + by in scrolls.indices) changeBook(index + by) { recordHop(); openBook(index + by, 0.0) }
    }

    private fun canStep(by: Int) = if (scrolls[index].chapter == null) chapterBeside(by) != null else index + by in scrolls.indices

    private fun refreshReference() {
        notebook?.let { n ->
            val text = n.pageText() ?: "Notebook"
            if (reference.text.toString() != text) reference.text = text
            return
        }
        if (scrolls.isEmpty()) return
        val s = scrolls[index]
        val text = "${s.name} ${s.chapter ?: currentChapter()}"
        prevPill.alpha = if (canStep(-1)) 1f else 0.3f
        nextPill.alpha = if (canStep(1)) 1f else 0.3f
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
        val ready = readyPicker?.takeIf { it.first == index }?.second
        closePicker()
        val p = ready ?: newPicker()
        picker = p
        addView(p, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** The picker for the book on screen, made and measured while the finger is still on its pill, so it is there as it lifts. */
    private var readyPicker: Pair<Int, BookPicker>? = null

    private fun readyPicker() {
        if (notebook != null || picker != null || readyPicker?.first == index || width == 0) return
        val p = newPicker()
        p.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        measureChildWithMargins(p, MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), 0, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY), 0)
        readyPicker = index to p
    }

    private fun newPicker(): BookPicker {
        // One entry per Bible book, even when each chapter is its own page (BIBLE-03).
        val books = scrolls.map { it.bookId }.distinct()
        fun pagesOf(b: Int) = scrolls.indices.filter { scrolls[it].bookId == books[b] }
        return BookPicker(context, books.map { b -> scrolls.first { it.bookId == b }.name }, books,
            { b -> pagesOf(b).flatMap { i -> scrolls[i].chapter?.let(::listOf) ?: layoutOf(i).chapters.map { it.chapter } } },
            books.indexOf(scrolls.getOrNull(index)?.bookId).coerceAtLeast(0),
            onPick = { b, c -> closePicker(); jumpTo(pagesOf(b).firstOrNull { scrolls[it].chapter == c } ?: pagesOf(b).first(), c) }, onClose = ::closePicker,
            onShare = { openBibleExport() })
    }

    fun closePicker(): Boolean {
        readyPicker = null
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
                add("previous" to prevPill); add("reference" to reference); add("next" to nextPill)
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
        closeCollection()
        finishLetters(); finishLoose()
        workshop?.release()
        bagTools.removeListener(toolsChanged)
        remember()
        notebook?.release(); notebook = null
        removeCallbacks(marginRefresh); marginWorker.shutdown()
        margin.release()
        deletePopup?.dismiss()
        clipMenu?.dismiss(); closeXref(animated = false); closePastePreview(); putAway()
        importer.shutdown()
        page.clipPainter?.release(); margin.clipPainter?.release()
        page.release()
    }

    private companion object {
        /** Between a Keepsake's id and what of its collection was shown, in a history place. */
        private const val COLLECTION = ":collection/"
        /** How long after an edit the margin is worked out again. */
        private const val MARGIN_REFRESH_MS = 60L
        private const val MARGIN_SETTLE_MS = 120L
        private const val LIGHT_MS = 1800L
        private const val PEEK_MS = 500L
        /** New lettering keeps this far from its paper's edge, and always has room for a word. */
        const val EDGE_MM = 4.0
        const val MIN_LETTER_ROOM_MM = 30.0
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
        /** XREF-05: a new clipping's width on the Bible page, in a margin section, at least, and while held. */
        const val PAGE_CLIP_WIDTH_MM = 80.0
        const val MARGIN_CLIP_WIDTH_MM = 70.0
        const val MIN_CLIP_WIDTH_MM = 36.0
        /** A new clipping's width on a notebook page (CLIP-01), narrower pages permitting. */
        const val NOTEBOOK_CLIP_WIDTH_MM = 90.0
        const val PENDING_WIDTH_MM = 70.0
        /** Characters beyond which pasted text is set off the UI thread. */
        const val LONG_PASTE = 12_000
        /** A passage of a Bible as a clipping. */
        fun passage(book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int) = Cut(app.gumpaper.core.model.SurfaceKind.SCRIPTURE_CLIPPING, "bible:$code") { s, x, y ->
            app.gumpaper.core.model.ScriptureClip(s, book, code, fc, fv, tc, tv, x, y)
        }
        /** CLIP-06: the practical maximum range of a clipping (layout stays well under a frame's budget). */
        const val MAX_CLIP_VERSES = 60
    }
}

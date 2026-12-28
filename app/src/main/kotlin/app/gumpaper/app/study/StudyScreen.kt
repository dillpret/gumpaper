package app.gumpaper.app.study

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.bag.SatchelView
import app.gumpaper.app.bible.BookPicker
import app.gumpaper.app.bible.Divider
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.bible.StudyInput
import app.gumpaper.app.bible.StudyView
import app.gumpaper.app.bible.Xrefs
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.clip.reference
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.guide.GuideView
import app.gumpaper.app.notebook.ContentsPage
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.notebook.PageOverview
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.StatusBarInk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.finiteDouble
import app.gumpaper.core.finiteFloat
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.core.nav.BackStep
import app.gumpaper.core.nav.NavHistory
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.core.nav.TopChrome
import app.gumpaper.core.nav.back
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.ink.Brushes
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.Document
import app.gumpaper.store.Edits
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.SpokenPage
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * The Bible study screen (WU-09, WU-10 first cut): one bound Bible, one book scroll at a time,
 * a reference pill that opens the book and chapter grids, next and previous book pills beside
 * it (BIBLE-03), pen and eraser, undo and redo. Each Bible reopens where it was left.
 */
class StudyScreen(context: Context, internal val graph: AppGraph, val bible: Book) : FrameLayout(context) {
    /** Starts a new Bible draft like this one (CREATE-06); set by the activity. */
    var onNewBible: (() -> Unit)? = null
    /** Opens another Bible picked in the bag. */
    var onOpenBible: ((Book) -> Unit)? = null
    /** Opens another Bible of the bag, then goes to a place in it on its own study screen (NAV-04, TAG-11). */
    var onOpenBibleThen: ((Book, (StudyScreen) -> Unit) -> Unit)? = null
    /** Starts a new notebook draft in the book-creation workshop (WU-21); set by the activity. */
    var onNewNotebook: (() -> Unit)? = null

    /** Opens the backup card (Section 15); set by the activity. */
    var onBackups: (() -> Unit)? = null

    /** The extra notebook open full screen over the Bible (NOTE-02), or null while reading the Bible. */
    var notebook: NotebookMode? = null
        private set
    internal val scrolls = BibleShelf.scrolls(graph.reader, bible)
    internal val history: History = Edits.loadHistory(graph.reader, bible.id, HISTORY_DEPTH, graph::noUndo)
    val doc = Document(graph.reader, graph.saves, history)
    internal val page = StudyView(context, graph.budget, graph.meshes, graph.reader, doc, graph.standIns)
    internal val ipv = InProgressStrokesView(context)
    internal val input = StudyInput(page, ipv, doc, bible.id)
    /** The magic margin and the divider between it and the Bible (MARGIN-02). */
    internal val margin = MarginView(context, page, TileRenderer(graph.meshes), doc)
    private val divider = Divider(context)
    /** The page, the margin and the notebook for screen readers. */
    internal val pageWords = PageWords(this)
    /** Android's clock and battery take their colour from the paper they sit on. */
    internal val statusBar = StatusBarInk(this) { x, y -> paperBehind(x, y) }
    /** The margin divider and its handle, for tests. */
    internal val marginHandle: Divider get() = divider
    private var split = 1.0 / 3
    /** The margin's share when it was last left open: a drag nearly closed does not forget it (MARGIN-02). */
    private var openSplit = 1.0 / 3
    var marginCollapsed = true
        private set
    /** Which note new marks join (Section 6, WU-12). */
    val notes = NoteFocus()
    private val look = BibleShelf.binding(graph.reader, bible.id) ?: BibleBinding()

    /** CTRL-01, CTRL-02: handedness, read once (changing it recreates the screen). */
    internal val leftHanded = Ui.leftHanded(context)
    /** The non-writing-hand side, where the satchel hangs from the top edge. */
    private val side = if (leftHanded) Gravity.END else Gravity.START
    private val colours = TextColours(look.bodyArgb, look.verseNumberArgb, look.headingArgb, look.christArgb, look.chapterNumberArgb)
    init {
        margin.paperArgb = look.marginPaperArgb; margin.ruling = look.marginRuling
        page.edgeArgb = CoverPeek.edge(look.pageEdges, look.edgeArgb)
        page.coverArgb = look.coverArgb
    }
    private val layouts = HashMap<Id, FrozenLayout>()
    /** How placed scripture clippings look (XREF-05); before init, which hands it to the painters. */
    internal val clipArt = graph.clipArt()
    private var index = 0
    /** Which of [scrolls] is on screen. */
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
    internal val bagTools = graph.workshop(bible.bag)
    /** What the bag's things are drawn with. */
    internal val art = graph.art(bible.bag)
    internal val satchel = SatchelView(context, { bagTools.contents }, art, { hand.pickFromBag(it) }, { bag.openBag() }, { collections.openCollection(it) }, { collections.prints[it] ?: 0 })
    val bibleBag: Id get() = bible.bag
    private val toolsChanged: () -> Unit = { post { hand.loadTools(); collections.forgetCollections(); collections.countPrints() } }
    // CTRL-01: New note, with a swatch of the colour the next note takes; lit while armed.
    private val newNoteButton = Ui.iconPill(context, IconDrawable.Icon.NOTE, "New note") { notes.newNotePressed() }
    /** CLIP-02: choose a passage from a Bible to place on the page as a clipping. */
    private val clipButton = Ui.iconPill(context, IconDrawable.Icon.CLIP, "Place a passage") { inHand.openClipPicker() }
    /** IMPORT-01: add a picture from the tablet's files (Paste takes a copied one). Notebooks only so far. */
    internal val pictureButton: View = Ui.iconPill(context, IconDrawable.Icon.PICTURE, "Add a picture") { pictures.addPicture() }
    /** PASTE-01: lay copied text, or a copied picture, on the page. Only in a notebook, where New note stands in the Bible. */
    private val pasteButton = Ui.iconPill(context, IconDrawable.Icon.PASTE, "Paste") { pasting.pasteFromClipboard() }.apply { visibility = GONE }
    /** ANNO-14: the focused note's colour, beside New note. */
    private val focusSwatch = View(context).apply { visibility = GONE; contentDescription = "Focused note" }
    /** The New note / Undo / Redo row along the top edge, set once in init. */
    internal var clusterView: View? = null
    private val undoButton = Ui.iconPill(context, IconDrawable.Icon.UNDO, "Undo") { undo() }
    private val redoButton = Ui.iconPill(context, IconDrawable.Icon.REDO, "Redo") { redo() }
    /** SCOPE-12: the help guide, always in reach at the end of the row. */
    private val helpButton = Ui.iconPill(context, IconDrawable.Icon.HELP, "Help guide") { openGuide("top") }
    private val debug = TextView(context).apply {
        textSize = 11f; typeface = Typeface.MONOSPACE; setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xB0202020.toInt()); val p = Ui.dp(context, 6f).toInt(); setPadding(p, p, p, p); visibility = GONE
    }
    internal var picker: View? = null
    /** The open picker card, for tests. */
    internal val pickerView: View? get() = picker
    // The parts of the screen, by job.
    /** What the pen does now. */
    internal val hand = ToolInHand(this)
    /** Cross references and footnote markers. */
    internal val xrefs = CrossRefSlips(this)
    /** A passage picked but not yet laid down. */
    internal val inHand = ClippingInHand(this)
    /** Keeps the magic margin in step with the Bible page. */
    internal val marginNotes = MarginKeeper(this)
    /** What lies on the paper and can be moved. */
    internal val things = PaperThings(this)
    /** Words and passages laid in a notebook. */
    internal val pasting = NotebookPasting(this)
    /** Typed lettering on the paper. */
    internal val lettering = LetteringOnPaper(this)
    /** Bringing in pictures. */
    internal val pictures = PicturesIn(this)
    /** The links between clippings and the passages they were cut from. */
    internal val links = ClippingLinks(this)
    /** Keepsake collections over the study screen. */
    internal val collections = KeepsakeCollections(this)
    /** Sharing as PDF or PNG. */
    internal val sharing = SharingCards(this)
    /** The open bag, its settings and the bag workshop, over the study screen. */
    internal val bag = BagOverStudy(this)
    /** The bag's books for the bag views (BIBLE-08 to BIBLE-10), and what its wastebasket holds. */
    internal val desk = StudyBookDesk(this)

    init {
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(margin, LayoutParams(0, LayoutParams.MATCH_PARENT))
        addView(divider, LayoutParams(Ui.dp(context, DIVIDER_DP).toInt(), LayoutParams.MATCH_PARENT))
        // The ink view covers both panels and never changes size (an Ink resize mid-stroke crashes).
        addView(ipv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ipv.eagerInit()
        ipv.setOnTouchListener(hand.byRuler(input))
        // The ink view lies over the papers and has nothing to say itself: a finger exploring with
        // a screen reader is passed on to the paper beneath it.
        ipv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ipv.setOnHoverListener { _, e -> hand.ruler.overlay.hover(e); pageWords.hover(e) || (notebook?.input?.onHover(e) ?: input.onHover(e)) }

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
        satchel.look = SatchelLook.decode(graph.reader.meta(Settings.satchel(bible.bag)))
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

        // The ruler lies on the paper and its ink, under everything that hangs or opens over them.
        addView(hand.ruler.overlay, indexOfChild(ipv) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(statusBar, indexOfChild(ipv) + 2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // The page runs under the system bars; the chrome keeps clear of them. The satchel hangs
        // from just under the status bar (run up under it, the clock sat on the leather).
        val base = Pair(top.layoutParams as LayoutParams, cluster.layoutParams as LayoutParams)
        val baseMargins = intArrayOf(base.first.topMargin, base.second.topMargin)
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val t = if (Build.VERSION.SDK_INT >= 30)
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top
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
            if (r - l != or - ol || b - t != ob - ot) Log.i("GumPaper", "ink view size ${or - ol}x${ob - ot} -> ${r - l}x${b - t}")
        }
        doc.onApplied = { e ->
            val created = notes.state == NoteFocus.State.Armed
            notes.applied(e)
            // ANNO-11: the new note's section opens, glides into place and lines up with the passage.
            e.ops.filterIsInstance<Op.AddAnnotation>().firstOrNull()?.let { op ->
                if (created) post { marginNotes.refreshMargin(); openMargin(); marginNotes.alignMarginTo(op.note.id) }
            }
            if (e.ops.any { it is Op.AddClipping || it is Op.RemoveClipping || it is Op.SetClipping ||
                    it is Op.AddObject || it is Op.RemoveObject || it is Op.SetObject }) {
                // What lies on the page and in the margin at once (a moved one is let go in the same frame), the rest after.
                marginNotes.refreshClips(); post { marginNotes.refreshMarginSoon(); links.refreshBacklinks() }
            }
            // More than strokes changed: notes, links or what lies on the paper.
            if (!e.ops.all { it is Op.AddMark || it is Op.RemoveMark || it is Op.ReplacePortions }) { marginNotes.arranged++; margin.dropClips() }
            marginNotes.edits++
            marginNotes.scheduleMarginRefresh()
        }
        doc.addListener { surface, region ->
            marginNotes.staleSections += surface
            if (surface == page.surface) { if (Looper.getMainLooper().isCurrentThread) margin.bibleInkChanged(region) else post { margin.bibleInkChanged(region) } }
            marginNotes.scheduleMarginRefresh()
        }
        notes.onChanged = { refreshNotes(); marginNotes.focus(notes.focused) }
        input.margin = margin
        input.onSectionWriting = { sec, depth ->
            if (depth == null) notes.focus(sec.note.id)
            else if (depth > (marginNotes.liveDepth[sec.note.id] ?: 0.0) + 1.0) { marginNotes.liveDepth[sec.note.id] = depth; marginNotes.placeSections() }
        }
        input.onLabelTap = { note -> notes.focus(note); openMargin(); marginNotes.alignMarginTo(note) }
        input.onBacklinkTap = { clip -> links.goToClip(clip) }
        input.onHold = { x, y -> xrefs.holdAt(x, y) }
        input.canHold = { x, y -> xrefs.canHoldAt(x, y) }
        for ((v, l) in listOf(page to page.layer, margin to margin.layer)) {
            l.clipPainter = ClipPainter(v, clipArt, graph.meshes).apply {
                inkOf = { id, r -> page.inkFor(id, r) }
                epochNow = { page.tiles.epochNow }
            }
            l.objectArt = graph.objectArt; l.bag = bible.bag
        }
        input.onPenLands = things::penLands; input.onTapElsewhere = { things.finishLoose() }; margin.onTapElsewhere = { things.finishLoose() }
        margin.onClippingHold = { sec, _, sx, sy, vx, vy -> xrefs.holdOnMarginClipping(sec, sx, sy, vx, vy) }
        things.wireClips(things.pagePlace()); things.wireClips(things.marginPlace())
        input.onTap = { things.clipMenu?.dismiss(); page.layer.selected = null; margin.layer.selected = null }
        Xrefs.warm(context)
        margin.noteMarks = { note -> doc.marksOf(note).toSet() }
        margin.bibleArgb = look.paperArgb
        page.paperArgb = look.paperArgb or 0xFF000000.toInt()
        margin.onSectionTapped = { s, fragment ->
            notes.focus(s.note.id)
            // MARGIN-12: tapping a clipping glides the Bible so the passage lines up with it.
            if (fragment != null) page.glideTo(s.fragments[fragment].top, margin.screenY(s.fragmentTops()[fragment]))
        }
        margin.onRuledLineLongPress = { sec, x, y -> marginNotes.offerDelete(sec, x, y) }
        divider.onDrag = { x -> setSplit(shareAt(x), collapsed = false, drag = true) }
        divider.onRelease = { x ->
            val share = shareAt(x)
            if (share < COLLAPSE_SHARE) glideSplit(collapsed = true) else setSplit(share, collapsed = false)
        }
        divider.onTap = { if (marginCollapsed) openMargin() else collapseMargin() }
        loadSplit()

        // Debug overlay (frame, tile and ink timings): long-press the reference pill.
        addView(debug, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { topMargin = gap * 8; leftMargin = gap })
        @Suppress("ClickableViewAccessibility") // Only listens; the pill still takes the touch.
        reference.setOnTouchListener { v, e ->
            // After the pill has shown it is pressed.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) v.post { if (v.isPressed) readyPicker() }
            false
        }
        reference.setOnLongClickListener {
            debug.visibility = if (debug.visibility == VISIBLE) GONE else VISIBLE
            watchFrames(debug.visibility == VISIBLE)
            page.invalidate(); true
        }
        page.onFrame = {
            if (debug.visibility == VISIBLE) debug.text = page.stats.summary(page.tiles.busy, graph.budget.usedBytes / 1048576.0,
                page.gestureLevel ?: TileGrid.levelFor(page.pxPerMm.toDouble()), page.pxPerMm) +
                "\n" + page.tiles.timing.summary() + "\n" + page.stats.windowSummary()
        }

        hand.loadTools()
        bagTools.addListener(toolsChanged)
        graph.reader.meta(Settings.ERASER_DP)?.finiteFloat()?.let { input.eraserRadiusPx = Ui.dp(context, it) }
        input.onEdited = { refreshUndo(); collections.peekPrints() }
        input.onFingerDrag = hand::hintStylus; margin.onFingerDrag = hand::hintStylus
        hand.chooseInk(0)

        page.onDrawn = { pageWords.drawn(page) }; margin.onDrawn = { pageWords.drawn(margin) }
        page.onCameraChanged = { refreshReference(); scheduleRemember() }
        restore()
        // NAV-02: a notebook left open reopens where it was.
        graph.reader.meta(openNotebookKey)?.takeIf { it.isNotEmpty() }?.let { id ->
            NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }?.let { post { if (notebook == null) openNotebook(it, record = false) } }
        }
        addView(things.looseBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        refreshUndo()
        post { collections.countPrints() }
    }

    /** New note: armed state, next-note swatch; the focused note's swatch (ANNO-14). */
    internal fun refreshNotes() {
        val armed = notes.state == NoteFocus.State.Armed
        Ui.selected(newNoteButton, armed)
        // (Outside apply: inside it, `current` would be the drawable's own getCurrent().)
        val nextColour = (hand.ink?.style?.let { Brushes.argb(it) } ?: 0xFF1F2A44.toInt()) or 0xFF000000.toInt()
        // The tab icon takes the colour the next note will have.
        (newNoteButton.compoundDrawablesRelative[0] as? IconDrawable)?.let { it.fill = nextColour; it.ink = if (armed) Ui.ACCENT else Ui.INK; it.invalidateSelf() }
        val focused = notes.focused
        val colour = focused?.let { id -> page.surface?.let { s -> doc.annotations(s).firstOrNull { it.id == id }?.argb } }
        focusSwatch.visibility = if (colour != null) VISIBLE else GONE
        if (colour != null) focusSwatch.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(colour); setStroke(Ui.dp(context, 2f).toInt(), Ui.CARD)
        }
    }

    // ---- Magic margin (WU-13) ----

    private val portrait get() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    private fun loadSplit() {
        val saved = graph.reader.meta(Settings.split(portrait))?.split(',')
        split = saved?.getOrNull(0)?.finiteDouble()?.takeIf { it in COLLAPSE_SHARE..MAX_SPLIT } ?: if (portrait) 0.5 else 2.0 / 3
        // Collapsed until the first note opens it, then remembered (MARGIN-02).
        marginCollapsed = saved?.getOrNull(1)?.toBooleanStrictOrNull() ?: true
        openSplit = split
        requestLayout()
    }

    /** [share] is the margin's share of the width. Collapsing clears focus (ANNO-13, AC-40). */
    internal fun setSplit(share: Double, collapsed: Boolean, drag: Boolean = false) {
        val wasCollapsed = marginCollapsed
        split = share.coerceIn(0.05, MAX_SPLIT)
        if (!drag && !collapsed) openSplit = split
        marginCollapsed = collapsed
        marginGlide?.cancel()
        if (collapsed && !wasCollapsed) notes.clear(NoteFocus.Reason.MARGIN_COLLAPSED)
        if (!collapsed) margin.ensureZoom(page.pxPerMm)
        layoutPanels(sliding = drag)
        if (!drag) graph.saves.submit(PendingWrite("split") { it.setMeta(Settings.split(portrait), "$split,$marginCollapsed") })
    }

    fun openMargin() { if (marginCollapsed) glideSplit(collapsed = false) }
    fun collapseMargin() { if (!marginCollapsed) glideSplit(collapsed = true) }

    /** The margin sliding open or closed, and how wide it shows while it does. */
    private var marginGlide: ValueAnimator? = null
    private var glideW = 0

    /**
     * Opens or closes the margin at the share it was last open at (MARGIN-02). It is open or closed
     * at once for everything else; only what shows slides there, the way a dragged divider does
     * (UX-05: at once with reduced motion).
     */
    private fun glideSplit(collapsed: Boolean) {
        val from = marginW()
        setSplit(openSplit, collapsed)
        val to = marginW()
        if (from == to || width == 0 || notebook != null || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
        glideW = from
        val glide = ValueAnimator.ofInt(from, to).apply {
            duration = MARGIN_GLIDE_MS; interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener { glideW = it.animatedValue as Int; layoutPanels() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { if (marginGlide === a) marginGlide = null; layoutPanels() }
            })
        }
        marginGlide = glide
        glide.start()
        layoutPanels()
    }

    /** How wide the margin shows now. */
    private fun marginW(): Int = if (marginGlide != null) glideW else if (marginCollapsed) 0 else (width * split).toInt()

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
            margin.clipBounds = Rect(0, 0, marginW, h)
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
        if (changed) marginGlide?.cancel()
        super.onLayout(changed, l, t, r, b)
        layoutPanels()
    }

    /** Places the Bible panel, divider and margin; the Bible never rescales (MARGIN-03). The margin
     * is on the writing-hand side: right for right-handed use, left for left-handed (CTRL-02). */
    private fun layoutPanels(sliding: Boolean = marginGlide != null) {
        val w = width; val h = height
        if (w == 0) return
        val dw = divider.layoutParams.width
        val marginW = marginW()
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
        margin.visibility = if (marginW == 0) INVISIBLE else VISIBLE
        divider.collapsed = marginCollapsed
        placeTopChrome()
    }

    /**
     * All the chrome is along the top edge (owner, 2026-12-20), so the Bible panel keeps its whole
     * width: the satchel on the non-writing-hand side, New note, Undo and Redo at the panel's
     * writing-hand edge, and the reference pills between them. When the panel is too narrow for
     * one row, they drop to rows below the satchel, so nothing ever covers a button
     * ([TopChrome]). The book's first line rests clear of all of it.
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
        val p = TopChrome.place(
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
        val top = drawn.indexOfLast { it.isShown && (it === bag.workshop || it is StatusBarInk.Sheet || it.background is ColorDrawable && it.layoutParams.width == LayoutParams.MATCH_PARENT && it.layoutParams.height == LayoutParams.MATCH_PARENT) }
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
            v !== page && v !== margin && v !== divider && v !== ipv && v !== statusBar && v !== hand.ruler.overlay &&
                v.layoutParams.width == LayoutParams.MATCH_PARENT && v.layoutParams.height == LayoutParams.MATCH_PARENT
        }
    }

    /** Lays [v] over the whole screen, [dp] up: a card with its shade, or a screen of its own. */
    internal fun layOver(v: View, dp: Float) {
        v.elevation = Ui.dp(context, dp)
        addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onViewAdded(child: View) { super.onViewAdded(child); refreshHandleGuard(); quietSoon() }
    override fun onViewRemoved(child: View) { super.onViewRemoved(child); refreshHandleGuard(); quietSoon() }

    /** The name of the book of the Bible on screen, and of any book by its code, for screen readers. */
    internal val scrollName: String get() = scrolls.getOrNull(index)?.name ?: "Bible"
    internal fun nameOf(code: String): String = scrolls.firstOrNull { it.bookId == code }?.name ?: code
    /** Something in the hand waits for a tap to be laid down. */
    internal val placing: Boolean get() = (notebook?.input?.placing ?: input.placing) != null
    internal fun wordsOf(letters: Id): String? = graph.letters.of(letters)?.lettering?.layout?.let(SpokenPage::all)

    /** The margin's share of the width with the divider dragged to [x]. */
    private fun shareAt(x: Float): Double = if (leftHanded) x / width.toDouble() else 1.0 - x / width.toDouble()

    /** Arms New note (for tests; the button does the same). */
    fun pressNewNote() = notes.newNotePressed()

    private val beforeDraw = ViewTreeObserver.OnPreDrawListener { things.placeLooseBar(); true }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(beforeDraw) }
    override fun onDetachedFromWindow() { marginGlide?.cancel(); viewTreeObserver.removeOnPreDrawListener(beforeDraw); super.onDetachedFromWindow() }

    internal fun say(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    // ---- Extra notebooks (WU-21) ----

    private val openNotebookKey get() = Settings.openNotebook(bible.id)
    /** The notebook last open beside this Bible: a passage held while reading can be laid in it. */
    private val lastNotebookKey get() = Settings.lastNotebook(bible.id)
    internal fun lastNotebook(): Book? = graph.reader.meta(lastNotebookKey)?.let { id ->
        NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }
    }

    /**
     * Opens [book] full screen over the Bible (NOTE-02). The satchel, bag, quick slots, Undo and
     * Redo stay where they are and act on the notebook; the reference pill names the page and
     * opens the page overview, the side pills turn pages (NOTE-03).
     */
    fun openNotebook(book: Book, record: Boolean = true) {
        if (notebook?.book?.id == book.id) return
        if (record) recordHop() // NAV-04: opening a notebook is a book switch
        lettering.finishLetters(); inHand.settleHeld()
        notebook?.let { it.release(); removeView(it.view) }
        notes.clear(NoteFocus.Reason.BOOK_CHANGED)
        val n = NotebookMode(context, graph, book, ipv, clipArt)
        notebook = n; pageWords.open(n)
        addView(n.view, indexOfChild(ipv), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        listOf(page, margin, divider).forEach { it.visibility = INVISIBLE }
        newNoteButton.visibility = GONE; focusSwatch.visibility = GONE; pasteButton.visibility = VISIBLE; pictureButton.visibility = VISIBLE
        pasting.closePastePreview(); inHand.cancelPending()
        things.wireNotebookClips(n)
        n.input.pen = hand.ink; n.input.erasing = input.tool == StudyInput.Tool.ERASER; n.input.eraserRadiusPx = { input.eraserRadiusPx }
        n.input.onEdited = { refreshUndo(); collections.peekPrints() }
        n.input.onFingerDrag = hand::hintStylus
        n.onEdited = { refreshUndo(); collections.peekPrints() }
        hand.useTweezers(hand.tweezers); hand.useTape(hand.tapeRoll); hand.useLetters(hand.letterStyle)
        // After drawing a heading box the pen comes back, ready for the title (NOTE-06).
        n.onHeadingDrawn = { hand.inkAgain() }
        placeTopChrome()
        n.view.onDrawn = { pageWords.drawn(n.view) }
        n.view.onCameraChanged = { n.moved(); refreshReference(); refreshPagePills(); scheduleRemember() }
        n.onPagesChanged = { refreshReference(); refreshPagePills() }
        ipv.setOnTouchListener(hand.byRuler(n.input))
        graph.saveMeta(openNotebookKey, book.id.toString())
        graph.saveMeta(lastNotebookKey, book.id.toString())
        refreshUndo(); refreshReference(); refreshPagePills()
        prevPill.visibility = if (n.binding.paged) VISIBLE else GONE; nextPill.visibility = prevPill.visibility
        pasting.takeShared()
    }

    /** Back to the Bible from a notebook. */
    fun closeNotebook() {
        val n = notebook ?: return
        lettering.finishLetters(); inHand.settleHeld()
        closePageOverview(); closeContents(); contentsReturn = false
        hand.dropStencil(); hand.choose(input.tool)
        things.closeLookCard(); pasting.closePastePreview(); inHand.cancelPending(); things.clipMenu?.dismiss(); n.input.cancelLift()
        n.release(); removeView(n.view); notebook = null; pageWords.open(null)
        listOf(page, margin, divider).forEach { it.visibility = VISIBLE }
        newNoteButton.visibility = VISIBLE; pasteButton.visibility = GONE
        links.refreshBacklinks()
        prevPill.visibility = VISIBLE; nextPill.visibility = VISIBLE
        ipv.setOnTouchListener(hand.byRuler(input))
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
    internal var pageOverview: PageOverview? = null
        private set

    internal fun openPageOverview() {
        val n = notebook ?: return
        if (!n.binding.paged) return
        closePageOverview(); things.finishLoose()
        val o = PageOverview(context, n, onPick = { i -> closePageOverview(); n.view.showPage(i, animate = false) }, onClose = { closePageOverview() },
            onShare = { i -> sharing.openNotebookExport(i) })
        pageOverview = o
        layOver(o, 36f)
    }

    /** The notebook's contents page (NOTE-08), when open. */
    internal var contents: ContentsPage? = null
        private set
    /** Set after a jump from the contents: Back returns there in one press (WU-22). */
    internal var contentsReturn = false

    internal fun openContents() {
        val n = notebook ?: return
        closeContents(); closePageOverview()
        contentsReturn = false
        val c = ContentsPage(context, n,
            onPick = { h -> closeContents(); n.showHeading(h); contentsReturn = true },
            onPages = if (n.binding.paged) ({ closeContents(); openPageOverview() }) else null,
            onClose = { closeContents() },
            onShare = { closeContents(); sharing.openNotebookExport() })
        contents = c
        layOver(c, 36f)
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

    fun undo(): Boolean = notebook?.let { n -> n.undo().also { refreshUndo(); if (it) things.revealLoose(n.doc.lastStep) } } ?: doc.undo().also { if (it) { afterStep(); things.revealLoose(doc.lastStep) } }
    fun redo(): Boolean = notebook?.let { n -> n.redo().also { refreshUndo() } } ?: doc.redo().also { if (it) afterStep() }

    private fun afterStep() { page.live.clearFresh(); margin.clearFresh(); refreshUndo(); reveal(doc.lastStep) }

    /**
     * SAFE-07: if a step changed something off screen, in another book or in a collapsed margin,
     * the view pans (and opens the margin) to show it: read-first, no focus, no history entry.
     */
    private fun reveal(edit: Edit?) {
        edit ?: return
        val portions = edit.ops.flatMap { op ->
            when (op) {
                is Op.AddMark -> op.portions
                is Op.RemoveMark -> op.portions
                is Op.ReplacePortions -> op.removed + op.added
                else -> emptyList()
            }
        }
        val noteIds = edit.ops.mapNotNull { op ->
            when (op) {
                is Op.AddAnnotation -> op.note.id
                is Op.RemoveAnnotation -> op.note.id
                is Op.TrashAnnotation -> op.note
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
            if (i != index) { notes.clear(NoteFocus.Reason.BOOK_CHANGED); openBook(i, top - viewH * 0.3) }
            else if (bottom < page.oy || top > page.oy + viewH) page.jumpTo(top - viewH * 0.3)
        }
        // Ink in a margin section: open the margin and line the section up.
        margin.sections.filter { s -> portions.any { it.surface == s.note.section } }.forEach { noteIds += it.note.id }
        // A collapsed margin may hold no laid-out sections, so also ask the document (AC-36).
        scrolls.getOrNull(index)?.let { sc -> doc.annotations(sc.surface.id).filter { n -> portions.any { it.surface == n.section } }.forEach { noteIds += it.id } }
        val note = noteIds.firstOrNull { id -> margin.sections.any { it.note.id == id } } ?: noteIds.firstOrNull() ?: return
        openMargin()
        post {
            marginNotes.refreshMargin()
            val s = margin.sections.firstOrNull { it.note.id == note } ?: return@post
            val f = s.fragments.firstOrNull()
            if (f != null) {
                val viewH = page.height / page.pxPerMm
                if (f.top < page.oy || f.top > page.oy + viewH) page.jumpTo(f.top - viewH * 0.3)
            }
            marginNotes.alignMarginTo(note)
        }
    }

    // ---- Navigation history and Back (WU-16, NAV-03 to NAV-11) ----

    /**
     * One history for the whole bag (NAV-04): its Bibles and notebooks share it. A place names its
     * book and page as "<book id>:<scroll key>" (a notebook's page key is empty; its camera says
     * where).
     */
    private val navKey get() = Settings.history(bible.bag)
    val nav: NavHistory by lazy { graph.nav(bible.bag, navKey) }

    /** The index of the scroll for [key] ("PSA", "PSA/23" or a history place), or -1. */
    fun scrollIndex(key: String): Int {
        val k = key.substringAfter(':')
        return scrolls.indexOfFirst { it.key == k }.takeIf { it >= 0 } ?: scrolls.indexOfFirst { it.bookId == k }
    }

    private fun here(): NavLocation? {
        notebook?.let { n -> return NavLocation("${n.book.id}:", n.view.oy, n.view.pxPerMm, n.view.ox) }
        return scrolls.getOrNull(index)?.let { NavLocation("${bible.id}:${it.key}", page.oy, page.pxPerMm, page.ox) }
    }

    /** NAV-08: a deleted book's places leave the history for good. */
    internal fun forget(book: Id) { nav.removeIf { it.book.startsWith("$book:") }; saveNav() }

    /** A chapter or book jump: the place being left joins the history (NAV-04). */
    internal fun recordHop(link: Boolean = false) {
        val h = here()?.copy(link = link) ?: return
        val last = nav.peek()
        if (last != null && last.book == h.book && abs(last.yMm - h.yMm) < 1.0) { if (last.link == link) return; nav.pop() }
        nav.push(h); saveNav()
    }

    internal fun saveNav() = graph.saveMeta(navKey, nav.encode())

    /**
     * NAV-11 step 7: returns to the previous location without recording a new one. Deleted
     * destinations are skipped (NAV-08); one that fails to load is reported by name and kept in
     * the history so the next Back retries it (NAV-09).
     */
    fun goBack(biblesOnly: Boolean = false): Boolean {
        // Only bound, live books: drafts and the wastebasket are never history places (NAV-08).
        val books = (BibleShelf.bibles(graph.reader, bible.bag) + NotebookShelf.notebooks(graph.reader, bible.bag)).associateBy { it.id.toString() }
        val step = nav.back({ to ->
            val id = to.book.substringBefore(':')
            when {
                biblesOnly && books[id]?.kind != BookKind.BIBLE -> false
                to.book.contains(KeepsakeCollections.COLLECTION) -> collections.keepsake(id) != null
                id == bible.id.toString() -> !biblesOnly && scrollIndex(to.book) >= 0
                else -> id in books
            }
        }) { to -> arrive(to, books[to.book.substringBefore(':')]) }
        saveNav()
        return when (step) {
            is BackStep.Went -> { scheduleRemember(); true }
            BackStep.Empty -> false
            is BackStep.Failed -> {
                val book = books[step.to.book.substringBefore(':')]
                val name = if (book?.kind == BookKind.NOTEBOOK) "The notebook"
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
    internal fun arrive(to: NavLocation, book: Book? = null) {
        if (to.book.contains(KeepsakeCollections.COLLECTION)) { collections.returnToCollection(to); return }
        if (book != null && book.id != bible.id) {
            if (book.kind == BookKind.NOTEBOOK) {
                openNotebook(book, record = false)
                notebook?.view?.restore(Triple(to.xMm, to.yMm, to.zoom))
            } else {
                inHand.settleHeld()
                (onOpenBibleThen ?: error("no way to open another Bible")).invoke(book) { it.arrive(to) }
            }
            return
        }
        val i = scrollIndex(to.book)
        layoutOf(i) // loads (and checks) the frozen layout before anything moves
        if (notebook != null) closeNotebook()
        if (i != index) notes.clear(NoteFocus.Reason.BOOK_CHANGED)
        openBook(i, to.yMm, to.zoom)
        page.panBy(((page.ox - to.xMm) * page.pxPerMm).toFloat(), 0f)
    }

    /** NAV-09: an unexpected load failure is said out loud, never skipped silently. */
    internal var lastLoadFailure: String? = null
        private set

    private fun showLoadFailure(what: String, error: Throwable) {
        val message = "$what could not be opened (${error.message ?: error.javaClass.simpleName}). It stays in your history: press Back to try again."
        lastLoadFailure = message
        Log.w("GumPaper", message, error)
        AlertDialog.Builder(context).setMessage(message).setPositiveButton("OK", null).show()
    }

    /** The open help guide (SCOPE-12), or null. */
    internal var guide: GuideView? = null
        private set

    /**
     * Opens the help guide over whatever is open here, which stays exactly as it is. It opens at
     * the page last read since GumPaper started, so a step can be tried and the guide taken up
     * again where it was; otherwise at [page], which suits where it was asked for.
     */
    internal fun openGuide(page: String) {
        if (guide != null) return
        hand.eraserPopup?.dismiss(); things.clipMenu?.dismiss()
        val g = GuideView(context, art.tools, GuideView.lastPage ?: page) { closeGuide() }
        guide = g
        addView(g, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); g.requestApplyInsets()
    }

    internal fun closeGuide(): Boolean { removeView(guide ?: return false); guide = null; return true }

    /** The state the Back priority list decides on. */
    fun backState() = BackPriority.State(
        overlay = guide != null || collections.collection != null || lettering.letterEditor != null || picker != null || things.lookCard != null || pasting.pastePreview != null || pageOverview != null || sharing.exportCard != null || bag.openBagView != null || bag.workshop?.overlayOpen == true || hand.eraserPopup?.isShowing == true || marginNotes.deletePopup?.isShowing == true || contents != null ||
            xrefs.xrefSlip != null || things.clipMenu?.isShowing == true,
        placement = inHand.pending != null || pictures.placeBar != null,
        arrangeTool = hand.tweezers != null,
        workshop = bag.workshop != null,
        linkHop = nav.peek()?.link == true,
        focused = notes.state != NoteFocus.State.Idle,
        history = !nav.isEmpty,
    )

    /** Android Back (NAV-11). Always consumed: GumPaper never exits on Back (NAV-03). */
    fun back(): BackPriority.Action {
        val state = backState()
        if (closeGuide()) return BackPriority.Action.DISMISS_OVERLAY // it lies over everything else
        if (state.arrangeTool && !state.overlay && !state.placement && !state.workshop) { hand.choose(input.tool); return BackPriority.Action.RESTORE_DRAWING_TOOL }
        // From a notebook, Back returns to the Bible it was opened over (NAV-04: one hop).
        if (notebook != null && !state.overlay && !state.workshop && !state.placement) {
            // A contents jump returns to the contents first (AC-28), then the shared history.
            if (contentsReturn) openContents() else if (!goBack()) closeNotebook()
            return BackPriority.Action.GO_BACK
        }
        val a = BackPriority.decide(state)
        when (a) {
            BackPriority.Action.DISMISS_OVERLAY -> {
                hand.eraserPopup?.dismiss(); marginNotes.deletePopup?.dismiss(); things.clipMenu?.dismiss()
                collections.closeCollection() || lettering.finishLetters() || sharing.closeExport() || things.lookCard?.back() == true || things.closeLookCard() || pasting.closePastePreview() || xrefs.closeXref(animated = true) || closePicker() || closeContents() || closePageOverview() || bag.closeBag() || bag.workshop?.back() == true
            }
            // Out of the workshop, Back lands on the open bag, like Done (owner, 2026-12-20).
            BackPriority.Action.CANCEL_PLACEMENT -> inHand.cancelPending()
            BackPriority.Action.EXIT_WORKSHOP -> bag.backToBag()
            BackPriority.Action.CLEAR_FOCUS -> notes.clear(NoteFocus.Reason.BACK)
            BackPriority.Action.GO_BACK, BackPriority.Action.RETURN_FROM_LINK -> goBack()
            else -> Unit
        }
        return a
    }

    internal fun refreshUndo() {
        val h = notebook?.history ?: history
        undoButton.alpha = if (h.canUndo) 1f else 0.4f
        redoButton.alpha = if (h.canRedo) 1f else 0.4f
    }

    internal fun layoutOf(i: Int): FrozenLayout = layouts.getOrPut(scrolls[i].surface.id) {
        BibleShelf.layout(graph.reader, scrolls[i].surface) ?: error("scroll ${scrolls[i].bookId} has no layout")
    }

    /** Opens Bible book [i] at [yMm] (and [zoom] when restoring). */
    fun openBook(i: Int, yMm: Double, zoom: Float = page.pxPerMm) {
        if (i !in scrolls.indices) return
        things.finishLoose()
        page.surface?.let { marginNotes.marginPositions[it] = margin.scrollY }
        index = i
        val l = layoutOf(i)
        xrefs.litAnim?.cancel(); page.lit = emptyList() // a glow belongs to the page being left
        page.show(scrolls[i].surface.id, l, BibleArt(PrintedText(l, graph.fonts, colours), look.paperArgb, look.paperTexture), yMm, zoom)
        marginNotes.refreshClips(); pictures.carryPlacing()
        links.refreshBacklinks()
        post {
            marginNotes.refreshMargin()
            // MARGIN-13: the margin returns to where it was for this book, or to the note nearest the landing point.
            val remembered = marginNotes.marginPositions[scrolls[i].surface.id]
            if (remembered != null) margin.scrollToY(remembered)
            else page.labels.minByOrNull { abs(it.yMm - (yMm + page.height / page.pxPerMm / 3)) }?.let { marginNotes.alignMarginTo(it.note) }
        }
        refreshReference()
        layNeighbours(i)
    }

    /** Reads the books either side of [i] in the background, so turning to the next one is instant. */
    private fun layNeighbours(i: Int) {
        val next = listOf(i + 1, i - 1).filter { it in scrolls.indices && scrolls[it].surface.id !in layouts }.map { scrolls[it].surface }
        if (next.isEmpty()) return
        thread(name = "gumpaper-neighbours", priority = Thread.MIN_PRIORITY) {
            for (s in next) runCatching { BibleShelf.layout(graph.reader, s)?.let { post { layouts.getOrPut(s.id) { it } } } }.onFailure { Log.w("GumPaper", "not read ahead", it) }
        }
    }

    /** ANNO-15: deliberately changing book clears focus; moving within a book never does. */
    private fun changeBook(target: Int, go: () -> Unit) {
        if (target in scrolls.indices && target != index) notes.clear(NoteFocus.Reason.BOOK_CHANGED)
        go()
    }

    private val frameWatcher = Window.OnFrameMetricsAvailableListener { _, m, _ -> page.stats.window(m) }
    private var watching = false

    /** Whole-frame timings for the debug overlay, only while it shows. */
    private fun watchFrames(on: Boolean) {
        val w = (context as? Activity)?.window ?: return
        if (on && !watching) w.addOnFrameMetricsAvailableListener(frameWatcher, handler)
        else if (!on && watching) w.removeOnFrameMetricsAvailableListener(frameWatcher)
        watching = on
    }

    /** The index of the book [bookId] (such as "PSA"), or -1 (tests). */
    internal fun bookIndex(bookId: String) = scrolls.indexOfFirst { it.bookId == bookId }

    fun jumpTo(book: Int, chapter: Int) {
        if (book !in scrolls.indices) return
        recordHop()
        if (book != index) notes.clear(NoteFocus.Reason.BOOK_CHANGED)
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
        if (reference.text.toString() != text) reference.text = text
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
        // Written as a place in the history is, and read as one: what makes no sense is left out.
        val saved = NavHistory.decode(graph.reader.meta(positionKey())).peek()
        val i = scrolls.indexOfFirst { it.key == saved?.book }
        if (saved != null && i >= 0) {
            openBook(i, saved.yMm, saved.zoom)
            page.panBy(((page.ox - saved.xMm) * page.pxPerMm).toFloat(), 0f)
        } else if (scrolls.isNotEmpty()) openBook(0, 0.0, 0f)
    }

    private fun positionKey() = Settings.position(bible.id)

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
            onShare = { sharing.openBibleExport() })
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
        fun rectOf(v: View): RectF? {
            if (!v.isShown || v.width == 0 || v.alpha < 0.05f) return null
            val at = IntArray(2).also(v::getLocationInWindow)
            val me = IntArray(2).also(this::getLocationInWindow)
            return RectF((at[0] - me[0]).toFloat(), (at[1] - me[1]).toFloat(), (at[0] - me[0] + v.width).toFloat(), (at[1] - me[1] + v.height).toFloat())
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
        hand.eraserPopup?.dismiss()
        xrefs.dismissMarker()
        collections.closeCollection()
        lettering.finishLetters(); things.finishLoose()
        bag.workshop?.release()
        bagTools.removeListener(toolsChanged)
        remember()
        notebook?.release(); notebook = null
        removeCallbacks(marginNotes.marginRefresh); marginNotes.marginWorker.shutdown()
        margin.release()
        marginNotes.deletePopup?.dismiss()
        things.clipMenu?.dismiss(); xrefs.closeXref(animated = false); pasting.closePastePreview(); inHand.putAway()
        pictures.importer.shutdown()
        page.clipPainter?.release(); margin.clipPainter?.release()
        page.release()
    }

    private companion object {
        /** The widest share of the screen the margin may take. */
        const val MAX_SPLIT = 0.85
        const val HISTORY_DEPTH = 500
        const val DIVIDER_DP = 18f
        /** Dragging the margin narrower than this share of the screen collapses it. */
        /** How long the margin takes to slide open or closed. */
        const val MARGIN_GLIDE_MS = 300L
        const val COLLAPSE_SHARE = 0.12
    }
}

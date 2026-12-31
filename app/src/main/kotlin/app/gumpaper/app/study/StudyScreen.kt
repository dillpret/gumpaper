package app.gumpaper.app.study

import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.FrameLayout
import app.gumpaper.app.bag.SatchelView
import app.gumpaper.app.bible.Xrefs
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.guide.GuideView
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.surface.LetterPen
import app.gumpaper.app.ui.StatusBarInk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.edit.Op
import app.gumpaper.core.finiteFloat
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.core.xref.Verse
import app.gumpaper.ink.Brushes
import app.gumpaper.store.KeepsakeUses
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.TypedText

/**
 * The Bible study screen (WU-09): one bound Bible with its magic margin, the satchel and the
 * controls along the top edge. Each Bible reopens where it was left.
 *
 * It makes the parts, says which of them follows from which, and settles what Back does. Every
 * job is done by a part ([StudyPart]), which knows only the parts it was given.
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
    /** The workshop for a book that is bound was asked for (CREATE-12). */
    var onChangeBook: ((Book) -> Unit)? = null
    /** The book was changed by Undo or Redo: this screen is to be made anew. */
    var onOpenAgain: (() -> Unit)? = null
    /** Opens the backup card (Section 15); set by the activity. */
    var onBackups: (() -> Unit)? = null

    // ---- The table, and going to and from it ----

    private val bagTools = graph.workshop(bible.bag)
    private val art = graph.art(bible.bag)
    internal val satchel = SatchelView(context, { bagTools.contents }, art, { hand.pickFromSlot(it) }, { bag.openBag() }, { collections.openCollection(it) }, { collections.prints[it] ?: 0 }) { bag.slotHolder.toggle(it) }
    internal val table = StudyTable(this, graph, bible, art, bagTools, satchel).also { it.onSteps = ::refreshUndo }

    val notebook: NotebookMode? get() = table.notebook
    val doc get() = table.doc
    val notes get() = table.notes
    internal val page get() = table.page
    internal val margin get() = table.margin
    internal val input get() = table.input
    internal val ipv get() = table.ipv

    private val travel = object : Travel {
        override fun recordHop(link: Boolean) = journey.recordHop(link)
        override fun openNotebook(book: Book, record: Boolean) = notebookOver.open(book, record)
        override fun closeNotebook() = notebookOver.close()
        override fun openBible(book: Book) { onOpenBible?.invoke(book) }
        override fun changeBook(book: Book) { onChangeBook?.invoke(book) }
        override fun openAgain() { onOpenAgain?.invoke() }
        override fun openBible(book: Book, then: (Arrivals) -> Unit) = (onOpenBibleThen ?: error("no way to open another Bible"))(book) { then(it.arrivals) }
    }

    private val arrivals = object : Arrivals {
        override fun atPlace(to: NavLocation) = journey.arrive(to)
        override fun atPassage(c: ScriptureClip) = links.landOnPassage(c)
        override fun atVerses(first: Verse, last: Verse) = xrefs.landOnVerses(first, last)
        override fun atUse(r: KeepsakeUses.Result) = collections.showUseOnScroll(r)
    }

    private val held = object : Held {
        override val passage: HeldPassage? get() = inHand.passage
        override fun settle() = inHand.settle()
        override fun cancel() = inHand.cancel()
    }

    // ---- The parts, each made from the ones before it ----

    /** Where in the Bible the screen is. */
    internal val reading: ReadingPlace = ReadingPlace(table, object : ReadingPlace.Around {
        override fun leaving() { things.finishLoose(); marginNotes.keepPlace() }
        override fun arrived(yMm: Double) {
            xrefs.putOut()
            marginNotes.refreshClips(); pictures.carryPlacing()
            links.refreshBacklinks()
            marginNotes.returnTo(yMm)
        }
        override fun moved() = refreshReference()
    })
    internal val topRow: TopRow = TopRow(table, object : TopRow.Press {
        override fun reference() { if (notebook != null) notebookOver.openContents() else grids.open() }
        override fun referenceTouched() = grids.makeReady()
        override fun referenceHeld() = timings.toggle()
        override fun step(by: Int) { if (notebook != null) notebookOver.step(by) else journey.step(by) }
        override fun newNote() = notes.newNotePressed()
        override fun clip() = inHand.openClipPicker()
        override fun picture() = pictures.addPicture()
        override fun paste() = pasting.pasteFromClipboard()
        override fun undo() { this@StudyScreen.undo() }
        override fun redo() { this@StudyScreen.redo() }
        override fun help() = openGuide("top")
    })
    /** The magic margin's share of the screen. */
    internal val marginPanel: MarginPanel = MarginPanel(table) { topRow.place() }
    /** Keeps the magic margin in step with the Bible page. */
    internal val marginNotes: MarginKeeper = MarginKeeper(table, reading) { sharing.openNoteExport(it) }
    /** Navigation history. */
    internal val journey: Journey = Journey(table, reading, travel, held, object : Journey.Collections {
        override fun has(id: String) = collections.keepsake(id) != null
        override fun returnTo(to: NavLocation) = collections.returnToCollection(to)
    })
    internal val picker: PickerCard = PickerCard(table)
    /** The book and chapter grids behind the reference pill. */
    internal val grids: BibleGrids = BibleGrids(table, reading, journey, picker) { sharing.openBibleExport() }
    /** What lies on the paper and can be moved. */
    internal val things: PaperThings = PaperThings(table, reading, marginPanel, marginNotes, object : PaperThings.Around {
        override fun typeIn(place: PaperThings.ClipPlace, o: PlacedObject) = lettering.typeIn(place, o)
        override fun changeWords(text: TypedText, style: PasteStyle, paper: ObjectLook?, c: ScriptureClip) = pasting.openPastePreview(text, style, paper, c)
        override fun rewrapped(place: PaperThings.ClipPlace, c: ScriptureClip, l: FrozenLayout) = pasting.rewrapped(place, c, l)
        override fun canChangeVerses(c: ScriptureClip) = inHand.canChangeVerses(c)
        override fun changeVerses(c: ScriptureClip, got: (code: String, fc: Int, fv: Int, tc: Int, tv: Int) -> Unit) = inHand.changeVerses(c, got)
        override fun crossReferences(c: ScriptureClip, ch: Int, v: Int, anchor: RectF, x: Float) {
            val (from, notice) = links.xrefBible(c)
            xrefs.openXref(from, c.bookCode, ch, v, anchor, x, lightsPage = false, notice = notice)
        }
        override fun readInItsBible(c: ScriptureClip) = links.showPassage(c)
    })
    /** Bringing in pictures. */
    internal val pictures: PicturesIn = PicturesIn(table, held, topRow::pictureSpot)
    /** What the pen does now. */
    internal val hand: ToolInHand = ToolInHand(table, marginPanel, pictures, held, object : ToolInHand.Around {
        override val bagOpen get() = bag.open
        override fun closeBag() = bag.closeBag()
        override fun beginLetters(b: LetterPen.Begin) = lettering.beginLetters(b)
        override fun fingerLetters(x: Float, y: Float, inMargin: Boolean) = lettering.fingerLetters(x, y, inMargin)
        override fun inkChosen() = refreshNotes()
    })
    /** Typed lettering on the paper. */
    internal val lettering: LetteringOnPaper = LetteringOnPaper(table, hand, things)
    /** Words and passages laid in a notebook. */
    internal val pasting: NotebookPasting = NotebookPasting(table, things, pictures, picker, held, travel) { bag.closeBag() }
    /** A passage picked but not yet laid down. */
    internal val inHand: ClippingInHand = ClippingInHand(table, things, pictures, pasting, picker)
    /** The links between clippings and the passages they were cut from. */
    internal val links: ClippingLinks = ClippingLinks(table, reading, marginPanel, marginNotes, held, travel)
    /** Cross references and footnote markers. */
    internal val xrefs: CrossRefSlips = CrossRefSlips(table, reading, inHand, links, travel)
    internal val covers: BookCovers = BookCovers(table)
    /** Keepsake collections over the study screen. */
    internal val collections: KeepsakeCollections = KeepsakeCollections(table, reading, marginPanel, marginNotes, xrefs, journey, covers, held, travel, object : KeepsakeCollections.Around {
        override fun putBagAway() { bag.closeBag(); bag.closeWorkshop(); notebookOver.fromContents = false }
        override fun printsChanged() { bag.openBagView?.invalidate(); bag.workshop?.refreshPrints() }
    })
    /** Sharing as PDF or PNG. */
    internal val sharing: SharingCards = SharingCards(table, reading, picker) { notebookOver.closePages() }
    /** The bag's books for the bag views (BIBLE-08 to BIBLE-10), and what its wastebasket holds. */
    internal val desk: StudyBookDesk = StudyBookDesk(table, marginNotes, links, journey, covers, travel, object : StudyBookDesk.Around {
        override fun booksChanged() { bag.workshop?.invalidateBooks() }
        override fun closeWorkshop() = bag.closeWorkshop()
    })
    /** The open bag, its settings and the bag workshop, over the study screen. */
    internal val bag: BagOverStudy = BagOverStudy(table, hand, marginNotes, pictures, collections, desk, covers, held, travel, object : BagOverStudy.Around {
        override fun newBible() { onNewBible?.invoke() }
        override fun newNotebook() { onNewNotebook?.invoke() }
        override fun openGuide(page: String) = this@StudyScreen.openGuide(page)
        override fun backups() { onBackups?.invoke() }
    })
    /** The page, the margin and the notebook for screen readers. */
    internal val pageWords: PageWords = PageWords(table, reading, xrefs::holdAt)
    /** The extra notebook over the Bible, its contents and its pages. */
    internal val notebookOver: NotebookOver = NotebookOver(table, marginPanel, topRow, hand, things, lettering, inHand, pasting, collections, sharing, object : NotebookOver.Around {
        override fun leaving() = journey.recordHop()
        override fun moved() = reading.scheduleRemember()
        override fun change(book: Book) = travel.changeBook(book)
        override fun taken(n: NotebookMode?) {
            pageWords.open(n)
            n?.view?.let { v -> v.onDrawn = { pageWords.drawn(v) } }
            ipv.setOnTouchListener(hand.byRuler(n?.input ?: input))
            if (n == null) { links.refreshBacklinks(); refreshNotes(); refreshReference() }
        }
    })
    private val steps: UndoReveal = UndoReveal(table, reading, marginPanel, marginNotes, things, travel)
    private val timings: FrameTimings = FrameTimings(table)
    /** Android's clock and battery take their colour from the paper they sit on. */
    internal val statusBar = StatusBarInk(this) { x, y -> paperBehind(x, y) }

    private val toolsChanged: () -> Unit = { post { hand.loadTools(); collections.forgetCollections(); collections.countPrints() } }

    init {
        val look = table.look
        margin.paperArgb = look.marginPaperArgb; margin.texture = look.marginTexture; margin.ruling = look.marginRuling; margin.bibleArgb = look.paperArgb
        page.coverArgb = look.coverArgb; page.paperArgb = look.paperArgb or 0xFF000000.toInt()
        page.pageInk = look.ink; page.marginInk = look.marginInk
        page.leftHanded = table.leftHanded
        layEverything()
        followDocument()
        followPaper()
        marginPanel.load()
        // Debug overlay (frame, tile and ink timings): long-press the reference pill.
        val gap = Ui.dp(context, 8f).toInt()
        addView(timings.view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { topMargin = gap * 8; leftMargin = gap })

        hand.loadTools()
        bagTools.addListener(toolsChanged)
        graph.reader.meta(Settings.ERASER_DP)?.finiteFloat()?.let { input.eraserRadiusPx = Ui.dp(context, it) }
        input.onEdited = { refreshUndo(); collections.peekPrints() }
        input.onFingerDrag = hand::hintStylus; margin.onFingerDrag = hand::hintStylus
        hand.chooseInk(0)

        page.onDrawn = { pageWords.drawn(page) }; margin.onDrawn = { pageWords.drawn(margin) }
        page.onCameraChanged = { refreshReference(); reading.scheduleRemember() }
        reading.restore()
        notebookOver.reopen()
        addView(things.looseBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        refreshUndo()
        post { collections.countPrints() }
    }

    /** The papers, the ink over them, and the controls over those, lowest first. */
    private fun layEverything() {
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(margin, LayoutParams(0, LayoutParams.MATCH_PARENT))
        addView(marginPanel.divider, LayoutParams(Ui.dp(context, DIVIDER_DP).toInt(), LayoutParams.MATCH_PARENT))
        // The ink view covers both panels and never changes size (an Ink resize mid-stroke crashes).
        addView(ipv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ipv.eagerInit()
        ipv.setOnTouchListener(hand.byRuler(input))
        // The ink view lies over the papers and has nothing to say itself: a finger exploring with
        // a screen reader is passed on to the paper beneath it.
        ipv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ipv.setOnHoverListener { _, e -> hand.ruler.overlay.hover(e); pageWords.hover(e) || (notebook?.input?.onHover(e) ?: input.onHover(e)) }
        // Diagnostics for the Ink front-buffer crash: log every change of the ink view's size.
        ipv.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) Log.i("GumPaper", "ink view size ${or - ol}x${ob - ot} -> ${r - l}x${b - t}")
        }
        // The ruler lies on the paper and its ink, under everything that hangs or opens over them.
        addView(hand.ruler.overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(statusBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        topRow.addNav()
        // BAG-01, BAG-06: the satchel hangs from the top edge on the non-writing-hand side, its
        // quick-slot tools poking down (owner, 2026-12-20: the side edge took horizontal space a
        // writing app can't spare).
        satchel.elevation = Ui.dp(context, 3f)
        // CTRL-02: for left-handed use the satchel hangs at the top right, drawn mirrored.
        if (table.leftHanded) satchel.scaleX = -1f
        satchel.look = SatchelLook.decode(graph.reader.meta(Settings.satchel(bible.bag)))
        val gap = Ui.dp(context, 8f).toInt()
        addView(satchel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or (if (table.leftHanded) Gravity.END else Gravity.START)).apply { leftMargin = gap; rightMargin = gap })
        topRow.addButtons()
        // The page runs under the system bars; the chrome keeps clear of them. The satchel hangs
        // from just under the status bar (run up under it, the clock sat on the leather).
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val t = if (Build.VERSION.SDK_INT >= 30)
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top
            else insets.systemWindowInsetTop
            statusBar.barPx = t
            (satchel.layoutParams as LayoutParams).let { it.topMargin = t; satchel.layoutParams = it }
            topRow.clear(t)
            insets
        }
    }

    /** What follows from every change to the Bible's marks, notes and things. */
    private fun followDocument() {
        doc.onApplied = { e ->
            val created = notes.state == NoteFocus.State.Armed
            notes.applied(e)
            // ANNO-11: the new note's section opens, glides into place and lines up with the passage.
            e.ops.filterIsInstance<Op.AddAnnotation>().firstOrNull()?.let { op ->
                if (created) post { marginNotes.refreshMargin(); marginPanel.open(); marginNotes.alignMarginTo(op.note.id) }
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
    }

    /** What the pen and fingers do on the Bible page and in its margin, beyond writing. */
    private fun followPaper() {
        input.notes = notes; input.margin = margin
        input.onSectionWriting = { sec, depth -> if (depth == null) notes.focus(sec.note.id) else marginNotes.writtenTo(sec.note.id, depth) }
        input.onLabelTap = { note -> notes.focus(note); marginPanel.open(); marginNotes.alignMarginTo(note) }
        input.onBacklinkTap = { clip -> links.goToClip(clip) }
        input.onHold = { x, y -> xrefs.holdAt(x, y) }
        input.canHold = { x, y -> xrefs.canHoldAt(x, y) }
        for ((v, l) in listOf(page to page.layer, margin to margin.layer)) {
            l.clipPainter = ClipPainter(v, table.clipArt, graph.meshes).apply {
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
        margin.onSectionTapped = { s, fragment ->
            notes.focus(s.note.id)
            // MARGIN-12: tapping a clipping glides the Bible so the passage lines up with it.
            if (fragment != null) page.glideTo(s.fragments[fragment].top, margin.screenY(s.fragmentTops()[fragment]))
        }
        margin.onRuledLineLongPress = { sec, x, y -> marginNotes.offerDelete(sec, x, y) }
    }

    // ---- What the controls show ----

    /** New note: armed state, next-note swatch; the focused note's swatch (ANNO-14). */
    private fun refreshNotes() {
        topRow.showNewNote(notes.state == NoteFocus.State.Armed, (hand.ink?.style?.let { Brushes.argb(it) } ?: 0xFF1F2A44.toInt()) or 0xFF000000.toInt())
        topRow.showFocus(notes.focused?.let { id -> page.surface?.let { s -> doc.annotations(s).firstOrNull { it.id == id }?.argb } })
    }

    private fun refreshUndo() { (notebook?.history ?: table.history).let { topRow.showUndo(it.canUndo, it.canRedo) } }

    private fun refreshReference() {
        if (notebook != null) { notebookOver.refreshPills(); return }
        val s = reading.scroll ?: return
        topRow.showSteps(back = reading.canStep(-1), on = reading.canStep(1))
        topRow.showReference("${s.name} ${s.chapter ?: reading.currentChapter()}")
    }

    // ---- The screen as one view ----

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        marginPanel.measure(measuredWidth, measuredHeight)
    }

    /** Layout passes of the study screen (HeavyScrollTest: scrolling must not lay out the screen). */
    var layoutPasses = 0L
        private set

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        layoutPasses++
        if (changed) marginPanel.stopGliding()
        super.onLayout(changed, l, t, r, b)
        marginPanel.place()
    }

    /** Under the open bag, the workshop or a card with its shade, screen readers skip what can't be used. */
    private val quieted = HashMap<View, Int>()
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
    private fun paperBehind(x: Float, y: Float): Int =
        notebook?.view?.paperAt(x, y) ?: if (marginPanel.isAt(x)) margin.paperArgb or 0xFF000000.toInt() else page.paperAt(x - page.left, y)

    /**
     * The collapsed margin handle keeps Android's edge swipe off itself (see [Divider]), but only
     * while it can be reached: under the workshop, the bag or a card, the whole edge is Back's.
     */
    private fun refreshHandleGuard() {
        val own = setOf(page, margin, marginPanel.divider, ipv, statusBar, hand.ruler.overlay)
        marginPanel.divider.reachable = (0 until childCount).map(::getChildAt).none { v ->
            v !in own && v.layoutParams.width == LayoutParams.MATCH_PARENT && v.layoutParams.height == LayoutParams.MATCH_PARENT
        }
    }

    override fun onViewAdded(child: View) { super.onViewAdded(child); Watch.mark(What.SCREEN, child.javaClass.simpleName); refreshHandleGuard(); post { quiet() } }
    override fun onViewRemoved(child: View) { super.onViewRemoved(child); refreshHandleGuard(); post { quiet() } }

    private val beforeDraw = ViewTreeObserver.OnPreDrawListener { things.placeLooseBar(); true }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(beforeDraw) }
    override fun onDetachedFromWindow() { marginPanel.stopGliding(); viewTreeObserver.removeOnPreDrawListener(beforeDraw); super.onDetachedFromWindow() }

    // ---- What the activity, and the tests, ask of the screen ----

    fun openNotebook(book: Book) = notebookOver.open(book)
    fun closeNotebook() = notebookOver.close()
    fun jumpTo(book: Int, chapter: Int) = journey.jumpTo(book, chapter)
    fun undo(): Boolean = steps.undo()
    fun redo(): Boolean = steps.redo()
    fun remember() = reading.remember()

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

    private fun closeGuide(): Boolean { removeView(guide ?: return false); guide = null; return true }

    // ---- Back (NAV-11) ----

    /** The state the Back priority list decides on. */
    fun backState() = BackPriority.State(
        overlay = guide != null || collections.collection != null || lettering.letterEditor != null || picker.view != null || things.lookCard != null || pasting.pastePreview != null ||
            notebookOver.pages != null || sharing.exportCard != null || bag.open || bag.workshop?.overlayOpen == true || hand.eraserPopup?.isShowing == true ||
            marginNotes.deletePopup?.isShowing == true || notebookOver.contents != null || xrefs.xrefSlip != null || things.clipMenu?.isShowing == true,
        placement = inHand.pending != null || pictures.placeBar != null,
        arrangeTool = hand.tweezers != null,
        workshop = bag.workshop != null,
        linkHop = journey.nav.peek()?.link == true,
        focused = notes.state != NoteFocus.State.Idle,
        history = !journey.nav.isEmpty,
    )

    /** Android Back (NAV-11). Always consumed: GumPaper never exits on Back (NAV-03). */
    fun back(): BackPriority.Action {
        val state = backState()
        if (closeGuide()) return BackPriority.Action.DISMISS_OVERLAY // it lies over everything else
        if (state.arrangeTool && !state.overlay && !state.placement && !state.workshop) { hand.choose(input.tool); return BackPriority.Action.RESTORE_DRAWING_TOOL }
        // From a notebook, Back returns to the Bible it was opened over (NAV-04: one hop).
        if (notebook != null && !state.overlay && !state.workshop && !state.placement) {
            // A contents jump returns to the contents first (AC-28), then the shared history.
            if (notebookOver.fromContents) notebookOver.openContents() else if (!journey.goBack()) closeNotebook()
            return BackPriority.Action.GO_BACK
        }
        val a = BackPriority.decide(state)
        when (a) {
            BackPriority.Action.DISMISS_OVERLAY -> dismissOverlay()
            BackPriority.Action.CANCEL_PLACEMENT -> inHand.cancel()
            // Out of the workshop, Back lands on the open bag, like Done (owner, 2026-12-20).
            BackPriority.Action.EXIT_WORKSHOP -> bag.backToBag()
            BackPriority.Action.CLEAR_FOCUS -> notes.clear(NoteFocus.Reason.BACK)
            BackPriority.Action.GO_BACK, BackPriority.Action.RETURN_FROM_LINK -> journey.goBack()
            else -> Unit
        }
        return a
    }

    /** Closes what lies uppermost, one thing at a time. */
    private fun dismissOverlay(): Boolean {
        hand.eraserPopup?.dismiss(); marginNotes.deletePopup?.dismiss(); things.clipMenu?.dismiss()
        return collections.closeCollection() || lettering.finishLetters() || sharing.closeExport() || things.lookCard?.back() == true || things.closeLookCard() || pasting.closePastePreview() ||
            xrefs.closeXref(animated = true) || picker.close() || notebookOver.closeContents() || notebookOver.closePages() || bag.closeBag() || bag.workshop?.back() == true
    }

    fun release() {
        timings.watch(false)
        hand.eraserPopup?.dismiss()
        xrefs.dismissMarker()
        collections.closeCollection()
        lettering.finishLetters(); things.finishLoose()
        bag.workshop?.release()
        bagTools.removeListener(toolsChanged)
        remember()
        notebookOver.release()
        marginNotes.release()
        margin.release()
        things.clipMenu?.dismiss(); xrefs.closeXref(animated = false); pasting.closePastePreview(); inHand.putAway()
        pictures.importer.shutdown()
        page.clipPainter?.release(); margin.clipPainter?.release()
        page.release()
    }

    private companion object {
        const val DIVIDER_DP = 18f
    }
}

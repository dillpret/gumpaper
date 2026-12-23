package app.gumpaper.app.bag

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import app.gumpaper.app.AppGraph
import app.gumpaper.app.CrashLogView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.MainActivity
import app.gumpaper.app.SettingsCard
import app.gumpaper.app.SpokenParts
import app.gumpaper.app.Ui
import app.gumpaper.app.create.BindingWorkshop
import app.gumpaper.app.letters.LetterBench
import app.gumpaper.app.pictures.LookCard
import app.gumpaper.app.surface.Floating
import app.gumpaper.app.surface.HoldMenu
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.PenWriter
import app.gumpaper.app.surface.StillScene
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.BookRow
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.bag.TabRow
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Contour
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.KEEPSAKE_TOOLS
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.StarterBag
import app.gumpaper.store.Workshop
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.BibleBinding
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * The bag workshop (BAG-15, Section 12.2): the bag laid open on a worktable, one divider face at
 * a time with its tab row. Everything is freeform: drag a tool anywhere on the face, drop it on
 * the wastebasket to delete it, tap it for its menu (edit on the stationery bench, duplicate,
 * delete). Every change applies at once and is undoable here; leaving needs no save.
 */
class WorkshopView(
    context: Context,
    val workshop: Workshop,
    private val meshes: Strokes.MeshCache,
    private val styleOf: (Id) -> ToolLook?,
    private val onClose: () -> Unit,
    private val onNewBible: () -> Unit = {},
    /** Starts a new notebook in the book-creation workshop (WU-21, CREATE-02). */
    private val onNewNotebook: () -> Unit = {},
    /** The bag's Bibles, shown on the book divider with a menu (BIBLE-08 to BIBLE-10). */
    val desk: BibleDesk? = null,
    /** Saves the chrome's light/dark choice and recreates the screen with it (UX-10). */
    private val onThemeChoice: (Ui.ThemeChoice) -> Unit = {},
    /** CTRL-01, CTRL-02: handedness; tapping the hand swaps it and recreates the screen. */
    private val leftHanded: Boolean = false,
    private val onHandChoice: (Boolean) -> Unit = {},
    /** BAG-17: the satchel's material and colour. */
    private val satchelLook: () -> SatchelLook = { SatchelLook() },
    private val onSatchelLook: (SatchelLook) -> Unit = {},
    /** Making pads and stickers, some of them from pictures (Section 9.2). */
    private val pictures: PictureDesk? = null,
    /** Opens a Keepsake's collection (TAG-06). */
    private val onCollection: (Id) -> Unit = {},
    /** How many places a Keepsake was used, up to the few its pocket shows (TAG-05). */
    private val prints: (Id) -> Int = { 0 },
    /** Opens the help guide over the workshop (SCOPE-12); null leaves its button out. */
    private val onHelp: (() -> Unit)? = null,
    /** The eraser's size, the same here as on pages (BAG-11). */
    private val eraser: EraserSize = EraserSize({ 9f }, {}, {}),
    /** Whether a finger draws like the pen up close: only until a stylus has been used. */
    private val fingersWrite: () -> Boolean = { true },
) : FrameLayout(context) {
    private val contents: BagContents get() = workshop.contents
    /** What the benches' scratch sheets are made of; the one picked stays from bench to bench. */
    private val testPapers by lazy { TestPapers(desk?.papers().orEmpty()) }
    var divider: Id? = contents.liveDividers.getOrNull(2)?.id ?: contents.liveDividers.firstOrNull()?.id
        private set
    /** The divider that was showing when a new one was added, to go back to if that is undone. */
    private var before: Id? = null
    var bench: BenchView? = null
        private set
    /** The open bench for a pad or a sticker, and the desk for drawing one (test hooks). */
    internal var padBench: PadBench? = null
        private set
    internal var letterBench: LetterBench? = null
        private set
    internal var rulerBench: RulerBench? = null
        private set
    internal var stickerDesk: StickerDesk? = null
        private set
    /** Cutting a sticker out of a picture (test hook). */
    internal var cutting: LookCard? = null
        private set
    /** A cover, spine, flap or divider being decorated up close (BAG-17, LETTER-01), if any. */
    internal var decorBoard: DecorBoard? = null
        private set
    private val onBench: View? get() = cutting ?: stickerDesk ?: padBench ?: letterBench ?: rulerBench ?: bench

    /** The pouch or pen roll lying open in place on this divider (BAG-16), if any. */
    var openContainer: Id? = null
        set(v) {
            val was = field; field = v
            if (v != was) { if (v != null) table.face.animate(table, v, true) else if (was != null) table.face.animate(table, was, false) }
            table.invalidate()
        }

    private val table = TableView()
    private lateinit var settingsPill: View
    private lateinit var makePill: View
    private lateinit var decoratePill: TextView
    private lateinit var decorateHint: View

    /** Decorate mode: touches draw on the bag with the tool in hand instead of moving things. */
    var decorating = false
        private set

    /** Whether open pouches and rolls show their edit pill (not while decorating). */
    internal val editPillsShown get() = table.face.editPills

    fun setDecorating(on: Boolean) {
        decorating = on
        Ui.selected(decoratePill, on)
        decorateHint.visibility = if (on) VISIBLE else GONE
        makePill.isEnabled = !on; makePill.alpha = if (on) 0.5f else 1f
        if (!on) ruler.putAway()
        // The holder's edit pill opens a menu that Decorate can't use, so it goes (owner, 2026-12-21).
        table.face.editPills = !on
        table.invalidate()
    }

    /**
     * The tool in hand for writing on the bag: any stationery in the bag, tapped on a face, in a
     * holder or in a quick slot while decorating (owner, 2026-12-20); the first pen at first.
     */
    var held: Id? = null
        private set

    fun heldTool(): BagContents.Item? = held?.let { h -> contents.items.firstOrNull { it.stationery.id == h } }
        ?: contents.quickSlots.firstOrNull { it.stationery.tool == ToolType.PEN } ?: contents.quickSlots.firstOrNull()

    fun hold(id: Id) { held = id; table.invalidate() }

    /** Tapped while decorating: a ruler comes out over the bag or goes back, anything else is taken in hand. */
    private fun takeUp(item: BagContents.Item) = if (item.stationery.tool == ToolType.RULER) ruler.pick(item) else hold(item.stationery.id)

    /** A ruler out over the bag while decorating (RULER-03): writing and tape run along it there too. */
    internal val ruler = RulerOut(context, { contents }, styleOf) { table.invalidate() }.apply {
        fun look() = heldTool()?.stationery?.let { s -> s.style?.let(styleOf) }
        overlay.rules = { decorating && heldTool()?.stationery?.tool.let { it == ToolType.ERASER || it == ToolType.TAPE || it in BrushStyle.INK_TOOLS } }
        overlay.clearance = { _, _ -> RulerOut.halfWidth(look(), table.scale, eraser.px()) }
        overlay.fingersDraw = fingersWrite
    }

    private fun boardFor(b: BookCover, spine: Boolean): DecorBoard.Wearer {
        val h = BookArt.H; val face = BagFace(styleOf, BagInkArt(meshes) { styleOf(it) as? BrushStyle })
        // As it is now: its colour or ink may have changed since it was drawn.
        // Written on up close, its ink changes while it is shown.
        val id = if (spine) BagInk.spineOf(b.book.id) else b.book.id
        var bytes = contents.labelBytes(id); var now = contents.label(id)
        fun label(): LabelInk { contents.labelBytes(id).let { if (it !== bytes) { bytes = it; now = LabelInk.decode(it) } }; return now }
        var working = false
        val local = { x: Float, y: Float -> floatArrayOf(x, y) }
        val ink = DecorBoard.Ink(meshes, { _, _ -> DecorBoard.Spot(id, if (spine) label().toObject(1f, 1f, 2f, 2f) else BookArt.inkOn(label()), local) }) { owner, base, stroke, decor -> working = owner != null; face.setWorking(owner, base, stroke, decor) }
        return if (spine) DecorBoard.Wearer(id, DecorBoard.Kind.SPINE, BookArt.SPINE_W, h, RectF(0f, 14f, BookArt.SPINE_W, h - 14f), b.coverArgb, ink = ink) { c, k, d ->
                face.pxPerMm = k; BookArt.spine(c, b.wearing(b.label, b.decor, label(), contents.decorOn(id)), 0f, 0f, face, if (working) null else d)
            }
            else DecorBoard.Wearer(id, DecorBoard.Kind.COVER, BookArt.W, h, RectF(6.5f, 3f, BookArt.W - 1.5f, h - 3f), b.coverArgb, ink = ink) { c, k, d ->
                face.pxPerMm = k; BookArt.front(c, b.wearing(label(), contents.decorOn(id)), 0f, 0f, face, if (working) null else d)
            }
    }

    internal fun decorateBook(b: BookCover, spine: Boolean) = openDecorBoard(boardFor(b, spine))

    /**
     * CREATE-11: [b], just bound, closed and up close with a pen in hand to write its name.
     * [onLeft] runs when its board goes, whether anything was put on it or not.
     */
    fun finishBook(b: BookCover, onLeft: () -> Unit) {
        val board = openDecorBoard(boardFor(b, spine = false), finishing = if (b.book.kind == BookKind.NOTEBOOK) "notebook" else "Bible")
        if (board == null) onLeft() else afterBoard = onLeft
    }
    private var afterBoard: (() -> Unit)? = null

    internal fun decorateFlap(): DecorBoard? {
        satchelPicker?.dismiss()
        val h = CoverFlap.H; val face = BagFace(styleOf, BagInkArt(meshes) { styleOf(it) as? BrushStyle }); var working = false
        return openDecorBoard(DecorBoard.Wearer(contents.bag, DecorBoard.Kind.FLAP, CoverFlap.W, h, RectF(3f, 3f, CoverFlap.W - 3f, h - 3f), satchelLook().argb,
            covered = { x, y -> CoverFlap.onBuckle(x, y - h) || CoverFlap.slotAt(x, y - h) in contents.quickSlots.indices },
            ink = DecorBoard.Ink(meshes, { _, _ -> DecorBoard.Spot(contents.bag, CoverFlap.inkOn(CoverFlap.label(contents))) { x, y -> floatArrayOf(x, y) } }) { owner, base, stroke, decor -> working = owner != null; face.setWorking(owner, base, stroke, decor) }) { c, k, d ->
            face.pxPerMm = k
            c.save(); c.translate(0f, h)
            CoverFlap.draw(c, contents.quickSlots, satchelLook(), styleOf, label = CoverFlap.label(contents), face = face,
                things = Triple(contents.bag, if (working) face.shown(contents.bag, contents.decorOn(contents.bag)) else d, k))
            c.restore()
        })
    }

    /** Every book in the bag. */
    private fun allBooks(): List<BookCover> = desk?.let { it.covers() + it.notebooks() } ?: emptyList()

    /** The books on [divider] and where (BAG-02, BAG-18), the topmost last. */
    internal fun booksOn(divider: Id?): List<BagBook> = if (divider == null) emptyList() else BagBook.on(contents, divider, allBooks())

    /** Puts [b] at [to], perhaps on another divider or [spineOut]; the books round it stay as they are. */
    internal fun placeBook(b: BagBook, to: Place, spineOut: Boolean? = null) =
        workshop.placeBook(b.id, to, (booksOn(b.place.divider) + booksOn(to.divider)).map { it.id to it.place }, spineOut)

    /** Moves [b] to a clear spot on [divider], turned as it was. */
    private fun bookToDivider(b: BagBook, divider: Id) {
        val w = b.wMm.toDouble(); val h = BookArt.H.toDouble()
        val spot = BookRow.freeOn(contents, divider, BagBook.standing(b.cover), allBooks().map(BagBook::standing), h, FACE_W)
        placeBook(b, onFace(Arrange.turnedAbout(spot, w, h, b.place.rotDeg), w, h))
    }

    /** [p] pushed back inside the divider's edges, for something [w] by [h] turned as it is. */
    private fun onFace(p: Place, w: Double, h: Double): Place {
        val b = Arrange.turnedBox(p.xMm, p.yMm, w, h, p.rotDeg)
        return p.copy(xMm = p.xMm + maxOf(0.0, -b.minX) - maxOf(0.0, b.maxX - FACE_W), yMm = p.yMm + maxOf(0.0, -b.minY) - maxOf(0.0, b.maxY - FACE_H))
    }

    /** Turns [b] to [deg] about its middle (its menu's quarter turn). */
    internal fun turnBook(b: BagBook, deg: Float) {
        val w = b.wMm.toDouble(); val h = BookArt.H.toDouble()
        placeBook(b, onFace(Arrange.turnedAbout(b.place, w, h, deg), w, h))
    }

    internal fun decorateDivider(d: Divider): DecorBoard? {
        val face = BagFace(styleOf, BagInkArt(meshes) { styleOf(it) as? BrushStyle }).also { it.prints = prints }; val books = booksOn(d.id)
        if (divider != d.id) divider = d.id
        openContainer = null
        var on: Id? = null
        return openDecorBoard(DecorBoard.Wearer(BagInk.faceOf(d.id), DecorBoard.Kind.FACE, FACE_W.toFloat(), FACE_H.toFloat(), RectF(4f, 4f, FACE_W.toFloat() - 4f, FACE_H.toFloat() - 4f), d.argb, TAB_H.toFloat(),
            covered = { x, y -> face.itemAt(contents, d.id, x, y) != null || face.containerAt(contents, d.id, null, x, y) != null || books.any { it.contains(x, y) } },
            // What stands on it is written on here just as on the open bag: tabs, covers, pockets and name tapes.
            ink = DecorBoard.Ink(meshes, { x, y -> table.wearerAt(x, y)?.let { DecorBoard.Spot(it.owner, it.base, it.local) } }) { owner, base, stroke, decor -> on = owner; face.setWorking(owner, base, stroke, decor) }) { c, k, laid ->
            face.pxPerMm = k; face.things = if (on == BagInk.faceOf(d.id)) null else laid; face.draw(c, contents, d.id, books = books)
        })
    }

    /** The satchel and the whole bag, over whatever is decorated up close or drawn. */
    private val bagAtHand by lazy {
        BagAtHand.Bag({ contents }, styleOf, BagInkArt(meshes) { styleOf(it) as? BrushStyle }, satchelLook, leftHanded, { divider },
            { desk?.let { it.covers() + it.notebooks() }.orEmpty() }, eraser, prints, onCollection, fingersWrite)
    }

    /** Brings a part of the bag up close to decorate it. */
    private fun openDecorBoard(on: DecorBoard.Wearer, finishing: String? = null): DecorBoard? {
        val kit = DecorArt.kit ?: return null
        closeDecorBoard()
        return DecorBoard(context, kit, workshop, on, bagAtHand, pictures, heldTool().takeIf { decorating }, finishing) { closeDecorBoard() }.also { v ->
            decorBoard = v; v.elevation = Ui.dp(context, 30f)
            // The worktable's own padding keeps clear of the bars; the board covers all of it.
            clipToPadding = false
            addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(-paddingLeft, -paddingTop, -paddingRight, -paddingBottom) })
            v.requestApplyInsets()
        }
    }

    fun closeDecorBoard() {
        decorBoard?.let { b ->
            b.finishTyping(); removeView(b)
            // The tool in hand up close stays in hand on the open bag.
            if (decorating && contents.item(b.inHand.stationery.id) != null) hold(b.inHand.stationery.id)
        }
        decorBoard = null; table.refresh(); afterBoard?.let { afterBoard = null; it() }
    }

    /** A short note over the worktable, for a drop that can't happen (a full loop, the eraser's slot). */
    private fun note(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    /** The front of holder [id] on this divider that can be written on, in face millimetres, for checks. */
    internal fun front(id: Id): RectF? = contents.container(id)?.let { table.face.front(contents, it, id == openContainer) }

    /** A stylus line across the worktable through face points (millimetres), for checks. */
    internal fun penOnTable(pointsMm: List<FloatArray>, eraser: Boolean = false, finger: Boolean = false) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (eraser) MotionEvent.TOOL_TYPE_ERASER else if (finger) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        pointsMm.forEachIndexed { i, mm ->
            val v = table.toView(mm[0], mm[1])
            val c = MotionEvent.PointerCoords().apply { x = v[0]; y = v[1]; pressure = 0.6f; size = 0.01f }
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; pointsMm.size - 1 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0).also { table.dispatchTouchEvent(it); it.recycle() }
        }
    }
    private val listener: () -> Unit = { post {
        // The divider shown can be gone: thrown away, or its making undone. Back to the one before it.
        fun live(id: Id?) = id?.takeIf { contents.divider(it)?.trashedAt == null && contents.divider(it) != null }
        divider = live(divider) ?: live(before) ?: contents.liveDividers.firstOrNull()?.id
        if (openContainer?.let { c -> contents.containersOn(divider ?: return@let null).none { it.container.id == c } } != false) openContainer = null
        ruler.refresh(); table.refresh() } }

    init {
        isClickable = true
        // The table runs on under Android's bars; without this the page showed there.
        setBackgroundColor(Ui.palette.table)
        addView(table, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(ruler.overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ruler.over(table, hovers = false)
        val gap = Ui.dp(context, 10f).toInt()
        val make = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Ui.iconPill(context, IconDrawable.Icon.UNDO, "Undo") { workshop.undo() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
            addView(Ui.iconPill(context, IconDrawable.Icon.REDO, "Redo") { workshop.redo() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap * 4 })
            // One "Make new" button opens a card of everything that can be made, grouped (owner,
            // 2026-12-19: a row of make buttons won't scale as stationery types are added).
            makePill = Ui.iconTextPill(context, IconDrawable.Icon.MAKE, "Make new") { openMakeCard() }
            addView(makePill)
            decoratePill = Ui.iconTextPill(context, IconDrawable.Icon.EDIT, "Decorate") { setDecorating(!decorating) }
            addView(decoratePill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        }
        make.elevation = Ui.dp(context, 4f)
        addView(make, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = gap * 2 })
        // Decorate mode (owner, 2026-12-19): while it is on, finger or pen draws on the bag with the
        // tool picked in the quick-slot strip and nothing moves; off, the workshop arranges as before.
        decorateHint = TextView(context).apply {
            typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); gravity = Gravity.CENTER
            text = "Tap a tool, then write, tape or stick on the bag, its pockets, tabs and covers, as on a page. Nothing moves until you tap Decorate again."
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.pill) }
            val p = Ui.dp(context, 8f).toInt(); setPadding(p * 2, p, p * 2, p); visibility = GONE; elevation = Ui.dp(context, 4f)
        }
        // On an upright screen it is narrower, to stay clear of Settings, the guide and Done in the corner.
        val clear = resources.displayMetrics.widthPixels - 2 * Ui.dp(context, 248f).toInt()
        addView(decorateHint, LayoutParams(minOf(Ui.dp(context, 560f).toInt(), clear), LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = gap * 3 })
        // BAG-17: the satchel's material, colour and name come from tapping its buckle on the flap
        // (owner, 2026-12-20: a separate satchel button did the same thing twice).
        // UX-10, CTRL-01/02, ENG-09: rare, screen-wide choices live on one settings card, in words.
        settingsPill = Ui.iconPill(context, IconDrawable.Icon.SETTINGS, "Settings") { openSettings() }
        AppGraph.get(context).backups.markIfNeeded(settingsPill)
        val leave = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; clipToPadding = false; clipChildren = false
            addView(settingsPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
            onHelp?.let { help -> addView(Ui.iconPill(context, IconDrawable.Icon.HELP, "Help guide") { help() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap }) }
            addView(Ui.donePill(context) { onClose() })
        }
        addView(leave, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = gap * 3; rightMargin = gap * 2 })
        workshop.addListener(listener)
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
    }


    /** The open settings card, if any. */
    internal var settings: PopupWindow? = null
    /** The open menu of a tool, holder, book or divider (UX-15; tests). */
    internal var menuShown: PopupWindow? = null
        private set

    fun openSettings() {
        settings?.dismiss()
        settings = SettingsCard.show(settingsPill, SettingsCard(context, Ui.themeChoice(context), leftHanded,
            onTheme = { settings?.dismiss(); onThemeChoice(it) },
            onHand = { settings?.dismiss(); onHandChoice(it) },
            onCrashLogs = { settings?.dismiss(); CrashLogView.open(context) },
            onTestBible = desk?.covers()?.let { cs -> (cs.firstOrNull { it.open } ?: cs.firstOrNull())?.book }?.let { b -> { settings?.dismiss(); confirmTestBible(b); Unit } }, storage = pictures?.storage,
            backup = AppGraph.get(context).backups.sentence() to { settings?.dismiss(); (context as? MainActivity)?.showBackups(); Unit }))
    }

    /** A finger drag across the worktable between two face points (millimetres), for checks; a second finger turns what is lifted by [turnDeg]. */
    internal fun dragOnTable(fromMm: FloatArray, toMm: FloatArray, turnDeg: Float = 0f) {
        val a = table.toView(fromMm[0], fromMm[1]); val b = table.toView(toMm[0], toMm[1])
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float, dt: Long) = MotionEvent.obtain(t, t + dt, action, x, y, 0).also { table.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, a[0], a[1], 0)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, a[0] + (b[0] - a[0]) * i / 12f, a[1] + (b[1] - a[1]) * i / 12f, i * 16L)
        if (turnDeg != 0f) {
            val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val far = Ui.dp(context, 150f)
            fun two(action: Int, deg: Float, dt: Long) {
                val r = Math.toRadians(deg.toDouble())
                val at = arrayOf(MotionEvent.PointerCoords().apply { x = b[0]; y = b[1] }, MotionEvent.PointerCoords().apply { x = b[0] + far * Math.cos(r).toFloat(); y = b[1] + far * Math.sin(r).toFloat() })
                MotionEvent.obtain(t, t + dt, action, 2, props, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).also { table.dispatchTouchEvent(it); it.recycle() }
            }
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            two(MotionEvent.ACTION_POINTER_DOWN or second, 0f, 200)
            for (i in 1..6) two(MotionEvent.ACTION_MOVE, turnDeg * i / 6f, 200 + i * 2L)
            two(MotionEvent.ACTION_POINTER_UP or second, turnDeg, 214)
        }
        send(MotionEvent.ACTION_UP, b[0], b[1], 220)
    }

    /** Opens a tool's menu as a tap on it does (tests). */
    internal fun openItemMenu(id: Id) {
        val item = contents.item(id) ?: return
        val p = table.toView(item.place.xMm.toFloat() + 4f, item.place.yMm.toFloat() + 20f)
        table.itemMenu(id, p[0], p[1])
    }

    /** What deleting a divider with [things] and [books] on it asks first (BAG-03). Books are never thrown away with it. */
    internal fun deleteDividerWords(things: Int, books: Int): String {
        val stay = if (books == 0) "" else if (books == 1) " The book on it stays in your bag, on another divider." else " The $books books on it stay in your bag, on another divider."
        return when (things) {
            0 -> "Move this divider to the wastebasket?"
            1 -> "Move this divider and the 1 thing on it to the wastebasket?"
            else -> "Move this divider and the $things things on it to the wastebasket?"
        } + stay
    }

    /** Whether [d]'s tab picture stays as it is: the books standing on it are found by it. */
    private fun pictureKept(d: Divider) = d.icon == "book" || (d.icon == "notebook" && booksOn(d.id).isNotEmpty())

    /** Opens the current divider's colour and tab-picture card (as its menu does). */
    internal fun openDividerStyle() {
        val d = divider?.let(contents::divider) ?: return
        val p = table.toView((FACE_W - BagFace.TAB_W).toFloat() * d.tabX, 0f)
        table.pickStyle(p[0], p[1], DIVIDER_COLOURS, d.argb, if (pictureKept(d)) null else TabIcons.CHOICES, d.icon,
            onIcon = { i -> workshop.restyleDivider(d.id, icon = i) }) { c -> workshop.restyleDivider(d.id, argb = c) }
    }

    /** The open colour/picture picker card, if any. */
    internal var stylePicker: PopupWindow? = null

    /** The open satchel picker, if any (BAG-17). */
    internal var satchelPicker: PopupWindow? = null
        private set

    /** CREATE-07: the next cover colour for a bound Bible. */
    fun nextCover(b: BookCover) {
        val colours = BindingWorkshop.COVER_COLOURS
        desk?.restyleCover(b.book.id, coverArgb = colours[(colours.indexOf(b.coverArgb) + 1).mod(colours.size)])
    }

    fun openSatchelPicker() {
        // BAG-17: the flap's drawn label identifies the bag; it is written from the same picker.
        satchelPicker?.dismiss()
        // Hung from the buckle it belongs to.
        val at = table.toView(CoverFlap.STAR_W / 2f, HINGE + 9f)
        val origin = IntArray(2).also(table::getLocationOnScreen)
        satchelPicker = SatchelPicker.showAt(this, origin[0] + at[0].toInt() - Ui.dp(context, 16f).toInt(), origin[1] + at[1].toInt(), satchelLook(), onSatchelLook, onDecorateFlap = if (pictures == null) null else ({ decorateFlap(); Unit }), onWriteFlap = ::writeOnFlap)
    }

    /** The bag's name goes on the label strip, until something is written straight on the flap: then more goes there with the same pens, so nothing written is lost. */
    internal fun writeOnFlap() {
        val ink = CoverFlap.label(contents)
        if (ink.space == LabelInk.Space.OBJECT && ink.hasInk) decorateFlap()?.startWriting() else openLabelPad(workshop.bag, satchelLook().argb)
    }

    fun release() { afterBoard = null; workshop.removeListener(listener); settings?.dismiss(); makeCard?.dismiss(); stylePicker?.dismiss(); closeLabelPad(); closeDecorBoard(); closeBench(); closeWastebasket(); satchelPicker?.dismiss() }

    /** The open label writing pad (TOOL-05, BAG-02, BAG-17), if any. */
    var labelPad: LabelPad? = null
        private set

    /** Opens the label strip for [owner] (a divider, a tool or the bag's flap) over the worktable. */
    fun openLabelPad(owner: Id, surfaceArgb: Int): LabelPad {
        closeLabelPad()
        satchelPicker?.dismiss()
        // The pad writes strip labels; ink written straight on the thing starts over here.
        return LabelPad(context, contents.label(owner).takeIf { it.space == LabelInk.Space.STRIP } ?: LabelInk.EMPTY, surfaceArgb, contents.swatches,
            onDone = { workshop.setLabel(owner, it); closeLabelPad() }, onCancel = { closeLabelPad() }).also {
            it.elevation = Ui.dp(context, 30f)
            labelPad = it
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); it.requestApplyInsets()
        }
    }

    fun closeLabelPad() { labelPad?.let { removeView(it) }; labelPad = null; table.invalidate() }

    /** Back: the label pad, the bench or the wastebasket first, then the workshop (Back priority list). */
    fun back(): Boolean {
        makeCard?.let { it.dismiss(); return true }
        decorBoard?.let { if (!it.back()) closeDecorBoard(); return true }
        if (table.zoom > 1f) { table.resetZoom(); return true }
        if (decorating) { setDecorating(false); return true }
        if (labelPad != null) { closeLabelPad(); return true }
        cutting?.let { if (!it.back()) closeBench(); return true }
        if (stickerDesk?.back() == true) return true
        if (onBench != null) { closeBench(); return true }
        if (wastebasket != null) { closeWastebasket(); return true }
        return false
    }

    /** Something drawn over the worktable that Back closes first. */
    val overlayOpen get() = makeCard != null || decorBoard != null || table.zoom > 1f || decorating || labelPad != null || onBench != null || wastebasket != null

    var wastebasket: WastebasketView? = null
        private set

    /** The worktable bin opens the wastebasket (WU-18). */
    fun openWastebasket(): WastebasketView = wastebasket ?: WastebasketView(context, workshop, styleOf, desk) { closeWastebasket() }.also {
        it.elevation = Ui.dp(context, 24f)
        wastebasket = it
        addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); it.requestApplyInsets()
    }

    fun closeWastebasket() { wastebasket?.let { it.release(); removeView(it) }; wastebasket = null; table.invalidate() }

    /** A new tool starts as a copy of the first of its kind, at a free spot on this divider. */
    fun makeTool(tool: ToolType): Id? {
        val d = divider ?: return null
        val base = contents.inkTools().firstOrNull { it.stationery.tool == tool }?.stationery?.style?.let(styleOf) as? BrushStyle ?: when (tool) {
            ToolType.PEN -> BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f)
            ToolType.PENCIL -> BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f, hardness = 0.5f, grain = 0.6f)
            ToolType.HIGHLIGHTER -> BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4.5f, nib = Nib.RECTANGLE)
            else -> BrushStyle(ToolType.WAX, 0xFFE98FA8.toInt(), 2.5f, grain = 0.5f)
        }
        val id = workshop.create(tool, base, freeSpot(d, tool))
        openBench(id)
        return id
    }

    /** A heading stencil (NOTE-07): no ink and nothing to set, so no bench. */
    fun makeStencil(): Id? {
        val d = divider ?: return null
        return workshop.create(ToolType.HEADING, null, freeSpot(d, ToolType.HEADING))
    }

    /** Another pair of tweezers (OBJECT-06): like the stencil, nothing to set. */
    fun makeTweezers(): Id? {
        val d = divider ?: return null
        return workshop.create(ToolType.TWEEZERS, null, freeSpot(d, ToolType.TWEEZERS))
    }

    fun openBench(item: Id) {
        val it = contents.item(item) ?: return
        val style = it.stationery.style ?: return
        if (it.stationery.keepsake != null) return // locked for good (TOOL-06)
        val desk = pictures
        if (it.stationery.tool == ToolType.LETTERING) {
            if (desk == null || styleOf(style) !is LetterStyle) return
            closeBench()
            letterBench = show(LetterBench(context, workshop, item, meshes, desk.art.letters, { styleOf(it) as? LetterStyle }, firstPen(), testPapers) { closeBench() })
            return
        }
        if (it.stationery.tool == ToolType.RULER) {
            closeBench()
            rulerBench = show(RulerBench(context, workshop, item, meshes, { styleOf(it) as? RulerStyle }, firstPen(), testPapers) { closeBench() })
            return
        }
        if (it.stationery.tool in SHEET_TOOLS) {
            if (desk == null || styleOf(style) !is Sheet) return
            closeBench()
            padBench = show(PadBench(context, workshop, item, meshes, desk, { styleOf(it) as? Sheet }, firstPen(), testPapers, keepsakeOffer(item)) { closeBench() })
            return
        }
        closeBench()
        bench = show(BenchView(context, workshop, item, meshes, { styleOf(it) as? BrushStyle }, testPapers, keepsakeOffer(item)) { closeBench() })
    }

    // ---- Keepsakes (TOOL-06, TAG-05) ----

    private fun keepsakeOffer(id: Id): (() -> Unit)? =
        if (contents.item(id)?.stationery?.tool in KEEPSAKE_TOOLS) ({ confirmKeepsake(id) }) else null

    /** TOOL-06: says what a Keepsake is and that it is for good, then makes it one. */
    internal fun confirmKeepsake(id: Id): AlertDialog? {
        val tool = contents.item(id)?.stationery?.tool ?: return null
        val many = tool == ToolType.STICKY_NOTE
        val it = if (many) "them" else "it"
        return AlertDialog.Builder(context).setTitle("Make ${if (many) "these sticky notes" else "this " + tool.title().replaceFirstChar { c -> c.lowercase() }} a Keepsake?")
            .setMessage("A Keepsake collects every place you use $it. ${if (many) "They get" else "It gets"} a clipping pocket in your bag, and tapping the pocket shows all those places together, whichever book they are in.\n\n" +
                "This is permanent. ${if (many) "They stay" else "It stays"} exactly as ${if (many) "they are" else "it is"} now and can't be changed again. Only what you add from now on is collected, not marks you have already made.\n\n" +
                "To try another look later, duplicate $it: the copy is an ordinary one you can edit.")
            .setPositiveButton("Make it a Keepsake") { _, _ -> makeKeepsake(id) }.setNegativeButton("Not yet", null).show()
    }

    /** Locks [id] and shows it in its new pocket. Returns the Keepsake's id. */
    internal fun makeKeepsake(id: Id): Id? {
        val item = contents.item(id) ?: return null
        closeBench()
        val made = workshop.makeKeepsake(id, pocketSpot(item), KeepsakeArt.paperFor(item.stationery.style?.let(styleOf))) ?: return null
        openContainer = null
        divider = contents.container(made)?.place?.divider ?: divider
        note("It has its own clipping pocket now. Tap the pocket to see where you used it.")
        return made
    }

    /** The clearest place for [item]'s pocket on its divider, as near the tool as it can be. */
    private fun pocketSpot(item: BagContents.Item): Place {
        val d = item.place.divider
        val (w, h) = KeepsakeArt.size(item.stationery.tool)
        val taken = contents.containersOn(d).map { face0.bounds(contents, it, false) } + contents.itemsOn(d).filter { it.stationery.id != item.stationery.id }.map { o ->
            val s = ToolArt.size(o.stationery.tool)
            val b = Arrange.turnedBox(o.place.xMm, o.place.yMm, s.widthMm.toDouble(), s.lengthMm.toDouble(), o.place.rotDeg)
            RectF(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat())
        }
        val home = item.place.container?.let(contents::container)?.let { face0.bounds(contents, it, false) }
        val x0 = (home?.left ?: item.place.xMm.toFloat()) - w / 2; val y0 = home?.top ?: item.place.yMm.toFloat()
        fun covered(x: Float, y: Float) = taken.sumOf { b -> (maxOf(0f, minOf(x + w + 2f, b.right) - maxOf(x - 2f, b.left)) * maxOf(0f, minOf(y + h, b.bottom) - maxOf(y, b.top))).toDouble() }
        var best = x0.coerceIn(BagFace.EDGE, FACE_W.toFloat() - BagFace.EDGE - w) to y0.coerceIn(BagFace.EDGE, FACE_H.toFloat() - BagFace.EDGE - h); var cost = Double.MAX_VALUE
        var y = BagFace.EDGE + 4f
        while (y <= FACE_H - BagFace.EDGE - h) {
            var x = BagFace.EDGE + 2f
            while (x <= FACE_W - BagFace.EDGE - w) {
                // Covering nothing matters most, then staying close to where the tool was.
                val c = covered(x, y) * 1000 + hypot((x - x0).toDouble(), (y - y0).toDouble())
                if (c < cost) { cost = c; best = x to y }
                x += 4f
            }
            y += 4f
        }
        return Place(d, best.first.toDouble(), best.second.toDouble())
    }

    /** What the pockets show changed (their clippings were counted). */
    fun refreshPrints() = table.refresh()

    private fun <V : View> show(v: V): V { v.elevation = Ui.dp(context, 24f); addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); v.requestApplyInsets(); return v }

    /** What writes on the bench's scratch sheet when it is a pad that is being made. */
    private fun firstPen(): BrushStyle = contents.inkTools().firstOrNull { it.stationery.tool == ToolType.PEN }?.stationery?.style?.let(styleOf) as? BrushStyle ?: BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f)

    fun closeBench() {
        listOfNotNull(bench, padBench, letterBench, rulerBench, stickerDesk, cutting).forEach { removeView(it) }
        bench = null; padBench = null; letterBench = null; rulerBench = null; stickerDesk = null; cutting = null
        table.invalidate()
    }

    // ---- Paper and stickers (Section 9.2) ----

    /** A new pad, a copy of the first of its kind, on the bench ready to change. */
    internal fun makePad(tool: ToolType): Id? {
        val d = divider ?: return null
        val base = contents.items.firstOrNull { it.stationery.tool == tool && it.stationery.trashedAt == null }?.stationery?.style?.let(styleOf) as? Sheet
            ?: when (tool) { ToolType.STICKY_NOTE -> StarterBag.STICKY; ToolType.TAPE -> StarterBag.TAPES.first(); else -> StarterBag.PAPERS }
        val id = workshop.create(tool, base, freeSpot(d, tool))
        // A new roll goes on the ring when one is open.
        if (tool == ToolType.TAPE) openContainer?.let { workshop.putIn(id, it) }
        return id.also { openBench(it) }
    }

    /** A new lettering style, a copy of the first one, in the open type case or the bag's first, on the bench ready to change. */
    internal fun makeLetters(): Id? {
        val d = divider ?: return null
        val base = contents.items.firstOrNull { it.stationery.tool == ToolType.LETTERING && it.stationery.trashedAt == null }?.stationery?.style?.let(styleOf) as? LetterStyle ?: StarterBag.LETTERS.first()
        val id = workshop.create(ToolType.LETTERING, base, freeSpot(d, ToolType.LETTERING))
        openContainer?.let { workshop.putIn(id, it) }
        return id.also { openBench(it) }
    }

    /** A new ruler, wooden to begin with, on the bench ready to change. */
    internal fun makeRuler(): Id? {
        val d = divider ?: return null
        return workshop.create(ToolType.RULER, RulerStyle(), freeSpot(d, ToolType.RULER)).also { openBench(it) }
    }

    /** Puts a new sticker in the open sticker book, or the bag's first, shows it there, and opens its bench. */
    private fun keepSticker(sheet: Sheet) {
        val d = divider ?: return
        val id = workshop.keepSticker(sheet, freeSpot(d, ToolType.STICKER), openContainer)
        contents.item(id)?.place?.let { p ->
            if (p.divider != divider) divider = p.divider
            p.container?.let { openContainer = it; table.face.showInBook(contents, it, id) }
        }
        openBench(id)
    }

    /** Draws a sticker with the bag's own pens. */
    internal fun drawSticker() {
        val desk = pictures ?: return
        closeBench()
        stickerDesk = show(StickerDesk(context, bagAtHand, meshes, onMade = { drawn, size ->
            desk.keep(drawn) { p -> desk.outline(p) { rings -> closeBench(); keepSticker(Sheet(cutTo(p, Contour.outside(rings), size).copy(borderMm = 1.5), size)) } }
        }, onCancel = { closeBench() }))
    }

    /** Makes a sticker of a picture: one with clear parts is cut round what is solid, any can be cropped, shaped or traced. */
    internal fun makePictureSticker() {
        val desk = pictures ?: return
        desk.pick { p -> desk.outline(p) { rings -> cutSticker(p, rings) } }
    }

    private fun cutSticker(p: Picture, rings: List<DoubleArray>) {
        val desk = pictures ?: return
        val k = STICKER_MM / maxOf(p.widthPx, p.heightPx); val size = MmSize(maxOf(Sheet.MIN_MM, p.widthPx * k), maxOf(Sheet.MIN_MM, p.heightPx * k))
        closeBench()
        cutting = show(LookCard(context, "Cut your sticker", size, cutTo(p, rings, size), 1f, CutShape.entries, canCrop = true, contents.swatches,
            draw = { c, look, px, _ -> desk.art.drawPiece(c, Sheet(look, size), SurfaceKind.STICKER, desk.bag, px) },
            onDone = { look -> closeBench(); keepSticker(Sheet(look, size)) }, onClose = { closeBench() }))
    }

    /** Picture [p] at [size], cut along [rings] (in shares of it) when it has clear parts. */
    private fun cutTo(p: Picture, rings: List<DoubleArray>, size: MmSize): ObjectLook {
        val cut = rings.map { r -> DoubleArray(r.size) { i -> r[i] * if (i % 2 == 0) size.width else size.height } }
        return if (cut.isEmpty()) ObjectLook(picture = p.hash)
        else ObjectLook(picture = p.hash, shape = CutShape.FREE, cut = Outline(cut))
    }

    /** The open "Make new" card, if any: laid over the worktable above the button, closed by tapping outside it. */
    internal var makeCard: Shown? = null
        private set

    inner class Shown(private val catcher: View) {
        internal val view: View get() = catcher
        fun dismiss() { removeView(catcher); if (makeCard === this) makeCard = null } }

    fun openMakeCard() {
        makeCard?.dismiss()
        val groups = listOfNotNull(
            MakeCard.Group("Writing tools", listOf(
                MakeCard.Entry(MakeIcon.Tool(ToolType.PEN), "Pen") { makeTool(ToolType.PEN) },
                MakeCard.Entry(MakeIcon.Tool(ToolType.PENCIL), "Pencil") { makeTool(ToolType.PENCIL) },
                MakeCard.Entry(MakeIcon.Tool(ToolType.HIGHLIGHTER), "Highlighter") { makeTool(ToolType.HIGHLIGHTER) },
                MakeCard.Entry(MakeIcon.Tool(ToolType.WAX), "Wax pencil") { makeTool(ToolType.WAX) },
                MakeCard.Entry(MakeIcon.Tool(ToolType.HEADING), "Heading stencil") { makeStencil() },
                MakeCard.Entry(MakeIcon.Tool(ToolType.TWEEZERS), "Tweezers") { makeTweezers() },
                MakeCard.Entry(MakeIcon.Tool(ToolType.RULER), "Ruler") { makeRuler() },
            )),
            MakeCard.Group("Paper, stickers and tape", listOf(
                MakeCard.Entry(MakeIcon.Piece(ToolType.STICKY_NOTE, StarterBag.STICKY), "Sticky notes") { makePad(ToolType.STICKY_NOTE) },
                MakeCard.Entry(MakeIcon.Piece(ToolType.SCRAP, StarterBag.PAPERS), "Paper pad") { makePad(ToolType.SCRAP) },
                MakeCard.Entry(MakeIcon.StickerBook, "Sticker book") { makeContainer(ContainerKind.STICKER_BOOK) },
                MakeCard.Entry(MakeIcon.DrawSticker, "Drawn sticker") { drawSticker() },
                MakeCard.Entry(MakeIcon.PictureSticker, "Picture sticker") { makePictureSticker() },
                MakeCard.Entry(MakeIcon.Piece(ToolType.TAPE, StarterBag.TAPES[1]), "Roll of tape") { makePad(ToolType.TAPE) },
                MakeCard.Entry(MakeIcon.TapeRing, "Tape ring") { makeContainer(ContainerKind.TAPE_RING) },
            )).takeIf { pictures != null },
            MakeCard.Group("Lettering", listOf(
                MakeCard.Entry(MakeIcon.Letters(StarterBag.LETTERS.first()), "Lettering style") { makeLetters() },
                MakeCard.Entry(MakeIcon.TypeCase, "Type case") { makeContainer(ContainerKind.TYPE_CASE) },
            )).takeIf { pictures != null },
            MakeCard.Group("Holders", listOf(
                MakeCard.Entry(MakeIcon.Pouch, "Pouch") { makeContainer(ContainerKind.POUCH) },
                MakeCard.Entry(MakeIcon.PenRoll, "Pen roll") { makeContainer(ContainerKind.PEN_ROLL) },
                // Owner (2026-12-20): holders so pens and things look properly held.
                MakeCard.Entry(MakeIcon.Pocket, "Pocket") { makeContainer(ContainerKind.POCKET) },
                MakeCard.Entry(MakeIcon.Loop, "Loop") { makeContainer(ContainerKind.LOOP) },
            )),
            // Book creation is reached from the same worktable (BAG-15, WU-17).
            MakeCard.Group("Books", listOf(
                MakeCard.Entry(MakeIcon.Bible, "Bible") { onNewBible() },
                MakeCard.Entry(MakeIcon.Notebook, "Notebook") { onNewNotebook() },
            )),
        )
        val card = MakeCard(context, groups) { makeCard?.dismiss() }.apply { isClickable = true }
        val catcher = FrameLayout(context).apply {
            isClickable = true; elevation = Ui.dp(context, 20f)
            addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = (this@WorkshopView.height - this@WorkshopView.paddingBottom - (makePill.parent as View).top).coerceAtLeast(0) + Ui.dp(context, 10f).toInt()
            })
        }
        val shown = Shown(catcher)
        catcher.setOnClickListener { shown.dismiss() }
        makeCard = shown
        addView(catcher, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Turns a loose tool to [deg] (its menu's quarter turn), for checks. */
    internal fun turnTool(id: Id, deg: Float) = table.turn(id, deg)

    /** The worktable's zoom, 1 for the whole bag. */
    val zoom get() = table.zoom
    internal fun zoomTo(z: Float, mx: Float, my: Float) = table.zoomForTest(z, mx, my)

    /** Redraws the Bibles on the book divider after one is deleted or restored. */
    fun invalidateBooks() = table.invalidate()

    /** What a screen reader finds on the worktable (test hook). */
    internal val spoken get() = table.spoken
    internal val tableView: View get() = table

    /** The "+" tab: a new, empty divider, shown at once. */
    internal fun addDivider() {
        before = divider
        divider = workshop.addDivider(DIVIDER_COLOURS[contents.liveDividers.size % DIVIDER_COLOURS.size], "star"); openContainer = null
    }

    fun showDivider(id: Id) { divider = id; openContainer = null; table.invalidate() }

    /** A new pouch or pen roll at a free spot on this divider, opened so it can be filled. */
    fun makeContainer(kind: ContainerKind): Id? {
        val d = divider ?: return null
        val (material, argb) = when (kind) {
            ContainerKind.PEN_ROLL -> "leather" to 0xFF8B5A2B.toInt()
            ContainerKind.LOOP -> "leather" to 0xFF5A3A22.toInt()
            ContainerKind.POCKET -> "canvas" to 0xFF8C6E52.toInt()
            ContainerKind.POUCH -> "canvas" to 0xFF6E8FA8.toInt()
            ContainerKind.STICKER_BOOK -> "cloth" to 0xFFB4637A.toInt()
            ContainerKind.TAPE_RING -> "leather" to 0xFF8A5B3C.toInt()
            ContainerKind.KEEPSAKE -> return null // only made with its Keepsake
            ContainerKind.TYPE_CASE -> "wood" to 0xFF9A6B42.toInt()
        }
        val taken = contents.containersOn(d).size
        val id = workshop.addContainer(kind, material, argb, Place(d, 150.0 - taken * 12.0, 20.0 + taken * 10.0))
        // A pouch or roll opens so it can be filled; pockets and loops are always open.
        if (!kind.alwaysOpen) openContainer = id
        return id
    }

    private fun freeSpot(d: Id, tool: ToolType): Place {
        val w = ToolArt.size(tool)
        val taken = contents.itemsOn(d)
        val boxes = contents.containersOn(d).map { face0.bounds(contents, it, false) } + booksOn(d).map { it.box }
        for (row in 0 until 3) for (col in 0 until 20) {
            val x = 20.0 + col * 20.0; val y = 20.0 + row * 112.0
            if (x + w.widthMm > FACE_W) break
            if (x - w.widthMm / 2 < 6) continue
            // Pads are wider than pens, so each keeps its own room.
            if (taken.none { val o = ToolArt.size(it.stationery.tool); abs(it.place.xMm - x) < maxOf(16f, (w.widthMm + o.widthMm) / 2 + 2f) && it.place.yMm < y + maxOf(60f, w.lengthMm) && y < it.place.yMm + maxOf(60f, o.lengthMm) } &&
                boxes.none { x + w.widthMm / 2 > it.left && x - w.widthMm / 2 < it.right && y + w.lengthMm > it.top && y < it.bottom }) return Place(d, x, y)
        }
        return Place(d, FACE_W / 2, FACE_H / 3)
    }

    private val face0 = BagFace(styleOf)

    companion object {
        fun ContainerKind.label() = when (this) { ContainerKind.PEN_ROLL -> "pen roll"; ContainerKind.STICKER_BOOK -> "sticker book"; ContainerKind.TAPE_RING -> "tape ring"; ContainerKind.TYPE_CASE -> "type case"; ContainerKind.POCKET -> "pocket"; ContainerKind.LOOP -> "loop"; ContainerKind.POUCH -> "pouch"; ContainerKind.KEEPSAKE -> "clipping pocket" }
        const val FACE_W = BagFace.FACE_W
        const val FACE_H = BagFace.FACE_H
        const val TAB_H = BagFace.TAB_H
        /** The gap between the cover flap's lower edge and the tab row, room for the tips. */
        const val GAP = OpenBagView.GAP
        /** The cover flap's lower edge, in face millimetres. */
        val HINGE = -TAB_H.toFloat() - GAP
        /** Room beside the bag for the tool in hand while decorating, in face millimetres. */
        const val SIDE_MM = OpenBagView.SIDE_MM
        /** The longest side of a sticker as it is first cut from a picture. */
        const val STICKER_MM = 45.0
        /** How far the worktable zooms in. */
        const val MAX_ZOOM = 4f
        /** A tap of the pen this soon after a line on the same thing is a dot. */
        const val DOT_MS = 1500L
        /** How near, in dp on screen, a dragged thing must come to line up with another. */
        const val SNAP_PX = 6f
    }

    /** The worktable, the open bag's current divider face, its tabs, the tools, the wastebasket. */
    private inner class TableView : View(context) {
        private val wood = Paint().apply { color = Ui.palette.table }
        private val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val face = BagFace(styleOf, BagInkArt(meshes) { styleOf(it) as? BrushStyle }).apply { editPills = true; prints = this@WorkshopView.prints }
        /** Screen pixels per face millimetre. */
        val scale get() = k
        private var k = 1f; private var fx = 0f; private var fy = 0f
        private var bin = RectF()
        private var dragging: Id? = null
        private var dragDx = 0f; private var dragDy = 0f; private var dragX = 0f; private var dragY = 0f
        private var downX = 0f; private var downY = 0f; private var moved = false
        private var overBin = false
        /** The Keepsake pressed in its pocket: dragging takes the whole pocket along, a tap is on the tool. */
        private var pressedKeepsake: Id? = null
        /** A divider tab held to slide it along the top edge (owner, 2026-12-18: hold and drag). */
        private var tabDrag: Divider? = null
        /** The books on this divider as last drawn, and the one pressed or carried. */
        private var books: List<BagBook> = emptyList()
        private var pressedBook: BagBook? = null
        private fun book(id: Id?) = pressedBook?.takeIf { it.id == id }
        /** The cover flap in screen pixels, for drops and taps (BAG-06). */
        val strip = RectF()
        /** Each filled quick slot's cell in face millimetres (flap's own y), from the last draw. */
        val slotRects = ArrayList<Pair<RectF, BagContents.Item>>()
        /** The quick slot a tool is being dragged over, lit as the drop target. */
        private var dropSlot = -1

        /** The worktable's own zoom (1 = the whole bag) and pan in pixels (owner, 2026-12-20: zoom in to write small). */
        var zoom = 1f
            private set
        private var panX = 0f; private var panY = 0f
        private var k0 = 1f; private var fx0 = 0f; private var fy0 = 0f
        /** Two fingers: pinching the worktable, or turning the lifted tool. [swallow] eats the rest of a gesture. */
        private var pinching = false; private var twisting = false; private var swallow = false
        private var span0 = 1f; private var zoom0 = 1f; private var focusMx = 0f; private var focusMy = 0f
        private var angle0 = 0f; private var rot0 = 0f; private var v0x = 0f; private var v0y = 0f
        /** The lifted tool's turn while it is dragged, in degrees. */
        private var dragRot = 0f
        /** The gentle pull lining the lifted thing up with its neighbours, in face millimetres, and its guides. */
        private var snapDx = 0.0; private var snapDy = 0.0
        private var guides: List<Arrange.Guide> = emptyList()
        /** Everything but the lifted thing, kept as one picture while dragging. */
        private val still = StillScene("worktable")
        /** The worktable under a line being written, which alone is drawn again for each point. */
        private val written = StillScene("written on", picture = false)
        /** An open holder's edit pill pressed, waiting for the finger to lift. */
        private var pillTap: Id? = null
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.35f; color = 0xCCFFF3D6.toInt(); pathEffect = DashPathEffect(floatArrayOf(1.6f, 1.2f), 0f) }

        /** The contents changed: the still picture must be drawn again. */
        fun refresh() { still.invalidate(); written.invalidate(); invalidate() }

        private fun layoutFace() {
            val top = -HINGE + CoverFlap.H
            val totalH = top + FACE_H.toFloat()
            k0 = min(width * 0.86f / (FACE_W.toFloat() + 2 * SIDE_MM), height * 0.74f / totalH)
            fx0 = (width - FACE_W.toFloat() * k0) / 2
            fy0 = (height - totalH * k0) / 2 + top * k0
            k = k0 * zoom; fx = fx0 * zoom + panX; fy = fy0 * zoom + panY
            strip.set(fx, fy + (HINGE - CoverFlap.H) * k, fx + FACE_W.toFloat() * k, fy + (HINGE + CoverFlap.POKE + CoverFlap.RAISE) * k)
            val b = 30f * k0
            bin.set(width - b * 1.6f, height - b * 1.9f, width - b * 0.6f, height - b * 0.6f)
        }

        /** Zooms to [z] keeping the face point ([mx], [my]) under the screen point ([sx], [sy]). */
        private fun zoomAbout(z: Float, mx: Float, my: Float, sx: Float, sy: Float) {
            zoom = z.coerceIn(1f, MAX_ZOOM)
            if (zoom <= 1.001f) { zoom = 1f; panX = 0f; panY = 0f; return }
            panX = sx - zoom * (fx0 + mx * k0); panY = sy - zoom * (fy0 + my * k0)
            // Keep some of the bag on screen.
            val cx = (fx0 + FACE_W.toFloat() / 2 * k0) * zoom; val cy = (fy0 + FACE_H.toFloat() / 2 * k0) * zoom
            panX = panX.coerceIn(-cx + width * 0.1f, width * 0.9f - cx)
            panY = panY.coerceIn(-cy + height * 0.1f, height * 0.9f - cy)
        }

        /** Back to the whole bag. */
        fun resetZoom() { zoom = 1f; panX = 0f; panY = 0f; refresh() }

        /** For checks: zoom by [z] about the face point ([mx], [my]), which stays where it is on screen. */
        internal fun zoomForTest(z: Float, mx: Float, my: Float) { layoutFace(); val s = toView(mx, my); zoomAbout(z, mx, my, s[0], s[1]); refresh() }

        /** The quick slot under a face point, or -1 off the flap. */
        private fun flapSlotAt(mx: Float, my: Float) = CoverFlap.slotAt(mx, my - HINGE)

        /** The worktable for screen readers: the flap, the tabs, what lies on the divider and the wastebasket. */
        internal val spoken = SpokenParts(this) {
            layoutFace()
            val out = ArrayList<SpokenParts.Part>()
            fun view(r: RectF) = RectF(fx + r.left * k, fy + r.top * k, fx + r.right * k, fy + r.bottom * k)
            out += SpokenParts.Part("buckle", "The bag's look and name", view(CoverFlap.starRect().apply { offset(0f, HINGE) }))
            for ((r, it) in slotRects) out += SpokenParts.Part("slot" to it.stationery.id, BagWords.tool(it, it.stationery.style?.let(styleOf)) + ", on the flap", view(RectF(r).apply { offset(0f, HINGE) }))
            out += BagWords.face(contents, face, divider, openContainer, books, styleOf, held.takeIf { decorating }, addTab = true, ::view)
            out += SpokenParts.Part("bin", "Wastebasket", RectF(bin))
            out
        }

        override fun onDraw(canvas: Canvas) {
            spoken.drawn()
            layoutFace()
            face.pxPerMm = k
            // A tap never lifts the picture: only a real drag does (owner, 2026-12-20: tapping a
            // slotted pen to edit it flashed the whole pen).
            val lifted = dragging?.takeIf { moved }
            if (writing != null || tape.strip != null) { written.draw(canvas, width, height) { drawScene(it, null) }; drawBin(canvas); drawStripPulled(canvas); return }
            if (lifted == null) { still.release(); drawScene(canvas, null); drawBin(canvas); return }
            still.draw(canvas, width, height) { drawScene(it, lifted) }
            canvas.save(); canvas.translate(fx, fy); canvas.scale(k, k)
            if (dropSlot >= 0) { canvas.save(); canvas.translate(0f, HINGE); CoverFlap.dropHighlight(canvas, dropSlot); canvas.restore() }
            for (g in guides) if (g.vertical) canvas.drawLine(g.atMm.toFloat(), -4f, g.atMm.toFloat(), FACE_H.toFloat() + 4f, guidePaint)
                else canvas.drawLine(-4f, g.atMm.toFloat(), FACE_W.toFloat() + 4f, g.atMm.toFloat(), guidePaint)
            canvas.restore()
            drawBin(canvas)
            canvas.save(); canvas.translate(fx, fy); canvas.scale(k, k)
            val mx = ((dragX - fx) / k - dragDx + snapDx).toFloat(); val my = ((dragY - fy) / k - dragDy + snapDy).toFloat()
            contents.item(lifted)?.let { face.drawItem(canvas, it.stationery.tool, it.stationery.style, mx, my, dragRot, true, contents.label(lifted), lifted) }
            contents.container(lifted)?.let { face.drawLifted(canvas, contents, it, lifted == openContainer, mx, my) }
            book(lifted)?.let { b -> b.draw(canvas, face, b.place.copy(xMm = mx.toDouble(), yMm = my.toDouble(), rotDeg = dragRot), lifted = true) }
            canvas.restore()
        }

        /** The worktable, the bag face, its flap and books: everything except the lifted [skip]. */
        private fun drawScene(canvas: Canvas, skip: Id?) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wood)
            canvas.save(); canvas.translate(fx, fy); canvas.scale(k, k)
            // While decorating, the tool in hand is out beside the bag and faded in its home spot.
            val inHand = if (decorating) heldTool() else null
            face.ghosts = setOfNotNull(inHand?.stationery?.id, ruler.id)
            books = booksOn(divider)
            face.draw(canvas, contents, divider, skip = skip, addTab = true, open = openContainer, books = books)
            drawStrip(canvas, skip)
            if (inHand != null) {
                val s = ToolArt.size(inHand.stationery.tool)
                CoverFlap.drawActive(canvas, inHand, styleOf, FACE_W.toFloat() + 6f + s.widthMm / 2, HINGE - CoverFlap.H + s.lengthMm)
            }
            canvas.restore()
        }

        /**
         * The satchel's cover flap with the quick slots, above the tab row as on the open bag in
         * study (BAG-06; owner, 2026-12-20): drag tools in and out of its loops, or along it. Its
         * buckle fastens the bag and opens the satchel picker.
         */
        private fun drawStrip(canvas: Canvas, skip: Id?) {
            canvas.save(); canvas.translate(0f, HINGE)
            slotRects.clear()
            slotRects += CoverFlap.draw(canvas, contents.quickSlots, satchelLook(), styleOf, ghost = if (decorating) heldTool()?.stationery?.id else null, out = ruler.id,
                skip = skip, dropAt = -1, label = CoverFlap.label(contents), things = Triple(contents.bag, DecorArt.decor(contents.bag, contents.decorOn(contents.bag)), k), face = face)
            canvas.restore()
        }

        /** SAFE-15: the lid lifts as something is dragged toward the bin, fully open over it. */
        private fun lidOpen(): Float {
            if (dragging == null || !moved) return 0f
            if (overBin) return 1f
            val d = hypot(dragX - bin.centerX(), dragY - bin.centerY())
            return (1f - (d - bin.width()) / (bin.width() * 5f)).coerceIn(0f, 0.8f)
        }

        /** A woven wicker wastebasket, tapering to its base, with a lid that lifts (SAFE-15). */
        private fun drawBin(canvas: Canvas) {
            val open = lidOpen()
            val base = if (overBin) 0xFF8C6A42.toInt() else 0xFFB08A5A.toInt()
            val inset = bin.width() * 0.12f
            val body = Path().apply {
                moveTo(bin.left, bin.top); lineTo(bin.right, bin.top); lineTo(bin.right - inset, bin.bottom); lineTo(bin.left + inset, bin.bottom); close()
            }
            canvas.drawPath(Path(body).apply { offset(3f, 4f) }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 })
            bagPaint.color = base; canvas.drawPath(body, bagPaint)
            canvas.save(); canvas.clipPath(body)
            // Weave: alternating darker bands, and slats that lean with the taper.
            val rows = 7; val rh = bin.height() / rows
            for (i in 0 until rows) {
                bagPaint.color = if (i % 2 == 0) ToolArt.mix(base, 0xFF000000.toInt(), 0.12f) else ToolArt.mix(base, 0xFFFFFFFF.toInt(), 0.1f)
                canvas.drawRect(bin.left, bin.top + i * rh, bin.right, bin.top + i * rh + rh * 0.55f, bagPaint)
            }
            bagPaint.color = 0x33000000; bagPaint.strokeWidth = 2f
            for (k in 1 until 6) {
                val t = k / 6f
                canvas.drawLine(bin.left + bin.width() * t, bin.top, bin.left + inset + (bin.width() - 2 * inset) * t, bin.bottom, bagPaint)
            }
            canvas.restore()
            // Rim and lid.
            val lift = 10f * open
            canvas.save(); canvas.rotate(-30f * open, bin.left, bin.top)
            bagPaint.color = ToolArt.mix(base, 0xFF000000.toInt(), 0.25f)
            canvas.drawRoundRect(RectF(bin.left - 5, bin.top - 9 - lift, bin.right + 5, bin.top - lift), 5f, 5f, bagPaint)
            bagPaint.color = ToolArt.mix(base, 0xFF000000.toInt(), 0.4f)
            canvas.drawRoundRect(RectF(bin.centerX() - 10, bin.top - 15 - lift, bin.centerX() + 10, bin.top - 8 - lift), 3f, 3f, bagPaint)
            canvas.restore()
        }

        private fun mxOf(x: Float) = (x - fx) / k
        private fun myOf(y: Float) = (y - fy) / k
        private fun tabAt(x: Float, y: Float): Any? = face.tabAt(contents, mxOf(x), myOf(y), addTab = true)

        override fun dispatchHoverEvent(e: MotionEvent): Boolean { if (decorating) ruler.overlay.hover(e); return super.dispatchHoverEvent(e) }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!replaying && twoFingers(e)) return true
            val mx = mxOf(e.x); val my = myOf(e.y)
            if (!replaying && (writing != null || e.actionMasked == MotionEvent.ACTION_DOWN && penWrites(e, mx, my))) { write(e); return true }
            if (decorating && !replaying && (tape.on != null || heldTool()?.stationery?.tool == ToolType.TAPE) && e.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER) { pullTape(e, mx, my); return true }
            if (decorating && !replaying && heldTool()?.stationery?.tool.isLaid()) {
                // Lettering and stickers aren't drawn with: a tap says where they go, or does what a tap always does here.
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
                if (e.actionMasked == MotionEvent.ACTION_UP && hypot(e.x - downX, e.y - downY) < Ui.dp(context, 12f)) replayTap(downX, downY, e.x, e.y, finger = e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER)
                return true
            }
            if (decorating && !replaying) {
                if (e.actionMasked == MotionEvent.ACTION_UP) toolUnder(mx, my)?.let(::takeUp)
                return true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; moved = false; dragX = e.x; dragY = e.y
                    snapDx = 0.0; snapDy = 0.0; guides = emptyList(); dragRot = 0f; pillTap = null; pressedKeepsake = null; pressedBook = null
                    // Every move is delivered as it happens rather than batched per frame, so the
                    // lifted thing keeps up with the finger.
                    requestUnbufferedDispatch(e)
                    val open = face.containerAt(contents, divider, openContainer, mx, my)?.takeIf { it.container.id == openContainer }
                    val inOpen = face.itemInOpen(contents, divider, openContainer, mx, my)
                    val slot = flapSlotAt(mx, my).takeIf { it >= 0 && my < HINGE + CoverFlap.POKE + CoverFlap.RAISE + 2f }
                    when {
                        // The open pouch or roll's edit pill: its menu, on lifting.
                        openContainer != null && face.onEditPill(contents, divider, openContainer, mx, my) -> pillTap = openContainer
                        // A tool lifted out of its loop on the cover flap.
                        slot != null && slot < contents.quickSlots.size -> {
                            val it = contents.quickSlots[slot]
                            dragging = it.stationery.id; dragDx = mx - CoverFlap.slotX(slot); dragDy = my - (HINGE + CoverFlap.toolTop(it))
                        }
                        slot != null -> {}
                        inOpen != null && workshop.pocketOf(inOpen.stationery.id) != null -> {
                            val h = workshop.pocketOf(inOpen.stationery.id)!!; val b = face.bounds(contents, h, true)
                            pressedKeepsake = inOpen.stationery.id; dragging = h.container.id; dragDx = mx - b.left; dragDy = my - b.top
                        }
                        inOpen != null -> {
                            val (sx, sy) = face.slotOf(contents, face.holderOf(contents, inOpen)!!, inOpen.stationery.id)!!
                            dragging = inOpen.stationery.id; dragDx = mx - sx; dragDy = my - sy
                        }
                        open != null -> { val b = face.bounds(contents, open, true); dragging = open.container.id; dragDx = mx - b.left; dragDy = my - b.top }
                        else -> face.itemAt(contents, divider, mx, my)?.let { dragging = it.stationery.id; dragDx = mx - it.place.xMm.toFloat(); dragDy = my - it.place.yMm.toFloat(); dragRot = it.place.rotDeg }
                            ?: face.containerAt(contents, divider, openContainer, mx, my)?.let { val b = face.bounds(contents, it, false); dragging = it.container.id; dragDx = mx - b.left; dragDy = my - b.top }
                            ?: face.bookAt(contents, divider, openContainer, books, mx, my)?.let { pressedBook = it; dragging = it.id; dragDx = mx - it.place.xMm.toFloat(); dragDy = my - it.place.yMm.toFloat(); dragRot = it.place.rotDeg }
                    }
                    tabDrag = if (dragging == null && pillTap == null) tabAt(e.x, e.y) as? Divider else null
                }
                MotionEvent.ACTION_MOVE -> if (dragging != null) {
                    if (abs(e.x - downX) + abs(e.y - downY) > 12) moved = true
                    dragX = e.x; dragY = e.y; overBin = moved && bin.contains(e.x, e.y)
                    val slotNow = if (moved && (contents.item(dragging!!) ?: contents.keepsake(dragging!!)) != null) flapSlotAt(mx, my).takeIf { my < HINGE + CoverFlap.POKE + 4f } ?: -1 else -1
                    // Dragging a tool or pouch up onto another divider's tab moves it to that divider.
                    val tabNow = if (moved) (tabAt(e.x, e.y) as? Divider)?.id?.takeIf { it != divider } else null
                    if (tabNow != face.hoverTab) { face.hoverTab = tabNow; still.invalidate() }
                    dropSlot = slotNow
                    alignLifted(mx, my)
                    invalidate()
                } else tabDrag?.let { t ->
                    if (abs(e.x - downX) > 12) moved = true
                    if (moved) { face.tabOverride = t.id to (t.tabX + (e.x - downX) / k / (FACE_W - BagFace.TAB_W).toFloat()).coerceIn(0f, TabRow.LAST); invalidate() }
                }
                MotionEvent.ACTION_UP -> {
                    val slid = tabDrag; tabDrag = null
                    val slidTo = face.tabOverride
                    if (slid != null && moved && slidTo != null) {
                        workshop.restyleDivider(slid.id, tabX = slidTo.second)
                        face.tabOverride = null; invalidate(); return true
                    }
                    face.tabOverride = null
                    val pill = pillTap; pillTap = null
                    val id = dragging; dragging = null; dropSlot = -1
                    if (pill != null) { if (face.onEditPill(contents, divider, openContainer, mx, my)) containerMenu(pill, e.x, e.y) }
                    else if (id != null && moved) drop(id, e.x, e.y, mx + snapDx.toFloat(), my + snapDy.toFloat())
                    else if (id != null && contents.container(id) != null) {
                        // A tap opens or closes a pouch or roll in place (its menu is on the edit pill,
                        // owner 2026-12-20); pockets and loops never close, so a tap gives their menu.
                        when {
                            pressedKeepsake != null -> itemMenu(pressedKeepsake!!, e.x, e.y)
                            contents.container(id)!!.container.kind.alwaysOpen -> containerMenu(id, e.x, e.y)
                            id == openContainer && face.leafAt(contents, divider, openContainer, mx, my) -> refresh()
                            id == openContainer -> openContainer = null
                            else -> openContainer = id
                        }
                    } else if (id != null && book(id) != null) bookMenu(book(id)!!, e.x, e.y)
                    else if (id != null) itemMenu(id, e.x, e.y)
                    else if (bin.contains(e.x, e.y)) openWastebasket()
                    // The buckle fastens the bag: its look and name.
                    else if (!moved && CoverFlap.onBuckle(mx, my - HINGE)) openSatchelPicker()
                    else if (!moved && strip.contains(e.x, e.y)) {}
                    else when (val t = tabAt(e.x, e.y)) {
                        "+" -> addDivider()
                        is Divider -> if (t.id == divider) dividerMenu(t, e.x, e.y) else { divider = t.id; openContainer = null }
                        else -> openContainer = null
                    }
                    endLift()
                }
                MotionEvent.ACTION_CANCEL -> { dragging = null; pillTap = null; dropSlot = -1; tabDrag = null; face.tabOverride = null; endLift() }
            }
            return true
        }

        private fun endLift() {
            overBin = false; face.hoverTab = null; guides = emptyList(); snapDx = 0.0; snapDy = 0.0; twisting = false
            still.release(); invalidate()
        }

        /**
         * A gentle pull lining the lifted tool or holder up with what else is on the face: tops,
         * centres and ends, and even gaps in a row (owner, 2026-12-20: slight, never eager). Not
         * while it is over a drop target (a loop, a holder, a tab, the bin).
         */
        private fun alignLifted(mx: Float, my: Float) {
            val id = dragging ?: return
            val d = divider ?: return
            val was = guides.isNotEmpty()
            snapDx = 0.0; snapDy = 0.0; guides = emptyList()
            if (!moved || overBin || dropSlot >= 0 || face.hoverTab != null) return
            val left = (mx - dragDx).toDouble(); val top = (my - dragDy).toDouble()
            val item = contents.item(id)
            val holder = contents.container(id)
            val box = when {
                item != null -> {
                    if (face.containerAt(contents, d, openContainer, mx, my)?.takeIf { it.container.id != item.place.container || contents.inQuickSlot(id) } != null) return
                    val s = ToolArt.size(item.stationery.tool)
                    Arrange.turnedBox(left, top, s.widthMm.toDouble(), s.lengthMm.toDouble(), dragRot)
                }
                book(id) != null -> Arrange.turnedBox(left, top, book(id)!!.wMm.toDouble(), BookArt.H.toDouble(), dragRot)
                holder != null -> face.bounds(contents, holder, id == openContainer).let { b -> MmRect(left, top, left + b.width(), top + b.height()) }
                else -> return
            }
            val others = ArrayList<MmRect>()
            for (o in contents.itemsOn(d)) if (o.stationery.id != id) {
                val s = ToolArt.size(o.stationery.tool)
                others += Arrange.turnedBox(o.place.xMm, o.place.yMm, s.widthMm.toDouble(), s.lengthMm.toDouble(), o.place.rotDeg)
            }
            for (h in contents.containersOn(d)) if (h.container.id != id) face.bounds(contents, h, h.container.id == openContainer).let { b ->
                others += MmRect(b.left.toDouble(), b.top.toDouble(), b.right.toDouble(), b.bottom.toDouble())
            }
            for (b in books) if (b.id != id) others += Arrange.turnedBox(b.place.xMm, b.place.yMm, b.wMm.toDouble(), BookArt.H.toDouble(), b.place.rotDeg)
            // About a fingertip's wobble on screen, and never more than 2.5 mm.
            val pull = (SNAP_PX * resources.displayMetrics.density / k).toDouble().coerceAtMost(2.5)
            val snap = Arrange.snap(box, others, pull)
            snapDx = snap.dx; snapDy = snap.dy; guides = snap.guides
            if (!was && guides.isNotEmpty()) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        /**
         * A second finger: while a loose tool or a book is lifted, the two fingers turn it about the first
         * (with a gentle pull to upright and sideways); otherwise they pinch and pan the
         * worktable (owner, 2026-12-20). A finger stroke being drawn is dropped for the pinch;
         * a pen stroke carries on (the second touch is the hand). Returns whether it took [e].
         */
        private fun twoFingers(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { swallow = false; pinching = false; twisting = false; return false }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.pointerCount != 2 || pinching || twisting) return true
                    if (writing != null && e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) return false
                    val id = dragging
                    val item = id?.let(contents::item)
                    if (!decorating && (item != null && item.stationery.tool != ToolType.ERASER || book(id) != null)) {
                        twisting = true; moved = true
                        angle0 = angleOf(e); rot0 = dragRot; v0x = -dragDx; v0y = -dragDy
                        return true
                    }
                    if (writing != null) { writer.cancel(); endWriting() }
                    if (tape.on != null) endTape()
                    dragging = null; tabDrag = null; face.tabOverride = null; pillTap = null; dropSlot = -1; endLift()
                    pinching = true
                    layoutFace()
                    val fxs = (e.getX(0) + e.getX(1)) / 2; val fys = (e.getY(0) + e.getY(1)) / 2
                    span0 = spanOf(e).coerceAtLeast(1f); zoom0 = zoom; focusMx = mxOf(fxs); focusMy = myOf(fys)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pinching && e.pointerCount >= 2) {
                        val fxs = (e.getX(0) + e.getX(1)) / 2; val fys = (e.getY(0) + e.getY(1)) / 2
                        zoomAbout(zoom0 * spanOf(e) / span0, focusMx, focusMy, fxs, fys)
                        refresh(); return true
                    }
                    if (twisting && e.pointerCount >= 2) {
                        val rot = Arrange.snapAngle(rot0 + (angleOf(e) - angle0))
                        if (rot != dragRot && rot % 90f == 0f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        // Turn the tool about the first finger: its place swings round with it.
                        val a = Math.toRadians((rot - rot0).toDouble()); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
                        dragDx = -(v0x * c - v0y * s); dragDy = -(v0x * s + v0y * c); dragRot = rot
                        dragX = e.getX(0); dragY = e.getY(0)
                        alignLifted(mxOf(dragX), myOf(dragY)); invalidate()
                        return true
                    }
                    return swallow || pinching
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (twisting) {
                        twisting = false
                        // The dragging finger lifted first: drop the tool where it is.
                        if (e.actionIndex == 0) {
                            val id = dragging; dragging = null; dropSlot = -1
                            if (id != null) drop(id, e.getX(0), e.getY(0), mxOf(e.getX(0)) + snapDx.toFloat(), myOf(e.getY(0)) + snapDy.toFloat())
                            endLift(); swallow = true
                        }
                        return true
                    }
                    if (pinching) { pinching = false; swallow = true }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swallow || pinching) { swallow = false; pinching = false; if (zoom < 1.05f) resetZoom(); return true }
                    return false
                }
            }
            return swallow
        }

        private fun spanOf(e: MotionEvent) = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))
        private fun angleOf(e: MotionEvent) = Math.toDegrees(atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()

        /** The tool under a face point: in a quick slot, in a holder that shows its tools, or loose. */
        fun toolUnder(mx: Float, my: Float): BagContents.Item? {
            flapSlotAt(mx, my).takeIf { it >= 0 && my < HINGE + CoverFlap.POKE + CoverFlap.RAISE + 2f }?.let { return contents.quickSlots.getOrNull(it) }
            return face.itemInOpen(contents, divider, openContainer, mx, my) ?: face.itemAt(contents, divider, mx, my)
        }

        /**
         * Something on the bag that takes ink: its wearer id, its ink as object ink, and how a
         * face point maps into its own millimetres (owner, 2026-12-19: use stationery on the bag
         * the same way as on a page; the pen writes, fingers arrange).
         */
        inner class Wearer(val owner: Id, val base: LabelInk, val local: (Float, Float) -> FloatArray)

        fun wearerAt(mx: Float, my: Float): Wearer? {
            (face.tabAt(contents, mx, my, addTab = false) as? Divider)?.let { d ->
                val x0 = (FACE_W - BagFace.TAB_W).toFloat() * d.tabX
                return Wearer(d.id, contents.label(d.id).toObject(1.5f, 1f, BagFace.TAB_W.toFloat() - 1.5f, BagFace.TAB_H.toFloat() + 1f)) { x, y -> floatArrayOf(x - x0, y + BagFace.TAB_H.toFloat()) }
            }
            face.bookAt(contents, divider, openContainer, books, mx, my)?.let { at ->
                val b = at.cover
                if (b.spineOut) return Wearer(BagInk.spineOf(b.book.id), b.spineLabel.toObject(1f, 1f, 2f, 2f), at::local)
                return Wearer(b.book.id, BookArt.inkOn(b.label), at::local)
            }
            val open = face.itemInOpen(contents, divider, openContainer, mx, my)
            val item = open ?: face.itemAt(contents, divider, mx, my)
            if (item != null) {
                val label = contents.label(item.stationery.id)
                if (label.space == LabelInk.Space.OBJECT || !label.isEmpty) {
                    val (x0, y0, rot) = if (open != null) face.slotOf(contents, face.holderOf(contents, open)!!, item.stationery.id)!!.let { Triple(it.first, it.second, 0f) }
                        else Triple(item.place.xMm.toFloat(), item.place.yMm.toFloat(), item.place.rotDeg)
                    val toLocal = { x: Float, y: Float ->
                        val a = Math.toRadians(-rot.toDouble()); val dx = x - x0; val dy = y - y0
                        floatArrayOf((dx * Math.cos(a) - dy * Math.sin(a)).toFloat(), (dx * Math.sin(a) + dy * Math.cos(a)).toFloat())
                    }
                    val p = toLocal(mx, my)
                    if (face.tapeRect(item.stationery.tool).contains(p[0], p[1])) {
                        val sz = ToolArt.size(item.stationery.tool)
                        val len = sz.lengthMm * 0.34f - 1.2f; val thick = sz.widthMm * 0.92f - 0.8f; val cy = sz.lengthMm * 0.46f + sz.lengthMm * 0.17f
                        return Wearer(item.stationery.id, label.toObject(-thick / 2, cy - len / 2, thick / 2, cy + len / 2, turned = true), toLocal)
                    }
                }
                // A tool without a name tape: ink goes on the face beneath it, hidden by the tool.
            }
            face.containerAt(contents, divider, openContainer, mx, my)?.let { h ->
                val on = face.front(contents, h, h.container.id == openContainer)
                if (on != null && on.contains(mx, my)) return Wearer(h.container.id, contents.label(h.container.id).toObject(0f, 0f, 1f, 1f)) { x, y -> floatArrayOf(x - on.left, y - on.top) }
            }
            val d = divider ?: return null
            if (mx !in 0f..FACE_W.toFloat() || my !in 0f..FACE_H.toFloat()) return null
            val faceOwner = BagInk.faceOf(d)
            return Wearer(faceOwner, contents.label(faceOwner).toObject(0f, 0f, 1f, 1f)) { x, y -> floatArrayOf(x, y) }
        }

        /** Something laid on the bag at a face point, brought up close with its handles out: true when there was something. */
        private fun reach(mx: Float, my: Float): Boolean {
            val a = acrossAt(mx, my) ?: return false
            if (face.containerAt(contents, divider, openContainer, mx, my) != null) return false
            val (x, y) = a.local(mx, my).map { it.toDouble() }
            val there = DecorArt.decor(a.id, contents.decorOn(a.id)).pieces.lastOrNull { p -> p.item.placement.toLocal(x, y).let { p.item.holds(it.x, it.y) } } ?: return false
            val book = a.book?.cover
            val board = if (book != null) decorateBook(book, book.spineOut) else if (my < 0f) decorateFlap() else divider?.let(contents::divider)?.let(::decorateDivider)
            board?.show(there.id)
            return board != null
        }

        /** What is laid on the bag up close instead of drawn on it here. */
        private fun ToolType?.isLaid() = this == ToolType.LETTERING || this in SHEET_TOOLS

        /** With lettering, a sticker, paper or tape in hand, takes it to the book, flap or divider tapped (BAG-19). */
        private fun layAt(mx: Float, my: Float): Boolean {
            if (heldTool()?.stationery?.tool == ToolType.TAPE) { if (acrossAt(mx, my) != null && face.containerAt(contents, divider, openContainer, mx, my) == null) { note("Pull the tape from where it starts to where it ends."); return true }; return false }
            val held = heldTool()?.takeIf { it.stationery.tool.isLaid() } ?: return false
            val style = held.stationery.style?.let(styleOf) ?: return false
            if (face.containerAt(contents, divider, openContainer, mx, my) != null) return false
            val book = face.bookAt(contents, divider, openContainer, books, mx, my)
            val (board, x, y) = when {
                book != null -> book.local(mx, my).let { Triple(decorateBook(book.cover, book.cover.spineOut), it[0], it[1]) }
                my in HINGE - CoverFlap.H..HINGE && mx in 0f..FACE_W.toFloat() -> Triple(decorateFlap(), mx, my - HINGE + CoverFlap.H)
                mx in 0f..FACE_W.toFloat() && my in 0f..FACE_H.toFloat() -> Triple(divider?.let(contents::divider)?.let(::decorateDivider), mx, my)
                else -> return false
            }
            // Once it is laid out and knows its size.
            board?.post {
                if (decorBoard !== board || board.editor != null) return@post
                if (style is LetterStyle) board.begin(x.toDouble(), y.toDouble(), style) else board.lay(held, x.toDouble(), y.toDouble())
            }
            return true
        }

        /** A part of the bag that tape is pulled across: its key and size, its colour, and the [book] it is or where it stands on the face. */
        private inner class Across(val id: Id, val widthMm: Float, val heightMm: Float, val argb: Int, val book: BagBook? = null, val top: Float = 0f) {
            /** A Keepsake counts only on a cover. */
            val cover get() = book != null && !book.cover.spineOut
            /** A face point in its own millimetres. */
            fun local(mx: Float, my: Float): FloatArray = book?.local(mx, my) ?: floatArrayOf(mx, my - top)
            /** Turns a canvas in face millimetres to its own. */
            fun into(canvas: Canvas) {
                if (book == null) { canvas.translate(0f, top); return }
                canvas.translate(book.place.xMm.toFloat(), book.place.yMm.toFloat()); canvas.rotate(book.place.rotDeg); canvas.translate(-widthMm / 2, 0f)
            }
        }

        private fun acrossAt(mx: Float, my: Float): Across? {
            books.lastOrNull { it.contains(mx, my) }?.let { b ->
                return Across(if (b.cover.spineOut) BagInk.spineOf(b.id) else b.id, b.wMm, BookArt.H, b.cover.coverArgb, b)
            }
            if (mx !in 0f..FACE_W.toFloat()) return null
            if (my in HINGE - CoverFlap.H..HINGE) return Across(contents.bag, CoverFlap.W, CoverFlap.H, satchelLook().argb, top = HINGE - CoverFlap.H)
            if (my !in 0f..FACE_H.toFloat()) return null
            val d = divider?.let(contents::divider) ?: return null
            return Across(BagInk.faceOf(d.id), FACE_W.toFloat(), FACE_H.toFloat(), d.argb)
        }

        private val tape = BagTape(this).also { it.ruled = { ruler.overlay.line != null } }
        private var across: Across? = null
        /** A pull that began on a holder, which takes no tape. */
        private var overHolder = false
        private val floating by lazy { DecorArt.kit?.let { Floating(it.objects, it.bag, it.meshes) { emptyList() } } }

        /** With a roll in hand, a strip is pulled straight across the bag, as over a page (BAG-19); a tap still turns tabs and picks tools. */
        private fun pullTape(e: MotionEvent, mx: Float, my: Float) {
            val a = across
            fun x() = a!!.local(mx, my)[0].toDouble()
            fun y() = a!!.local(mx, my)[1].toDouble()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; across = null; overHolder = false
                    requestUnbufferedDispatch(e)
                    val roll = heldTool()?.stationery?.style?.let(styleOf) as? Sheet ?: return
                    val on = acrossAt(mx, my) ?: return
                    if (face.containerAt(contents, divider, openContainer, mx, my) != null) { overHolder = true; return }
                    across = on; on.local(mx, my).let { tape.down(on.id, roll, on.widthMm, on.heightMm, it[0].toDouble(), it[1].toDouble()) }
                }
                MotionEvent.ACTION_MOVE -> if (a != null && (tape.strip != null || hypot(e.x - downX, e.y - downY) > Ui.dp(context, 12f))) { tape.move(x(), y()); invalidate() }
                MotionEvent.ACTION_UP -> {
                    val tapped = hypot(e.x - downX, e.y - downY) < Ui.dp(context, 12f)
                    if (tapped) { endTape(); replayTap(downX, downY, e.x, e.y, finger = e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) }
                    else if (a != null) { tape.up(x(), y())?.let { layTape(a, it) }; endTape() }
                    else if (overHolder) note("Tape sticks to the bag and to covers. Start beside the holder.")
                }
                MotionEvent.ACTION_CANCEL -> endTape()
            }
        }
        private fun endTape() { tape.cancel(); across = null; written.release(); invalidate() }

        /** Lays the strip [o] on top of what lies on [a], as one step, with a firm tick when it holds something down (OBJECT-11). */
        private fun layTape(a: Across, o: PlacedObject) {
            val there = DecorArt.decor(a.id, contents.decorOn(a.id)).pieces
            val top = (there.maxOfOrNull { Placed.stackValue(it.item.stackKey) } ?: 0L) + 1
            val laid = o.copy(surface = o.surface.copy(orderKey = Placed.stackKeyOf(top)), keepsake = heldTool()?.stationery?.keepsake.takeIf { a.cover })
            workshop.setDecor(a.id, Decor.of(there + Decor.Piece(laid)))
            if (Fastening(there.map { it.item } + laid).stuckTo(laid.id).size > 1) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }

        /** The strip being pulled, over the bag as it was. */
        private fun drawStripPulled(canvas: Canvas) {
            val a = across ?: return; val o = tape.strip ?: return
            canvas.save(); canvas.translate(fx, fy); canvas.scale(k, k); a.into(canvas); canvas.translate(o.xMm.toFloat(), o.yMm.toFloat()); canvas.rotate(o.rotDeg)
            floating?.draw(canvas, o, k, lifted = true, moving = true, BibleBinding.dark(a.argb), a.argb)
            canvas.restore()
        }

        private var writing: Wearer? = null
        private var writeT0 = 0L
        /** What was written on last and when, for the dot that follows. */
        private var wroteOn: Id? = null; private var wroteAt = 0L
        private var penDownX = 0f; private var penDownY = 0f
        private var replaying = false

        /**
         * Decorate mode writes and erases through the same pen pipeline as Bible pages and margin
         * sections (owner 2026-12-20): the same wet ink, the same eraser cutting strokes instead of
         * rubbing them out whole. Bag ink is still kept as label ink on the wearer.
         */
        private val bagLive = LiveInk(this, meshes, null)
        private val writer = PenWriter(null, null, null) { styleOf(it) as? BrushStyle ?: error("missing brush style $it") }

        private inner class BagTarget(val w: Wearer, pen: Pen?) : BagInkTarget(workshop, w.owner, w.base, bagLive, pen, cover = books.any { it.id == w.owner }) {
            override val pxPerMm get() = k
            // The wearer's own millimetres may be turned (a tool's name tape): three points fix the map.
            private val toLocal = Matrix().apply {
                val src = floatArrayOf(0f, 0f, 100f, 0f, 0f, 100f)
                val dst = FloatArray(6)
                for (i in 0 until 3) { val q = w.local(mxOf(src[i * 2]), myOf(src[i * 2 + 1])); dst[i * 2] = q[0]; dst[i * 2 + 1] = q[1] }
                setPolyToPoly(src, 0, dst, 0, 3)
            }
            override fun viewToSurface() = Matrix(toLocal)
            override fun eraserCursor(at: Triple<Float, Float, Float>?) { invalidate() }
            override fun show(base: LabelInk, stroke: Pair<LabelInk.Stroke, BrushStyle>?, decor: Decor?) {
                val same = stroke != null && decor == null && face.liveBase === base && face.live?.first == w.owner
                face.setWorking(w.owner, base, stroke, decor)
                if (same) face.moving.again() else written.invalidate()
                invalidate()
            }
            override fun ended() = endWriting()
        }

        /** Whether a tap at a face point does something here besides leaving a dot. */
        private fun tapActs(mx: Float, my: Float): Boolean {
            (face.tabAt(contents, mx, my, addTab = false) as? Divider)?.let { return it.id != divider }
            toolUnder(mx, my)?.let { return it.stationery.id != heldTool()?.stationery?.id }
            return face.containerAt(contents, divider, openContainer, mx, my)?.container?.kind?.alwaysOpen == false
        }

        private fun replayTap(x0: Float, y0: Float, x1: Float, y1: Float, finger: Boolean = false) {
            if (decorating) {
                // While decorating a tap only turns to another divider or opens or closes a holder.
                val mx = mxOf(x1); val my = myOf(y1)
                when (val t = face.tabAt(contents, mx, my, addTab = false)) {
                    is Divider -> { if (t.id != divider) { divider = t.id; openContainer = null }; invalidate(); return }
                }
                // A tap on any tool takes it in hand (owner, 2026-12-20).
                toolUnder(mx, my)?.let { takeUp(it); return }
                if (finger && reach(mx, my)) return
                if (layAt(mx, my)) return
                face.containerAt(contents, divider, openContainer, mx, my)?.takeIf { !it.container.kind.alwaysOpen }?.let { h -> openContainer = if (h.container.id == openContainer) null else h.container.id }
                return
            }
            replaying = true
            val t = SystemClock.uptimeMillis()
            MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y0, 0).also { onTouchEvent(it); it.recycle() }
            MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x1, y1, 0).also { onTouchEvent(it); it.recycle() }
            replaying = false
        }

        /** Whether this touch draws on the bag: Decorate mode on, a tool in hand, and something there to take ink. */
        private fun penWrites(e: MotionEvent, mx: Float, my: Float): Boolean {
            if (!decorating) return false
            val type = e.getToolType(0)
            if (heldTool()?.stationery?.tool.isLaid() && type != MotionEvent.TOOL_TYPE_ERASER) return false
            if (heldTool() == null && type != MotionEvent.TOOL_TYPE_ERASER) return false
            if (strip.contains(e.x, e.y) || bin.contains(e.x, e.y)) return false
            return wearerAt(mx, my) != null
        }

        private fun write(e: MotionEvent) {
            val mx = mxOf(e.x); val my = myOf(e.y)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val w = wearerAt(mx, my) ?: return
                    penDownX = e.x; penDownY = e.y; writeT0 = e.eventTime
                    val rubbing = e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || heldTool()?.stationery?.tool == ToolType.ERASER
                    val pen = heldTool()?.stationery?.let { s -> s.style?.let { id -> (styleOf(id) as? BrushStyle)?.let { Pen(it, id, s.keepsake) } } }
                    if (!writer.down(this, e, BagTarget(w, pen), pen, rubbing, eraser.px())) return
                    writing = w
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (writing != null) writer.move(e)
                MotionEvent.ACTION_UP -> if (writing != null) {
                    // A quick tap turns to another tab, takes a tool or opens a holder. The pen's leaves a
                    // dot anywhere else, and always just after a line there, as over an i.
                    val on = writing!!.owner; val finger = e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                    if (e.eventTime - writeT0 < 250 && hypot(e.x - penDownX, e.y - penDownY) < 1.5f * k &&
                        (finger || !(on == wroteOn && writeT0 - wroteAt < DOT_MS) && tapActs(mx, my))) {
                        writer.cancel(); endWriting(); replayTap(penDownX, penDownY, e.x, e.y, finger); return
                    }
                    writer.up(e); endWriting(); wroteOn = on; wroteAt = e.eventTime
                }
                MotionEvent.ACTION_CANCEL -> if (writing != null) { writer.up(e); endWriting() }
            }
        }

        private fun endWriting() { writing = null; face.setWorking(null, null, null); written.release(); face.moving.release(); invalidate() }

        /** A face point in this view's pixels. */
        fun toView(mx: Float, my: Float): FloatArray { layoutFace(); return floatArrayOf(fx + mx * k, fy + my * k) }

        private fun drop(id: Id, x: Float, y: Float, mx: Float, my: Float) {
            book(id)?.let { dropBook(it, x, y, mx, my); return }
            val holder = contents.container(id)
            // Pulled up to the cover flap, a pocket stays where it is and its Keepsake is clipped in (BAG-06).
            val kept = if (holder?.container?.kind == ContainerKind.KEEPSAKE) contents.keepsake(id) else null
            val dragged = contents.item(id)
            // Onto the cover flap: clipped into the quick slot there, or moved along it (BAG-06).
            val slot = flapSlotAt(mx, my).takeIf { my < HINGE + CoverFlap.POKE + 4f } ?: -1
            if ((dragged ?: kept) != null && slot >= 0) {
                if (!workshop.putInQuickSlot((dragged ?: kept)!!.stationery.id, slot) && !contents.inQuickSlot(id)) note("The quick slots are full, and the eraser always keeps its own.")
                return
            }
            // The eraser always keeps a quick slot (owner, 2026-12-20): anywhere else, it springs back.
            if (dragged?.stationery?.tool == ToolType.ERASER) { note("The eraser always stays in a quick slot."); return }
            if (bin.contains(x, y)) {
                if (holder == null || kept != null) workshop.trash(kept?.stationery?.id ?: id)
                else {
                    val n = contents.itemsIn(id).size
                    if (n == 0) workshop.trashContainer(id)
                    else AlertDialog.Builder(context).setMessage("Move this ${holder.container.kind.label()} and the $n things in it to the wastebasket?")
                        .setPositiveButton("Move to wastebasket") { _, _ -> workshop.trashContainer(id) }.setNegativeButton("Keep", null).show()
                }
                return
            }
            // A Keepsake out of its quick slot always goes home to its pocket (TAG-05).
            if (dragged != null && workshop.pocketOf(id) != null) {
                workshop.takeOutOfQuickSlot(id, dragged.place)
                if (dragged.place.divider != divider) note("It went back to its pocket on its own divider.")
                return
            }
            face.hoverTab?.let { to ->
                if (holder != null) workshop.move(id, holder.place.copy(divider = to))
                else contents.item(id)?.let { item ->
                    if (item.place.container != null) workshop.takeOut(id, Place(to, FACE_W / 2, 30.0))
                    else workshop.move(id, item.place.copy(divider = to))
                }
                return
            }
            if (holder != null) {
                val left = mx - dragDx; val top = my - dragDy
                val (px, py) = if (id == openContainer) face.placeForOpenAt(contents, holder, left, top) else left.toDouble() to top.toDouble()
                workshop.move(id, holder.place.copy(xMm = px.coerceIn(0.0, FACE_W - 20), yMm = py.coerceIn(0.0, FACE_H - 30)))
                return
            }
            val item = contents.item(id) ?: return
            val target = face.containerAt(contents, divider, openContainer, mx, my)
            val slotted = contents.inQuickSlot(id)
            if (target != null && (target.container.id != item.place.container || slotted)) {
                if (!workshop.putIn(id, target.container.id)) note(when {
                    target.container.kind == ContainerKind.KEEPSAKE -> "A clipping pocket only holds its own Keepsake."
                    target.container.kind == ContainerKind.STICKER_BOOK -> "The sticker book only holds stickers."
                    target.container.kind == ContainerKind.TYPE_CASE -> "The type case only holds lettering styles."
                    item.stationery.tool == ToolType.LETTERING -> "Lettering styles go in a type case. They can also lie on the divider or go in a quick slot."
                    target.container.kind == ContainerKind.TAPE_RING -> "The tape ring only holds rolls of tape."
                    item.stationery.tool == ToolType.TAPE -> "Rolls of tape go on a tape ring. They can also lie on the divider or go in a quick slot."
                    !target.container.kind.holds(item.stationery.tool) -> "That is too wide to go in there. It can lie on the divider or go in a quick slot."
                    else -> "A loop holds one tool."
                })
                return
            }
            if (target != null) return
            val s = ToolArt.size(item.stationery.tool)
            // Kept on the face, turned or not: its turned outline is pushed back inside the edges.
            var px = (mx - dragDx).toDouble(); var py = (my - dragDy).toDouble()
            val box = Arrange.turnedBox(px, py, s.widthMm.toDouble(), s.lengthMm.toDouble(), dragRot)
            px += maxOf(0.0, -box.minX) - maxOf(0.0, box.maxX - FACE_W)
            py += maxOf(0.0, -box.minY) - maxOf(0.0, box.minY - (FACE_H - 20.0))
            val d = divider ?: item.place.divider
            // Out of its loop on the flap, it lies on the face shown, turned as it was carried.
            if (slotted) workshop.takeOutOfQuickSlot(id, Place(d, px, py, dragRot))
            else if (item.place.container != null) workshop.takeOut(id, Place(item.place.divider, px, py, dragRot))
            else workshop.move(id, item.place.copy(xMm = px, yMm = py, rotDeg = dragRot))
        }

        /** Lets go of a carried book: on the bin it asks, on another tab it moves there, else it lies where it is (BAG-02). */
        private fun dropBook(b: BagBook, x: Float, y: Float, mx: Float, my: Float) {
            val to = face.hoverTab
            when {
                bin.contains(x, y) -> if (b.cover.book.kind == BookKind.NOTEBOOK) confirmTrashNotebook(b.cover.book) else confirmTrashBible(b.cover.book)
                to != null -> bookToDivider(b, to)
                else -> placeBook(b, onFace(b.place.copy(xMm = (mx - dragDx).toDouble(), yMm = (my - dragDy).toDouble(), rotDeg = dragRot), b.wMm.toDouble(), BookArt.H.toDouble()))
            }
        }

        fun pickStyle(x: Float, y: Float, colours: List<Int>, current: Int, icons: List<String>? = null, icon: String? = null,
                              onIcon: ((String) -> Unit)? = null, onColour: (Int) -> Unit) {
            stylePicker?.dismiss()
            val at = IntArray(2).also(this::getLocationOnScreen)
            stylePicker = StylePicker.show(this, at[0] + x - Ui.dp(context, 40f), at[1] + y + Ui.dp(context, 12f),
                StylePicker(context, colours, current, icons, icon, onColour = { c -> onColour(c); invalidate() }, onIcon = onIcon?.let { f -> { i: String -> f(i); invalidate() } }))
        }

        /** The shared menu (UX-15) beside the finger at ([x], [y]) on the worktable. */
        private fun menu(x: Float, y: Float, title: String, items: List<HoldMenu.Item>) {
            val r = Ui.dp(context, 26f)
            menuShown = HoldMenu.show(this@WorkshopView, RectF(x - r, y - r, x + r, y + r), title, items)
        }
        private fun item(icon: IconDrawable.Icon?, label: String, danger: Boolean = false, enabled: Boolean = true, act: () -> Unit) = HoldMenu.Item(icon, label, danger, enabled, act)

        private fun containerMenu(id: Id, x: Float, y: Float) {
            val h = contents.container(id) ?: return
            val kept = h.container.kind == ContainerKind.KEEPSAKE
            val colours = if (kept) POCKET_COLOURS else if (h.container.kind == ContainerKind.PEN_ROLL || h.container.kind == ContainerKind.LOOP || h.container.kind == ContainerKind.TAPE_RING) ROLL_COLOURS else if (h.container.kind == ContainerKind.TYPE_CASE) WOOD_COLOURS else if (h.container.kind == ContainerKind.STICKER_BOOK) BOOK_COLOURS else POUCH_COLOURS
            val items = ArrayList<HoldMenu.Item>()
            if (kept) items += item(IconDrawable.Icon.KEEPSAKE, "See its clippings") { onCollection(id) }
            if (!h.container.kind.alwaysOpen) items += item(IconDrawable.Icon.CLOSE, "Close it") { openContainer = null }
            items += item(IconDrawable.Icon.COLOUR, "Colour") { pickStyle(x, y, colours, h.container.argb) { c -> contents.container(id)?.let { workshop.restyleContainer(id, it.container.material, c) } } }
            if (h.container.kind == ContainerKind.POUCH) items += item(IconDrawable.Icon.FINISH, if (h.container.material == "mesh") "Make it canvas" else "Make it clear mesh") {
                workshop.restyleContainer(id, if (h.container.material == "mesh") "canvas" else "mesh", h.container.argb)
            }
            items += item(IconDrawable.Icon.THROW_AWAY, "Delete", danger = true) {
                val n = contents.itemsIn(id).size
                if (n == 0 || kept) workshop.trashContainer(id)
                else AlertDialog.Builder(context).setMessage("Move this ${h.container.kind.label()} and the $n things in it to the wastebasket?")
                    .setPositiveButton("Move to wastebasket") { _, _ -> workshop.trashContainer(id) }.setNegativeButton("Keep", null).show()
            }
            menu(x, y, (if (kept) contents.keepsake(id)?.stationery?.tool?.keepsakeTitle() else null) ?: h.container.kind.label().replaceFirstChar { it.uppercase() }, items)
        }

        internal fun itemMenu(id: Id, x: Float, y: Float) {
            val item = contents.item(id) ?: return
            val eraser = item.stationery.tool == ToolType.ERASER
            val inSlots = id in contents.quickSlotIds
            val items = ArrayList<HoldMenu.Item>()
            val keepsake = item.stationery.keepsake
            if (keepsake != null) items += item(IconDrawable.Icon.KEEPSAKE, "See its clippings") { onCollection(keepsake) }
            if (!eraser && item.stationery.style != null && keepsake == null) items += item(IconDrawable.Icon.EDIT, "Edit") { openBench(id) }
            if (!eraser) items += item(IconDrawable.Icon.COPY, "Duplicate") { workshop.duplicate(id) }
            items += item(IconDrawable.Icon.SATCHEL, if (inSlots) "Take out of quick slots" else "Put in quick slots",
                enabled = inSlots || contents.quickSlots.count { it.stationery.tool != ToolType.ERASER } < BagContents.USER_QUICK_SLOTS) { workshop.toggleQuickSlot(id) }
            // A name tape to write on with the pen (TOOL-05); peeling it off takes its writing too.
            val taped = !contents.label(id).isEmpty
            val flat = item.stationery.tool in SHEET_TOOLS || item.stationery.tool == ToolType.LETTERING || item.stationery.tool == ToolType.RULER
            if (!eraser && !flat) items += item(IconDrawable.Icon.LABEL, if (taped) "Peel off the name tape" else "Wrap a name tape") { workshop.setLabel(id, if (taped) LabelInk.EMPTY else LabelInk.BLANK) }
            // Turning: two fingers while dragging, or a quarter turn at a time from here.
            val loose = !eraser && !inSlots && item.place.container == null
            if (loose) items += item(IconDrawable.Icon.REDO, "Turn a quarter") { turn(id, Arrange.snapAngle(item.place.rotDeg + 90f)) }
            if (loose && item.place.rotDeg != 0f) items += item(IconDrawable.Icon.UNDO, "Stand upright") { turn(id, 0f) }
            if (!eraser) items += item(IconDrawable.Icon.THROW_AWAY, "Delete", danger = true) { workshop.trash(id) }
            menu(x, y, if (keepsake != null) item.stationery.tool.keepsakeTitle() else item.stationery.tool.title(), items)
        }

        /** Turns a loose tool to [deg] about its middle, kept on the face. */
        fun turn(id: Id, deg: Float) {
            val item = contents.item(id) ?: return
            val s = ToolArt.size(item.stationery.tool)
            val w = s.widthMm.toDouble(); val h = s.lengthMm.toDouble()
            workshop.move(id, onFace(Arrange.turnedAbout(item.place, w, h, deg), w, h))
        }

        private fun bookMenu(at: BagBook, x: Float, y: Float) {
            val desk = desk ?: return
            val b = at.cover
            if (b.book.kind == BookKind.NOTEBOOK) { notebookMenu(at, x, y); return }
            val isDefault = desk.defaultId() == b.book.id
            menu(x, y, "Bible", listOf(
                item(IconDrawable.Icon.DONE, if (isDefault) "Your default Bible" else "Make default Bible", enabled = !isDefault) { desk.setDefault(b.book.id); invalidate() },
                // CREATE-07: covers stay decoratable after binding.
                item(IconDrawable.Icon.COLOUR, "Cover colour") { pickStyle(x, y, BindingWorkshop.COVER_COLOURS, b.coverArgb) { c -> desk.restyleCover(b.book.id, coverArgb = c); postDelayed({ invalidate() }, 120) } },
                *standing(at),
                // WU-20: a separate Bible full of test notes, for checking speed on heavy data (PERF-11).
                item(IconDrawable.Icon.COPY, "Make a test copy with heavy data") { confirmTestBible(b.book) },
                item(IconDrawable.Icon.THROW_AWAY, "Delete Bible", danger = true) { confirmTrashBible(b.book) },
            ))
        }

        /** Decorating a book and turning it on the divider (BAG-17, LETTER-01, BAG-03). */
        private fun standing(at: BagBook) = at.cover.let { b -> listOfNotNull(
            item(IconDrawable.Icon.STICKER, "Decorate the cover") { decorateBook(b, spine = false) },
            item(IconDrawable.Icon.ALONG, "Decorate the spine") { decorateBook(b, spine = true) },
            item(IconDrawable.Icon.SPINE, if (b.spineOut) "Stand it front out" else "Stand it spine out") {
                // About its middle, and inside the edges when it grows.
                val w = if (b.spineOut) BookArt.W else BookArt.SPINE_W
                placeBook(at, onFace(at.place, w.toDouble(), BookArt.H.toDouble()), spineOut = !b.spineOut)
            },
            item(IconDrawable.Icon.REDO, "Turn a quarter") { turnBook(at, Arrange.snapAngle(at.place.rotDeg + 90f)) },
            item(IconDrawable.Icon.UNDO, "Stand upright") { turnBook(at, 0f) }.takeIf { at.place.rotDeg != 0f },
        ).toTypedArray() }

        /** A notebook in the bag: its cover colour (CREATE-07) and deleting it (SAFE-09). */
        private fun notebookMenu(at: BagBook, x: Float, y: Float) {
            val desk = desk ?: return
            val b = at.cover
            menu(x, y, "Notebook", listOf(
                item(IconDrawable.Icon.COLOUR, "Cover colour") { pickStyle(x, y, BindingWorkshop.COVER_COLOURS, b.coverArgb) { c -> desk.restyleNotebookCover(b.book.id, c); postDelayed({ invalidate() }, 120) } },
                *standing(at),
                item(IconDrawable.Icon.THROW_AWAY, "Delete notebook", danger = true) { confirmTrashNotebook(b.book) },
            ))
        }

        private fun dividerMenu(d: Divider, x: Float, y: Float) {
            // Tabs slide by holding and dragging them; colour and picture come from a picker card.
            menu(x, y, "Divider", listOf(
                item(IconDrawable.Icon.COLOUR, if (pictureKept(d)) "Colour" else "Colour and tab picture") {
                    pickStyle(x, y, DIVIDER_COLOURS, d.argb, if (pictureKept(d)) null else TabIcons.CHOICES, d.icon,
                        onIcon = { i -> workshop.restyleDivider(d.id, icon = i) }) { c -> workshop.restyleDivider(d.id, argb = c) }
                },
                item(IconDrawable.Icon.STICKER, "Decorate it") { decorateDivider(d) },
                item(IconDrawable.Icon.THROW_AWAY, "Delete divider", danger = true) {
                    val n = contents.items.count { it.place.divider == d.id } + contents.containersOn(d.id).size
                    val books = booksOn(d.id).size
                    // BAG-03: deleting a divider with contents asks first.
                    if (n == 0 && books == 0) workshop.trashDivider(d.id)
                    else AlertDialog.Builder(context).setMessage(deleteDividerWords(n, books))
                        .setPositiveButton("Move to wastebasket") { _, _ -> workshop.trashDivider(d.id) }.setNegativeButton("Keep", null).show()
                },
            ))
        }
    }

    /** WU-20: asks first, then makes the heavy test Bible in the background with a waiting note. */
    fun confirmTestBible(like: Book): AlertDialog? {
        val desk = desk ?: return null
        return AlertDialog.Builder(context).setTitle("Make a test Bible?")
            .setMessage("This binds a separate copy of this Bible and fills it with years of made-up marks and 3,000 notes, for performance testing. Your own Bibles are not changed. It can take a few minutes, and you can delete the copy from its menu afterwards.")
            .setPositiveButton("Make it") { _, _ ->
                val wait = AlertDialog.Builder(context).setMessage("Making the test Bible\u2026").setCancelable(false).show()
                desk.makeTestBible(like) { made ->
                    wait.dismiss()
                    if (made == null) AlertDialog.Builder(context).setMessage("The test Bible couldn't be made. The crash logbook may say why.").setPositiveButton("OK", null).show()
                    table.invalidate()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** SAFE-09: a notebook goes to the wastebasket with its pages; it can be put back from there. */
    fun confirmTrashNotebook(book: Book): AlertDialog? {
        val desk = desk ?: return null
        return AlertDialog.Builder(context).setTitle("Delete this notebook?")
            .setMessage("It goes to the wastebasket with all its pages, headings, clippings and ink, and you can put it back from there. Its clippings stop showing beside their verses until then.")
            .setPositiveButton("Move to wastebasket") { _, _ -> desk.trashNotebook(book); table.invalidate() }.setNegativeButton("Keep", null).show()
    }

    /**
     * BIBLE-08 to BIBLE-10: the last Bible can't go (and says why); deleting warns that its notes
     * and ink are lost once it is thrown away, and deleting the default picks the next default.
     */
    fun confirmTrashBible(book: Book): AlertDialog? {
        val desk = desk ?: return null
        if (!desk.canTrash(book)) return AlertDialog.Builder(context).setTitle("This is your only Bible")
            .setMessage("A bag with Bibles always keeps at least one. Make another Bible first if you want to replace this one.")
            .setPositiveButton("OK", null).show()
        // CLIP-11: say how many clippings elsewhere come from it.
        val clips = desk.clippingsFrom(book.id)
        val clipNote = when (clips) { 0 -> ""; 1 -> " One clipping elsewhere was cut from it: it keeps its words, but its link back waits until the Bible returns."
            else -> " $clips clippings elsewhere were cut from it: they keep their words, but their links back wait until the Bible returns." }
        val warning = "It goes to the wastebasket with its magic margin, highlights and ink, and you can restore it from there. " +
            "Once you throw it away, all of its notes and ink are gone for good.$clipNote"
        val others = desk.covers().filter { it.book.id != book.id }
        if (desk.defaultId() != book.id) return AlertDialog.Builder(context).setTitle("Delete this Bible?").setMessage(warning)
            .setPositiveButton("Move to wastebasket") { _, _ -> desk.trash(book, null) }.setNegativeButton("Keep", null).show()
        // The default: choose which remaining Bible takes over, inside the same confirmation.
        var chosen = others.first().book.id
        val pad = Ui.dp(context, 20f).toInt()
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0)
            addView(TextView(context).apply { typeface = Ui.font(context); text = "$warning\n\nThis is your default Bible. Which one should be the default instead?"; setTextColor(Ui.INK); textSize = 15f })
            addView(RadioGroup(context).apply {
                others.forEachIndexed { i, c ->
                    addView(RadioButton(context).apply {
                        id = View.generateViewId(); text = "Bible ${desk.covers().indexOfFirst { it.book.id == c.book.id } + 1}"
                        buttonTintList = ColorStateList.valueOf(c.coverArgb); isChecked = i == 0
                        setOnCheckedChangeListener { _, on -> if (on) chosen = c.book.id }
                    })
                }
            })
        }
        return AlertDialog.Builder(context).setTitle("Delete your default Bible?").setView(body)
            .setPositiveButton("Move to wastebasket") { _, _ -> desk.trash(book, chosen) }.setNegativeButton("Keep", null).show()
    }

    private val ROLL_COLOURS = listOf(0xFF8B5A2B, 0xFF5A3A22, 0xFF2F2A26, 0xFFA0522D, 0xFF6B4E3D).map { it.toInt() }
    private val WOOD_COLOURS = listOf(0xFF9A6B42, 0xFF6E472B, 0xFFC49A6C, 0xFF4A3527, 0xFFB5764F).map { it.toInt() }
    private val BOOK_COLOURS = listOf(0xFFB4637A, 0xFF5F7F6B, 0xFF4F6D8C, 0xFFC99A3F, 0xFF7A5A86, 0xFF3B3A3C).map { it.toInt() }
    private val POCKET_COLOURS = listOf(0xFFE9D9BC, 0xFFE8C9C4, 0xFFF0DDA0, 0xFFC5D8C2, 0xFFBFD2DE, 0xFFD3C8E0).map { it.toInt() }
    private val POUCH_COLOURS = listOf(0xFF6E8FA8, 0xFFD9A5B3, 0xFF9DB89A, 0xFFE3C27A, 0xFF8E7CC3, 0xFF4A4A4A).map { it.toInt() }

    private val DIVIDER_COLOURS = listOf(0xFF7A5C3E, 0xFF8C6A4F, 0xFF3F5E7A, 0xFFB8860B, 0xFF5E7A4F, 0xFF7A3F5E, 0xFF4F4F7A).map { it.toInt() }
}

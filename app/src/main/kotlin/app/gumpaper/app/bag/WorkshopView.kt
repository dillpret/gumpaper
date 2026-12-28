package app.gumpaper.app.bag

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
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
import app.gumpaper.app.Ui
import app.gumpaper.app.create.BindingWorkshop
import app.gumpaper.app.letters.LetterBench
import app.gumpaper.app.pictures.LookCard
import app.gumpaper.app.surface.Pen
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.BookRow
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Contour
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.KEEPSAKE_TOOLS
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.StarterBag
import app.gumpaper.store.Workshop
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The bag workshop (BAG-15, Section 12.2): the bag laid open on a worktable, one divider face at
 * a time with its tab row. Everything is freeform: drag a tool anywhere on the face, drop it on
 * the wastebasket to delete it, tap it for its menu (edit on the stationery bench, duplicate,
 * delete). Every change applies at once and is undoable here; leaving needs no save.
 */
class WorkshopView(
    context: Context,
    val workshop: Workshop,
    internal val meshes: Strokes.MeshCache,
    internal val styleOf: (Id) -> ToolLook?,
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
    internal val satchelLook: () -> SatchelLook = { SatchelLook() },
    private val onSatchelLook: (SatchelLook) -> Unit = {},
    /** Making pads and stickers, some of them from pictures (Section 9.2). */
    private val pictures: PictureDesk? = null,
    /** Opens a Keepsake's collection (TAG-06). */
    internal val onCollection: (Id) -> Unit = {},
    /** How many places a Keepsake was used, up to the few its pocket shows (TAG-05). */
    internal val prints: (Id) -> Int = { 0 },
    /** Opens the help guide over the workshop (SCOPE-12); null leaves its button out. */
    private val onHelp: (() -> Unit)? = null,
    /** The eraser's size, the same here as on pages (BAG-11). */
    internal val eraser: EraserSize,
    /** Whether a finger draws like the pen up close: only until a stylus has been used. */
    private val fingersWrite: () -> Boolean = { true },
) : FrameLayout(context) {
    internal val contents: BagContents get() = workshop.contents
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
    internal var eraserBench: EraserBench? = null
        private set
    internal var stickerDesk: StickerDesk? = null
        private set
    /** Cutting a sticker out of a picture (test hook). */
    internal var cutting: LookCard? = null
        private set
    /** A cover, spine, flap or divider being decorated up close (BAG-17, LETTER-01), if any. */
    internal var decorBoard: DecorBoard? = null
        private set
    private val onBench: View? get() = cutting ?: stickerDesk ?: padBench ?: letterBench ?: rulerBench ?: eraserBench ?: bench

    /** The pouch or pen roll lying open in place on this divider (BAG-16), if any. */
    var openContainer: Id? = null
        set(v) {
            val was = field; field = v
            if (v != was) { if (v != null) table.face.animate(table, v, true) else if (was != null) table.face.animate(table, was, false) }
            table.invalidate()
        }

    private val table = Worktable(this)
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
    internal fun takeUp(item: BagContents.Item) = if (item.stationery.tool == ToolType.RULER) ruler.pick(item) else hold(item.stationery.id)

    /** A ruler out over the bag while decorating (RULER-03): writing and tape run along it there too. */
    internal val ruler = RulerOut(context, { contents }, styleOf) { table.invalidate() }.apply {
        fun look() = heldTool()?.stationery?.let { s -> s.style?.let(styleOf) }
        overlay.rules = { decorating && heldTool()?.stationery?.tool.let { it == ToolType.ERASER || it == ToolType.TAPE || it in BrushStyle.INK_TOOLS } }
        overlay.clearance = { _, _ -> RulerOut.halfWidth(look(), table.camera.k, eraser.px()) }
        overlay.fingersDraw = fingersWrite
    }

    private fun boardFor(b: BookCover, spine: Boolean): DecorBoard.Wearer {
        val h = BookArt.H; val face = BagFace(styleOf, BagInkArt(meshes) { styleOf(it) as? BrushStyle })
        // As it is now: its colour or ink may have changed since it was drawn.
        // Written on up close, its ink changes while it is shown.
        val id = if (spine) BagInk.spineOf(b.book.id) else b.book.id
        fun label(): LabelInk = contents.label(id)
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

    /** Every book in the bag. */
    private fun allBooks(): List<BookCover> = desk?.let { it.covers() + it.notebooks() } ?: emptyList()

    /** The books on [divider] and where (BAG-02, BAG-18), the topmost last. */
    internal fun booksOn(divider: Id?): List<BagBook> = if (divider == null) emptyList() else BagBook.on(contents, divider, allBooks())

    /** Puts [b] at [to], perhaps on another divider or [spineOut]; the books round it stay as they are. */
    internal fun placeBook(b: BagBook, to: Place, spineOut: Boolean? = null) =
        workshop.placeBook(b.id, to, (booksOn(b.place.divider) + booksOn(to.divider)).map { it.id to it.place }, spineOut)

    /** Moves [b] to a clear spot on [divider], turned as it was. */
    internal fun bookToDivider(b: BagBook, divider: Id) {
        val w = b.wMm.toDouble(); val h = BookArt.H.toDouble()
        val spot = BookRow.freeOn(contents, divider, BagBook.standing(b.cover), allBooks().map(BagBook::standing), h, FACE_W)
        placeBook(b, onFace(Arrange.turnedAbout(spot, w, h, b.place.rotDeg), w, h))
    }

    /** [p] pushed back inside the divider's edges, for something [w] by [h] turned as it is. */
    internal fun onFace(p: Place, w: Double, h: Double): Place {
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
            ink = DecorBoard.Ink(meshes, table.spots::inkAt) { owner, base, stroke, decor -> on = owner; face.setWorking(owner, base, stroke, decor) }) { c, k, laid ->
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
    internal fun note(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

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
        table.menus.item(id, p[0], p[1])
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
    internal fun pictureKept(d: Divider) = d.icon == "book" || (d.icon == "notebook" && booksOn(d.id).isNotEmpty())

    /** Opens the current divider's colour and tab-picture card (as its menu does). */
    internal fun openDividerStyle() {
        val d = divider?.let(contents::divider) ?: return
        val p = table.toView((FACE_W - BagFace.TAB_W).toFloat() * d.tabX, 0f)
        table.menus.dividerStyle(d, p[0], p[1])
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
        satchelPicker?.dismiss()
        // Hung from the buckle it belongs to.
        val at = table.toView(CoverFlap.STAR_W / 2f, HINGE + 9f)
        val origin = IntArray(2).also(table::getLocationOnScreen)
        satchelPicker = SatchelPicker.showAt(this, origin[0] + at[0].toInt() - Ui.dp(context, 16f).toInt(), origin[1] + at[1].toInt(), satchelLook(), onSatchelLook)
    }

    fun release() { afterBoard = null; workshop.removeListener(listener); settings?.dismiss(); makeCard?.dismiss(); stylePicker?.dismiss(); closeLabelPad(); closeDecorBoard(); closeBench(); closeWastebasket(); satchelPicker?.dismiss() }

    /** The open label writing pad (TOOL-05, BAG-02, BAG-17), if any. */
    var labelPad: LabelPad? = null
        private set

    /** Opens the label strip for [owner] (a divider or a tool) over the worktable. */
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
        if (table.camera.zoom > 1f) { table.resetZoom(); return true }
        if (decorating) { setDecorating(false); return true }
        if (labelPad != null) { closeLabelPad(); return true }
        cutting?.let { if (!it.back()) closeBench(); return true }
        if (stickerDesk?.back() == true) return true
        if (onBench != null) { closeBench(); return true }
        if (wastebasket != null) { closeWastebasket(); return true }
        return false
    }

    /** Something drawn over the worktable that Back closes first. */
    val overlayOpen get() = makeCard != null || decorBoard != null || table.camera.zoom > 1f || decorating || labelPad != null || onBench != null || wastebasket != null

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
        if (it.stationery.tool == ToolType.ERASER) {
            closeBench()
            eraserBench = show(EraserBench(context, workshop, item, meshes, { styleOf(it) as? EraserStyle }, firstPen(), testPapers, eraser.px) { closeBench() })
            return
        }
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
        listOfNotNull(bench, padBench, letterBench, rulerBench, eraserBench, stickerDesk, cutting).forEach { removeView(it) }
        bench = null; padBench = null; letterBench = null; rulerBench = null; eraserBench = null; stickerDesk = null; cutting = null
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
    internal fun turnTool(id: Id, deg: Float) = table.menus.turn(id, deg)

    /** The worktable's zoom, 1 for the whole bag. */
    val zoom get() = table.camera.zoom
    internal fun zoomTo(z: Float, mx: Float, my: Float) = table.zoomForTest(z, mx, my)

    /** Redraws the Bibles on the book divider after one is deleted or restored. */
    fun invalidateBooks() = table.invalidate()

    /** What a screen reader finds on the worktable (test hook). */
    internal val spoken get() = table.spoken
    internal val tableView: View get() = table
    /** Where a face point (millimetres) is on [tableView], for checks. */
    internal fun onTable(mx: Float, my: Float): FloatArray = table.toView(mx, my)

    /** The "+" tab: a new, empty divider, shown at once. */
    internal fun addDivider() {
        before = divider
        divider = workshop.addDivider(TableMenus.DIVIDER_COLOURS[contents.liveDividers.size % TableMenus.DIVIDER_COLOURS.size], "star"); openContainer = null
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
}

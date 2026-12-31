package app.gumpaper.app.study

import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.Toast
import app.gumpaper.app.bag.BenchSamples
import app.gumpaper.app.bag.EraserSize
import app.gumpaper.app.bag.RulerOut
import app.gumpaper.app.bible.StudyInput
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.LetterPen
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Flecks
import app.gumpaper.ink.Grain
import app.gumpaper.store.Settings
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * What the pen does now: the ink tool, eraser, heading stencil, tweezers, tape or lettering picked
 * from the bag, and the small cards that set them.
 */
internal class ToolInHand(table: StudyTable, private val panel: MarginPanel, private val pictures: PicturesIn, private val held: Held, private val around: Around) : StudyPart(table) {
    /** What a tool picked up does beyond the paper it is for. */
    interface Around {
        val bagOpen: Boolean
        fun closeBag(): Boolean
        /** A pen with a lettering style touched the paper. */
        fun beginLetters(b: LetterPen.Begin)
        /** A finger did. False when it only lets go of what was selected. */
        fun fingerLetters(x: Float, y: Float, inMargin: Boolean): Boolean
        /** Another ink tool is in hand. */
        fun inkChosen()
    }

    private var tools = emptyList<Pen>()
    private var current = 0
    /** The ink tool picked last, which the pen goes back to after an eraser, tape or lettering. */
    val ink: Pen? get() = tools.getOrNull(current)
    /** The ink tool in hand, for tests. */
    val pen: Pen? get() = input.pen
    private var toolItems = emptyList<Id>()
    /** Rebuilds the tray from the bag, keeping the chosen tool when it still exists. */
    fun loadTools() {
        // Kept by the tool itself: a Keepsake and its copy share a look but are not the same pen (TOOL-07).
        val keep = toolItems.getOrNull(current)
        val inks = bagTools.contents.inkTools().mapNotNull { item ->
            val id = item.stationery.style ?: return@mapNotNull null
            graph.reader.style(id)?.let { item.stationery.id to Pen(it, id, item.stationery.keepsake) }
        }
        tools = inks.map { it.second }; toolItems = inks.map { it.first }
        // Their grain is made ready now, or the first pencil stroke would wait for it.
        val looks = tools.map { it.style }
        // The bag's pictures too, or opening it for the first time would draw every tool there.
        val c = bagTools.contents
        val things = (c.quickSlots + c.items).distinctBy { it.stationery.id }.filter { it.stationery.trashedAt == null }.map { it.stationery.tool to it.stationery.style }
        val cell = Ui.dp(context, BenchSamples.CELL_DP).toInt()
        thread(name = "gumpaper-warm", priority = Thread.MIN_PRIORITY) {
            looks.forEach { Grain.warm(it); Flecks.warm(it) }
            BenchSamples.warm(cell)
            for ((tool, style) in things) if (!runCatching { table.art.tools.warm(tool, style?.let { graph.reader.look(it) }) }.onFailure { Log.w("GumPaper", "a tool was not drawn ahead", it) }.getOrDefault(true)) break
        }
        current = toolItems.indexOf(keep).coerceAtLeast(0)
        // The pen in hand has just become a Keepsake: what it writes from now on is collected.
        input.pen = tools.getOrNull(current); notebook?.input?.pen = input.pen
        // The roll in hand follows its workbench, or is put down when it left the bag.
        tapeRoll?.let { if (rollOf(it) != null) useTape(it) else choose(input.tool) }
        letterStyle?.let { if (letterStyleOf(it) != null) useLetters(it) else choose(input.tool) }
        ruler.refresh()
        satchel.requestLayout(); satchel.invalidate()
        expectInk()
    }

    /** The ruler, out over the page or in the bag (RULER-01). The tool in hand stays in hand and is held to it. */
    val ruler = RulerOut(context, { bagTools.contents }, { graph.reader.look(it) }) { satchel.out = it }.apply {
        overlay.rules = { tweezers == null && letterStyle == null && (stencil == null || notebook == null) }
        overlay.clearance = { x, _ ->
            val look = tapeRoll?.let(::rollOf) ?: if (input.tool == StudyInput.Tool.ERASER) null else ink?.style
            val scale = notebook?.view?.pxPerMm ?: if (panel.isAt(x)) margin.pxPerMm else page.pxPerMm
            RulerOut.halfWidth(look, scale, input.eraserRadiusPx)
        }
    }

    /** Takes the ink view's touches to [paper] by way of the ruler, which holds the pen straight and is held by fingers. */
    fun byRuler(paper: View.OnTouchListener) = View.OnTouchListener { v, e -> ruler.overlay.touch(v, e, paper) }

    /** CTRL-05: says once that writing needs a stylus; the drag itself still pans. */
    fun hintStylus() { if (graph.stylusHint.fingerDragged()) table.say("Writing needs a stylus. A finger moves the page.") }

    /** A tool tapped in its quick slot on the closed satchel. A holder open under it closes first, so a tool already in hand still offers its sizes. */
    fun pickFromSlot(item: BagContents.Item) { around.closeBag(); pickFromBag(item) }

    /** A tool picked from the satchel or the open bag (BAG-06, BAG-07). */
    fun pickFromBag(item: BagContents.Item) {
        Watch.mark(What.SCREEN, "picked up ${item.stationery.tool}")
        if (item.stationery.tool == ToolType.RULER) { ruler.pick(item); around.closeBag(); return }
        graph.stylusHint.picked(item.stationery.tool)
        if (item.stationery.tool == ToolType.HEADING) { pickStencil(item); around.closeBag(); return }
        if (item.stationery.tool == ToolType.TWEEZERS) { pickTweezers(item.stationery.id); around.closeBag(); return }
        if (item.stationery.tool == ToolType.TAPE) { pickTape(item.stationery.id); around.closeBag(); return }
        if (item.stationery.tool == ToolType.LETTERING) { pickLetters(item.stationery.id); around.closeBag(); return }
        if (item.stationery.tool in SHEET_TOOLS) { pickSheet(item); around.closeBag(); return }
        // BAG-11: picking the eraser again while it is in hand offers its sizes.
        if (item.stationery.tool == ToolType.ERASER && input.tool == StudyInput.Tool.ERASER && !around.bagOpen) { offerEraserSizes(); return }
        if (item.stationery.tool == ToolType.ERASER) choose(StudyInput.Tool.ERASER)
        else toolItems.indexOf(item.stationery.id).takeIf { it >= 0 }?.let { chooseInk(it) }
        around.closeBag()
    }

    /**
     * A sticky note, a piece of paper or a sticker off its pad or sheet: held over the page to be
     * placed (OBJECT-16), with the tool in hand unchanged, so it can be written on straight after.
     */
    private fun pickSheet(item: BagContents.Item) {
        val sheet = item.stationery.style?.let { graph.reader.look(it) } as? Sheet ?: return
        held.settle()
        // Every torn or deckled piece tears its own way.
        // Over the Bible a big piece is a smaller one of its kind, not a shrunken one, so the pen writes on it at its own width.
        val k = if (notebook != null) 1.0 else minOf(1.0, pictures.bibleRoom() / maxOf(sheet.size.width, sheet.size.height)).coerceAtLeast(Sheet.MIN_MM / minOf(sheet.size.width, sheet.size.height))
        val piece = if (k == 1.0) sheet else sheet.times(k)
        pictures.holdNew(ObjectArt.kindOf(item.stationery.tool), piece.look.copy(seed = 1 + Random.nextInt(1_000_000)), piece.size, item.stationery.keepsake)
    }

    var eraserPopup: PopupWindow? = null
        private set


    /** The heading stencil in hand, if any. */
    var stencil: Id? = null
        private set
    /** The level the stencil draws (1 to 3), remembered. */
    var headingLevel: Int = graph.reader.meta(Settings.HEADING_LEVEL)?.toIntOrNull()?.coerceIn(1, 3) ?: 1
        private set

    /**
     * Picks the heading stencil: in a notebook the stylus then draws heading areas; picking it
     * again while in hand offers the level. On the Bible it says where headings go.
     */
    fun pickStencil(item: BagContents.Item) {
        val n = notebook
        if (n == null) {
            Toast.makeText(context, "Headings go in notebooks. Open a notebook from the bag, then draw a heading box on a page.", Toast.LENGTH_LONG).show()
            return
        }
        if (stencil == item.stationery.id && !around.bagOpen) { offerHeadingLevels(); return }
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
        if (tweezers == id && !around.bagOpen) { choose(input.tool); return }
        dropStencil(); useTape(null); useLetters(null); useTweezers(id)
        satchel.chosen = id
    }

    fun useTweezers(id: Id?) {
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
        if (tapeRoll == id && !around.bagOpen) { choose(input.tool); return }
        if (rollOf(id) == null) return
        // The pen's barrel button still rubs out.
        choose(StudyInput.Tool.PEN); held.settle()
        useTape(id)
        satchel.chosen = id
    }

    private fun rollOf(id: Id) = bagTools.contents.item(id)?.stationery?.style?.let { graph.reader.look(it) } as? Sheet

    fun useTape(id: Id?) {
        tapeRoll = id
        val roll = id?.let(::rollOf)
        for (t in listOfNotNull(input.tape, notebook?.input?.tape)) {
            t.roll = roll; t.keepsake = id?.let { bagTools.contents.item(it)?.stationery?.keepsake }
            t.ruled = { ruler.overlay.line != null }
            t.onLaid = { refreshUndo() }
            t.onTooShort = { table.say("Pull the pen across the paper to lay tape.") }
        }
    }

    /** The lettering style in hand, if any: the pen or a finger taps the paper to type there (LETTER-02). */
    var letterStyle: Id? = null
        private set

    /** Picks a lettering style from the type case; picking it again, or any other tool, puts it back. */
    fun pickLetters(id: Id) {
        if (letterStyle == id && !around.bagOpen) { choose(input.tool); return }
        if (letterStyleOf(id) == null) return
        choose(StudyInput.Tool.PEN); held.settle()
        useLetters(id)
        satchel.chosen = id
    }

    fun letterStyleOf(id: Id) = bagTools.contents.item(id)?.stationery?.style?.let { graph.reader.look(it) } as? LetterStyle

    fun useLetters(id: Id?) {
        letterStyle = id
        val st = id?.let(::letterStyleOf)
        for (l in listOfNotNull(input.letters, notebook?.input?.letters)) { l.style = st; l.onBegin = around::beginLetters }
        input.fingerLetters = if (st == null) null else { x, y, inMargin -> around.fingerLetters(x, y, inMargin) }
        notebook?.input?.fingerLetters = if (st == null) null else { x, y, _ -> around.fingerLetters(x, y, false) }
    }

    fun dropStencil() { stencil = null; notebook?.input?.stencilLevel = null }

    /** Sets the stencil's level (tests; the level popup does the same). */
    fun setHeadingLevel(level: Int) {
        headingLevel = level.coerceIn(1, 3)
        notebook?.input?.let { if (it.stencilLevel != null) it.stencilLevel = headingLevel }
        graph.saveMeta(Settings.HEADING_LEVEL, headingLevel.toString())
    }

    /** Heading level 1, 2 or 3, as three sample boxes under the satchel (UX-13: words, it is rare). */
    fun offerHeadingLevels() {
        eraserPopup?.dismiss()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val p = Ui.dp(context, 10f).toInt(); setPadding(p, p / 2, p, p / 2)
            background = GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 28f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        }
        var popup: PopupWindow? = null
        for (l in 1..3) row.addView(Ui.pill(context, "Heading $l") { setHeadingLevel(l); popup?.dismiss() }.also { Ui.selected(it, l == headingLevel) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = Ui.dp(context, 6f).toInt() })
        popup = PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 6f); isOutsideTouchable = true
            val cx = stencil?.let { satchel.toolCentreX(it) } ?: 0f
            val x = if (leftHanded) satchel.right - cx else satchel.left + cx
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            showAtLocation(screen, Gravity.TOP or Gravity.START, (x - row.measuredWidth / 2f).toInt().coerceIn(0, (screen.width - row.measuredWidth).coerceAtLeast(0)), satchel.bottom + Ui.dp(context, 6f).toInt())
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
        eraserPopup = eraserSize.offer(screen, satchel, bagTools.contents.eraser?.stationery?.id, leftHanded)
    }

    /** The eraser's size on screen, the same on every page and on the bag. */
    val eraserSize = EraserSize({ input.eraserRadiusPx }, { input.eraserRadiusPx = it }) { graph.saveMeta(Settings.ERASER_DP, (input.eraserRadiusPx / Ui.dp(context, 1f)).toString()) }

    fun selectPen() = selectInk(0)
    fun selectEraser() = choose(StudyInput.Tool.ERASER)
    /** Picks the bag's first tool of kind [i]: 0 pen, 1 pencil, 2 highlighter, 3 wax. */
    fun selectInk(i: Int) {
        val kind = listOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX)[i]
        chooseInk(tools.indexOfFirst { it.style.tool == kind }.coerceAtLeast(0))
    }

    /** Takes up the ink tool picked last again, or the nearest one left in the bag. */
    fun inkAgain() = chooseInk(current.coerceAtMost((tools.size - 1).coerceAtLeast(0)))

    fun chooseInk(i: Int) {
        if (tools.isEmpty()) return
        current = i
        input.pen = tools[i]
        notebook?.input?.pen = tools[i]
        choose(StudyInput.Tool.PEN)
        around.inkChosen()
        expectInk()
    }

    /** Makes the ink in hand ready, once what is on the screen now has been drawn. */
    private fun expectInk() { screen.post { ink?.let { (notebook?.view ?: page).expect(it.style) } } }

    fun choose(t: StudyInput.Tool) {
        dropStencil(); useTweezers(null); useTape(null); useLetters(null)
        input.tool = t
        notebook?.input?.erasing = t == StudyInput.Tool.ERASER
        satchel.chosen = if (t == StudyInput.Tool.ERASER) bagTools.contents.eraser?.stationery?.id else toolItems.getOrNull(current)
    }
}

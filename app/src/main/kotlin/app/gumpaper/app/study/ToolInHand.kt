package app.gumpaper.app.study

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import app.gumpaper.app.Ui
import app.gumpaper.app.bag.Kept
import app.gumpaper.app.bag.ToolArt
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.Pen
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.nav.back
import app.gumpaper.ink.Grain
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.random.Random

/**
 * What the pen does now: the ink tool, eraser, heading stencil, tweezers, tape or lettering picked
 * from the bag, and the small cards that set them.
 */
internal class ToolInHand(study: StudyScreen) : StudyPart(study) {
    private var tools = emptyList<Pen>()
    private var current = 0
    /** The ink tool picked last, which the pen goes back to after an eraser, tape or lettering. */
    val ink: Pen? get() = tools.getOrNull(current)
    /** The ink tool in hand, for tests. */
    val held: Pen? get() = input.pen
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
        thread(name = "gumpaper-warm", priority = Thread.MIN_PRIORITY) {
            looks.forEach(Grain::warm)
            for ((tool, style) in things) if (!runCatching { ToolArt.warm(tool, style?.let { graph.reader.look(it) }) }.getOrDefault(true)) break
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
    fun hintStylus() { if (graph.stylusHint.fingerDragged()) study.say("Writing needs a stylus. A finger moves the page.") }

    /** A tool picked from the satchel or the open bag (BAG-06, BAG-07). */
    fun pickFromBag(item: BagContents.Item) {
        graph.stylusHint.picked(item.stationery.tool)
        if (item.stationery.tool == ToolType.HEADING) { pickStencil(item); study.bag.closeBag(); return }
        if (item.stationery.tool == ToolType.TWEEZERS) { pickTweezers(item.stationery.id); study.bag.closeBag(); return }
        if (item.stationery.tool == ToolType.TAPE) { pickTape(item.stationery.id); study.bag.closeBag(); return }
        if (item.stationery.tool == ToolType.LETTERING) { pickLetters(item.stationery.id); study.bag.closeBag(); return }
        if (item.stationery.tool in SHEET_TOOLS) { pickSheet(item); study.bag.closeBag(); return }
        // BAG-11: picking the eraser again while it is in hand offers its sizes.
        if (item.stationery.tool == ToolType.ERASER && input.tool == StudyInput.Tool.ERASER && study.bag.openBagView == null) { offerEraserSizes(); return }
        if (item.stationery.tool == ToolType.ERASER) choose(StudyInput.Tool.ERASER)
        else toolItems.indexOf(item.stationery.id).takeIf { it >= 0 }?.let { chooseInk(it) }
        study.bag.closeBag()
    }

    /**
     * A sticky note, a piece of paper or a sticker off its pad or sheet: held over the page to be
     * placed (OBJECT-16), with the tool in hand unchanged, so it can be written on straight after.
     */
    private fun pickSheet(item: BagContents.Item) {
        val sheet = item.stationery.style?.let { graph.reader.look(it) } as? Sheet ?: return
        study.inHand.settleHeld()
        // Every torn or deckled piece tears its own way.
        // Over the Bible a big piece is a smaller one of its kind, not a shrunken one, so the pen writes on it at its own width.
        val k = if (notebook != null) 1.0 else minOf(1.0, study.pictures.bibleRoom() / maxOf(sheet.size.width, sheet.size.height)).coerceAtLeast(Sheet.MIN_MM / minOf(sheet.size.width, sheet.size.height))
        val piece = if (k == 1.0) sheet else sheet.times(k)
        study.pictures.holdNew(ObjectArt.kindOf(item.stationery.tool), piece.look.copy(seed = 1 + Random.nextInt(1_000_000)), piece.size, item.stationery.keepsake)
    }

    var eraserPopup: PopupWindow? = null
        private set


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
    fun pickStencil(item: BagContents.Item) {
        val n = notebook
        if (n == null) {
            Toast.makeText(context, "Headings go in notebooks. Open a notebook from the bag, then draw a heading box on a page.", Toast.LENGTH_LONG).show()
            return
        }
        if (stencil == item.stationery.id && study.bag.openBagView == null) { offerHeadingLevels(); return }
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
        if (tweezers == id && study.bag.openBagView == null) { choose(input.tool); return }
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
        if (tapeRoll == id && study.bag.openBagView == null) { choose(input.tool); return }
        if (rollOf(id) == null) return
        // The pen's barrel button still rubs out.
        choose(StudyInput.Tool.PEN); study.inHand.settleHeld()
        useTape(id)
        satchel.chosen = id
    }

    private fun rollOf(id: Id) = bagTools.contents.item(id)?.stationery?.style?.let { graph.reader.look(it) } as? Sheet

    fun useTape(id: Id?) {
        tapeRoll = id
        val roll = id?.let(::rollOf)
        for (t in listOfNotNull(input.tape, notebook?.input?.tape)) {
            t.roll = roll; t.keepsake = id?.let { bagTools.contents.item(it)?.stationery?.keepsake }
            t.onLaid = { study.refreshUndo() }
            t.onTooShort = { study.say("Pull the pen across the paper to lay tape.") }
        }
    }

    /** The lettering style in hand, if any: the pen or a finger taps the paper to type there (LETTER-02). */
    var letterStyle: Id? = null
        private set

    /** Picks a lettering style from the type case; picking it again, or any other tool, puts it back. */
    fun pickLetters(id: Id) {
        if (letterStyle == id && study.bag.openBagView == null) { choose(input.tool); return }
        if (letterStyleOf(id) == null) return
        choose(StudyInput.Tool.PEN); study.inHand.settleHeld()
        useLetters(id)
        satchel.chosen = id
    }

    fun letterStyleOf(id: Id) = bagTools.contents.item(id)?.stationery?.style?.let { graph.reader.look(it) } as? LetterStyle

    fun useLetters(id: Id?) {
        letterStyle = id
        val st = id?.let(::letterStyleOf)
        for (l in listOfNotNull(input.letters, notebook?.input?.letters)) { l.style = st; l.onBegin = study.lettering::beginLetters }
        input.fingerLetters = if (st == null) null else { x, y, inMargin -> study.lettering.fingerLetters(x, y, inMargin) }
        notebook?.input?.fingerLetters = if (st == null) null else { x, y -> study.lettering.fingerLetters(x, y, false) }
    }

    fun dropStencil() { stencil = null; notebook?.input?.stencilLevel = null }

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
            background = GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 28f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        }
        var popup: PopupWindow? = null
        for (l in 1..3) row.addView(Ui.pill(context, "Heading $l") { setHeadingLevel(l); popup?.dismiss() }.also { Ui.selected(it, l == headingLevel) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = Ui.dp(context, 6f).toInt() })
        popup = PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 6f); isOutsideTouchable = true
            val cx = stencil?.let { satchel.toolCentreX(it) } ?: 0f
            val x = if (study.leftHanded) satchel.right - cx else satchel.left + cx
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            showAtLocation(study, Gravity.TOP or Gravity.START, (x - row.measuredWidth / 2f).toInt().coerceIn(0, (study.width - row.measuredWidth).coerceAtLeast(0)), satchel.bottom + Ui.dp(context, 6f).toInt())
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
            background = GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 28f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        }
        val dot = object : View(context) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Ui.ACCENT }
            override fun onDraw(c: Canvas) {
                paint.strokeWidth = Ui.dp(context, 2f)
                c.drawCircle(width / 2f, height / 2f, input.eraserRadiusPx.coerceAtMost(width / 2f - 2f), paint)
            }
        }
        val side = (ERASER_MAX_PX * 2 + Ui.dp(context, 8f)).toInt()
        row.addView(TextView(context).apply { typeface = Ui.font(context); text = "Eraser size"; textSize = 15f; setTextColor(Ui.INK); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(context, 6f).toInt(); marginEnd = Ui.dp(context, 8f).toInt() })
        row.addView(dot, LinearLayout.LayoutParams(side, side))
        val slider = SeekBar(context).apply {
            contentDescription = "Eraser size"
            // In the chrome's own colours: the system's track can't be seen on the dark card.
            thumbTintList = ColorStateList.valueOf(Ui.ACCENT); progressTintList = thumbTintList
            progressBackgroundTintList = ColorStateList.valueOf((Ui.INK and 0x00FFFFFF) or 0x88000000.toInt())
            max = (ERASER_MAX_PX - ERASER_MIN_PX).toInt()
            progress = (input.eraserRadiusPx - ERASER_MIN_PX).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) { input.eraserRadiusPx = ERASER_MIN_PX + v; dot.invalidate() }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) { graph.saveMeta("study.eraser.px", input.eraserRadiusPx.toString()) }
            })
        }
        row.addView(slider, LinearLayout.LayoutParams(Ui.dp(context, 220f).toInt(), Ui.dp(context, 48f).toInt()))
        eraserPopup = PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 6f); isOutsideTouchable = true
            setOnDismissListener { graph.saveMeta("study.eraser.px", input.eraserRadiusPx.toString()) }
            // Just under the eraser on the satchel (critique 2026-12-19: a shadowed name sent it to
            // the middle of the screen, far from the eraser it belongs to).
            val ex = bagTools.contents.eraser?.stationery?.id?.let { satchel.toolCentreX(it) } ?: 0f
            val x = if (study.leftHanded) satchel.right - ex else satchel.left + ex
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            showAtLocation(study, Gravity.TOP or Gravity.START, (x - row.measuredWidth / 2f).toInt().coerceIn(0, (study.width - row.measuredWidth).coerceAtLeast(0)), satchel.bottom + Ui.dp(context, 6f).toInt())
        }
    }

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
        study.refreshNotes()
    }

    fun choose(t: StudyInput.Tool) {
        dropStencil(); useTweezers(null); useTape(null); useLetters(null)
        input.tool = t
        notebook?.input?.erasing = t == StudyInput.Tool.ERASER
        satchel.chosen = if (t == StudyInput.Tool.ERASER) bagTools.contents.eraser?.stationery?.id else toolItems.getOrNull(current)
    }

    private companion object {
        /** BAG-11: eraser radius range in screen pixels (fixed on screen at any zoom). */
        const val ERASER_MIN_PX = 6f
        const val ERASER_MAX_PX = 60f
    }
}

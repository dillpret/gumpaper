package app.gumpaper.app.study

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

/**
 * The Bible study screen (WU-09, WU-10 first cut): one bound Bible, one book scroll at a time,
 * a reference pill that opens the book and chapter grids, next and previous book pills beside
 * it (BIBLE-03), pen and eraser, undo and redo. Each Bible reopens where it was left.
 */
class StudyScreen(context: Context, private val graph: AppGraph, private val bible: Book) : FrameLayout(context) {
    private val scrolls = BibleShelf.scrolls(graph.reader, bible)
    private val history: History = Edits.loadHistory(graph.reader, bible.id, HISTORY_DEPTH)
    val doc = Document(graph.reader, graph.saves, history)
    internal val page = StudyView(context, graph.budget, graph.meshes, graph.reader, doc)
    internal val ipv = InProgressStrokesView(context)
    private val input = StudyInput(page, ipv, doc, bible.id)
    private val colours = TextColours()
    private val layouts = HashMap<Id, FrozenLayout>()
    private var index = 0
    val bookIndex get() = index

    private val reference = Ui.pill(context, "") { openPicker() }
    private val prevBook = Ui.pill(context, "‹") { openBook(index - 1, 0.0) }
    private val nextBook = Ui.pill(context, "›") { openBook(index + 1, 0.0) }
    private val penButton = Ui.pill(context, "Pen") { choose(StudyInput.Tool.PEN) }
    private val eraserButton = Ui.pill(context, "Eraser") { choose(StudyInput.Tool.ERASER) }
    private val undoButton = Ui.pill(context, "Undo") { if (doc.undo()) { page.clearFresh(); refreshUndo() } }
    private val redoButton = Ui.pill(context, "Redo") { if (doc.redo()) { page.clearFresh(); refreshUndo() } }
    private val debug = TextView(context).apply {
        textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE; setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xB0202020.toInt()); val p = Ui.dp(context, 6f).toInt(); setPadding(p, p, p, p); visibility = GONE
    }
    private var picker: View? = null

    init {
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(ipv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ipv.eagerInit()
        ipv.setOnTouchListener(input)

        val gap = Ui.dp(context, 8f).toInt()
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            listOf(prevBook, reference, nextBook).forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(gap / 2, 0, gap / 2, 0) }) }
        }
        addView(top, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = gap * 2 })
        val tools = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            listOf(penButton, eraserButton, undoButton, redoButton).forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(gap / 2, 0, gap / 2, 0) }) }
        }
        addView(tools, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = gap * 2 })

        // Debug overlay (frame, tile and ink timings): long-press the reference pill.
        addView(debug, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { topMargin = gap * 8; leftMargin = gap })
        reference.setOnLongClickListener { debug.visibility = if (debug.visibility == VISIBLE) GONE else VISIBLE; page.invalidate(); true }
        page.onFrame = {
            if (debug.visibility == VISIBLE) debug.text = page.stats.summary(page.tiles.busy, graph.budget.usedBytes / 1048576.0,
                page.gestureLevel ?: app.gumpaper.core.tiles.TileGrid.levelFor(page.pxPerMm.toDouble()), page.pxPerMm)
        }

        // Phase 1 starter pen until the bag and stationery arrive (WU-11): the prototype's
        // pressure pen, which the owner preferred.
        val penStyle = BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, pressureWidth = true)
        val penId = graph.onSaveThread { it.internStyle(penStyle, Id.new()) }
        input.pen = penStyle to penId
        input.onEdited = ::refreshUndo
        choose(StudyInput.Tool.PEN)

        page.onCameraChanged = { refreshReference(); scheduleRemember() }
        restore()
        refreshUndo()
    }

    fun selectPen() = choose(StudyInput.Tool.PEN)
    fun selectEraser() = choose(StudyInput.Tool.ERASER)

    private fun choose(t: StudyInput.Tool) {
        input.tool = t
        Ui.selected(penButton, t == StudyInput.Tool.PEN)
        Ui.selected(eraserButton, t == StudyInput.Tool.ERASER)
    }

    private fun refreshUndo() {
        undoButton.alpha = if (history.canUndo) 1f else 0.4f
        redoButton.alpha = if (history.canRedo) 1f else 0.4f
    }

    private fun layoutOf(i: Int): FrozenLayout = layouts.getOrPut(scrolls[i].surface.id) {
        BibleShelf.layout(graph.reader, scrolls[i].surface) ?: error("scroll ${scrolls[i].bookId} has no layout")
    }

    /** Opens Bible book [i] at [yMm] (and [zoom] when restoring). */
    fun openBook(i: Int, yMm: Double, zoom: Float = page.pxPerMm) {
        if (i !in scrolls.indices) return
        index = i
        val l = layoutOf(i)
        page.show(scrolls[i].surface.id, l, BibleArt(PrintedText(l, graph.fonts, colours), Ui.PAPER), yMm, zoom)
        prevBook.alpha = if (i > 0) 1f else 0.3f
        nextBook.alpha = if (i < scrolls.lastIndex) 1f else 0.3f
        refreshReference()
    }

    fun jumpTo(book: Int, chapter: Int) {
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
        if (scrolls.isEmpty()) return
        val name = scrolls[index].name
        val chapters = page.layout?.chapters?.size ?: 0
        reference.text = if (chapters > 1) "$name ${currentChapter()}" else name
    }

    // ---- Remembering the place (WU-09 acceptance 3) ----

    private val rememberTask = Runnable { remember() }
    private fun scheduleRemember() { removeCallbacks(rememberTask); postDelayed(rememberTask, 1500) }

    fun remember() {
        val s = scrolls.getOrNull(index) ?: return
        val value = "${s.bookId},${page.oy},${page.pxPerMm},${page.ox}"
        graph.saves.submit(PendingWrite("position") { it.setMeta(positionKey(), value) })
    }

    private fun restore() {
        val saved = graph.reader.meta(positionKey())?.split(',')
        val i = saved?.getOrNull(0)?.let { id -> scrolls.indexOfFirst { it.bookId == id } }?.takeIf { it >= 0 }
        if (i != null) {
            openBook(i, saved[1].toDoubleOrNull() ?: 0.0, saved.getOrNull(2)?.toFloatOrNull() ?: 0f)
            saved.getOrNull(3)?.toDoubleOrNull()?.let { page.panBy(((page.ox - it) * page.pxPerMm).toFloat(), 0f) }
        }
        else if (scrolls.isNotEmpty()) openBook(0, 0.0, 0f)
    }

    private fun positionKey() = "study.position.${bible.id}"

    // ---- Book and chapter grids (NAV-01) ----

    private fun openPicker() {
        closePicker()
        val p = BookPicker(context, scrolls.map { it.name }, { i -> layoutOf(i).chapters.map { it.chapter } }, index,
            onPick = { b, c -> closePicker(); jumpTo(b, c) }, onClose = ::closePicker)
        picker = p
        addView(p, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun closePicker(): Boolean {
        val p = picker ?: return false
        removeView(p); picker = null
        return true
    }

    fun release() {
        remember()
        page.release()
    }

    private companion object { const val HISTORY_DEPTH = 500 }
}

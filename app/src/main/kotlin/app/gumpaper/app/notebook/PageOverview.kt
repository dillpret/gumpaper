package app.gumpaper.app.notebook

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.Surface
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.Document
import app.gumpaper.store.NotebookShelf
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor

/**
 * The page overview of a notebook (NOTE-05): a sheet of page thumbnails laid out on the
 * desk, drawn by the same page code as the notebook (ENG-15). Tap a page to go to it. Hold a page
 * and it lifts: drag it to another place to move it there, or let go where it is for its menu
 * (duplicate, share, delete) on the shared [HoldMenu]. Deleting a page with writing on it asks
 * first; every change is one undoable step. The waiting blank page is shown last, faint. An endless
 * page shows where its writing begins ([PageThumbs]). Whether pages are read one at a time or as one
 * long scroll is switched here too (NOTE-11).
 */
class PageOverview(
    context: Context,
    private val mode: NotebookMode,
    private val onPick: (Int) -> Unit,
    private val onClose: () -> Unit,
    /** Opens the share card starting from a page index (EXPORT-01). */
    private val onShare: (Int) -> Unit = {},
    /** Opens the workshop for changing this notebook (CREATE-12), or null where it can't be. */
    onChange: (() -> Unit)? = null,
) : FrameLayout(context) {
    private val gap = Ui.dp(context, 12f).toInt()
    private val sheet = Sheet()
    private val scroll = ScrollView(context).apply {
        addView(sheet)
        setOnScrollChangeListener { _, _, _, _, _ -> seen() }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post { seen() } }
    }
    private val worker = Executors.newSingleThreadExecutor { r -> Ui.worker("gumpaper-thumbs", r) }
    private val renderer = TileRenderer(mode.view.meshes)
    /** Drawn pages, the ones seen longest ago dropped first: a thousand of them would fill the memory. */
    private val thumbs = object : LinkedHashMap<Id, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Id, Bitmap>) = size > maxOf(MIN_THUMBS, 2 * sheet.childCount)
    }
    private val pagesChanged: () -> Unit = { post { rebuild() } }
    private val inkChanged = Document.Listener { s, _ -> post { thumbs.remove(mode.view.heading(s)?.page ?: s); rebuild() } }

    init {
        setBackgroundColor(0x66000000)
        isClickable = true
        setOnClickListener { onClose() }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.palette.table) }
            setPadding(gap * 2, gap * 2, gap * 2, gap * 2)
        }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.title(context, "Pages", 22f))
        head.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.9f
            text = "Tap a page to open it. Hold a page to drag it somewhere else, or let go for more."
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gap * 2 })
        if (mode.binding.heightMm != null) head.addView(Ui.pill(context, "") {}.apply {
            fun show() { val on = mode.view.turned; text = if (on) "✓ One page at a time" else "One page at a time"; Ui.selected(this, on) }
            setOnClickListener { mode.showOnePage(!mode.view.turned); show() }
            show()
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        if (onChange != null) head.addView(Ui.iconTextPill(context, IconDrawable.Icon.EDIT, "Change", onChange).apply { contentDescription = "Change this notebook" },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        head.addView(Ui.iconTextPill(context, IconDrawable.Icon.SHARE, "Share") { onShare(mode.view.currentPage) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        head.addView(Ui.donePill(context) { onClose() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        card.addView(head)
        card.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = gap })
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(gap * 3, gap * 5, gap * 3, gap * 3) })
        mode.doc.addSurfaceListener(pagesChanged)
        mode.doc.addListener(inkChanged)
        post { rebuild() }
    }

    private val thumbW get() = Ui.dp(context, 120f)
    private val thumbH = thumbW * PageThumbs.shape(mode.binding).toFloat()

    private fun rebuild() {
        sheet.lay(mode.pages.all, ((width - gap * 10) / (thumbW + gap * 2)).toInt().coerceAtLeast(2))
        seen()
    }

    private inner class Cell(val view: View, val thumb: Thumb)

    /**
     * The pages in rows. Only those on screen and a screen either way have views: a notebook of
     * hundreds of pages took a second or more to open, and as long again at every change.
     */
    private inner class Sheet : ViewGroup(context) {
        private var pages: List<Surface> = emptyList()
        private var cols = 2
        /** The top of each row, and the bottom of the last. */
        private var tops = IntArray(1)
        private val cellW = thumbW.toInt() + gap
        private val labelH = label("0").let { it.measure(0, 0); it.measuredHeight }
        private val shown = HashMap<Int, Cell>()
        private val at = IntArray(2)

        fun cell(i: Int) = shown[i]?.view

        fun lay(all: List<Surface>, columns: Int) {
            pages = all; cols = columns
            val rows = (all.size + cols - 1) / cols
            tops = IntArray(rows + 1)
            for (r in 0 until rows) tops[r + 1] = tops[r] + gap / 2 * 2 + labelH + thumbH.toInt()
            removeAllViews(); shown.clear(); requestLayout()
        }

        /** Has views for the pages between [from] and [to] down the sheet, and only those. */
        fun show(from: Int, to: Int) {
            var first = 0; while (first < tops.size - 1 && tops[first + 1] <= from) first++
            var last = first; while (last < tops.size - 1 && tops[last] < to) last++
            val want = first * cols until minOf(pages.size, last * cols)
            val gone = shown.keys.filter { it !in want }
            for (i in gone) removeView(shown.remove(i)!!.view)
            for (i in want) if (i !in shown) shown[i] = cellOf(pages[i], i).also { addView(it.view) }
        }

        /** Asks for the pictures of what has views, nearest [middle] first. */
        fun ask(middle: Int) = shown.entries.sortedBy { (i, _) -> abs((tops[i / cols] + tops[i / cols + 1]) / 2 - middle) }.forEach { it.value.thumb.ask() }

        /** The page at screen ([rx], [ry]), or -1. */
        fun pageAt(rx: Float, ry: Float): Int {
            getLocationOnScreen(at)
            val x = rx - at[0]; val y = ry - at[1]
            val c = floor(x / cellW).toInt(); val r = tops.indexOfLast { it <= y }
            val i = r * cols + c
            return if (c in 0 until cols && r in 0 until tops.size - 1 && i < pages.size) i else -1
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            for ((i, c) in shown) c.view.measure(exactly(cellW), exactly(tops[i / cols + 1] - tops[i / cols]))
            setMeasuredDimension(maxOf(MeasureSpec.getSize(widthSpec), cols * cellW), tops.last())
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for ((i, c) in shown) { val x = i % cols * cellW; val y = tops[i / cols]; c.view.layout(x, y, x + c.view.measuredWidth, y + c.view.measuredHeight) }
        }

        private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
    }

    private fun label(words: String) = TextView(context).apply { typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); gravity = Gravity.CENTER; text = words }

    private fun cellOf(s: Surface, i: Int): Cell {
        val waiting = s.id == mode.pages.waiting?.id
        val thumb = Thumb(s, waiting)
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
            addView(thumb, LinearLayout.LayoutParams(thumbW.toInt(), thumbH.toInt()))
            addView(label(if (waiting) "Next blank page" else "${i + 1}").apply { alpha = if (waiting) 0.6f else 0.9f })
            contentDescription = if (waiting) "Next blank page" else "Page ${i + 1}"
            isClickable = true
            setOnClickListener { onPick(i) }
            if (!waiting) {
                setOnTouchListener(PageHold(this, s, i))
                accessibilityActions(this, actionsFor(this, s, i))
            }
        }
        return Cell(cell, thumb)
    }

    /** TalkBack has no drag: moving page [s] earlier or later stays reachable as actions. */
    private fun actionsFor(v: View, s: Surface, i: Int): List<Pair<String, () -> Unit>> = buildList {
        if (i > 0) add("Move earlier" to { moveTo(s, i, i - 1) })
        if (i < mode.stored.lastIndex) add("Move later" to { moveTo(s, i, i + 1) })
        add("More for this page" to { menu(v, s, i) })
    }

    /** How far down the sheet is, for the thread that draws pages. */
    @Volatile private var seenY = 0

    /** Has the pages on screen, and a screen ahead of them either way, drawn nearest the middle first. */
    private fun seen() {
        val h = scroll.height; if (h == 0) return
        seenY = scroll.scrollY
        sheet.show(seenY - h, seenY + 2 * h)
        sheet.ask(seenY + h / 2)
    }

    private fun accessibilityActions(v: View, acts: List<Pair<String, () -> Unit>>) {
        val ids = acts.map { View.generateViewId() to it }
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                ids.forEach { (k, a) -> info.addAction(AccessibilityNodeInfo.AccessibilityAction(k, a.first)) }
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                ids.firstOrNull { it.first == action }?.let { it.second.second(); true } ?: super.performAccessibilityAction(host, action, args)
        }
    }

    /** Moves page [s] from index [from] so it lies at index [to] (NOTE-05, one undoable step). */
    fun moveTo(s: Surface, from: Int, to: Int) {
        val kept = mode.pages.kept
        if (to == from || to < 0) return
        val before = if (to < from) kept[to].id else kept.getOrNull(to + 1)?.id
        NotebookShelf.move(mode.doc, mode.book.id, kept, s.id, before)
    }

    /** The menu of a held page that was let go where it was. */
    fun menu(anchor: View, s: Surface, i: Int) {
        val kept = mode.pages.kept
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val me = IntArray(2); getLocationInWindow(me)
        val r = RectF((loc[0] - me[0]).toFloat(), (loc[1] - me[1]).toFloat(), (loc[0] - me[0] + anchor.width).toFloat(), (loc[1] - me[1] + anchor.height).toFloat())
        menuShown = HoldMenu.show(this, r, "Page ${i + 1}", listOf(
            HoldMenu.Item(IconDrawable.Icon.COPY, "Duplicate") { NotebookShelf.duplicate(mode.doc, mode.book.id, kept, s.id, System.currentTimeMillis(), Id::new) },
            HoldMenu.Item(IconDrawable.Icon.SHARE, "Share…") { onShare(i) },
            HoldMenu.Item(IconDrawable.Icon.THROW_AWAY, "Delete page", danger = true) { delete(s, i) },
        ))
    }

    /** The centre of page [i]'s thumbnail in window pixels (tests). */
    internal fun cellCentre(i: Int): FloatArray {
        val c = sheet.cell(i)!!; val loc = IntArray(2); c.getLocationInWindow(loc)
        return floatArrayOf(loc[0] + c.width / 2f, loc[1] + c.height / 2f)
    }

    /** The open page menu (tests). */
    var menuShown: PopupWindow? = null
        private set

    /**
     * A finger on a page thumbnail: a tap opens the page; a hold lifts it (haptic, raised and a
     * little larger); dragging then carries it over the others, the page it would land before lit,
     * and letting go moves it there. Let go without moving off the page and its menu opens. Before
     * the hold, moving the finger scrolls the sheet as usual.
     */
    private inner class PageHold(val cell: View, val s: Surface, val i: Int) : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f
        private var lifted = false
        private var moved = false
        private val drift get() = Ui.dp(context, HOLD_DRIFT_DP)
        private val lift = Runnable {
            lifted = true; moved = false
            cell.parent?.requestDisallowInterceptTouchEvent(true)
            cell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            cell.animate().scaleX(1.06f).scaleY(1.06f).translationZ(Ui.dp(context, 12f)).setDuration(120).start()
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; lifted = false; moved = false
                    v.isPressed = true
                    v.postDelayed(lift, HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!lifted) {
                        if (Math.hypot(dx.toDouble(), dy.toDouble()) > Ui.dp(context, 10f)) { v.removeCallbacks(lift); v.isPressed = false }
                    } else {
                        if (!moved && Math.hypot(dx.toDouble(), dy.toDouble()) > drift) moved = true
                        if (moved) { cell.translationX = dx; cell.translationY = dy; mark(dropIndex(e.rawX, e.rawY)) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(lift); v.isPressed = false
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (lifted) {
                        val to = if (moved) dropIndex(e.rawX, e.rawY) else -1
                        mark(-1)
                        cell.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).translationZ(0f).setDuration(140).start()
                        if (up && !moved) menu(cell, s, i)
                        else if (up && to >= 0 && to != i) moveTo(s, i, to)
                    } else if (up && Math.hypot((e.rawX - downX).toDouble(), (e.rawY - downY).toDouble()) <= Ui.dp(context, 10f)) v.performClick()
                    lifted = false; moved = false
                }
            }
            return true
        }

        /** The stored index the page would take if let go at screen ([rx], [ry]); -1 off the pages. */
        private fun dropIndex(rx: Float, ry: Float): Int = sheet.pageAt(rx, ry).takeIf { it != i }?.coerceAtMost(mode.stored.lastIndex) ?: -1

        private var marked = -1
        /** Lights page [k], the one this would land before, or none (-1). */
        private fun mark(k: Int) {
            if (k == marked) return
            sheet.cell(marked)?.background = null
            sheet.cell(k)?.background = GradientDrawable().apply {
                cornerRadius = Ui.dp(context, 10f); setColor((Ui.ACCENT and 0x00FFFFFF) or 0x33000000)
                setStroke(Ui.dp(context, 2f).toInt(), Ui.ACCENT)
            }
            marked = k
        }
    }

    /** NOTE-05: a page with something on it asks first and goes to the wastebasket (SAFE-18); a blank one goes straight away. Both undo. */
    private fun delete(s: Surface, i: Int) {
        val go = { NotebookShelf.delete(mode.doc, mode.book.id, mode.stored, s.id) }
        if (!NotebookShelf.hasInk(mode.doc, mode.book.id, s.id)) { go(); return }
        AlertDialog.Builder(context).setTitle("Delete page ${i + 1}?")
            .setMessage("It goes to the wastebasket with everything on it. Undo brings it back too.")
            .setPositiveButton("Delete") { _, _ -> go() }.setNegativeButton("Keep", null).show()
    }

    /** One page thumbnail: rendered off the UI thread with the notebook's own page drawing. */
    private inner class Thumb(val s: Surface, val waiting: Boolean) : View(context) {
        private val shadow = Paint().apply { color = 0x30000000 }
        private val paper = Paint().apply { color = mode.binding.paperArgb or 0xFF000000.toInt() }
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        @Volatile private var asked = false
        private fun far(): Boolean { val c = parent as? View ?: return true; val y = seenY; val h = scroll.height; return c.bottom < y - 2 * h || c.top > y + 3 * h }
        init { alpha = if (waiting) 0.55f else 1f }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(3f, 4f, width.toFloat(), height.toFloat(), shadow)
            canvas.drawRect(0f, 0f, width - 3f, height - 4f, paper)
            val b = thumbs[s.id]
            if (b != null) canvas.drawBitmap(b, null, RectF(0f, 0f, width - 3f, height - 4f), bmpPaint)
        }

        fun ask() {
            if (asked || width == 0 || s.id in thumbs) return
            asked = true
            val w = (width - 3).coerceAtLeast(1); val h = (height - 4).coerceAtLeast(1)
            val id = s.id
            worker.execute {
                // Scrolled far past before its turn came: it is asked for again when it comes back.
                if (far()) { asked = false; return@execute }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val region = PageThumbs.region(mode.binding) { mode.writtenOn(id) }
                PageDrawing.draw(Canvas(bmp), renderer, region, w / region.width, mode.view.pageContent(id, region, preview = false, skip = null))
                post { thumbs[id] = bmp; invalidate() }
            }
        }
    }

    companion object {
        const val HOLD_MS = 450L
        /** After a hold, the finger may wander this far before it counts as a drag (fingers wobble). */
        const val HOLD_DRIFT_DP = 18f
        private const val MIN_THUMBS = 64
    }

    fun release() {
        mode.doc.removeSurfaceListener(pagesChanged)
        mode.doc.removeListener(inkChanged)
        worker.shutdownNow()
    }
}

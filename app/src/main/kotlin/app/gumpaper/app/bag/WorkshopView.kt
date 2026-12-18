package app.gumpaper.app.bag

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop
import kotlin.math.abs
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
    private val styleOf: (Id) -> BrushStyle?,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    private val contents: BagContents get() = workshop.contents
    var divider: Id? = contents.liveDividers.getOrNull(2)?.id ?: contents.liveDividers.firstOrNull()?.id
        private set
    var bench: BenchView? = null
        private set

    private val table = TableView()
    private val listener: () -> Unit = { post { if (divider?.let(contents::divider)?.trashedAt != null || divider == null) divider = contents.liveDividers.firstOrNull()?.id; table.invalidate() } }

    init {
        isClickable = true
        addView(table, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val gap = Ui.dp(context, 10f).toInt()
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.pill(context, "Undo") { workshop.undo() })
            addView(View(context), LinearLayout.LayoutParams(1, gap))
            addView(Ui.pill(context, "Redo") { workshop.redo() })
        }
        left.elevation = Ui.dp(context, 4f)
        addView(left, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = gap * 2 })
        val make = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((label, tool) in listOf("New pen" to ToolType.PEN, "New pencil" to ToolType.PENCIL, "New highlighter" to ToolType.HIGHLIGHTER, "New wax" to ToolType.WAX))
                addView(Ui.pill(context, label) { makeTool(tool) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        }
        make.elevation = Ui.dp(context, 4f)
        addView(make, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = gap * 2 })
        addView(Ui.pill(context, "Done") { onClose() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = gap * 3; rightMargin = gap * 2 })
        workshop.addListener(listener)
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
    }

    fun release() { workshop.removeListener(listener); closeBench() }

    /** Back: the bench first, then the workshop (Back priority list). */
    fun back(): Boolean { if (bench != null) { closeBench(); return true }; return false }

    /** A new tool starts as a copy of the first of its kind, at a free spot on this divider. */
    fun makeTool(tool: ToolType): Id? {
        val d = divider ?: return null
        val base = contents.inkTools().firstOrNull { it.stationery.tool == tool }?.stationery?.style?.let(styleOf) ?: when (tool) {
            ToolType.PEN -> BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f)
            ToolType.PENCIL -> BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f, hardness = 0.5f, grain = 0.6f)
            ToolType.HIGHLIGHTER -> BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4.5f, nib = Nib.RECTANGLE)
            else -> BrushStyle(ToolType.WAX, 0xFFE98FA8.toInt(), 2.5f, grain = 0.5f)
        }
        val id = workshop.create(tool, base, freeSpot(d, tool))
        openBench(id)
        return id
    }

    fun openBench(item: Id) {
        val it = contents.item(item) ?: return
        if (it.stationery.style == null) return
        closeBench()
        bench = BenchView(context, workshop, item, meshes, styleOf) { closeBench() }.also { it.elevation = Ui.dp(context, 24f); addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); it.requestApplyInsets() }
    }

    fun closeBench() { bench?.let { removeView(it) }; bench = null; table.invalidate() }

    fun showDivider(id: Id) { divider = id; table.invalidate() }

    private fun freeSpot(d: Id, tool: ToolType): Place {
        val w = ToolArt.size(tool)
        val taken = contents.itemsOn(d)
        for (row in 0 until 3) for (col in 0 until 20) {
            val x = 20.0 + col * 20.0; val y = 20.0 + row * 112.0
            if (x + w.widthMm > FACE_W) break
            if (taken.none { abs(it.place.xMm - x) < 16 && abs(it.place.yMm - y) < 60 }) return Place(d, x, y)
        }
        return Place(d, FACE_W / 2, FACE_H / 3)
    }

    companion object {
        const val FACE_W = 250.0
        const val FACE_H = 150.0
        const val TAB_W = 28.0
        const val TAB_H = 11.0
    }

    /** The worktable, the open bag's current divider face, its tabs, the tools, the wastebasket. */
    private inner class TableView : View(context) {
        private val wood = Paint().apply { color = 0xFFB89A74.toInt() }
        private val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F5E9D4.toInt(); pathEffect = DashPathEffect(floatArrayOf(2.2f, 1.6f), 0f); strokeWidth = 0.45f }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); textSize = 4f; textAlign = Paint.Align.CENTER }
        private val r = RectF()
        private var k = 1f; private var fx = 0f; private var fy = 0f
        private var bin = RectF()
        private var dragging: Id? = null
        private var dragDx = 0f; private var dragDy = 0f; private var dragX = 0f; private var dragY = 0f
        private var downX = 0f; private var downY = 0f; private var moved = false
        private var overBin = false

        private fun layoutFace() {
            k = min(width * 0.74f / FACE_W.toFloat(), height * 0.72f / (FACE_H + TAB_H).toFloat())
            fx = (width - FACE_W.toFloat() * k) / 2; fy = (height - FACE_H.toFloat() * k) / 2 + TAB_H.toFloat() * k * 0.5f
            val b = 30f * k
            bin.set(width - b * 1.6f, height - b * 1.9f, width - b * 0.6f, height - b * 0.6f)
        }

        override fun onDraw(canvas: Canvas) {
            layoutFace()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wood)
            val dividers = contents.liveDividers
            val cur = dividers.firstOrNull { it.id == divider }
            canvas.save(); canvas.translate(fx, fy); canvas.scale(k, k)
            // Tabs: the others behind, the current one joined to its face (BAG-03).
            for (d in dividers) if (d.id != divider) tab(canvas, d.tabX, d.argb, d.icon, false)
            tab(canvas, ADD_TAB_X, 0xFF9C8A70.toInt(), "+", false)
            r.set(1.2f, 1.6f, FACE_W.toFloat() + 1.2f, FACE_H.toFloat() + 1.6f); canvas.drawRoundRect(r, 6f, 6f, shadow)
            bagPaint.color = cur?.argb ?: 0xFF7A5C3E.toInt()
            r.set(0f, 0f, FACE_W.toFloat(), FACE_H.toFloat()); canvas.drawRoundRect(r, 6f, 6f, bagPaint)
            r.inset(3f, 3f); canvas.drawRoundRect(r, 4f, 4f, stitch)
            if (cur != null) tab(canvas, cur.tabX, cur.argb, cur.icon, true)
            for (it in divider?.let(contents::itemsOn).orEmpty()) {
                if (it.stationery.id == dragging) continue
                drawItem(canvas, it.stationery.tool, it.stationery.style, it.place.xMm.toFloat(), it.place.yMm.toFloat(), it.place.rotDeg, false)
            }
            canvas.restore()
            drawBin(canvas)
            dragging?.let { id -> contents.item(id)?.let { item ->
                canvas.save(); canvas.translate(fx, fy); canvas.scale(k, k)
                drawItem(canvas, item.stationery.tool, item.stationery.style, (dragX - fx) / k - dragDx, (dragY - fy) / k - dragDy, item.place.rotDeg, true)
                canvas.restore()
            } }
        }

        private fun drawItem(canvas: Canvas, tool: ToolType, style: Id?, x: Float, y: Float, rot: Float, lifted: Boolean) {
            canvas.save(); canvas.translate(x, y); canvas.rotate(rot)
            val s = ToolArt.size(tool)
            r.set(-s.widthMm / 2 + 0.8f, 0.8f + (if (lifted) 2.5f else 0f), s.widthMm / 2 + 0.8f, s.lengthMm + 0.8f + (if (lifted) 2.5f else 0f))
            canvas.drawRoundRect(r, 2f, 2f, shadow)
            ToolArt.draw(canvas, tool, style?.let(styleOf))
            canvas.restore()
        }

        private fun tab(canvas: Canvas, tabX: Float, argb: Int, icon: String, front: Boolean) {
            val x = (FACE_W - TAB_W).toFloat() * tabX
            r.set(x, -TAB_H.toFloat(), x + TAB_W.toFloat(), if (front) 4f else 2f)
            bagPaint.color = if (front) argb else ToolArt.mix(argb, 0xFF000000.toInt(), 0.18f)
            canvas.drawRoundRect(r, 3f, 3f, bagPaint)
            canvas.drawText(icon, x + TAB_W.toFloat() / 2, -TAB_H.toFloat() / 2 + 1.5f, label)
        }

        private fun drawBin(canvas: Canvas) {
            bagPaint.color = if (overBin) 0xFF6B5B4A.toInt() else 0xFF8A7864.toInt()
            canvas.drawRoundRect(bin, 6f, 6f, bagPaint)
            val lid = RectF(bin.left - 4, bin.top - (if (overBin) 18 else 8), bin.right + 4, bin.top - (if (overBin) 10 else 0))
            if (overBin) { canvas.save(); canvas.rotate(-14f, bin.left, bin.top) }
            canvas.drawRoundRect(lid, 4f, 4f, bagPaint)
            if (overBin) canvas.restore()
        }

        private fun itemAt(x: Float, y: Float): BagContents.Item? {
            val mx = (x - fx) / k; val my = (y - fy) / k
            return contents.itemsOn(divider ?: return null).lastOrNull {
                val s = ToolArt.size(it.stationery.tool)
                mx >= it.place.xMm - s.widthMm / 2 - 3 && mx <= it.place.xMm + s.widthMm / 2 + 3 && my >= it.place.yMm - 2 && my <= it.place.yMm + s.lengthMm + 2
            }
        }

        private fun tabAt(x: Float, y: Float): Any? {
            val mx = (x - fx) / k; val my = (y - fy) / k
            if (my < -TAB_H - 2 || my > 2) return null
            fun hit(tabX: Float) = mx >= (FACE_W - TAB_W) * tabX && mx <= (FACE_W - TAB_W) * tabX + TAB_W
            if (hit(ADD_TAB_X)) return "+"
            return contents.liveDividers.lastOrNull { hit(it.tabX) }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; moved = false
                    itemAt(e.x, e.y)?.let { dragging = it.stationery.id; dragDx = (e.x - fx) / k - it.place.xMm.toFloat(); dragDy = (e.y - fy) / k - it.place.yMm.toFloat(); dragX = e.x; dragY = e.y }
                }
                MotionEvent.ACTION_MOVE -> if (dragging != null) {
                    if (abs(e.x - downX) + abs(e.y - downY) > 12) moved = true
                    dragX = e.x; dragY = e.y; overBin = moved && bin.contains(e.x, e.y); invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val id = dragging; dragging = null
                    if (id != null && moved) {
                        if (bin.contains(e.x, e.y)) workshop.trash(id)
                        else {
                            val item = contents.item(id)!!; val s = ToolArt.size(item.stationery.tool)
                            val x = ((e.x - fx) / k - dragDx).toDouble().coerceIn(s.widthMm / 2.0, FACE_W - s.widthMm / 2)
                            val y = ((e.y - fy) / k - dragDy).toDouble().coerceIn(0.0, FACE_H - 20.0)
                            workshop.move(id, item.place.copy(xMm = x, yMm = y))
                        }
                    } else if (id != null) itemMenu(id, e.x, e.y)
                    else when (val t = tabAt(e.x, e.y)) {
                        "+" -> divider = workshop.addDivider(DIVIDER_COLOURS[contents.liveDividers.size % DIVIDER_COLOURS.size], "new")
                        is app.gumpaper.core.model.Divider -> if (t.id == divider) dividerMenu(t, e.x, e.y) else divider = t.id
                    }
                    overBin = false; invalidate()
                }
                MotionEvent.ACTION_CANCEL -> { dragging = null; overBin = false; invalidate() }
            }
            return true
        }

        private fun anchor(x: Float, y: Float): View = View(context).also { a ->
            this@WorkshopView.addView(a, LayoutParams(1, 1).apply { leftMargin = x.toInt(); topMargin = y.toInt() })
        }

        private fun itemMenu(id: Id, x: Float, y: Float) {
            val item = contents.item(id) ?: return
            if (item.stationery.tool == ToolType.ERASER) return
            val a = anchor(x, y)
            PopupMenu(context, a).apply {
                menu.add(0, 1, 0, "Edit"); menu.add(0, 2, 1, "Duplicate"); menu.add(0, 3, 2, "Delete")
                setOnMenuItemClickListener { m -> when (m.itemId) { 1 -> openBench(id); 2 -> workshop.duplicate(id); 3 -> workshop.trash(id) }; true }
                setOnDismissListener { this@WorkshopView.removeView(a) }
                show()
            }
        }

        private fun dividerMenu(d: app.gumpaper.core.model.Divider, x: Float, y: Float) {
            val a = anchor(x, y)
            PopupMenu(context, a).apply {
                menu.add(0, 1, 0, "Next colour"); menu.add(0, 2, 1, "Slide tab left"); menu.add(0, 3, 2, "Slide tab right"); menu.add(0, 4, 3, "Delete divider")
                setOnMenuItemClickListener { m ->
                    when (m.itemId) {
                        1 -> workshop.restyleDivider(d.id, argb = DIVIDER_COLOURS[(DIVIDER_COLOURS.indexOf(d.argb) + 1).mod(DIVIDER_COLOURS.size)])
                        2 -> workshop.restyleDivider(d.id, tabX = d.tabX - 0.08f)
                        3 -> workshop.restyleDivider(d.id, tabX = d.tabX + 0.08f)
                        4 -> {
                            val n = contents.itemsOn(d.id).size
                            // BAG-03: deleting a divider with contents asks first.
                            if (n == 0) workshop.trashDivider(d.id)
                            else AlertDialog.Builder(context).setMessage("Move this divider and the $n things on it to the wastebasket?")
                                .setPositiveButton("Move to wastebasket") { _, _ -> workshop.trashDivider(d.id) }.setNegativeButton("Keep", null).show()
                        }
                    }
                    true
                }
                setOnDismissListener { this@WorkshopView.removeView(a) }
                show()
            }
        }
    }

    private val ADD_TAB_X = 0.98f
    private val DIVIDER_COLOURS = listOf(0xFF7A5C3E, 0xFF8C6A4F, 0xFF3F5E7A, 0xFFB8860B, 0xFF5E7A4F, 0xFF7A3F5E, 0xFF4F4F7A).map { it.toInt() }
}
